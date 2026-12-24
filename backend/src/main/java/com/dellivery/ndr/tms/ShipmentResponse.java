package com.dellivery.ndr.tms;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record ShipmentResponse(
        String awb,
        String brand,
        String status,
        String payment_mode,
        BigDecimal cod_amount,
        Address address,
        NextAttempt next_attempt,
        Boolean opted_out,
        List<TimelineEvent> timeline) {

    public record TimelineEvent(Instant at, String event, String detail) {}
}
