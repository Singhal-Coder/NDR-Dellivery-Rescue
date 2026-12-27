package com.dellivery.ndr.ops;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.agent.AgentReply;
import com.dellivery.ndr.agent.PendingAction;
import com.dellivery.ndr.agent.PiiScrubberService;
import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Message;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TimelineActor;
import com.dellivery.ndr.domain.TmsWriteJob;
import com.dellivery.ndr.domain.WriteActionType;
import com.dellivery.ndr.domain.WriteJobStatus;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.repository.TmsWriteJobRepository;
import com.dellivery.ndr.tms.NdrItem;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/** Everything behind the ops console and the customer simulator. */
@Service
public class OpsService {

    private static final int MAX_TEXT_LENGTH = 4000;

    private static final Set<WriteActionType> RESCUE_ACTIONS =
            Set.of(WriteActionType.REATTEMPT, WriteActionType.ADDRESS_UPDATE, WriteActionType.PREPAID_CONVERSION);

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final ShipmentRepository shipments;
    private final ShipmentTimelineRepository timeline;
    private final TmsWriteJobRepository jobs;
    private final AgentOrchestrator agent;
    private final PiiScrubberService pii;
    private final TmsClient tmsClient;
    private final TransactionTemplate transaction;
    private final String defaultApiKey;
    private final JsonMapper json = JsonMapper.builder().build();
    private final ReentrantLock[] locks = new ReentrantLock[64];

    public OpsService(
            ConversationRepository conversations,
            MessageRepository messages,
            ShipmentRepository shipments,
            ShipmentTimelineRepository timeline,
            TmsWriteJobRepository jobs,
            AgentOrchestrator agent,
            PiiScrubberService pii,
            TmsClient tmsClient,
            PlatformTransactionManager transactionManager,
            @Value("${app.tms.api-key:}") String defaultApiKey) {
        this.conversations = conversations;
        this.messages = messages;
        this.shipments = shipments;
        this.timeline = timeline;
        this.jobs = jobs;
        this.agent = agent;
        this.pii = pii;
        this.tmsClient = tmsClient;
        this.transaction = new TransactionTemplate(transactionManager);
        this.defaultApiKey = defaultApiKey;
        Arrays.setAll(locks, i -> new ReentrantLock());
    }

    /**
     * Serialises work on one conversation (or AWB). The agent saves the whole conversation row after the model
     * call, so without this a takeover made during a turn would be overwritten. Single instance only.
     */
    public <T> T locked(String key, Supplier<T> work) {
        ReentrantLock lock = locks[Math.floorMod(key.hashCode(), locks.length)];
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    /** Newest first. A null or blank filter matches everything. */
    public List<OpsDtos.ConversationSummary> list(
            String state, String reason, String brand, String language, Boolean takeover, String q) {
        ConversationState wantedState = parseState(state);
        String needle = blank(q) ? null : q.strip().toLowerCase(Locale.ROOT);
        Map<String, Shipment> byAwb =
                shipments.findAll().stream().collect(Collectors.toMap(Shipment::getAwb, Function.identity()));
        return conversations.findAll().stream()
                .filter(c -> wantedState == null || c.getState() == wantedState)
                .filter(c -> matches(language, c.getLanguage()))
                .filter(c -> takeover == null || c.isHumanTakeover() == takeover)
                .filter(c -> {
                    Shipment s = byAwb.get(c.getAwb());
                    return matches(reason, s.getReasonCode())
                            && matches(brand, s.getBrand())
                            && (needle == null
                                    || s.getAwb().toLowerCase(Locale.ROOT).contains(needle)
                                    || s.getCustomerName().toLowerCase(Locale.ROOT).contains(needle));
                })
                .sorted(Comparator.comparing(Conversation::getUpdatedAt).reversed())
                .map(c -> summary(c, byAwb.get(c.getAwb())))
                .toList();
    }

    public OpsDtos.ConversationDetail detail(String id) {
        Conversation c = conversation(id);
        Shipment s = shipments.findById(c.getAwb()).orElseThrow();
        return new OpsDtos.ConversationDetail(
                c.getId(),
                c.getAwb(),
                c.getState(),
                c.getOutcome(),
                c.getLanguage(),
                c.isHumanTakeover(),
                c.getEstimatedCostInr(),
                c.getCreatedAt(),
                c.getUpdatedAt(),
                c.getResolvedAt(),
                shipmentView(s),
                messages.findByConversationIdOrderByCreatedAtAscIdAsc(id).stream()
                        .map(m -> new OpsDtos.MessageView(m.getId(), m.getSender(), m.getContent(), m.getCreatedAt()))
                        .toList(),
                timeline.findByAwbOrderByCreatedAtAscIdAsc(c.getAwb()).stream()
                        .map(e -> new OpsDtos.TimelineView(
                                e.getId(),
                                e.getEventType(),
                                e.getActor(),
                                e.getDetailJson() == null ? null : json.readTree(e.getDetailJson()),
                                e.getConversationId(),
                                e.getCreatedAt()))
                        .toList());
    }

    public record MaskedPreview(
            String masked_customer_name,
            String masked_phone,
            String masked_address,
            List<MaskedMessage> masked_messages,
            PendingAction pending_action_masked) {}

    public record MaskedMessage(MessageSender sender, String masked_text) {}

    /**
     * Messages are the stored masked copies, which are what the model reads as history. As in the agent, the street
     * of a pending address update is hidden too: it is not on file, so the shipment-based mask misses it.
     */
    public MaskedPreview maskedPreview(String id) {
        Conversation c = conversation(id);
        Shipment s = shipments.findById(c.getAwb()).orElseThrow();
        PendingAction pending = c.getPendingActionJson() == null
                ? null
                : json.readValue(c.getPendingActionJson(), PendingAction.class);
        // Carries only the pending street, so that the scrubber masks it. Never saved.
        Shipment proposed = new Shipment();
        if (pending != null && pending.type() == WriteActionType.ADDRESS_UPDATE) {
            proposed.setAddressLine1(pending.line1());
            pending = new PendingAction(
                    pending.type(),
                    null,
                    null,
                    pii.mask(pending.line1(), proposed),
                    pii.mask(pii.mask(pending.landmark(), proposed), s),
                    pending.city(),
                    pending.pincode());
        }
        String phone = pii.mask(s.getCustomerPhone(), s);
        return new MaskedPreview(
                pii.mask(s.getCustomerName(), s),
                // A number in a format the scrubber does not recognise is still never returned.
                phone.equals(s.getCustomerPhone()) ? "[PHONE]" : phone,
                pii.mask(
                        Stream.of(s.getAddressLine1(), s.getAddressLandmark(), s.getAddressCity(), s.getAddressPincode())
                                .filter(Objects::nonNull)
                                .collect(Collectors.joining(", ")),
                        s),
                messages.findByConversationIdOrderByCreatedAtAscIdAsc(id).stream()
                        .filter(m -> m.getMaskedContent() != null)
                        .map(m -> new MaskedMessage(m.getSender(), pii.mask(m.getMaskedContent(), proposed)))
                        .toList(),
                pending);
    }

    public OpsDtos.ConversationDetail takeover(String id, boolean takeover) {
        return locked(id, () -> {
            transaction.executeWithoutResult(status -> {
                Conversation c = conversation(id);
                if (c.isHumanTakeover() != takeover) {
                    c.setHumanTakeover(takeover);
                    dropUnconfirmedAction(c);
                    conversations.save(c);
                    addEvent(c.getAwb(), id, "HUMAN_TAKEOVER", TimelineActor.OPS, Map.of("takeover", takeover));
                }
            });
            return detail(id);
        });
    }

    /**
     * Once a person has joined, a later "ok" may be answering them, so it must not confirm what the bot proposed.
     * A write the customer already confirmed (WRITE_PENDING) is left alone.
     */
    private static void dropUnconfirmedAction(Conversation c) {
        if (c.getState() == ConversationState.AWAITING_CONFIRMATION) {
            c.setPendingActionJson(null);
            c.setState(ConversationState.AWAITING_REPLY);
        }
    }

    /** Stored as an OPS message; the model is not called. Refused once the customer has opted out. */
    public OpsDtos.ConversationDetail reply(String id, String text) {
        requireText(text);
        return locked(id, () -> {
            transaction.executeWithoutResult(status -> {
                Conversation c = conversation(id);
                Shipment s = shipments.findById(c.getAwb()).orElseThrow();
                if (c.getState() == ConversationState.OPTED_OUT || s.isOptedOut()) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Customer has opted out");
                }
                dropUnconfirmedAction(c);
                conversations.save(c);
                String masked = pii.mask(text, s);
                Message m = new Message();
                m.setConversationId(id);
                m.setSender(MessageSender.OPS);
                m.setContent(text);
                // Masking can lengthen the text.
                m.setMaskedContent(masked.substring(0, Math.min(masked.length(), MAX_TEXT_LENGTH)));
                messages.save(m);
                addEvent(c.getAwb(), id, "OPS_MSG", TimelineActor.OPS, Map.of("text", m.getMaskedContent()));
            });
            return detail(id);
        });
    }

    /** Resumes the latest conversation for this AWB and key, or starts one. */
    public OpsDtos.ConversationDetail startChat(String awb, String tmsApiKey) {
        if (blank(awb)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "awb is required");
        }
        String key = blank(tmsApiKey) ? defaultApiKey : tmsApiKey.strip();
        if (blank(key)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tms_api_key is required");
        }
        String wanted = awb.strip();
        String id = locked(wanted, () -> latestConversation(wanted, key)
                .map(Conversation::getId)
                .orElseGet(() -> newChat(wanted, key)));
        return detail(id);
    }

    public OpsDtos.ConversationDetail customerMessage(String id, String text) {
        requireText(text);
        return locked(id, () -> {
            conversation(id);
            agent.handleCustomerMessage(id, text);
            return detail(id);
        });
    }

    /** Contacts an NDR seen for the first time; a known AWB is left alone. */
    boolean contactIfNew(NdrItem ndr, String apiKey) {
        return locked(ndr.awb(), () -> {
            if (shipments.existsById(ndr.awb())) {
                return false;
            }
            ingestAndStart(ndr, apiKey);
            return true;
        });
    }

    public OpsDtos.Metrics metrics() {
        List<Conversation> all = conversations.findAll();
        long contacted = all.stream().map(Conversation::getAwb).distinct().count();
        List<Conversation> done = all.stream().filter(c -> c.getResolvedAt() != null).toList();
        long resolved = done.stream().map(Conversation::getAwb).distinct().count();
        // From the write log, not the outcome: a later STOP overwrites the outcome but not the rescue.
        long rescued = jobs.findAll().stream()
                .filter(j -> j.getStatus() == WriteJobStatus.SUCCEEDED && RESCUE_ACTIONS.contains(j.getActionType()))
                .map(TmsWriteJob::getAwb)
                .distinct()
                .count();
        BigDecimal totalCost =
                all.stream().map(Conversation::getEstimatedCostInr).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal rescuedPct = contacted == 0
                ? null
                : BigDecimal.valueOf(rescued * 100).divide(BigDecimal.valueOf(contacted), 2, RoundingMode.HALF_UP);
        BigDecimal costPerRescue =
                rescued == 0 ? null : totalCost.divide(BigDecimal.valueOf(rescued), 4, RoundingMode.HALF_UP);
        return new OpsDtos.Metrics(
                contacted, resolved, rescued, rescuedPct, medianSeconds(done), totalCost, costPerRescue);
    }

    private static Long medianSeconds(List<Conversation> done) {
        long[] seconds = done.stream()
                .mapToLong(c -> Duration.between(c.getCreatedAt(), c.getResolvedAt()).toSeconds())
                .sorted()
                .toArray();
        if (seconds.length == 0) {
            return null;
        }
        int middle = seconds.length / 2;
        return seconds.length % 2 == 1 ? seconds[middle] : (seconds[middle - 1] + seconds[middle]) / 2;
    }

    private Optional<Conversation> latestConversation(String awb, String apiKey) {
        return conversations.findByAwb(awb).stream()
                .filter(c -> c.getTmsApiKey().equals(apiKey))
                .max(Comparator.comparing(Conversation::getCreatedAt));
    }

    private String newChat(String awb, String apiKey) {
        Shipment known = shipments.findById(awb).orElse(null);
        AgentReply reply =
                known != null ? agent.startConversation(known, apiKey) : ingestAndStart(lookup(awb, apiKey), apiKey);
        if (reply.conversationId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Customer has opted out");
        }
        return reply.conversationId();
    }

    private NdrItem lookup(String awb, String apiKey) {
        try {
            return tmsClient.findNdr(apiKey, awb)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No NDR for this AWB"));
        } catch (TmsException e) {
            HttpStatus status = e.status() == 404 ? HttpStatus.NOT_FOUND : HttpStatus.BAD_GATEWAY;
            throw new ResponseStatusException(status, "TMS lookup failed", e);
        }
    }

    /** One transaction, so a failure leaves the AWB unknown and it is picked up again. No TMS call inside. */
    private AgentReply ingestAndStart(NdrItem ndr, String apiKey) {
        return transaction.execute(status -> {
            Shipment s = new Shipment();
            s.setAwb(ndr.awb());
            s.setNdrId(ndr.ndr_id());
            s.setBrand(ndr.brand());
            s.setReasonCode(ndr.reason_code());
            s.setCourierRemark(ndr.courier_remark());
            s.setAttemptNo(Objects.requireNonNullElse(ndr.attempt_no(), 1));
            s.setAttemptedAt(ndr.attempted_at());
            s.setPaymentMode(ndr.payment_mode());
            s.setCodAmount(ndr.cod_amount());
            s.setCustomerName(ndr.customer().name());
            s.setCustomerPhone(ndr.customer().phone());
            s.setPreferredLanguage(ndr.customer().preferred_language());
            s.setAddressLine1(ndr.address().line1());
            s.setAddressLandmark(ndr.address().landmark());
            s.setAddressCity(ndr.address().city());
            s.setAddressPincode(ndr.address().pincode());
            s.setItemsJson(ndr.items() == null ? null : json.writeValueAsString(ndr.items()));
            s.setTmsStatus(Objects.requireNonNullElse(ndr.status(), "NDR"));
            Shipment saved = shipments.save(s);

            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("ndr_id", ndr.ndr_id());
            detail.put("reason_code", ndr.reason_code());
            detail.put("attempt_no", ndr.attempt_no());
            addEvent(ndr.awb(), null, "NDR_INGESTED", TimelineActor.SYSTEM, detail);
            return agent.startConversation(saved, apiKey);
        });
    }

    private void addEvent(
            String awb, String conversationId, String type, TimelineActor actor, Map<String, Object> detail) {
        ShipmentTimeline event = new ShipmentTimeline();
        event.setAwb(awb);
        event.setConversationId(conversationId);
        event.setEventType(type);
        event.setActor(actor);
        event.setDetailJson(json.writeValueAsString(detail));
        timeline.save(event);
    }

    private Conversation conversation(String id) {
        return conversations.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown conversation"));
    }

    private static OpsDtos.ConversationSummary summary(Conversation c, Shipment s) {
        return new OpsDtos.ConversationSummary(
                c.getId(),
                c.getAwb(),
                s.getBrand(),
                s.getReasonCode(),
                s.getCustomerName(),
                c.getLanguage(),
                c.getState(),
                c.getOutcome(),
                c.isHumanTakeover(),
                c.getEstimatedCostInr(),
                c.getUpdatedAt());
    }

    private static OpsDtos.ShipmentView shipmentView(Shipment s) {
        return new OpsDtos.ShipmentView(
                s.getAwb(),
                s.getBrand(),
                s.getReasonCode(),
                s.getCourierRemark(),
                s.getAttemptNo(),
                s.getAttemptedAt(),
                s.getPaymentMode(),
                s.getCodAmount(),
                s.getCustomerName(),
                maskPhone(s.getCustomerPhone()),
                s.getAddressLine1(),
                s.getAddressLandmark(),
                s.getAddressCity(),
                s.getAddressPincode(),
                s.getTmsStatus(),
                s.isOptedOut());
    }

    private static String maskPhone(String phone) {
        return phone.length() <= 4 ? "XXXXXX" : "XXXXXX" + phone.substring(phone.length() - 4);
    }

    private static ConversationState parseState(String state) {
        if (blank(state)) {
            return null;
        }
        try {
            return ConversationState.valueOf(state.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown state");
        }
    }

    private static boolean matches(String filter, String value) {
        return blank(filter) || filter.strip().equalsIgnoreCase(value);
    }

    private static void requireText(String text) {
        if (blank(text) || text.length() > MAX_TEXT_LENGTH) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "text is required, up to " + MAX_TEXT_LENGTH + " characters");
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
