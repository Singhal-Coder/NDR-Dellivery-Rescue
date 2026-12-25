package com.dellivery.ndr.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dellivery.ndr.agent.AgentTurnOutput;
import com.dellivery.ndr.agent.LlmExtractorService;
import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.repository.TmsWriteJobRepository;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsWriteResponse;
import com.dellivery.ndr.tms.WriteCommand;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.w3c.dom.Document;

/** Real controller, agent, write service and database; the model and the TMS are mocks. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VoiceControllerTest {

    private static final String AWB = "VOICE001";
    private static final String KEY = "test-key";

    @Autowired MockMvc mvc;
    @Autowired ShipmentRepository shipments;
    @Autowired ConversationRepository conversations;
    @Autowired MessageRepository messages;
    @Autowired ShipmentTimelineRepository timeline;
    @Autowired TmsWriteJobRepository jobs;

    @MockitoBean TmsClient tmsClient;
    @MockitoBean LlmExtractorService llm;

    @AfterEach
    void cleanUp() {
        jobs.deleteAll();
        timeline.deleteAll();
        messages.deleteAll();
        conversations.deleteAll();
        shipments.deleteAll();
    }

    @Test
    void startLogsTheTriggerAndSpeaksTheCustomersLanguage() throws Exception {
        String id = conversation(ConversationState.AWAITING_REPLY, "ta", false);

        startCall(id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversation_id").value(id))
                .andExpect(jsonPath("$.language").value("ta-IN"))
                .andExpect(jsonPath("$.speech_text").isNotEmpty());

        assertThat(events()).containsExactly("VOICE_FALLBACK_TRIGGERED");
    }

    @Test
    void startRefusesAnOptedOutCustomerAndLogsNothing() throws Exception {
        String id = conversation(ConversationState.OPTED_OUT, "en", false);
        optOutShipment();

        startCall(id).andExpect(status().isConflict()).andExpect(jsonPath("$.speech_text").value(""));
        webhook(id, "CallStatus", "in-progress").andExpect(content().string(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Response><Hangup/></Response>"));

        assertThat(events()).isEmpty();
        startCall("nope").andExpect(status().isNotFound());
    }

    @Test
    void noAnswerHangUpAndSilenceTakeNoAction() throws Exception {
        String id = conversation(ConversationState.AWAITING_REPLY, "en", false);

        for (String body : new String[] {
            "{\"transcript\":\"\",\"call_status\":\"no_answer\"}",
            "{\"transcript\":\"cancel the order\",\"call_status\":\"hung_up\"}",
            "{\"transcript\":\"  \",\"call_status\":\"in_progress\"}"
        }) {
            turn(id, body)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.speech_text").value(""))
                    .andExpect(jsonPath("$.ended").value(true))
                    .andExpect(jsonPath("$.state").value("AWAITING_REPLY"));
        }

        assertNothingDone();
        assertThat(events()).containsOnly("VOICE_CALL_NO_ANSWER").hasSize(3);
        assertThat(messages.count()).isZero();
    }

    @Test
    void noAnswerLeavesAPendingReturnUnconfirmed() throws Exception {
        String id = conversation(ConversationState.AWAITING_REPLY, "en", false);
        model("rto");
        turn(id, speech("return it")).andExpect(jsonPath("$.state").value("AWAITING_CONFIRMATION"));

        // Calling again repeats the pending question, so a "yes" answers something the caller has heard.
        startCall(id).andExpect(jsonPath("$.speech_text")
                .value("Shall we cancel delivery and return the parcel? Reply yes or no."));
        turn(id, "{\"transcript\":\"\",\"call_status\":\"no_answer\"}")
                .andExpect(jsonPath("$.state").value("AWAITING_CONFIRMATION"));

        verifyNoInteractions(tmsClient);
        assertThat(jobs.count()).isZero();
    }

    @Test
    void noAnswerAfterTheReminderGoesToOpsWithoutAWrite() throws Exception {
        String id = conversation(ConversationState.AWAITING_REPLY, "en", true);

        turn(id, "{\"transcript\":\"\",\"call_status\":\"no_answer\"}")
                .andExpect(jsonPath("$.state").value("ESCALATED"));

        assertNothingDone();
        assertThat(events()).containsExactly("VOICE_CALL_NO_ANSWER", "HANDED_TO_OPS");
    }

    @Test
    void spokenTurnsGoThroughTheAgentToASingleWrite() throws Exception {
        String id = conversation(ConversationState.AWAITING_REPLY, "en", false);
        model("prepaid");
        when(tmsClient.write(eq(KEY), eq(AWB), any(), anyString())).thenReturn(new TmsClient.WriteOutcome(
                new TmsWriteResponse(AWB, "NDR", null, null, "PREPAID", "https://pay.example/x", false), 1, false));

        turn(id, speech("I will pay online"))
                .andExpect(jsonPath("$.speech_text").isNotEmpty())
                .andExpect(jsonPath("$.state").value("AWAITING_CONFIRMATION"))
                .andExpect(jsonPath("$.ended").value(false))
                .andExpect(jsonPath("$.language").value("en-IN"));
        turn(id, speech("Yes."))
                .andExpect(jsonPath("$.state").value("RESOLVED"))
                .andExpect(jsonPath("$.ended").value(true));

        verify(tmsClient).write(eq(KEY), eq(AWB), eq(new WriteCommand.PrepaidConversion()), anyString());
        assertThat(events()).contains("CUSTOMER_MSG", "TMS_WRITE_OK");
        turn(id, "{\"transcript\":\"hi\",\"call_status\":\"ringing\"}").andExpect(status().isBadRequest());
    }

    @Test
    void spokenStopOptsOutWithoutTheModel() throws Exception {
        String id = conversation(ConversationState.AWAITING_REPLY, "en", false);
        when(tmsClient.write(eq(KEY), eq(AWB), any(), anyString())).thenReturn(new TmsClient.WriteOutcome(
                new TmsWriteResponse(AWB, "NDR", null, null, null, null, true), 1, false));

        turn(id, speech("Stop.")).andExpect(jsonPath("$.state").value("OPTED_OUT"));

        verifyNoInteractions(llm);
        startCall(id).andExpect(status().isConflict());
    }

    @Test
    void webhookGreetsGathersAndHangsUpInTwiml() throws Exception {
        String id = conversation(ConversationState.AWAITING_REPLY, "hi", false);

        Document greeting = xml(webhook(id, "CallStatus", "in-progress"));
        assertThat(greeting.getElementsByTagName("Gather").item(0).getAttributes().getNamedItem("action")
                        .getNodeValue())
                .isEqualTo("/api/voice/webhook?conversation_id=" + id + "&gathered=true");
        assertThat(greeting.getElementsByTagName("Say").item(0).getTextContent()).contains("Plum");

        model("prepaid");
        Document reply = xml(webhook(id, "SpeechResult", "online payment"));
        assertThat(reply.getElementsByTagName("Gather").getLength()).isEqualTo(1);

        // Silence: the Gather calls back with no SpeechResult.
        Document silence = xml(mvc.perform(post("/api/voice/webhook?conversation_id=" + id + "&gathered=true")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("CallSid", "CA1")
                .param("CallStatus", "in-progress")));
        assertThat(silence.getElementsByTagName("Hangup").getLength()).isEqualTo(1);
        assertThat(events()).contains("VOICE_CALL_NO_ANSWER");

        Document busy = xml(mvc.perform(post("/api/voice/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"conversation_id\":\"" + id + "\",\"CallStatus\":\"busy\"}")));
        assertThat(busy.getElementsByTagName("Hangup").getLength()).isEqualTo(1);
        verifyNoInteractions(tmsClient);
        assertThat(jobs.count()).isZero();
    }

    private void assertNothingDone() {
        verifyNoInteractions(llm, tmsClient);
        assertThat(jobs.count()).isZero();
    }

    private java.util.List<String> events() {
        return timeline.findByAwbOrderByCreatedAtAscIdAsc(AWB).stream()
                .map(ShipmentTimeline::getEventType)
                .toList();
    }

    private ResultActions startCall(String id) throws Exception {
        return mvc.perform(post("/api/voice/call/start")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"conversation_id\":\"" + id + "\"}"));
    }

    private ResultActions turn(String id, String body) throws Exception {
        return mvc.perform(
                post("/api/voice/call/{id}/turn", id).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String speech(String transcript) {
        return "{\"transcript\":\"" + transcript + "\",\"call_status\":\"in_progress\"}";
    }

    private ResultActions webhook(String id, String field, String value) throws Exception {
        return mvc.perform(post("/api/voice/webhook")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("conversation_id", id)
                .param("CallSid", "CA1")
                .param(field, value));
    }

    private static Document xml(ResultActions result) throws Exception {
        byte[] body = result.andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_XML))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)
                .getBytes(StandardCharsets.UTF_8);
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(body));
    }

    private void model(String intent) {
        when(llm.extract(any(), any(), any(), any(), any(), any(), any())).thenReturn(
                new LlmExtractorService.Extraction(
                        new AgentTurnOutput(intent, null, null, null, "ok"), 1000, 100));
    }

    private String conversation(ConversationState state, String language, boolean reminderSent) {
        Shipment s = new Shipment();
        s.setAwb(AWB);
        s.setNdrId("NDR-" + AWB);
        s.setBrand("Plum");
        s.setReasonCode("COD_NOT_READY");
        s.setAttemptNo(1);
        s.setAttemptedAt(Instant.now());
        s.setPaymentMode("COD");
        s.setCustomerName("Asha Verma");
        s.setCustomerPhone("9876541521");
        s.setAddressLine1("1 Test Road");
        s.setAddressCity("Pune");
        s.setAddressPincode("411001");
        s.setTmsStatus("NDR");
        shipments.save(s);

        Conversation c = new Conversation();
        c.setId(UUID.randomUUID().toString());
        c.setAwb(AWB);
        c.setTmsApiKey(KEY);
        c.setState(state);
        c.setLanguage(language);
        c.setReminderSent(reminderSent);
        return conversations.save(c).getId();
    }

    private void optOutShipment() {
        Shipment s = shipments.findById(AWB).orElseThrow();
        s.setOptedOut(true);
        shipments.save(s);
    }
}
