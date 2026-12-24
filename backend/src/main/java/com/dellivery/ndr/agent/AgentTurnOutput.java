package com.dellivery.ndr.agent;

import com.fasterxml.jackson.annotation.JsonProperty;

/** What the model extracted from one customer turn. Nothing here is trusted until the orchestrator checks it. */
public record AgentTurnOutput(
        String intent,
        String detected_language,
        @JsonProperty(required = false) ReattemptExtract reattempt,
        @JsonProperty(required = false) AddressExtract address,
        String reply_text) {

    public record ReattemptExtract(
            @JsonProperty(required = false) Integer day_offset, @JsonProperty(required = false) String slot) {}

    public record AddressExtract(
            @JsonProperty(required = false) String line1,
            @JsonProperty(required = false) String landmark,
            @JsonProperty(required = false) String pincode) {}
}
