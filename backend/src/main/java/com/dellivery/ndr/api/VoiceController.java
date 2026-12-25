package com.dellivery.ndr.api;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TimelineActor;
import com.dellivery.ndr.ops.OpsDtos;
import com.dellivery.ndr.ops.OpsService;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/**
 * Outbound voice fallback: a thin adapter that turns speech transcripts into ordinary agent turns, so masking,
 * {@code STOP}, date and pincode rules, confirmation, brand config and idempotent writes are the chat's own.
 *
 * <p>Its one rule is <b>no action taken</b>: a call that is unanswered, hung up or silent reaches neither the
 * model nor the TMS. Silence is never a refusal, so it can never return a parcel.
 *
 * <p>No authentication of its own: Caddy puts Basic Auth in front of {@code /api/voice/*}.
 */
@RestController
@RequestMapping("/api/voice")
public class VoiceController {

    private static final String WEBHOOK = "/api/voice/webhook";
    private static final int MAX_TRANSCRIPT = 4000;
    private static final Set<ConversationState> TERMINAL = Set.of(
            ConversationState.RESOLVED,
            ConversationState.ESCALATED,
            ConversationState.CLOSED,
            ConversationState.OPTED_OUT);

    private final ConversationRepository conversations;
    private final ShipmentRepository shipments;
    private final MessageRepository messages;
    private final ShipmentTimelineRepository timeline;
    private final AgentOrchestrator agent;
    private final OpsService ops;
    private final JsonMapper json = JsonMapper.builder().build();

    public VoiceController(
            ConversationRepository conversations,
            ShipmentRepository shipments,
            MessageRepository messages,
            ShipmentTimelineRepository timeline,
            AgentOrchestrator agent,
            OpsService ops) {
        this.conversations = conversations;
        this.shipments = shipments;
        this.messages = messages;
        this.timeline = timeline;
        this.agent = agent;
        this.ops = ops;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    public record StartRequest(String conversationId) {}

    @JsonNaming(SnakeCaseStrategy.class)
    public record StartResponse(String conversationId, String language, String speechText) {}

    @JsonNaming(SnakeCaseStrategy.class)
    public record TurnRequest(String transcript, String callStatus) {}

    /** {@code language} is the speech locale of {@code speechText}; the customer may switch mid-call. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record TurnResponse(String speechText, String state, boolean ended, String language) {}

    /** An opted-out customer is never called: 409, an empty prompt and nothing logged. */
    @PostMapping("/call/start")
    public ResponseEntity<StartResponse> start(@RequestBody StartRequest request) {
        StartResponse response = startCall(request.conversationId(), null);
        HttpStatus status = response.speechText().isEmpty() ? HttpStatus.CONFLICT : HttpStatus.OK;
        return ResponseEntity.status(status).body(response);
    }

    @PostMapping("/call/{conversationId}/turn")
    public TurnResponse turn(@PathVariable String conversationId, @RequestBody TurnRequest request) {
        String status = request.callStatus() == null ? "in_progress" : request.callStatus();
        if (!Set.of("in_progress", "no_answer", "hung_up").contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "call_status is not recognised");
        }
        return takeTurn(conversationId, request.transcript(), status, null);
    }

    @PostMapping(
            value = "/webhook",
            consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_XML_VALUE)
    public String formWebhook(@RequestParam Map<String, String> fields) {
        return twiml(fields);
    }

    @PostMapping(
            value = "/webhook",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_XML_VALUE)
    public String jsonWebhook(@RequestParam Map<String, String> query, @RequestBody Map<String, String> body) {
        Map<String, String> fields = new HashMap<>(query);
        fields.putAll(body);
        return twiml(fields);
    }

    /**
     * The first request of a call carries no {@code SpeechResult} and gets the greeting. Every later one comes from
     * a {@code <Gather>}, marked {@code gathered}, where a missing or blank result means the customer said nothing.
     */
    private String twiml(Map<String, String> fields) {
        String id = fields.get("conversation_id");
        String callSid = fields.get("CallSid");
        String speech = fields.get("SpeechResult");
        String status = switch (fields.getOrDefault("CallStatus", "in-progress").toLowerCase(Locale.ROOT)) {
            case "completed" -> "hung_up";
            case "no-answer", "no_answer", "busy", "failed", "canceled" -> "no_answer";
            case "hung_up" -> "hung_up";
            default -> "in_progress";
        };

        if (status.equals("in_progress") && speech == null && !fields.containsKey("gathered")) {
            StartResponse greeting = startCall(id, callSid);
            return greeting.speechText().isEmpty()
                    ? response("<Hangup/>")
                    : gather(greeting.conversationId(), greeting.language(), greeting.speechText());
        }
        TurnResponse reply = takeTurn(id, speech, status, callSid);
        if (reply.speechText().isEmpty()) {
            return response("<Hangup/>");
        }
        return reply.ended()
                ? response(say(reply.language(), reply.speechText()) + "<Hangup/>")
                : gather(id, reply.language(), reply.speechText());
    }

    private StartResponse startCall(String conversationId, String callSid) {
        Conversation c = conversation(conversationId);
        Shipment s = shipments.findById(c.getAwb()).orElseThrow();
        String locale = locale(c.getLanguage());
        if (optedOut(c, s)) {
            return new StartResponse(c.getId(), locale, "");
        }
        log(c, "VOICE_FALLBACK_TRIGGERED", callSid, Map.of("language", locale));
        return new StartResponse(c.getId(), locale, prompt(c, s));
    }

    private TurnResponse takeTurn(String conversationId, String transcript, String status, String callSid) {
        Conversation c = conversation(conversationId);
        if (!status.equals("in_progress") || transcript == null || transcript.isBlank()) {
            return noAction(c, status, callSid);
        }
        String text = transcript.length() > MAX_TRANSCRIPT ? transcript.substring(0, MAX_TRANSCRIPT) : transcript;
        // Runs AgentOrchestrator.handleCustomerMessage under the same conversation lock as the chat.
        OpsDtos.ConversationDetail detail = ops.customerMessage(c.getId(), text);
        List<OpsDtos.MessageView> all = detail.messages();
        int lastCustomer = all.size() - 1;
        while (lastCustomer >= 0 && all.get(lastCustomer).sender() != MessageSender.CUSTOMER) {
            lastCustomer--;
        }
        String speech = all.subList(lastCustomer + 1, all.size()).stream()
                .filter(m -> m.sender() == MessageSender.BOT)
                .map(OpsDtos.MessageView::content)
                .collect(Collectors.joining(" "));
        // Silence from the agent (takeover, closed chat) leaves nothing to keep the line open for.
        boolean ended = speech.isEmpty() || TERMINAL.contains(detail.state());
        return new TurnResponse(speech, detail.state().name(), ended, locale(detail.language()));
    }

    /**
     * The premature-RTO guard. The conversation stays as it is, except that one which has already had its reminder
     * goes to ops, as it would after silence in chat. Any pending action stays unconfirmed.
     */
    private TurnResponse noAction(Conversation c, String status, String callSid) {
        Shipment s = shipments.findById(c.getAwb()).orElseThrow();
        ConversationState state = c.getState();
        if (!optedOut(c, s)) {
            log(c, "VOICE_CALL_NO_ANSWER", callSid, Map.of(
                    "call_status", status.equals("in_progress") ? "no_speech" : status,
                    "action", "no-action-taken"));
            if (state == ConversationState.AWAITING_REPLY && c.isReminderSent()) {
                state = agent.sendReminderIfStale(c.getId()).state();
            }
        }
        return new TurnResponse("", state.name(), true, locale(c.getLanguage()));
    }

    /** While an answer is pending, a spoken "yes" would confirm it, so the caller must hear the question again. */
    private String prompt(Conversation c, Shipment s) {
        if (c.getState() == ConversationState.AWAITING_CONFIRMATION) {
            return messages.findByConversationIdOrderByCreatedAtAscIdAsc(c.getId()).reversed().stream()
                    .filter(m -> m.getSender() == MessageSender.BOT)
                    .map(m -> m.getContent())
                    .findFirst()
                    .orElseGet(() -> greeting(c.getLanguage(), s));
        }
        return greeting(c.getLanguage(), s);
    }

    private static String greeting(String language, Shipment s) {
        String[] byLanguage = switch (s.getReasonCode()) {
            case "CUSTOMER_NOT_REACHABLE", "FUTURE_DELIVERY_REQUESTED" -> new String[] {
                "Hello, this is a call about your %s order, which we couldn't deliver. Which day and time should we try again? Say stop to end these messages.",
                "नमस्ते, आपके %s ऑर्डर के बारे में कॉल है, जो डिलीवर नहीं हो पाया। हम किस दिन और किस समय दोबारा आएँ? संदेश बंद करने के लिए stop कहें।",
                "Hello, aapke %s order ke baare mein call hai, jo deliver nahi ho paya. Hum kis din aur kis time dobara aayein? Messages band karne ke liye stop bolein.",
                "வணக்கம், டெலிவரி ஆகாத உங்கள் %s ஆர்டர் பற்றிய அழைப்பு. எந்த நாள், எந்த நேரத்தில் மீண்டும் வரலாம்? செய்திகளை நிறுத்த stop என்று சொல்லுங்கள்."
            };
            case "ADDRESS_ISSUE" -> new String[] {
                "Hello, we couldn't find the address for your %s order. Please say your full address with a landmark and pincode. Say stop to end these messages.",
                "नमस्ते, आपके %s ऑर्डर का पता नहीं मिल पाया। कृपया पूरा पता, लैंडमार्क और पिनकोड बताएँ। संदेश बंद करने के लिए stop कहें।",
                "Hello, aapke %s order ka address nahi mil paya. Please pura address, landmark aur pincode batayein. Messages band karne ke liye stop bolein.",
                "வணக்கம், உங்கள் %s ஆர்டரின் முகவரியைக் கண்டுபிடிக்க முடியவில்லை. முழு முகவரி, அடையாளக் குறி மற்றும் பின்கோடைச் சொல்லுங்கள். செய்திகளை நிறுத்த stop என்று சொல்லுங்கள்."
            };
            case "CUSTOMER_REFUSED" -> new String[] {
                "Hello, your %s order was marked as refused. Would you like us to deliver again, or return it? Say stop to end these messages.",
                "नमस्ते, आपका %s ऑर्डर अस्वीकार दर्ज हुआ है। दोबारा डिलीवरी करें या वापस भेज दें? संदेश बंद करने के लिए stop कहें।",
                "Hello, aapka %s order refused mark hua hai. Dobara delivery karein ya return kar dein? Messages band karne ke liye stop bolein.",
                "வணக்கம், உங்கள் %s ஆர்டர் மறுக்கப்பட்டதாகப் பதிவாகியுள்ளது. மீண்டும் டெலிவரி செய்யவா, திருப்பி அனுப்பவா? செய்திகளை நிறுத்த stop என்று சொல்லுங்கள்."
            };
            case "COD_NOT_READY" -> new String[] {
                "Hello, your %s order wasn't delivered because the cash wasn't ready. Would you like to pay online, or choose another day? Say stop to end these messages.",
                "नमस्ते, नकद तैयार न होने से आपका %s ऑर्डर डिलीवर नहीं हुआ। ऑनलाइन भुगतान करेंगे या कोई और दिन चुनेंगे? संदेश बंद करने के लिए stop कहें।",
                "Hello, cash ready nahi hone se aapka %s order deliver nahi hua. Online pay karenge ya koi aur din? Messages band karne ke liye stop bolein.",
                "வணக்கம், பணம் தயாராக இல்லாததால் உங்கள் %s ஆர்டர் டெலிவரி ஆகவில்லை. ஆன்லைனில் செலுத்துகிறீர்களா, வேறு நாள் வேண்டுமா? செய்திகளை நிறுத்த stop என்று சொல்லுங்கள்."
            };
            default -> new String[] {
                "Hello, we couldn't deliver your %s order. Would you like us to try again, or return it? Say stop to end these messages.",
                "नमस्ते, हम आपका %s ऑर्डर डिलीवर नहीं कर पाए। दोबारा कोशिश करें या वापस भेज दें? संदेश बंद करने के लिए stop कहें।",
                "Hello, aapka %s order deliver nahi ho paya. Dobara try karein ya return kar dein? Messages band karne ke liye stop bolein.",
                "வணக்கம், உங்கள் %s ஆர்டரை டெலிவரி செய்ய முடியவில்லை. மீண்டும் முயற்சிக்கவா, திருப்பி அனுப்பவா? செய்திகளை நிறுத்த stop என்று சொல்லுங்கள்."
            };
        };
        int index = switch (language == null ? "en" : language) {
            case "hi" -> 1;
            case "hinglish" -> 2;
            case "ta" -> 3;
            default -> 0;
        };
        return byLanguage[index].formatted(s.getBrand());
    }

    /** Hinglish is written in Latin script, which the Indian English voice and recogniser handle. */
    private static String locale(String language) {
        return switch (language == null ? "en" : language) {
            case "hi" -> "hi-IN";
            case "ta" -> "ta-IN";
            default -> "en-IN";
        };
    }

    private static boolean optedOut(Conversation c, Shipment s) {
        return c.getState() == ConversationState.OPTED_OUT || s.isOptedOut();
    }

    private Conversation conversation(String id) {
        if (id == null || id.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "conversation_id is required");
        }
        return conversations.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown conversation"));
    }

    private void log(Conversation c, String type, String callSid, Map<String, Object> detail) {
        Map<String, Object> fields = new LinkedHashMap<>(detail);
        if (callSid != null) {
            fields.put("call_sid", callSid);
        }
        ShipmentTimeline event = new ShipmentTimeline();
        event.setAwb(c.getAwb());
        event.setConversationId(c.getId());
        event.setEventType(type);
        event.setActor(TimelineActor.SYSTEM);
        event.setDetailJson(json.writeValueAsString(fields));
        timeline.save(event);
    }

    private static String gather(String conversationId, String locale, String speech) {
        String action = WEBHOOK + "?conversation_id=" + conversationId + "&gathered=true";
        return response("<Gather input=\"speech\" language=\"%s\" action=\"%s\" method=\"POST\" "
                        .formatted(locale, escape(action))
                // Without this, silence skips the action and the no-answer guard never records it.
                + "speechTimeout=\"auto\" actionOnEmptyResult=\"true\">" + say(locale, speech) + "</Gather>");
    }

    private static String say(String locale, String speech) {
        return "<Say language=\"" + locale + "\">" + escape(speech) + "</Say>";
    }

    private static String escape(String value) {
        return HtmlUtils.htmlEscape(value, "UTF-8");
    }

    private static String response(String verbs) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Response>" + verbs + "</Response>";
    }
}
