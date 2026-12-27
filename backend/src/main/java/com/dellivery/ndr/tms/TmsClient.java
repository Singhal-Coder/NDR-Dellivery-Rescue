package com.dellivery.ndr.tms;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * TMS HTTP client. Every attempt, retries included, takes a slot from the caller's per-key rate limit.
 * The API key is a per-call argument because each tenant has its own; it is never logged.
 */
@Component
public class TmsClient {

    static final int MAX_ATTEMPTS = 4;
    static final Duration BASE_BACKOFF = Duration.ofMillis(300);
    static final Duration DEFAULT_RETRY_AFTER = Duration.ofSeconds(2);
    /** A longer wait would hold the customer's request and the conversation lock. */
    static final long MAX_RETRY_AFTER_SECONDS = 10;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);
    private static final int PER_PAGE = 50;

    /** A successful write: what the TMS said, how many HTTP attempts it took, and whether it was a replay. */
    public record WriteOutcome(TmsWriteResponse response, int attempts, boolean replayed) {}

    private record Result<T>(ResponseEntity<T> entity, int attempts) {}

    private final RestClient restClient;
    private final PerKeyRateLimiter rateLimiter;
    private final PerKeyRateLimiter.Sleeper sleeper;

    @Autowired
    public TmsClient(@Value("${tms.base-url:${app.tms.base-url}}") String baseUrl, PerKeyRateLimiter rateLimiter) {
        this(defaultRestClient(baseUrl), rateLimiter, Thread::sleep);
    }

    TmsClient(RestClient restClient, PerKeyRateLimiter rateLimiter, PerKeyRateLimiter.Sleeper sleeper) {
        this.restClient = restClient;
        this.rateLimiter = rateLimiter;
        this.sleeper = sleeper;
    }

    private static RestClient defaultRestClient(String baseUrl) {
        var factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        factory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public NdrPageResponse fetchOpenNdrs(String apiKey, int page) {
        return get(apiKey, NdrPageResponse.class, "/v1/ndr?status=open&page={page}&per_page={perPage}", page, PER_PAGE);
    }

    /** With more than {@link PerKeyRateLimiter#LIMIT} pages this blocks on the rate limit. */
    public List<NdrItem> fetchAllOpenNdrs(String apiKey) {
        List<NdrItem> all = new ArrayList<>();
        Integer page = 1;
        while (page != null) {
            NdrPageResponse response = fetchOpenNdrs(apiKey, page);
            all.addAll(response.data());
            page = response.next_page();
        }
        return all;
    }

    public Optional<NdrItem> findNdr(String apiKey, String awb) {
        return get(apiKey, NdrPageResponse.class, "/v1/ndr?awb={awb}", awb).data().stream().findFirst();
    }

    public ShipmentResponse getShipment(String apiKey, String awb) {
        return get(apiKey, ShipmentResponse.class, "/v1/shipments/{awb}", awb);
    }

    public PincodeResponse checkPincode(String apiKey, String pincode) {
        return get(apiKey, PincodeResponse.class, "/v1/pincodes/{pincode}", pincode);
    }

    /** Sends the same {@code idempotencyKey} on every attempt, so a lost response cannot double-book. */
    public WriteOutcome write(String apiKey, String awb, WriteCommand command, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("TMS writes require an idempotency key");
        }
        Result<TmsWriteResponse> result = execute(apiKey, "POST " + command.pathSegment(), () -> restClient
                .post()
                .uri("/v1/shipments/{awb}/{action}", awb, command.pathSegment())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(command)
                .retrieve()
                .toEntity(TmsWriteResponse.class));
        boolean replayed = "true".equalsIgnoreCase(result.entity().getHeaders().getFirst("idempotent-replay"));
        return new WriteOutcome(result.entity().getBody(), result.attempts(), replayed);
    }

    private <T> T get(String apiKey, Class<T> type, String uri, Object... variables) {
        return execute(apiKey, "GET " + uri, () -> restClient
                        .get()
                        .uri(uri, variables)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                        .retrieve()
                        .toEntity(type))
                .entity()
                .getBody();
    }

    private interface Call<T> {
        ResponseEntity<T> run();
    }

    private <T> Result<T> execute(String apiKey, String operation, Call<T> call) {
        for (int attempt = 1; ; attempt++) {
            rateLimiter.acquire(apiKey);
            try {
                ResponseEntity<T> entity = call.run();
                if (entity.getBody() == null) {
                    throw new TmsException(
                            "TMS " + operation + " returned an empty body", entity.getStatusCode().value(), attempt, null);
                }
                return new Result<>(entity, attempt);
            } catch (RestClientException e) {
                int status = e instanceof RestClientResponseException r ? r.getStatusCode().value() : 0;
                Optional<Function<Integer, Duration>> delay = retryDelay(e);
                if (delay.isEmpty() || attempt == MAX_ATTEMPTS) {
                    throw new TmsException(
                            "TMS " + operation + " failed after " + attempt + " attempt(s): " + e.getMessage(),
                            status, attempt, e);
                }
                pause(delay.get().apply(attempt), status, attempt);
            }
        }
    }

    /** Empty means do not retry; otherwise the wait to apply after the given attempt number. */
    private static Optional<Function<Integer, Duration>> retryDelay(RestClientException e) {
        if (e instanceof RestClientResponseException response) {
            if (response.getStatusCode().value() == HttpStatus.TOO_MANY_REQUESTS.value()) {
                Duration retryAfter = retryAfter(response.getResponseHeaders());
                return Optional.of(attempt -> retryAfter);
            }
            if (response.getStatusCode().is5xxServerError()) {
                return Optional.of(TmsClient::backoff);
            }
            // A 2xx whose body was cut off also lands here; fall through to the I/O check.
            if (response.getStatusCode().is4xxClientError()) {
                return Optional.empty();
            }
        }
        if (e instanceof ResourceAccessException || causedByIo(e)) {
            return Optional.of(TmsClient::backoff);
        }
        return Optional.empty();
    }

    private static boolean causedByIo(Throwable e) {
        for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof IOException) {
                return true;
            }
        }
        return false;
    }

    private static Duration retryAfter(HttpHeaders headers) {
        String value = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
        if (value == null) {
            return DEFAULT_RETRY_AFTER;
        }
        try {
            return Duration.ofSeconds(Math.clamp(Long.parseLong(value.strip()), 0, MAX_RETRY_AFTER_SECONDS));
        } catch (NumberFormatException e) {
            return DEFAULT_RETRY_AFTER;
        }
    }

    /** 300ms, 600ms, 1200ms... plus up to 25% jitter. */
    private static Duration backoff(int attempt) {
        long base = BASE_BACKOFF.toMillis() << (attempt - 1);
        return Duration.ofMillis(base + ThreadLocalRandom.current().nextLong(base / 4 + 1));
    }

    private void pause(Duration duration, int status, int attempt) {
        try {
            sleeper.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TmsException("Interrupted while waiting to retry the TMS", status, attempt, e);
        }
    }
}
