package com.dellivery.ndr.api;

import com.dellivery.ndr.api.dto.StartConversationRequest;
import com.dellivery.ndr.ops.OpsDtos;
import com.dellivery.ndr.ops.OpsService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Customer simulator: the same agent as the real channel. Both calls return the whole conversation. */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final OpsService ops;

    public ChatController(OpsService ops) {
        this.ops = ops;
    }

    @PostMapping("/start")
    public OpsDtos.ConversationDetail start(@RequestBody StartConversationRequest request) {
        return ops.startChat(request.awb(), request.tmsApiKey());
    }

    @PostMapping("/{id}/messages")
    public OpsDtos.ConversationDetail send(@PathVariable String id, @RequestBody OpsDtos.TextRequest request) {
        return ops.customerMessage(id, request.text());
    }
}
