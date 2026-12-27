package com.dellivery.ndr.tms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class TmsClientTest {

    private static final String BASE = "http://tms.test";

    /** A clock that only moves when something sleeps on it. */
    private static final class FakeClock extends Clock {
        private Instant now = Instant.parse("2026-12-25T00:00:00Z");
        final List<Duration> sleeps = new ArrayList<>();

        void sleep(Duration duration) {
            sleeps.add(duration);
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private final FakeClock clock = new FakeClock();
    private final PerKeyRateLimiter limiter = new PerKeyRateLimiter(clock, clock::sleep);
    private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final TmsClient client = new TmsClient(builder.build(), limiter, clock::sleep);

    @AfterEach
    void verifyServer() {
        server.verify();
    }

    @Test
    void fetchAllOpenNdrsFollowsNextPage() {
        server.expect(once(), requestTo(BASE + "/v1/ndr?status=open&page=1&per_page=50"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer key-a"))
                .andRespond(withSuccess(page("AWB1", 1, "2"), MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(BASE + "/v1/ndr?status=open&page=2&per_page=50"))
                .andRespond(withSuccess(page("AWB2", 2, "null"), MediaType.APPLICATION_JSON));

        assertThat(client.fetchAllOpenNdrs("key-a")).extracting(NdrItem::awb).containsExactly("AWB1", "AWB2");
    }

    @Test
    void findNdrReturnsEmptyForUnknownAwb() {
        server.expect(once(), requestTo(BASE + "/v1/ndr?awb=NOPE"))
                .andRespond(withSuccess(
                        "{\"data\":[],\"page\":1,\"per_page\":1,\"total\":0,\"next_page\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.findNdr("key-a", "NOPE")).isEmpty();
    }

    @Test
    void shipmentResponseMatchesLiveShape() {
        server.expect(once(), requestTo(BASE + "/v1/shipments/AWB1"))
                .andRespond(withSuccess("""
                        {"awb":"AWB1","brand":"Wakefit","status":"REATTEMPT_SCHEDULED","payment_mode":"COD",
                         "cod_amount":399,"address":{"line1":"1 Test Rd","city":"Mumbai","pincode":"400013"},
                         "next_attempt":{"date":"2026-12-26","slot":"morning"},"opted_out":false,
                         "timeline":[{"at":"2026-12-21T14:36:29.718Z","event":"DELIVERY_FAILED","detail":"x"}]}
                        """, MediaType.APPLICATION_JSON));

        ShipmentResponse shipment = client.getShipment("key-a", "AWB1");

        assertThat(shipment.next_attempt()).isEqualTo(new NextAttempt(LocalDate.of(2026, 12, 26), "morning"));
        assertThat(shipment.address().landmark()).isNull();
        assertThat(shipment.timeline()).singleElement()
                .satisfies(e -> assertThat(e.event()).isEqualTo("DELIVERY_FAILED"));
    }

    @Test
    void retryAfterIsCappedAtTenSeconds() {
        String url = BASE + "/v1/pincodes/560038";
        for (String retryAfter : List.of("3600", "10", "-5")) {
            server.expect(once(), requestTo(url)).andRespond(
                    withStatus(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, retryAfter));
        }
        server.expect(once(), requestTo(url)).andRespond(withSuccess(
                "{\"pincode\":\"560038\",\"valid\":true,\"serviceable\":true}", MediaType.APPLICATION_JSON));

        assertThat(client.checkPincode("key-a", "560038").serviceable()).isTrue();
        assertThat(clock.sleeps).containsExactly(Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ZERO);
    }

    @Test
    void retries5xxWithTheSameIdempotencyKey() {
        for (HttpStatus status : List.of(HttpStatus.INTERNAL_SERVER_ERROR, HttpStatus.BAD_GATEWAY)) {
            expectReattempt().andRespond(withStatus(status));
        }
        expectReattempt().andRespond(withSuccess(
                "{\"awb\":\"AWB1\",\"status\":\"REATTEMPT_SCHEDULED\",\"opted_out\":false}",
                MediaType.APPLICATION_JSON));

        TmsClient.WriteOutcome outcome = client.write("key-a", "AWB1", reattempt(), "idem-1");

        assertThat(outcome.attempts()).isEqualTo(3);
        assertThat(clock.sleeps).hasSize(2);
        assertThat(clock.sleeps.get(0).toMillis()).isBetween(300L, 375L);
        assertThat(clock.sleeps.get(1).toMillis()).isBetween(600L, 750L);
    }

    @Test
    void honoursRetryAfterOn429() {
        server.expect(once(), requestTo(BASE + "/v1/pincodes/560038"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, "1"));
        server.expect(once(), requestTo(BASE + "/v1/pincodes/560038"))
                .andRespond(withSuccess(pincode("560038", true), MediaType.APPLICATION_JSON));

        assertThat(client.checkPincode("key-a", "560038").serviceable()).isTrue();
        assertThat(clock.sleeps).containsExactly(Duration.ofSeconds(1));
    }

    @Test
    void defaultsToTwoSecondsWhenRetryAfterIsMissingAndStopsAfterFourAttempts() {
        server.expect(times(4), requestTo(BASE + "/v1/pincodes/560038"))
                .andRespond(withRawStatus(429));

        assertThatThrownBy(() -> client.checkPincode("key-a", "560038"))
                .isInstanceOfSatisfying(TmsException.class, e -> {
                    assertThat(e.status()).isEqualTo(429);
                    assertThat(e.attempts()).isEqualTo(4);
                });
        assertThat(clock.sleeps).containsExactly(
                Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(2));
    }

    @Test
    void doesNotRetryOther4xx() {
        expectReattempt().andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT));

        assertThatThrownBy(() -> client.write("key-a", "AWB1", reattempt(), "idem-1"))
                .isInstanceOfSatisfying(TmsException.class, e -> assertThat(e.attempts()).isEqualTo(1));
        assertThat(clock.sleeps).isEmpty();
    }

    @Test
    void optOutSendsAnEmptyObject() {
        server.expect(once(), requestTo(BASE + "/v1/shipments/AWB1/opt-out"))
                .andExpect(content().string("{}"))
                .andRespond(withSuccess("{\"awb\":\"AWB1\",\"opted_out\":true}", MediaType.APPLICATION_JSON));

        assertThat(client.write("key-a", "AWB1", new WriteCommand.OptOut(), "idem-2").response().opted_out())
                .isTrue();
    }

    @Test
    void exhaustingOneKeyDoesNotBlockAnother() {
        for (int i = 0; i < PerKeyRateLimiter.LIMIT; i++) {
            limiter.acquire("key-a");
        }

        limiter.acquire("key-b");
        assertThat(clock.sleeps).isEmpty();

        limiter.acquire("key-a");
        assertThat(clock.sleeps).containsExactly(PerKeyRateLimiter.WINDOW);
    }

    @Test
    void parsesPincodeServiceability() {
        server.expect(once(), requestTo(BASE + "/v1/pincodes/560038"))
                .andRespond(withSuccess(pincode("560038", true), MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(BASE + "/v1/pincodes/41102"))
                .andRespond(withSuccess(pincode("41102", false), MediaType.APPLICATION_JSON));

        assertThat(client.checkPincode("key-a", "560038")).isEqualTo(new PincodeResponse("560038", true, true));
        assertThat(client.checkPincode("key-a", "41102")).isEqualTo(new PincodeResponse("41102", false, false));
    }

    private org.springframework.test.web.client.ResponseActions expectReattempt() {
        return server.expect(once(), requestTo(BASE + "/v1/shipments/AWB1/reattempt"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "idem-1"))
                .andExpect(content().json("{\"date\":\"2026-12-26\",\"slot\":\"morning\",\"note\":\"call first\"}"));
    }

    private static WriteCommand reattempt() {
        return new WriteCommand.Reattempt(LocalDate.of(2026, 12, 26), "morning", "call first");
    }

    private static String page(String awb, int page, String nextPage) {
        return "{\"data\":[{\"awb\":\"%s\"}],\"page\":%d,\"per_page\":50,\"total\":2,\"next_page\":%s}"
                .formatted(awb, page, nextPage);
    }

    private static String pincode(String pincode, boolean ok) {
        return "{\"pincode\":\"%s\",\"valid\":%b,\"serviceable\":%b}".formatted(pincode, ok, ok);
    }
}
