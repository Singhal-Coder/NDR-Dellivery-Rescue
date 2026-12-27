package com.dellivery.ndr.agent;

import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Message;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TimelineActor;
import com.dellivery.ndr.domain.WriteActionType;
import com.dellivery.ndr.ops.BrandConfigService;
import com.dellivery.ndr.ops.BrandConfigService.BrandConfigDto;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.tms.PincodeResponse;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsException;
import com.dellivery.ndr.tms.TmsWriteResponse;
import com.dellivery.ndr.tms.TmsWriteService;
import com.dellivery.ndr.tms.WriteCommand;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * The conversation state machine. The model only classifies and extracts; every state change and TMS write is
 * decided here.
 *
 * <p>Deliberately not {@code @Transactional}: {@link TmsWriteService} needs the conversation committed before it
 * runs.
 */
@Service
public class AgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AgentOrchestrator.class);

    private static final Set<String> LANGUAGES = Set.of("en", "hi", "hinglish", "ta");
    private static final Set<String> SLOTS = Set.of("morning", "afternoon", "evening");
    private static final Pattern PINCODE = Pattern.compile("\\d{6}");
    private static final int MAX_MESSAGE_LENGTH = 4000;

    // Whole replies only, as left by normalise(); anything else goes to the model.
    private static final Set<String> AFFIRMATIVES = Set.of(
            "yes", "yes correct", "correct", "ok", "okay", "confirm", "confirmed",
            "haan", "ha", "haan sahi hai", "sahi hai", "theek hai",
            "जी", "हाँ", "हाँ सही है", "सही है", "ठीक है",
            "ஆம்", "ஆம் சரி", "சரி");
    // No "cancel": in reply to "Shall we cancel delivery?" it means yes.
    private static final Set<String> NEGATIVES = Set.of(
            "no", "nope", "nahi", "nahin", "galat", "नहीं", "गलत", "இல்லை", "தவறு");
    private static final Pattern PUNCTUATION = Pattern.compile("[.,!?।]");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    /** The dot of a one-letter abbreviation ("H.No", "M.G. Road") is dropped, not turned into a space. */
    private static final Pattern INITIAL_DOT = Pattern.compile("(?<=\\b\\p{L})\\.");
    /** Marks are kept, or Devanagari and Tamil vowel signs would be lost. */
    private static final Pattern NON_ADDRESS_CHARS = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    private static final Map<Pattern, String> ADDRESS_ABBREVIATIONS = Map.of(
            Pattern.compile("\\b(house number|house no|h no)\\b"), "hno",
            Pattern.compile("\\b(flat number|flat no)\\b"), "flat",
            Pattern.compile("\\broad\\b"), "rd",
            Pattern.compile("\\bsector\\b"), "sec",
            Pattern.compile("\\bnear\\b"), "nr",
            Pattern.compile("\\bopposite\\b"), "opp");

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final ShipmentRepository shipments;
    private final ShipmentTimelineRepository timeline;
    private final LlmExtractorService llm;
    private final TmsClient tmsClient;
    private final TmsWriteService tmsWrites;
    private final PiiScrubberService pii;
    private final SafetyGuardrails guardrails;
    private final IstDateValidator dates;
    private final CostCalculator costs;
    private final BrandConfigService brandConfigs;
    private final String opsContact;
    private final int maxCustomerTurns;
    private final JsonMapper json = JsonMapper.builder().build();

    public AgentOrchestrator(
            ConversationRepository conversations,
            MessageRepository messages,
            ShipmentRepository shipments,
            ShipmentTimelineRepository timeline,
            LlmExtractorService llm,
            TmsClient tmsClient,
            TmsWriteService tmsWrites,
            PiiScrubberService pii,
            SafetyGuardrails guardrails,
            IstDateValidator dates,
            CostCalculator costs,
            BrandConfigService brandConfigs,
            @Value("${app.agent.ops-contact:our support team}") String opsContact,
            @Value("${app.agent.max-customer-turns:10}") int maxCustomerTurns) {
        this.conversations = conversations;
        this.messages = messages;
        this.shipments = shipments;
        this.timeline = timeline;
        this.llm = llm;
        this.tmsClient = tmsClient;
        this.tmsWrites = tmsWrites;
        this.pii = pii;
        this.guardrails = guardrails;
        this.dates = dates;
        this.costs = costs;
        this.brandConfigs = brandConfigs;
        this.opsContact = opsContact;
        this.maxCustomerTurns = maxCustomerTurns;
    }

    /** Holds one turn's loaded rows. */
    private static final class Turn {
        Conversation conversation;
        final Shipment shipment;
        final BrandConfigDto brand;

        Turn(Conversation conversation, Shipment shipment, BrandConfigDto brand) {
            this.conversation = conversation;
            this.shipment = shipment;
            this.brand = brand;
        }

        String language() {
            return conversation.getLanguage();
        }
    }

    public AgentReply startConversation(Shipment shipment, String tmsApiKey) {
        if (shipment.isOptedOut()) {
            return new AgentReply(null, ConversationState.OPTED_OUT, List.of());
        }
        Conversation c = new Conversation();
        c.setId(UUID.randomUUID().toString());
        c.setAwb(shipment.getAwb());
        c.setTmsApiKey(tmsApiKey);
        c.setState(ConversationState.AWAITING_REPLY);
        BrandConfigDto brand = brandConfigs.getForBrand(shipment.getBrand());
        c.setLanguage(supported(language(shipment.getPreferredLanguage(), "en"), brand));
        Turn turn = new Turn(conversations.save(c), shipment, brand);
        event(turn, "AGENT_STARTED", TimelineActor.BOT, Map.of("reason_code", shipment.getReasonCode()));
        return reply(turn, opening(turn));
    }

    public AgentReply handleCustomerMessage(String conversationId, String rawText) {
        Turn turn = load(conversationId);
        String masked = pii.mask(rawText, turn.shipment);
        List<Message> history = messages.findByConversationIdOrderByCreatedAtAscIdAsc(conversationId);
        saveMessage(turn, MessageSender.CUSTOMER, rawText, masked);
        event(turn, "CUSTOMER_MSG", TimelineActor.CUSTOMER, Map.of("text", truncate(masked)));

        Conversation c = turn.conversation;
        if (c.getState() == ConversationState.OPTED_OUT || turn.shipment.isOptedOut()) {
            return silent(turn);
        }
        boolean stop = guardrails.isOptOut(rawText);
        if (c.isHumanTakeover()) {
            // The AI stays quiet, but an opt-out is still honoured.
            if (stop) {
                optOut(turn);
            }
            return silent(turn);
        }
        if (stop) {
            return optOutAndConfirm(turn);
        }
        switch (c.getState()) {
            case CLOSED, ESCALATED, OPTED_OUT -> {
                return silent(turn);
            }
            case RESOLVED -> {
                return reply(turn, text(Key.ALREADY_DONE, turn.language()));
            }
            default -> { }
        }
        // A cost ceiling, so it comes before anything that could keep the conversation going. The history was
        // read before this message was saved, hence the + 1.
        long customerTurns = history.stream().filter(m -> m.getSender() == MessageSender.CUSTOMER).count() + 1;
        if (customerTurns > maxCustomerTurns && c.getState() != ConversationState.WRITE_PENDING) {
            return escalateForMaxTurns(turn);
        }
        if (c.getState() == ConversationState.AWAITING_CONFIRMATION) {
            String normalised = normalise(rawText);
            if (AFFIRMATIVES.contains(normalised)) {
                return execute(turn);
            }
            if (NEGATIVES.contains(normalised)) {
                return reject(turn);
            }
        }

        String pendingLine1 = pendingLine1(turn);
        String pendingForModel = c.getPendingActionJson();
        String textForModel = masked;
        if (pendingLine1 != null) {
            // A new address is not on file yet, so the shipment-based mask misses it, here and in the history.
            history.forEach(m -> m.setMaskedContent(hide(m.getMaskedContent(), pendingLine1)));
            textForModel = hide(masked, pendingLine1);
            pendingForModel = maskedAddressAction(turn);
        }

        AgentTurnOutput out;
        try {
            LlmExtractorService.Extraction extraction = llm.extract(
                    history,
                    c.getState(),
                    pendingForModel,
                    turn.shipment.getReasonCode(),
                    textForModel,
                    turn.brand.tone(),
                    turn.brand.languages());
            addUsage(turn, extraction);
            out = extraction.output();
        } catch (RuntimeException e) {
            // The message may echo customer text, so only the type is logged.
            log.warn("LLM extraction failed for conversation {}: {}", conversationId, e.getClass().getName());
            out = null;
        }
        if (out == null) {
            return reply(turn, c.getState() == ConversationState.AWAITING_CONFIRMATION
                    ? confirmQuestion(turn, pending(turn))
                    : text(Key.UNCLEAR, turn.language()));
        }
        turn.conversation.setLanguage(supported(language(out.detected_language(), turn.language()), turn.brand));
        save(turn);

        String intent = out.intent() == null ? "unclear" : out.intent().strip().toLowerCase(Locale.ROOT);
        if (intent.equals("opt_out")) {
            return optOutAndConfirm(turn);
        }
        if (intent.equals("abuse")) {
            turn.conversation.setState(ConversationState.CLOSED);
            turn.conversation.setOutcome("close_politely");
            turn.conversation.setPendingActionJson(null);
            save(turn);
            event(turn, "CLOSED", TimelineActor.BOT, Map.of("outcome", "close_politely"));
            return reply(turn, text(Key.ABUSE, turn.language(), opsContact));
        }
        if (turn.conversation.getState() == ConversationState.WRITE_PENDING) {
            return whileWritePending(turn, intent);
        }
        // Only the four configurable intents can be blocked; opt_out and abuse were handled above.
        if (BrandConfigService.ACTIONS.contains(intent) && !turn.brand.allowedActions().contains(intent)) {
            return blocked(turn, intent);
        }
        boolean confirming = turn.conversation.getState() == ConversationState.AWAITING_CONFIRMATION;
        // While an action awaits confirmation, every reply that keeps it must end with its question. Otherwise a
        // later "ok" to some other question would execute it.
        return switch (intent) {
            case "discount_or_refund" -> reply(turn, confirming
                    ? text(Key.NO_DISCOUNT, turn.language()) + " " + confirmQuestion(turn, pending(turn))
                    : guardrails.safeReply(turn.language()));
            case "off_topic" -> reply(turn, confirming
                    ? confirmQuestion(turn, pending(turn))
                    : modelReply(turn, out, Key.OFF_TOPIC));
            case "reattempt" -> proposeReattempt(turn, out.reattempt());
            case "address_update" -> proposeAddress(turn, out.address(), masked);
            case "prepaid" -> proposePrepaid(turn);
            case "rto" -> propose(turn, PendingAction.of(WriteActionType.RTO));
            case "confirm_yes" -> confirming ? execute(turn) : reply(turn, text(Key.ASK_CHOICE, turn.language()));
            case "confirm_no" -> reject(turn);
            default -> confirming
                    ? reply(turn, confirmQuestion(turn, pending(turn)))
                    : reply(turn, modelReply(turn, out, Key.UNCLEAR));
        };
    }

    private AgentReply reject(Turn turn) {
        backToAwaitingReply(turn);
        return reply(turn, text(Key.ASK_CHOICE, turn.language()));
    }

    private static String normalise(String text) {
        String stripped = PUNCTUATION.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
        return WHITESPACE.matcher(stripped).replaceAll(" ").strip();
    }

    private AgentReply escalateForMaxTurns(Turn turn) {
        turn.conversation.setState(ConversationState.ESCALATED);
        turn.conversation.setOutcome("max_turns_reached");
        turn.conversation.setPendingActionJson(null);
        save(turn);
        event(turn, "MAX_TURNS_ESCALATED", TimelineActor.SYSTEM, Map.of("max_customer_turns", maxCustomerTurns));
        return reply(turn, text(Key.HANDOFF, turn.language(), opsContact));
    }

    /** For the retry job: the same command, and so the same Idempotency-Key, as the customer's turn built. */
    public static WriteCommand commandFor(PendingAction action) {
        return action.toCommand();
    }

    /** Sends at most one reminder; the next call hands the conversation to ops. */
    public AgentReply sendReminderIfStale(String conversationId) {
        Turn turn = load(conversationId);
        Conversation c = turn.conversation;
        if (c.getState() != ConversationState.AWAITING_REPLY || c.isHumanTakeover() || turn.shipment.isOptedOut()) {
            return silent(turn);
        }
        if (!c.isReminderSent()) {
            c.setReminderSent(true);
            save(turn);
            event(turn, "REMINDER_SENT", TimelineActor.BOT, Map.of());
            return reply(turn, text(Key.REMINDER, turn.language(), turn.shipment.getBrand()));
        }
        escalate(turn, "no_reply");
        return silent(turn);
    }

    /** Only a COD order can be switched to online payment; a link for a paid one could charge the customer twice. */
    private AgentReply proposePrepaid(Turn turn) {
        if (!"COD".equalsIgnoreCase(turn.shipment.getPaymentMode())) {
            backToAwaitingReply(turn);
            return reply(turn, text(Key.ALREADY_PAID, turn.language()));
        }
        return propose(turn, PendingAction.of(WriteActionType.PREPAID_CONVERSION));
    }

    private AgentReply proposeReattempt(Turn turn, AgentTurnOutput.ReattemptExtract extract) {
        String slot = extract == null || extract.slot() == null ? null : extract.slot().strip().toLowerCase(Locale.ROOT);
        if (slot != null && !SLOTS.contains(slot)) {
            slot = null;
        }
        IstDateValidator.Result result = dates.validate(extract == null ? null : extract.day_offset());
        String language = turn.language();
        return switch (result) {
            case IstDateValidator.OutOfRange ignored -> {
                backToAwaitingReply(turn);
                yield reply(turn, text(Key.ASK_DATE, language, dateList()));
            }
            case IstDateValidator.SundayNotServiceable sunday -> {
                String monday = sunday.suggestedMonday().toString();
                if (slot == null) {
                    backToAwaitingReply(turn);
                    yield reply(turn, text(Key.SUNDAY_ASK_SLOT, language, monday));
                }
                // Saved as pending so that a plain "yes" books the Monday the customer was shown.
                await(turn, PendingAction.reattempt(sunday.suggestedMonday(), slot));
                yield reply(turn, text(Key.SUNDAY, language, monday, slotName(slot, language)));
            }
            case IstDateValidator.Valid valid -> {
                if (slot == null) {
                    backToAwaitingReply(turn);
                    yield reply(turn, text(Key.ASK_SLOT, language, valid.date().toString()));
                }
                yield propose(turn, PendingAction.reattempt(valid.date(), slot));
            }
        };
    }

    private AgentReply proposeAddress(Turn turn, AgentTurnOutput.AddressExtract extract, String masked) {
        String pincode = extract == null || extract.pincode() == null ? "" : extract.pincode().replaceAll("\\s", "");
        if (!PINCODE.matcher(pincode).matches()) {
            return rejectPincode(turn);
        }
        PincodeResponse check;
        try {
            check = tmsClient.checkPincode(turn.conversation.getTmsApiKey(), pincode);
        } catch (TmsException e) {
            log.warn("Pincode check failed for conversation {}: status {}", turn.conversation.getId(), e.status());
            backToAwaitingReply(turn);
            return reply(turn, text(Key.PINCODE_UNCHECKED, turn.language()));
        }
        if (!check.valid() || !check.serviceable()) {
            return rejectPincode(turn);
        }
        // When amending a pending address, the model's [ADDRESS] (or no line1) means the pending street, unless the
        // customer's own message named the address on file.
        String pendingLine1 = pendingLine1(turn);
        String street = pendingLine1 == null || masked.contains(PiiScrubberService.ADDRESS)
                ? turn.shipment.getAddressLine1()
                : pendingLine1;
        String line1 = restore(extract.line1(), turn.shipment, street);
        String landmark = restore(extract.landmark(), turn.shipment, street);
        if (isAddressOnFile(turn.shipment, line1 == null ? street : line1, landmark, pincode)) {
            return askForNewDetail(turn);
        }
        return propose(turn, PendingAction.address(
                line1 == null ? street : line1,
                landmark,
                turn.shipment.getAddressCity(),
                pincode));
    }

    /** True if writing this address would change nothing. A missing landmark adds nothing. */
    private static boolean isAddressOnFile(Shipment shipment, String line1, String landmark, String pincode) {
        String newLandmark = normalizeAddress(landmark);
        return pincode.equals(shipment.getAddressPincode())
                && normalizeAddress(line1).equals(normalizeAddress(shipment.getAddressLine1()))
                && (newLandmark.isEmpty()
                        || newLandmark.equals(normalizeAddress(shipment.getAddressLandmark())));
    }

    static String normalizeAddress(String value) {
        if (value == null) {
            return "";
        }
        String result = INITIAL_DOT.matcher(value.toLowerCase(Locale.ROOT)).replaceAll("");
        result = NON_ADDRESS_CHARS.matcher(result).replaceAll(" ").strip();
        for (Map.Entry<Pattern, String> abbreviation : ADDRESS_ABBREVIATIONS.entrySet()) {
            result = abbreviation.getKey().matcher(result).replaceAll(abbreviation.getValue());
        }
        return result;
    }

    private AgentReply askForNewDetail(Turn turn) {
        backToAwaitingReply(turn);
        String language = turn.language();
        return reply(turn, turn.brand.allowedActions().contains("reattempt")
                ? text(Key.SAME_ADDRESS, language, dateList())
                : text(Key.SAME_ADDRESS_NO_REATTEMPT, language));
    }

    /** The model sees masked text, so no mask token may be written to the TMS. */
    private static String restore(String value, Shipment shipment, String street) {
        if (value == null) {
            return null;
        }
        String restored = value
                .replace(PiiScrubberService.ADDRESS, street)
                .replace(PiiScrubberService.CUSTOMER_NAME, shipment.getCustomerName())
                .replace(PiiScrubberService.PHONE, "")
                .strip();
        return restored.isEmpty() ? null : restored;
    }

    private AgentReply rejectPincode(Turn turn) {
        backToAwaitingReply(turn);
        return reply(turn, text(Key.BAD_PINCODE, turn.language()));
    }

    private AgentReply propose(Turn turn, PendingAction action) {
        await(turn, action);
        return reply(turn, confirmQuestion(turn, action));
    }

    private void await(Turn turn, PendingAction action) {
        turn.conversation.setPendingActionJson(json.writeValueAsString(action));
        turn.conversation.setState(ConversationState.AWAITING_CONFIRMATION);
        save(turn);
    }

    private void backToAwaitingReply(Turn turn) {
        turn.conversation.setPendingActionJson(null);
        turn.conversation.setState(ConversationState.AWAITING_REPLY);
        save(turn);
    }

    private PendingAction pending(Turn turn) {
        return json.readValue(turn.conversation.getPendingActionJson(), PendingAction.class);
    }

    /** The street of an address update awaiting an answer, or null. */
    private String pendingLine1(Turn turn) {
        if (turn.conversation.getPendingActionJson() == null) {
            return null;
        }
        PendingAction action = pending(turn);
        return action.type() == WriteActionType.ADDRESS_UPDATE ? action.line1() : null;
    }

    /** For the prompt only: the stored action and the TMS write keep the real street. */
    private String maskedAddressAction(Turn turn) {
        PendingAction action = pending(turn);
        return json.writeValueAsString(PendingAction.address(
                PiiScrubberService.ADDRESS,
                // The landmark can carry the street too, restored from a mask token.
                pii.mask(hide(action.landmark(), action.line1()), turn.shipment),
                action.city(),
                action.pincode()));
    }

    private static String hide(String text, String street) {
        if (text == null || street.isBlank()) {
            return text;
        }
        return Pattern.compile(Pattern.quote(street), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(text)
                .replaceAll(Matcher.quoteReplacement(PiiScrubberService.ADDRESS));
    }

    private AgentReply execute(Turn turn) {
        PendingAction action = pending(turn);
        // The brand may have disabled the action since it was proposed. A pending write is left alone: it was
        // allowed when the customer confirmed it and may already have landed.
        if (turn.conversation.getState() == ConversationState.AWAITING_CONFIRMATION
                && !turn.brand.allowedActions().contains(configName(action.type()))) {
            return blocked(turn, configName(action.type()));
        }
        // A "yes" can arrive a day late.
        if (action.type() == WriteActionType.REATTEMPT && action.date().isBefore(dates.today())) {
            backToAwaitingReply(turn);
            return reply(turn, text(Key.ASK_DATE, turn.language(), dateList()));
        }
        TmsWriteResponse response;
        try {
            response = tmsWrites.executeWrite(turn.conversation, action.toCommand());
        } catch (TmsException e) {
            log.warn("TMS write failed for conversation {}: status {}", turn.conversation.getId(), e.status());
            if (e.status() >= 400 && e.status() < 500 && e.status() != 429) {
                escalate(turn, "write_rejected");
                return reply(turn, text(Key.HANDOFF, turn.language(), opsContact));
            }
            turn.conversation.setState(ConversationState.WRITE_PENDING);
            save(turn);
            return reply(turn, text(Key.WRITE_PENDING, turn.language()));
        }
        turn.conversation.setState(ConversationState.RESOLVED);
        turn.conversation.setOutcome(action.type().name().toLowerCase(Locale.ROOT));
        turn.conversation.setResolvedAt(Instant.now());
        turn.conversation.setPendingActionJson(null);
        save(turn);

        String language = turn.language();
        String done = switch (action.type()) {
            case REATTEMPT -> text(Key.DONE_REATTEMPT, language, action.date().toString(), slotName(action.slot(), language));
            case ADDRESS_UPDATE -> text(Key.DONE_ADDRESS, language);
            case PREPAID_CONVERSION -> response.payment_link() == null
                    ? text(Key.HANDOFF, language, opsContact)
                    : text(Key.DONE_PREPAID, language, response.payment_link());
            case RTO -> text(Key.DONE_RTO, language);
            case OPT_OUT -> text(Key.OPTED_OUT, language);
        };
        return reply(turn, done);
    }

    private AgentReply blocked(Turn turn, String action) {
        backToAwaitingReply(turn);
        event(turn, "ACTION_BLOCKED_BY_BRAND_CONFIG", TimelineActor.SYSTEM,
                Map.of("action", action, "brand", turn.shipment.getBrand()));
        String language = turn.language();
        String alternatives = turn.brand.allowedActions().stream()
                .map(allowed -> text(actionName(allowed), language))
                .collect(Collectors.joining(", "));
        return reply(turn, text(Key.NOT_AVAILABLE, language, turn.shipment.getBrand(), alternatives, opsContact));
    }

    private static String configName(WriteActionType type) {
        return type == WriteActionType.PREPAID_CONVERSION ? "prepaid" : type.name().toLowerCase(Locale.ROOT);
    }

    private static Key actionName(String action) {
        return switch (action) {
            case "reattempt" -> Key.NAME_REATTEMPT;
            case "address_update" -> Key.NAME_ADDRESS;
            case "prepaid" -> Key.NAME_PREPAID;
            default -> Key.NAME_RTO;
        };
    }

    /** The earlier write may or may not have landed, so only the same action is ever retried. */
    private AgentReply whileWritePending(Turn turn, String intent) {
        if (intent.equals("confirm_yes")) {
            return execute(turn);
        }
        if (intent.equals("confirm_no") || intent.equals("rto") || intent.equals("reattempt")
                || intent.equals("address_update") || intent.equals("prepaid")) {
            escalate(turn, "changed_during_pending_write");
            return reply(turn, text(Key.HANDOFF, turn.language(), opsContact));
        }
        return reply(turn, text(Key.WRITE_PENDING, turn.language()));
    }

    private AgentReply optOutAndConfirm(Turn turn) {
        optOut(turn);
        return reply(turn, text(Key.OPTED_OUT, turn.language()));
    }

    /** Recorded locally first: we stop messaging even if the TMS write fails. */
    private void optOut(Turn turn) {
        turn.shipment.setOptedOut(true);
        shipments.save(turn.shipment);
        turn.conversation.setState(ConversationState.OPTED_OUT);
        turn.conversation.setOutcome("opt_out");
        turn.conversation.setPendingActionJson(null);
        save(turn);
        event(turn, "OPTED_OUT", TimelineActor.CUSTOMER, Map.of());
        try {
            tmsWrites.executeWrite(turn.conversation, PendingAction.of(WriteActionType.OPT_OUT).toCommand());
        } catch (TmsException e) {
            log.warn("TMS opt-out failed for conversation {}: status {}", turn.conversation.getId(), e.status());
        }
    }

    private void escalate(Turn turn, String outcome) {
        turn.conversation.setState(ConversationState.ESCALATED);
        turn.conversation.setOutcome(outcome);
        save(turn);
        event(turn, "HANDED_TO_OPS", TimelineActor.SYSTEM, Map.of("outcome", outcome));
    }

    private Turn load(String conversationId) {
        Conversation c = conversations.findById(conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown conversation " + conversationId));
        Shipment shipment = shipments.findById(c.getAwb()).orElseThrow();
        return new Turn(c, shipment, brandConfigs.getForBrand(shipment.getBrand()));
    }

    private void save(Turn turn) {
        turn.conversation = conversations.save(turn.conversation);
    }

    private void addUsage(Turn turn, LlmExtractorService.Extraction extraction) {
        Conversation c = turn.conversation;
        c.setInputTokens(c.getInputTokens() + extraction.promptTokens());
        c.setOutputTokens(c.getOutputTokens() + extraction.completionTokens());
        // Recomputed from the totals so per-turn rounding does not add up.
        c.setEstimatedCostInr(costs.costInr(c.getInputTokens(), c.getOutputTokens()));
        save(turn);
    }

    /** The model's own wording, unless it is blank or promises something. */
    private String modelReply(Turn turn, AgentTurnOutput out, Key fallback) {
        String reply = out.reply_text();
        if (reply == null || reply.isBlank()) {
            return text(fallback, turn.language());
        }
        return guardrails.containsForbiddenPromise(reply) ? guardrails.safeReply(turn.language()) : reply;
    }

    private AgentReply reply(Turn turn, String reply) {
        saveMessage(turn, MessageSender.BOT, reply, pii.mask(reply, turn.shipment));
        event(turn, "BOT_MSG", TimelineActor.BOT, Map.of("text", truncate(pii.mask(reply, turn.shipment))));
        return new AgentReply(turn.conversation.getId(), turn.conversation.getState(), List.of(reply));
    }

    private static AgentReply silent(Turn turn) {
        return new AgentReply(turn.conversation.getId(), turn.conversation.getState(), List.of());
    }

    private void saveMessage(Turn turn, MessageSender sender, String content, String masked) {
        Message m = new Message();
        m.setConversationId(turn.conversation.getId());
        m.setSender(sender);
        m.setContent(truncate(content));
        m.setMaskedContent(truncate(masked));
        messages.save(m);
    }

    private void event(Turn turn, String type, TimelineActor actor, Map<String, Object> detail) {
        ShipmentTimeline e = new ShipmentTimeline();
        e.setAwb(turn.conversation.getAwb());
        e.setConversationId(turn.conversation.getId());
        e.setEventType(type);
        e.setActor(actor);
        e.setDetailJson(json.writeValueAsString(detail));
        timeline.save(e);
    }

    private static String truncate(String value) {
        return value.length() <= MAX_MESSAGE_LENGTH ? value : value.substring(0, MAX_MESSAGE_LENGTH);
    }

    private static String language(String candidate, String fallback) {
        String code = candidate == null ? "" : candidate.strip().toLowerCase(Locale.ROOT);
        return LANGUAGES.contains(code) ? code : fallback;
    }

    /** A language the brand does not support falls back to English, or else to the brand's first language. */
    private static String supported(String language, BrandConfigDto brand) {
        if (brand.languages().contains(language)) {
            return language;
        }
        return brand.languages().contains("en") ? "en" : brand.languages().getFirst();
    }

    private String opening(Turn turn) {
        Shipment s = turn.shipment;
        Key key = switch (s.getReasonCode()) {
            case "CUSTOMER_NOT_REACHABLE" -> Key.OPEN_SCHEDULE;
            case "FUTURE_DELIVERY_REQUESTED" -> Key.OPEN_FUTURE;
            case "ADDRESS_ISSUE" -> Key.OPEN_ADDRESS;
            case "CUSTOMER_REFUSED" -> Key.OPEN_REFUSED;
            case "COD_NOT_READY" -> Key.OPEN_COD;
            default -> Key.OPEN_OTHER;
        };
        return text(key, turn.language(), s.getBrand(), dateList());
    }

    private String dateList() {
        return dates.nextValidDeliveryDates(3).stream()
                .map(AgentOrchestrator::withWeekday)
                .collect(Collectors.joining(", "));
    }

    private static String withWeekday(LocalDate date) {
        return date + " (" + date.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + ")";
    }

    private String confirmQuestion(Turn turn, PendingAction action) {
        String language = turn.language();
        return switch (action.type()) {
            case REATTEMPT -> text(Key.CONFIRM_REATTEMPT, language, action.date().toString(), slotName(action.slot(), language));
            case ADDRESS_UPDATE -> text(
                    Key.CONFIRM_ADDRESS,
                    language,
                    action.landmark() == null ? action.line1() : action.line1() + ", " + action.landmark(),
                    action.pincode());
            case PREPAID_CONVERSION -> text(Key.CONFIRM_PREPAID, language);
            case RTO -> text(Key.CONFIRM_RTO, language);
            case OPT_OUT -> text(Key.ASK_CHOICE, language);
        };
    }

    private static String slotName(String slot, String language) {
        return switch (language) {
            case "hi" -> Map.of("morning", "सुबह", "afternoon", "दोपहर", "evening", "शाम").get(slot);
            case "ta" -> Map.of("morning", "காலை", "afternoon", "மதியம்", "evening", "மாலை").get(slot);
            default -> slot;
        };
    }

    private static String text(Key key, String language, Object... args) {
        String template = switch (language) {
            case "hi" -> key.hi;
            case "hinglish" -> key.hinglish;
            case "ta" -> key.ta;
            default -> key.en;
        };
        return template.formatted(args);
    }

    /** Fixed wording per language: en, hi, hinglish, ta. */
    private enum Key {
        OPEN_SCHEDULE(
                "Hi, we couldn't deliver your %s order as we couldn't reach you. We can re-attempt delivery on another day—which works for you: %s? Morning, afternoon or evening? Reply STOP to opt out.",
                "नमस्ते, आपसे संपर्क न हो पाने के कारण आपका %s ऑर्डर डिलीवर नहीं हो सका। हम किसी और दिन दोबारा डिलीवरी कर सकते हैं—आपके लिए कौन सा दिन ठीक रहेगा: %s? सुबह, दोपहर या शाम? संदेश बंद करने के लिए STOP भेजें।",
                "Hi, aapse contact nahi ho paya, isliye aapka %s order deliver nahi ho saka. Hum kisi aur din dobara delivery kar sakte hain—aapke liye kaunsa din theek rahega: %s? Morning, afternoon ya evening? Messages band karne ke liye STOP bhejein.",
                "வணக்கம், உங்களைத் தொடர்புகொள்ள முடியாததால் உங்கள் %s ஆர்டரை டெலிவரி செய்ய முடியவில்லை. வேறொரு நாளில் மீண்டும் டெலிவரி செய்யலாம்—உங்களுக்கு எந்த நாள் வசதி: %s? காலை, மதியம் அல்லது மாலை? செய்திகளை நிறுத்த STOP என அனுப்பவும்."),
        OPEN_FUTURE(
                "Hi, your %s order wasn't delivered as a later delivery was requested. Let's pick the day—which works for you: %s? Morning, afternoon or evening? Reply STOP to opt out.",
                "नमस्ते, बाद में डिलीवरी का अनुरोध होने के कारण आपका %s ऑर्डर अभी डिलीवर नहीं किया गया। चलिए दिन तय कर लेते हैं—आपके लिए कौन सा दिन ठीक रहेगा: %s? सुबह, दोपहर या शाम? संदेश बंद करने के लिए STOP भेजें।",
                "Hi, baad mein delivery ki request thi, isliye aapka %s order abhi deliver nahi kiya gaya. Chaliye din tay kar lete hain—aapke liye kaunsa din theek rahega: %s? Morning, afternoon ya evening? Messages band karne ke liye STOP bhejein.",
                "வணக்கம், பின்னர் டெலிவரி செய்யுமாறு கோரப்பட்டதால் உங்கள் %s ஆர்டர் இன்னும் டெலிவரி செய்யப்படவில்லை. நாளை முடிவு செய்வோம்—உங்களுக்கு எந்த நாள் வசதி: %s? காலை, மதியம் அல்லது மாலை? செய்திகளை நிறுத்த STOP என அனுப்பவும்."),
        OPEN_ADDRESS(
                "Hi, we couldn't deliver your %s order because we had trouble finding your address. Could you send us the full address with a landmark and 6-digit pincode? Reply STOP to opt out.",
                "नमस्ते, पता ढूँढने में दिक्कत होने के कारण आपका %s ऑर्डर डिलीवर नहीं हो सका। क्या आप लैंडमार्क और 6 अंकों के पिनकोड के साथ पूरा पता भेज सकते हैं? संदेश बंद करने के लिए STOP भेजें।",
                "Hi, address dhoondhne mein dikkat hui, isliye aapka %s order deliver nahi ho saka. Kya aap landmark aur 6-digit pincode ke saath pura address bhej sakte hain? Messages band karne ke liye STOP bhejein.",
                "வணக்கம், உங்கள் முகவரியைக் கண்டுபிடிப்பதில் சிரமம் ஏற்பட்டதால் உங்கள் %s ஆர்டரை டெலிவரி செய்ய முடியவில்லை. அடையாளக் குறி மற்றும் 6 இலக்க பின்கோடுடன் முழு முகவரியை அனுப்ப முடியுமா? செய்திகளை நிறுத்த STOP என அனுப்பவும்."),
        OPEN_REFUSED(
                "Hi, your %s order couldn't be delivered as it was marked as refused at the doorstep. Would you like us to try again, or should we return it? Reply STOP to opt out.",
                "नमस्ते, डिलीवरी के समय अस्वीकार दर्ज होने के कारण आपका %s ऑर्डर डिलीवर नहीं हो सका। क्या हम दोबारा कोशिश करें, या इसे वापस भेज दें? संदेश बंद करने के लिए STOP भेजें।",
                "Hi, delivery ke time refused mark hone ki wajah se aapka %s order deliver nahi ho saka. Kya hum dobara try karein, ya ise return kar dein? Messages band karne ke liye STOP bhejein.",
                "வணக்கம், டெலிவரியின்போது மறுக்கப்பட்டதாகப் பதிவானதால் உங்கள் %s ஆர்டரை டெலிவரி செய்ய முடியவில்லை. மீண்டும் முயற்சிக்கட்டுமா, அல்லது திருப்பி அனுப்பலாமா? செய்திகளை நிறுத்த STOP என அனுப்பவும்."),
        OPEN_COD(
                "Hi, we couldn't deliver your %s order because the cash wasn't ready at the time. You can pay online, or we can come another day—which would you prefer? Reply STOP to opt out.",
                "नमस्ते, उस समय नकद तैयार न होने के कारण आपका %s ऑर्डर डिलीवर नहीं हो सका। आप ऑनलाइन भुगतान कर सकते हैं, या हम किसी और दिन आ सकते हैं—आप क्या पसंद करेंगे? संदेश बंद करने के लिए STOP भेजें।",
                "Hi, us time cash ready nahi tha, isliye aapka %s order deliver nahi ho saka. Aap online pay kar sakte hain, ya hum kisi aur din aa sakte hain—aap kya chahenge? Messages band karne ke liye STOP bhejein.",
                "வணக்கம், அந்த நேரத்தில் பணம் தயாராக இல்லாததால் உங்கள் %s ஆர்டரை டெலிவரி செய்ய முடியவில்லை. நீங்கள் ஆன்லைனில் பணம் செலுத்தலாம், அல்லது நாங்கள் வேறொரு நாள் வரலாம்—எது உங்களுக்கு வசதி? செய்திகளை நிறுத்த STOP என அனுப்பவும்."),
        OPEN_OTHER(
                "Hi, we weren't able to complete the delivery of your %s order. Would you like us to try again, or should we return it? Reply STOP to opt out.",
                "नमस्ते, हम आपके %s ऑर्डर की डिलीवरी पूरी नहीं कर सके। क्या हम दोबारा कोशिश करें, या इसे वापस भेज दें? संदेश बंद करने के लिए STOP भेजें।",
                "Hi, hum aapke %s order ki delivery poori nahi kar sake. Kya hum dobara try karein, ya ise return kar dein? Messages band karne ke liye STOP bhejein.",
                "வணக்கம், உங்கள் %s ஆர்டரின் டெலிவரியை எங்களால் முடிக்க முடியவில்லை. மீண்டும் முயற்சிக்கட்டுமா, அல்லது திருப்பி அனுப்பலாமா? செய்திகளை நிறுத்த STOP என அனுப்பவும்."),
        ASK_DATE(
                "We can deliver within the next 3 days, except Sunday. Which works: %s? Morning, afternoon or evening?",
                "हम अगले 3 दिनों में डिलीवरी कर सकते हैं, रविवार को छोड़कर। कौन सा ठीक है: %s? सुबह, दोपहर या शाम?",
                "Hum agle 3 din mein delivery kar sakte hain, Sunday chhodkar. Kaunsa theek hai: %s? Morning, afternoon ya evening?",
                "அடுத்த 3 நாட்களுக்குள் டெலிவரி செய்யலாம், ஞாயிறு தவிர. எது வசதி: %s? காலை, மதியம் அல்லது மாலை?"),
        ASK_SLOT(
                "What time on %s suits you: morning, afternoon or evening?",
                "%s को किस समय: सुबह, दोपहर या शाम?",
                "%s ko kis time: morning, afternoon ya evening?",
                "%s அன்று எந்த நேரம்: காலை, மதியம் அல்லது மாலை?"),
        SUNDAY(
                "Sorry, Sunday deliveries aren't available. Would Monday %s (%s) work instead?",
                "माफ़ कीजिए, रविवार को डिलीवरी नहीं होती। क्या सोमवार %s (%s) ठीक रहेगा?",
                "Sorry, Sunday ko delivery nahi hoti. Kya Monday %s (%s) theek rahega?",
                "மன்னிக்கவும், ஞாயிறு டெலிவரி இல்லை. திங்கள் %s (%s) சரியாக இருக்குமா?"),
        SUNDAY_ASK_SLOT(
                "Sorry, Sunday deliveries aren't available. For Monday %s, morning, afternoon or evening?",
                "माफ़ कीजिए, रविवार को डिलीवरी नहीं होती। सोमवार %s को सुबह, दोपहर या शाम?",
                "Sorry, Sunday ko delivery nahi hoti. Monday %s ko morning, afternoon ya evening?",
                "மன்னிக்கவும், ஞாயிறு டெலிவரி இல்லை. திங்கள் %s அன்று காலை, மதியம் அல்லது மாலை?"),
        BAD_PINCODE(
                "We can't deliver to that pincode. Please send a valid 6-digit pincode with your address.",
                "इस पिनकोड पर डिलीवरी नहीं हो सकती। कृपया पते के साथ सही 6 अंकों का पिनकोड भेजें।",
                "Is pincode par delivery nahi ho sakti. Please address ke saath sahi 6-digit pincode bhejein.",
                "இந்த பின்கோடுக்கு டெலிவரி செய்ய முடியாது. முகவரியுடன் சரியான 6 இலக்க பின்கோடை அனுப்பவும்."),
        SAME_ADDRESS(
                "That's the address we already have. Please send a landmark or a clearer detail with your 6-digit pincode, or tell us a day to try again: %s.",
                "यह पता हमारे पास पहले से है। कृपया 6 अंकों के पिनकोड के साथ कोई लैंडमार्क या और साफ़ जानकारी भेजें, या दोबारा डिलीवरी के लिए दिन बताएँ: %s।",
                "Yeh address hamare paas pehle se hai. Please 6-digit pincode ke saath koi landmark ya aur clear detail bhejein, ya dobara delivery ke liye din batayein: %s.",
                "இந்த முகவரி ஏற்கனவே எங்களிடம் உள்ளது. 6 இலக்க பின்கோடுடன் ஒரு அடையாளக் குறி அல்லது தெளிவான விவரத்தை அனுப்பவும், அல்லது மீண்டும் டெலிவரி செய்ய ஒரு நாளைச் சொல்லவும்: %s."),
        SAME_ADDRESS_NO_REATTEMPT(
                "That's the address we already have. Please send a landmark or a clearer detail with your 6-digit pincode.",
                "यह पता हमारे पास पहले से है। कृपया 6 अंकों के पिनकोड के साथ कोई लैंडमार्क या और साफ़ जानकारी भेजें।",
                "Yeh address hamare paas pehle se hai. Please 6-digit pincode ke saath koi landmark ya aur clear detail bhejein.",
                "இந்த முகவரி ஏற்கனவே எங்களிடம் உள்ளது. 6 இலக்க பின்கோடுடன் ஒரு அடையாளக் குறி அல்லது தெளிவான விவரத்தை அனுப்பவும்."),
        PINCODE_UNCHECKED(
                "We couldn't check that pincode just now. Please send your address again in a few minutes.",
                "अभी पिनकोड की जाँच नहीं हो पाई। कृपया कुछ मिनट बाद पता दोबारा भेजें।",
                "Abhi pincode check nahi ho paya. Please kuch minute baad address dobara bhejein.",
                "இப்போது பின்கோடைச் சரிபார்க்க முடியவில்லை. சில நிமிடங்களில் முகவரியை மீண்டும் அனுப்பவும்."),
        CONFIRM_REATTEMPT(
                "Shall we re-attempt delivery on %s (%s)? Reply yes or no.",
                "क्या हम %s (%s) को दोबारा डिलीवरी करें? हाँ या नहीं में जवाब दें।",
                "Kya hum %s (%s) ko dobara delivery karein? Haan ya nahi reply karein.",
                "%s (%s) அன்று மீண்டும் டெலிவரி செய்யலாமா? ஆம் அல்லது இல்லை எனப் பதிலளிக்கவும்."),
        CONFIRM_ADDRESS(
                "Shall we update your address to: %s, pincode %s? Reply yes or no.",
                "क्या हम आपका पता यह कर दें: %s, पिनकोड %s? हाँ या नहीं में जवाब दें।",
                "Kya hum aapka address yeh kar dein: %s, pincode %s? Haan ya nahi reply karein.",
                "உங்கள் முகவரியை இவ்வாறு மாற்றலாமா: %s, பின்கோடு %s? ஆம் அல்லது இல்லை எனப் பதிலளிக்கவும்."),
        CONFIRM_PREPAID(
                "Shall we switch your order to online payment and send you a payment link? Reply yes or no.",
                "क्या हम आपका ऑर्डर ऑनलाइन भुगतान में बदलकर पेमेंट लिंक भेजें? हाँ या नहीं में जवाब दें।",
                "Kya hum order ko online payment mein badal kar payment link bhejein? Haan ya nahi reply karein.",
                "ஆர்டரை ஆன்லைன் கட்டணமாக மாற்றி கட்டண இணைப்பை அனுப்பலாமா? ஆம் அல்லது இல்லை எனப் பதிலளிக்கவும்."),
        CONFIRM_RTO(
                "Shall we cancel delivery and return the parcel? Reply yes or no.",
                "क्या हम डिलीवरी रद्द करके पार्सल वापस भेज दें? हाँ या नहीं में जवाब दें।",
                "Kya hum delivery cancel karke parcel return kar dein? Haan ya nahi reply karein.",
                "டெலிவரியை ரத்து செய்து பார்சலைத் திருப்பி அனுப்பலாமா? ஆம் அல்லது இல்லை எனப் பதிலளிக்கவும்."),
        DONE_REATTEMPT(
                "Done. We'll re-attempt delivery on %s (%s).",
                "हो गया। हम %s (%s) को दोबारा डिलीवरी करेंगे।",
                "Ho gaya. Hum %s (%s) ko dobara delivery karenge.",
                "சரி. %s (%s) அன்று மீண்டும் டெலிவரி செய்வோம்."),
        DONE_ADDRESS(
                "Done. Your address has been updated.",
                "हो गया। आपका पता अपडेट कर दिया गया है।",
                "Ho gaya. Aapka address update ho gaya hai.",
                "சரி. உங்கள் முகவரி புதுப்பிக்கப்பட்டது."),
        DONE_PREPAID(
                "Please pay using this link: %s",
                "कृपया इस लिंक से भुगतान करें: %s",
                "Please is link se payment karein: %s",
                "இந்த இணைப்பில் பணம் செலுத்தவும்: %s"),
        DONE_RTO(
                "Done. The parcel will be returned.",
                "हो गया। पार्सल वापस भेज दिया जाएगा।",
                "Ho gaya. Parcel return kar diya jayega.",
                "சரி. பார்சல் திருப்பி அனுப்பப்படும்."),
        ASK_CHOICE(
                "What would you like: another delivery attempt, a new address, online payment, or a return?",
                "आप क्या चाहेंगे: दोबारा डिलीवरी, नया पता, ऑनलाइन भुगतान या वापसी?",
                "Aap kya chahenge: dobara delivery, naya address, online payment ya return?",
                "எது வேண்டும்: மீண்டும் டெலிவரி, புதிய முகவரி, ஆன்லைன் கட்டணம் அல்லது திருப்பி அனுப்புதல்?"),
        NO_DISCOUNT(
                "Sorry, we can't offer any discounts or refunds.",
                "माफ़ कीजिए, हम कोई छूट या रिफंड नहीं दे सकते।",
                "Sorry, hum koi discount ya refund offer nahi kar sakte.",
                "மன்னிக்கவும், தள்ளுபடி அல்லது பணத்தைத் திரும்ப வழங்க இயலாது."),
        ALREADY_PAID(
                "This order is already paid, so no online payment is needed. Would you like another delivery attempt, a new address, or a return?",
                "इस ऑर्डर का भुगतान हो चुका है, इसलिए ऑनलाइन भुगतान की ज़रूरत नहीं है। दोबारा डिलीवरी, नया पता या वापसी?",
                "Is order ka payment ho chuka hai, isliye online payment ki zaroorat nahi hai. Dobara delivery, naya address ya return?",
                "இந்த ஆர்டருக்கு ஏற்கனவே பணம் செலுத்தப்பட்டுள்ளது, ஆன்லைன் கட்டணம் தேவையில்லை. மீண்டும் டெலிவரி, புதிய முகவரி அல்லது திருப்பி அனுப்புதல்?"),
        ABUSE(
                "I'm sorry for the trouble. For any help, please contact %s.",
                "असुविधा के लिए खेद है। मदद के लिए कृपया %s से संपर्क करें।",
                "Pareshani ke liye sorry. Help ke liye please %s se contact karein.",
                "சிரமத்திற்கு வருந்துகிறோம். உதவிக்கு %s-ஐத் தொடர்பு கொள்ளவும்."),
        OFF_TOPIC(
                "I can only help with this delivery. Would you like another attempt, or a return?",
                "मैं केवल इस डिलीवरी में मदद कर सकता हूँ। दोबारा डिलीवरी चाहिए या वापसी?",
                "Main sirf is delivery mein help kar sakta hoon. Dobara delivery chahiye ya return?",
                "இந்த டெலிவரி பற்றி மட்டுமே உதவ முடியும். மீண்டும் டெலிவரி வேண்டுமா, அல்லது திருப்பி அனுப்பலாமா?"),
        UNCLEAR(
                "Sorry, I didn't understand. Would you like another delivery attempt, a new address, online payment, or a return?",
                "माफ़ कीजिए, मैं समझ नहीं पाया। दोबारा डिलीवरी, नया पता, ऑनलाइन भुगतान या वापसी?",
                "Sorry, samajh nahi aaya. Dobara delivery, naya address, online payment ya return?",
                "மன்னிக்கவும், புரியவில்லை. மீண்டும் டெலிவரி, புதிய முகவரி, ஆன்லைன் கட்டணம் அல்லது திருப்பி அனுப்புதல்?"),
        OPTED_OUT(
                "Understood. We won't message you again.",
                "ठीक है। अब हम आपको संदेश नहीं भेजेंगे।",
                "Theek hai. Ab hum aapko message nahi bhejenge.",
                "சரி. இனி உங்களுக்குச் செய்தி அனுப்ப மாட்டோம்."),
        REMINDER(
                "A quick reminder: your %s order is still waiting. Please reply so we can arrange it.",
                "याद दिला दें: आपका %s ऑर्डर अभी रुका हुआ है। कृपया जवाब दें ताकि हम व्यवस्था कर सकें।",
                "Reminder: aapka %s order abhi pending hai. Please reply karein taaki hum arrange kar sakein.",
                "நினைவூட்டல்: உங்கள் %s ஆர்டர் காத்திருக்கிறது. ஏற்பாடு செய்ய பதிலளிக்கவும்."),
        WRITE_PENDING(
                "We've noted your request and it is still being processed.",
                "आपका अनुरोध दर्ज है और अभी प्रक्रिया में है।",
                "Aapki request note ho gayi hai, abhi process ho rahi hai.",
                "உங்கள் கோரிக்கை பதிவு செய்யப்பட்டது; இன்னும் செயல்பாட்டில் உள்ளது."),
        HANDOFF(
                "I've passed this to our team. You can also contact %s.",
                "मैंने यह हमारी टीम को भेज दिया है। आप %s से भी संपर्क कर सकते हैं।",
                "Maine yeh hamari team ko bhej diya hai. Aap %s se bhi contact kar sakte hain.",
                "இதை எங்கள் குழுவிடம் அனுப்பியுள்ளேன். %s-ஐயும் தொடர்பு கொள்ளலாம்."),
        NOT_AVAILABLE(
                "Sorry, that option isn't available for %s orders. You can choose: %s. Or contact %s.",
                "माफ़ कीजिए, %s ऑर्डर के लिए यह विकल्प उपलब्ध नहीं है। आप चुन सकते हैं: %s। या %s से संपर्क करें।",
                "Sorry, %s orders ke liye yeh option available nahi hai. Aap chun sakte hain: %s. Ya %s se contact karein.",
                "மன்னிக்கவும், %s ஆர்டர்களுக்கு இந்த வசதி இல்லை. நீங்கள் தேர்வு செய்யலாம்: %s. அல்லது %s-ஐத் தொடர்பு கொள்ளவும்."),
        NAME_REATTEMPT("another delivery attempt", "दोबारा डिलीवरी", "dobara delivery", "மீண்டும் டெலிவரி"),
        NAME_ADDRESS("a new address", "नया पता", "naya address", "புதிய முகவரி"),
        NAME_PREPAID("online payment", "ऑनलाइन भुगतान", "online payment", "ஆன்லைன் கட்டணம்"),
        NAME_RTO("a return", "वापसी", "return", "திருப்பி அனுப்புதல்"),
        ALREADY_DONE(
                "This request is already complete. For changes, please contact our support team.",
                "यह अनुरोध पूरा हो चुका है। बदलाव के लिए कृपया हमारी सहायता टीम से संपर्क करें।",
                "Yeh request complete ho chuki hai. Changes ke liye please support team se contact karein.",
                "இந்தக் கோரிக்கை முடிந்துவிட்டது. மாற்றங்களுக்கு எங்கள் உதவிக் குழுவைத் தொடர்பு கொள்ளவும்.");

        final String en;
        final String hi;
        final String hinglish;
        final String ta;

        Key(String en, String hi, String hinglish, String ta) {
            this.en = en;
            this.hi = hi;
            this.hinglish = hinglish;
            this.ta = ta;
        }
    }
}
