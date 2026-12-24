package com.dellivery.ndr.tms;

import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TimelineActor;
import com.dellivery.ndr.domain.TmsWriteJob;
import com.dellivery.ndr.domain.WriteJobStatus;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.repository.TmsWriteJobRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Idempotent TMS write-back, recorded in {@code tms_write_jobs} and the shipment timeline. */
@Service
public class TmsWriteService {

    private static final int MAX_ERROR_LENGTH = 2000;

    private final TmsClient client;
    private final TmsWriteJobRepository jobs;
    private final ShipmentTimelineRepository timeline;
    private final TransactionTemplate transaction;
    private final JsonMapper json = JsonMapper.builder().build();

    public TmsWriteService(
            TmsClient client,
            TmsWriteJobRepository jobs,
            ShipmentTimelineRepository timeline,
            PlatformTransactionManager transactionManager) {
        this.client = client;
        this.jobs = jobs;
        this.timeline = timeline;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * Runs outside any caller transaction so that the IN_PROGRESS row is committed before the TMS is called.
     * The conversation must therefore already be committed.
     *
     * @throws TmsException if the write failed; the job is then FAILED and a later call retries with the same key
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public TmsWriteResponse executeWrite(Conversation conversation, WriteCommand command) {
        String key = idempotencyKey(conversation.getId(), command);
        TmsWriteJob job = jobs.findByIdempotencyKey(key).orElse(null);
        if (job != null && job.getStatus() == WriteJobStatus.SUCCEEDED) {
            return cached(job);
        }
        job = markInProgress(job, conversation, command, key);
        if (job.getStatus() == WriteJobStatus.SUCCEEDED) {
            return cached(job);
        }

        TmsClient.WriteOutcome outcome;
        try {
            outcome = client.write(conversation.getTmsApiKey(), conversation.getAwb(), command, key);
        } catch (TmsException e) {
            recordFailure(key, e);
            throw e;
        }
        recordSuccess(key, outcome);
        return outcome.response();
    }

    static String idempotencyKey(String conversationId, WriteCommand command) {
        StringBuilder canonical = new StringBuilder(conversationId).append(':').append(command.actionType());
        // Length prefixes stop a ':' inside a value from making two different field lists collide.
        command.keyFields().forEach(field -> canonical.append(':').append(field.length()).append(':').append(field));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private TmsWriteJob markInProgress(TmsWriteJob job, Conversation conversation, WriteCommand command, String key) {
        if (job == null) {
            job = new TmsWriteJob();
            job.setConversationId(conversation.getId());
            job.setAwb(conversation.getAwb());
            job.setActionType(command.actionType());
            job.setIdempotencyKey(key);
        }
        job.setPayloadJson(json.writeValueAsString(command));
        job.setStatus(WriteJobStatus.IN_PROGRESS);
        try {
            return jobs.saveAndFlush(job);
        } catch (DataIntegrityViolationException e) {
            // Another thread inserted the same key first. Calling the TMS with that key is still safe.
            return jobs.findByIdempotencyKey(key).orElseThrow(() -> e);
        }
    }

    private void recordSuccess(String key, TmsClient.WriteOutcome outcome) {
        transaction.executeWithoutResult(status -> {
            TmsWriteJob job = jobs.findByIdempotencyKey(key).orElseThrow();
            job.setStatus(WriteJobStatus.SUCCEEDED);
            job.setResponseJson(json.writeValueAsString(outcome.response()));
            job.setAttempts(job.getAttempts() + outcome.attempts());
            job.setLastError(null);

            Map<String, Object> detail = detail(job);
            detail.put("replayed", outcome.replayed());
            detail.put("status", outcome.response().status());
            if (outcome.response().payment_link() != null) {
                detail.put("payment_link", outcome.response().payment_link());
            }
            addTimeline(job, "TMS_WRITE_OK", detail);
        });
    }

    private void recordFailure(String key, TmsException error) {
        transaction.executeWithoutResult(status -> {
            TmsWriteJob job = jobs.findByIdempotencyKey(key).orElseThrow();
            if (job.getStatus() == WriteJobStatus.SUCCEEDED) {
                return; // a concurrent call already got through
            }
            String message = error.getMessage();
            job.setStatus(WriteJobStatus.FAILED);
            job.setAttempts(job.getAttempts() + error.attempts());
            job.setLastError(message.substring(0, Math.min(message.length(), MAX_ERROR_LENGTH)));

            Map<String, Object> detail = detail(job);
            detail.put("http_status", error.status());
            addTimeline(job, "TMS_WRITE_FAILED", detail);
        });
    }

    private static Map<String, Object> detail(TmsWriteJob job) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", job.getActionType());
        detail.put("idempotency_key", job.getIdempotencyKey());
        detail.put("attempts", job.getAttempts());
        return detail;
    }

    private void addTimeline(TmsWriteJob job, String eventType, Map<String, Object> detail) {
        ShipmentTimeline event = new ShipmentTimeline();
        event.setAwb(job.getAwb());
        event.setConversationId(job.getConversationId());
        event.setEventType(eventType);
        event.setActor(TimelineActor.SYSTEM);
        event.setDetailJson(json.writeValueAsString(detail));
        timeline.save(event);
    }

    private TmsWriteResponse cached(TmsWriteJob job) {
        return json.readValue(job.getResponseJson(), TmsWriteResponse.class);
    }
}
