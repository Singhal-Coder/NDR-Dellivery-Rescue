package com.dellivery.ndr.tms;

public record TmsWriteResponse(
        String awb,
        String status,
        NextAttempt next_attempt,
        Address address,
        String payment_mode,
        String payment_link,
        Boolean opted_out) {}
