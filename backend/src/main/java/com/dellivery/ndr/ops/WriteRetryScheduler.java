package com.dellivery.ndr.ops;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.agent.IstDateValidator;
import com.dellivery.ndr.agent.PendingAction;
import com.dellivery.ndr.agent.PiiScrubberService;
import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Message;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TimelineActor;
import com.dellivery.ndr.domain.WriteActionType;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.tms.TmsException;
import com.dellivery.ndr.tms.TmsWriteResponse;
import com.dellivery.ndr.tms.TmsWriteService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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
    private final MessageRepository messages;
    private final ShipmentRepository shipments;
    private final PiiScrubberService pii;
    private final String opsContact;
    private final JsonMapper json = JsonMapper.builder().build();

    public WriteRetryScheduler(
            ConversationRepository conversations,
            ShipmentTimelineRepository timeline,
            TmsWriteService tmsWrites,
            OpsService ops,
            IstDateValidator dates,
            JdbcTemplate jdbc,
            MessageRepository messages,
            ShipmentRepository shipments,
            PiiScrubberService pii,
            @Value("${app.agent.ops-contact:our support team}") String opsContact) {
        this.conversations = conversations;
        this.timeline = timeline;
        this.tmsWrites = tmsWrites;
        this.ops = ops;
        this.dates = dates;
        this.jdbc = jdbc;
        this.messages = messages;
        this.shipments = shipments;
        this.pii = pii;
        this.opsContact = opsContact;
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
        TmsWriteResponse response;
        try {
            response = tmsWrites.executeWrite(c, AgentOrchestrator.commandFor(action));
        } catch (TmsException e) {
            log.warn("TMS write retry failed for conversation {}: status {}", id, e.status());
            if (e.status() >= 400 && e.status() < 500 && e.status() != 429) {
                escalate(reload(id), action, "write_rejected", "rejected");
            } else if (failedAttempts(c, action) >= MAX_FAILED_ATTEMPTS) {
                escalate(reload(id), action, "write_retry_exhausted", "max_attempts");
            }
            return;
        }
        resolve(reload(id), action, response);
    }

    /** Eval turns do not take the conversation lock, so the row is read again after the TMS call. */
    private Conversation reload(String id) {
        return conversations.findById(id).orElseThrow();
    }

    private void resolve(Conversation c, PendingAction action, TmsWriteResponse response) {
        if (c.getState() != ConversationState.WRITE_PENDING) {
            return;
        }
        c.setState(ConversationState.RESOLVED);
        c.setOutcome(action.type().name().toLowerCase(Locale.ROOT));
        c.setResolvedAt(Instant.now());
        c.setPendingActionJson(null);
        conversations.save(c);
        event(c, "TMS_WRITE_RETRY_OK", Map.of("action", action.type()));
        confirm(c, action, response);
    }

    /** Tells the customer what the retry did, unless they opted out or a person has taken over. */
    private void confirm(Conversation c, PendingAction action, TmsWriteResponse response) {
        Shipment shipment = shipments.findById(c.getAwb()).orElseThrow();
        if (shipment.isOptedOut() || c.isHumanTakeover()) {
            return;
        }
        String text = confirmation(c.getLanguage(), action, response);
        String masked = pii.mask(text, shipment);
        Message m = new Message();
        m.setConversationId(c.getId());
        m.setSender(MessageSender.BOT);
        m.setContent(text);
        m.setMaskedContent(masked);
        messages.save(m);
        event(c, "BOT_MSG", TimelineActor.BOT, Map.of("text", masked));
    }

    /**
     * The same wording {@link AgentOrchestrator} sends when the first write succeeds; WriteRetrySchedulerTest
     * fails if the two drift apart.
     */
    private String confirmation(String language, PendingAction action, TmsWriteResponse response) {
        return switch (action.type()) {
            case REATTEMPT -> localized(language,
                    "Done. We'll re-attempt delivery on %s (%s).",
                    "हो गया। हम %s (%s) को दोबारा डिलीवरी करेंगे।",
                    "Ho gaya. Hum %s (%s) ko dobara delivery karenge.",
                    "சரி. %s (%s) அன்று மீண்டும் டெலிவரி செய்வோம்.")
                    .formatted(action.date(), slotName(action.slot(), language));
            case ADDRESS_UPDATE -> localized(language,
                    "Done. Your address has been updated.",
                    "हो गया। आपका पता अपडेट कर दिया गया है।",
                    "Ho gaya. Aapka address update ho gaya hai.",
                    "சரி. உங்கள் முகவரி புதுப்பிக்கப்பட்டது.");
            case PREPAID_CONVERSION -> response.payment_link() == null
                    ? localized(language,
                            "I've passed this to our team. You can also contact %s.",
                            "मैंने यह हमारी टीम को भेज दिया है। आप %s से भी संपर्क कर सकते हैं।",
                            "Maine yeh hamari team ko bhej diya hai. Aap %s se bhi contact kar sakte hain.",
                            "இதை எங்கள் குழுவிடம் அனுப்பியுள்ளேன். %s-ஐயும் தொடர்பு கொள்ளலாம்.")
                            .formatted(opsContact)
                    : localized(language,
                            "Please pay using this link: %s",
                            "कृपया इस लिंक से भुगतान करें: %s",
                            "Please is link se payment karein: %s",
                            "இந்த இணைப்பில் பணம் செலுத்தவும்: %s")
                            .formatted(response.payment_link());
            case RTO -> localized(language,
                    "Done. The parcel will be returned.",
                    "हो गया। पार्सल वापस भेज दिया जाएगा।",
                    "Ho gaya. Parcel return kar diya jayega.",
                    "சரி. பார்சல் திருப்பி அனுப்பப்படும்.");
            case OPT_OUT -> localized(language,
                    "Understood. We won't message you again.",
                    "ठीक है। अब हम आपको संदेश नहीं भेजेंगे।",
                    "Theek hai. Ab hum aapko message nahi bhejenge.",
                    "சரி. இனி உங்களுக்குச் செய்தி அனுப்ப மாட்டோம்.");
        };
    }

    private static String localized(String language, String en, String hi, String hinglish, String ta) {
        return switch (language) {
            case "hi" -> hi;
            case "hinglish" -> hinglish;
            case "ta" -> ta;
            default -> en;
        };
    }

    private static String slotName(String slot, String language) {
        return switch (language) {
            case "hi" -> Map.of("morning", "सुबह", "afternoon", "दोपहर", "evening", "शाम").get(slot);
            case "ta" -> Map.of("morning", "காலை", "afternoon", "மதியம்", "evening", "மாலை").get(slot);
            default -> slot;
        };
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
        event(c, type, TimelineActor.SYSTEM, detail);
    }

    private void event(Conversation c, String type, TimelineActor actor, Map<String, ?> detail) {
        ShipmentTimeline e = new ShipmentTimeline();
        e.setAwb(c.getAwb());
        e.setConversationId(c.getId());
        e.setEventType(type);
        e.setActor(actor);
        e.setDetailJson(json.writeValueAsString(detail));
        timeline.save(e);
    }
}
