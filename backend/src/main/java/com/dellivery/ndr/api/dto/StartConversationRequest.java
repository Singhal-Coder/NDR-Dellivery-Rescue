package com.dellivery.ndr.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record StartConversationRequest(String awb, @JsonProperty("tms_api_key") String tmsApiKey) {

    /** The API key must never reach a log. */
    @Override
    public String toString() {
        return "StartConversationRequest[awb=" + awb + "]";
    }
}
