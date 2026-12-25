package com.dellivery.ndr.ops;

import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.TimelineActor;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** Ops API payloads, snake_case on the wire. The TMS API key is deliberately in none of them. */
public final class OpsDtos {

    private OpsDtos() {}

    @JsonNaming(SnakeCaseStrategy.class)
    public record ConversationSummary(
            String id,
            String awb,
            String brand,
            String reasonCode,
            String customerName,
            String language,
            ConversationState state,
            String outcome,
            boolean humanTakeover,
            BigDecimal estimatedCostInr,
            Instant updatedAt) {}

    /** {@code customerPhone} is masked to its last four digits. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record ShipmentView(
            String awb,
            String brand,
            String reasonCode,
            String courierRemark,
            int attemptNo,
            Instant attemptedAt,
            String paymentMode,
            BigDecimal codAmount,
            String customerName,
            String customerPhone,
            String addressLine1,
            String addressLandmark,
            String addressCity,
            String addressPincode,
            String tmsStatus,
            boolean optedOut) {}

    @JsonNaming(SnakeCaseStrategy.class)
    public record MessageView(Long id, MessageSender sender, String content, Instant createdAt) {}

    @JsonNaming(SnakeCaseStrategy.class)
    public record TimelineView(
            Long id, String eventType, TimelineActor actor, JsonNode detail, String conversationId, Instant createdAt) {}

    @JsonNaming(SnakeCaseStrategy.class)
    public record ConversationDetail(
            String id,
            String awb,
            ConversationState state,
            String outcome,
            String language,
            boolean humanTakeover,
            BigDecimal estimatedCostInr,
            Instant createdAt,
            Instant updatedAt,
            Instant resolvedAt,
            ShipmentView shipment,
            List<MessageView> messages,
            List<TimelineView> shipmentTimeline) {}

    /** Counts are of shipments, not conversations. A null figure means there is nothing to compute it from. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record Metrics(
            long contacted,
            long resolved,
            long rescuedCount,
            BigDecimal rescuedPct,
            Long medianResolveSeconds,
            BigDecimal totalCostInr,
            BigDecimal costPerRescueInr) {}

    public record TakeoverRequest(Boolean takeover) {}

    public record TextRequest(String text) {}
}
