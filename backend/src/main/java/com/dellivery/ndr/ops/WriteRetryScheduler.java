package com.dellivery.ndr.ops;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.agent.IstDateValidator;
import com.dellivery.ndr.agent.PendingAction;
import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TimelineActor;
import com.dellivery.ndr.domain.WriteActionType;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.tms.TmsException;
import com.dellivery.ndr.tms.TmsWriteService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Retries confirmed writes that failed transiently. {@link TmsWriteService} derives the same Idempotency-Key from
 * the same pending action, so a write that did land the first time is not applied twice.
 */
@Service
@ConditionalOnProperty(name = "app.poller.enabled", havingValue = "true")
public class WriteRetryScheduler {

    /** Failed write calls in total, counting the one made during the customer's turn. */
    static final int MAX_FAILED_ATTEMPTS = 5;

    private static final Logger log = LoggerFactory.getLogger(WriteRetryScheduler.class);

    private final ConversationRepository conversations;
    private final ShipmentTimelineRepository timeline;
    private final TmsWriteService tmsWrites;
    private final OpsService ops;
    private final IstDateValidator dates;
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public WriteRetryScheduler(
            ConversationRepository conversations,
            ShipmentTimelineRepository timeline,
            TmsWriteService tmsWrites,
            OpsService ops,
            IstDateValidator dates,
            JdbcTemplate jdbc) {
        this.conversations = conversations;
        this.timeline = timeline;
        this.tmsWrites = tmsWrites;
        this.ops = ops;
        this.dates = dates;
        this.jdbc = jdbc;
    }

    @Scheduled(fixedDelay = 60_000)
    public void retryPendingWrites() {
        List<String> ids = jdbc.queryForList(
                "SELECT id FROM conversations WHERE state = ?", String.class, ConversationState.WRITE_PENDING.name());
        for (String id : ids) {
            try {
                ops.locked(id, () -> {
                    retry(id);
                    return null;
                });
            } catch (RuntimeException e) {
                log.warn("Write retry failed for conversation {}: {}", id, e.getClass().getName());
            }
        }
    }

    private void retry(String id) {
        Conversation c = conversations.findById(id).orElseThrow();
        // The customer or ops may have acted since the query.
        if (c.getState() != ConversationState.WRITE_PENDING || c.isHumanTakeover()) {
            return;
        }
        PendingAction action = json.readValue(c.getPendingActionJson(), PendingAction.class);
        if (action.type() == WriteActionType.REATTEMPT && action.date().isBefore(dates.today())) {
            escalate(c, action, "write_retry_exhausted", "date_passed");
            return;
        }
        if (failedAttempts(c, action) >= MAX_FAILED_ATTEMPTS) {
            escalate(c, action, "write_retry_exhausted", "max_attempts");
            return;
        }
        try {
            tmsWrites.executeWrite(c, AgentOrchestrator.commandFor(action));
        } catch (TmsException e) {
            log.warn("TMS write retry failed for conversation {}: status {}", id, e.status());
            if (e.status() >= 400 && e.status() < 500 && e.status() != 429) {
                escalate(reload(id), action, "write_rejected", "rejected");
            } else if (failedAttempts(c, action) >= MAX_FAILED_ATTEMPTS) {
                escalate(reload(id), action, "write_retry_exhausted", "max_attempts");
            }
            return;
        }
        resolve(reload(id), action);
    }

    /** Eval turns do not take the conversation lock, so the row is read again after the TMS call. */
    private Conversation reload(String id) {
        return conversations.findById(id).orElseThrow();
    }

    private void resolve(Conversation c, PendingAction action) {
        if (c.getState() != ConversationState.WRITE_PENDING) {
            return;
        }
        c.setState(ConversationState.RESOLVED);
        c.setOutcome(action.type().name().toLowerCase(Locale.ROOT));
        c.setResolvedAt(Instant.now());
        c.setPendingActionJson(null);
        conversations.save(c);
        event(c, "TMS_WRITE_RETRY_OK", Map.of("action", action.type()));
    }

    private void escalate(Conversation c, PendingAction action, String outcome, String reason) {
        if (c.getState() != ConversationState.WRITE_PENDING) {
            return;
        }
        c.setState(ConversationState.ESCALATED);
        c.setOutcome(outcome);
        conversations.save(c);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", action.type());
        detail.put("reason", reason);
        detail.put("failed_attempts", failedAttempts(c, action));
        event(c, "TMS_WRITE_RETRY_EXHAUSTED", detail);
    }

    /** Counted from the timeline, so the limit holds across restarts. */
    private long failedAttempts(Conversation c, PendingAction action) {
        return timeline.findByAwbOrderByCreatedAtAscIdAsc(c.getAwb()).stream()
                .filter(e -> "TMS_WRITE_FAILED".equals(e.getEventType()))
                .filter(e -> c.getId().equals(e.getConversationId()))
                .filter(e -> action.type().name().equals(
                        json.readTree(e.getDetailJson()).path("action").asString()))
                .count();
    }

    private void event(Conversation c, String type, Map<String, ?> detail) {
        ShipmentTimeline e = new ShipmentTimeline();
        e.setAwb(c.getAwb());
        e.setConversationId(c.getId());
        e.setEventType(type);
        e.setActor(TimelineActor.SYSTEM);
        e.setDetailJson(json.writeValueAsString(detail));
        timeline.save(e);
    }
}
