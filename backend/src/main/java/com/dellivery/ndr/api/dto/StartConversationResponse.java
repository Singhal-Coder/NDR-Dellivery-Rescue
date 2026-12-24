package com.dellivery.ndr.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record StartConversationResponse(
        @JsonProperty("conversation_id") String conversationId, List<MessageDto> messages) {}
