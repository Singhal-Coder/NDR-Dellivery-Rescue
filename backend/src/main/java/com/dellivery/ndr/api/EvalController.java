package com.dellivery.ndr.api;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.agent.AgentReply;
import com.dellivery.ndr.api.dto.MessageDto;
import com.dellivery.ndr.api.dto.MessagesResponse;
import com.dellivery.ndr.api.dto.SendMessageRequest;
import com.dellivery.ndr.api.dto.StartConversationRequest;
import com.dellivery.ndr.api.dto.StartConversationResponse;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TimelineActor;
import com.dellivery.ndr.ops.OpsDtos;
import com.dellivery.ndr.ops.OpsService;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.tms.NdrItem;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/** Hooks for the automated grader. Unauthenticated, so the beans do not exist unless explicitly enabled. */
@RestController
@RequestMapping("/api/eval/conversations")
@ConditionalOnProperty(name = "app.eval-hooks-enabled", havingValue = "true")
public class EvalController {

    private final TmsClient tmsClient;
    private final AgentOrchestrator agent;
    private final OpsService ops;
    private final ShipmentRepository shipments;
    private final ShipmentTimelineRepository timeline;
    private final JsonMapper json = JsonMapper.builder().build();

    public EvalController(
            TmsClient tmsClient,
            AgentOrchestrator agent,
            OpsService ops,
            ShipmentRepository shipments,
            ShipmentTimelineRepository timeline) {
        this.tmsClient = tmsClient;
        this.agent = agent;
        this.ops = ops;
        this.shipments = shipments;
        this.timeline = timeline;
    }

    /** An opted-out shipment gets no conversation: {@code conversation_id} is null and there are no messages. */
    @PostMapping
    public StartConversationResponse start(@RequestBody StartConversationRequest request) {
        require(request.awb(), "awb");
        require(request.tmsApiKey(), "tms_api_key");
        NdrItem ndr = findNdr(request);
        // The poller and simulator use the same lock, so two starts cannot both insert the shipment.
        AgentReply reply = ops.locked(ndr.awb(), () -> {
            Shipment shipment = upsert(ndr);
            logIngested(ndr);
            return agent.startConversation(shipment, request.tmsApiKey());
        });
        return new StartConversationResponse(reply.conversationId(), messages(reply));
    }

    /**
     * Synchronous: the model call, validation and any TMS write are done when this returns. Takes the conversation
     * lock; 404 for an unknown conversation, 400 for a text over the console's length limit.
     */
    @PostMapping("/{id}/messages")
    public MessagesResponse send(@PathVariable String id, @RequestBody SendMessageRequest request) {
        require(request.text(), "text");
        return new MessagesResponse(latestReplies(ops.customerMessage(id, request.text())));
    }

    private NdrItem findNdr(StartConversationRequest request) {
        try {
            return tmsClient.findNdr(request.tmsApiKey(), request.awb())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No NDR for this AWB"));
        } catch (TmsException e) {
            HttpStatus status = e.status() == 404 ? HttpStatus.NOT_FOUND : HttpStatus.BAD_GATEWAY;
            throw new ResponseStatusException(status, "TMS lookup failed", e);
        }
    }

    /** Refreshes the TMS fields only, so a local opt-out survives a re-ingest. */
    private Shipment upsert(NdrItem ndr) {
        Shipment s = shipments.findById(ndr.awb()).orElseGet(Shipment::new);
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
        return shipments.save(s);
    }

    private void logIngested(NdrItem ndr) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("ndr_id", ndr.ndr_id());
        detail.put("reason_code", ndr.reason_code());
        detail.put("attempt_no", ndr.attempt_no());
        ShipmentTimeline event = new ShipmentTimeline();
        event.setAwb(ndr.awb());
        event.setEventType("NDR_INGESTED");
        event.setActor(TimelineActor.SYSTEM);
        event.setDetailJson(json.writeValueAsString(detail));
        timeline.save(event);
    }

    /** The bot messages after the customer's latest one: none if the agent stayed silent. */
    private static List<MessageDto> latestReplies(OpsDtos.ConversationDetail detail) {
        List<MessageDto> replies = new ArrayList<>();
        for (OpsDtos.MessageView m : detail.messages()) {
            if (m.sender() == MessageSender.CUSTOMER) {
                replies.clear();
            } else if (m.sender() == MessageSender.BOT) {
                replies.add(new MessageDto(m.content()));
            }
        }
        return replies;
    }

    private static List<MessageDto> messages(AgentReply reply) {
        return reply.replies().stream().map(MessageDto::new).toList();
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " is required");
        }
    }
}
