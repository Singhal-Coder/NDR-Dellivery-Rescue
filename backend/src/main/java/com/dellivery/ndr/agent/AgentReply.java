package com.dellivery.ndr.agent;

import com.dellivery.ndr.domain.ConversationState;
import java.util.List;

/** What to send to the customer. An empty {@code replies} list means: send nothing. */
public record AgentReply(String conversationId, ConversationState state, List<String> replies) {}
