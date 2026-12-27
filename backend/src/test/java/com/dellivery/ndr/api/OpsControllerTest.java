package com.dellivery.ndr.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.agent.LlmExtractorService;
import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Message;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TimelineActor;
import com.dellivery.ndr.domain.TmsWriteJob;
import com.dellivery.ndr.domain.WriteActionType;
import com.dellivery.ndr.domain.WriteJobStatus;
import com.dellivery.ndr.ops.NdrPollerService;
import com.dellivery.ndr.ops.OpsService;
import com.dellivery.ndr.ops.ReminderSchedulerService;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.repository.TmsWriteJobRepository;
import com.dellivery.ndr.tms.Address;
import com.dellivery.ndr.tms.NdrItem;
import com.dellivery.ndr.tms.NdrPageResponse;
import com.dellivery.ndr.tms.TmsClient;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Real controllers, services, agent and database; the model and the TMS are mocks. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OpsControllerTest {

    private static final String BASE = "/api/ops/conversations";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired OpsService ops;
    @Autowired AgentOrchestrator agent;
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
        jdbc.update("DELETE FROM brand_configs WHERE brand = 'NewCo'");
    }

    @Test
    void brandsAreListedAndUpdated() throws Exception {
        mvc.perform(get("/api/ops/brands"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$[?(@.brand == 'boAt')].tone").value("concise"))
                .andExpect(jsonPath("$[0].allowed_actions.length()").value(4))
                .andExpect(jsonPath("$[0].languages.length()").value(4))
                .andExpect(jsonPath("$[0].updated_at").isString());

        putBrand("""
                {"tone":"formal","allowed_actions":["rto","reattempt","rto"],"languages":["ta","en"]}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.brand").value("NewCo"))
                .andExpect(jsonPath("$.tone").value("formal"))
                .andExpect(jsonPath("$.allowed_actions[0]").value("reattempt"))
                .andExpect(jsonPath("$.allowed_actions.length()").value(2))
                .andExpect(jsonPath("$.languages[0]").value("en"))
                .andExpect(jsonPath("$.updated_at").isString());
        mvc.perform(get("/api/ops/brands")).andExpect(jsonPath("$.length()").value(7));
    }

    @Test
    void invalidBrandConfigIsRejected() throws Exception {
        for (String body : List.of(
                """
                {"tone":"rude","allowed_actions":["rto"],"languages":["en"]}""",
                """
                {"tone":"formal","allowed_actions":[],"languages":["en"]}""",
                """
                {"tone":"formal","allowed_actions":["refund"],"languages":["en"]}""",
                """
                {"tone":"formal","allowed_actions":["rto"],"languages":[]}""",
                """
                {"tone":"formal","allowed_actions":["rto"]}""")) {
            putBrand(body).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/ops/brands")).andExpect(jsonPath("$.length()").value(6));
    }

    @Test
    void devServerMayPutBrandConfig() throws Exception {
        mvc.perform(options("/api/ops/brands/Plum")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "PUT"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
    }

    private ResultActions putBrand(String body) throws Exception {
        return mvc.perform(put("/api/ops/brands/NewCo").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void listFiltersOnEveryParameter() throws Exception {
        shipment("AWB-A", "Plum", "COD_NOT_READY", "Asha Verma");
        shipment("AWB-B", "Mamaearth", "ADDRESS_ISSUE", "Ravi Kumar");
        conversation("AWB-A", ConversationState.AWAITING_REPLY, "en", false);
        conversation("AWB-B", ConversationState.ESCALATED, "ta", true);

        mvc.perform(get(BASE)).andExpect(jsonPath("$.length()").value(2));
        only("state", "ESCALATED", "AWB-B");
        only("reason", "COD_NOT_READY", "AWB-A");
        only("brand", "mamaearth", "AWB-B");
        only("language", "en", "AWB-A");
        only("takeover", "true", "AWB-B");
        only("takeover", "false", "AWB-A");
        only("q", "awb-b", "AWB-B");
        only("q", "asha", "AWB-A");
        mvc.perform(get(BASE).param("brand", "Plum").param("state", "ESCALATED"))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(BASE).param("state", "NOPE")).andExpect(status().isBadRequest());
    }

    @Test
    void detailHasMaskedPhoneMessagesAndOrderedTimelineButNoApiKey() throws Exception {
        shipment("AWB-A", "Plum", "COD_NOT_READY", "Asha Verma");
        String id = conversation("AWB-A", ConversationState.AWAITING_REPLY, "en", false);
        message(id, MessageSender.BOT, "Hello");
        message(id, MessageSender.CUSTOMER, "Hi");
        event("AWB-A", id, "AGENT_STARTED");
        event("AWB-A", id, "BOT_MSG");

        mvc.perform(get(BASE + "/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipment.customer_phone").value("XXXXXX1521"))
                .andExpect(jsonPath("$.messages[0].sender").value("BOT"))
                .andExpect(jsonPath("$.messages[1].content").value("Hi"))
                .andExpect(jsonPath("$.shipment_timeline[0].event_type").value("AGENT_STARTED"))
                .andExpect(jsonPath("$.shipment_timeline[1].event_type").value("BOT_MSG"))
                .andExpect(jsonPath("$.shipment_timeline[0].detail.k").value("v"))
                .andExpect(jsonPath("$.tms_api_key").doesNotExist());
        mvc.perform(get(BASE + "/nope")).andExpect(status().isNotFound());
    }

    @Test
    void maskedPreviewHidesPiiAndCallsNeitherTheModelNorTheTms() throws Exception {
        shipment("AWB-A", "Plum", "ADDRESS_ISSUE", "Asha Verma");
        String id = conversation("AWB-A", ConversationState.ESCALATED, "en", true);
        postJson(BASE + "/" + id + "/reply", "{\"text\":\"Asha Verma, 9876541521, 1 Test Road or 7 New Lane\"}")
                .andExpect(status().isOk());
        Conversation c = conversations.findById(id).orElseThrow();
        c.setPendingActionJson("""
                {"type":"ADDRESS_UPDATE","line1":"7 New Lane","landmark":"behind 7 New Lane","city":"Pune",\
                "pincode":"411001"}""");
        conversations.save(c);

        mvc.perform(get(BASE + "/{id}/masked-preview", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.masked_customer_name").value("[CUSTOMER_NAME]"))
                .andExpect(jsonPath("$.masked_phone").value("[PHONE]"))
                .andExpect(jsonPath("$.masked_address").value("[ADDRESS], Pune, 411001"))
                .andExpect(jsonPath("$.masked_messages[0].sender").value("OPS"))
                .andExpect(jsonPath("$.masked_messages[0].masked_text")
                        .value("[CUSTOMER_NAME], [PHONE], [ADDRESS] or [ADDRESS]"))
                .andExpect(jsonPath("$.pending_action_masked.line1").value("[ADDRESS]"))
                .andExpect(jsonPath("$.pending_action_masked.landmark").value("behind [ADDRESS]"));
        mvc.perform(get(BASE + "/nope/masked-preview")).andExpect(status().isNotFound());
        verifyNoInteractions(llm, tmsClient);
    }

    @Test
    void takeoverPausesTheAiAndHandingBackResumesIt() throws Exception {
        shipment("AWB-A", "Plum", "COD_NOT_READY", "Asha Verma");
        String id = conversation("AWB-A", ConversationState.AWAITING_REPLY, "en", false);

        postJson(BASE + "/" + id + "/takeover", "{\"takeover\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.human_takeover").value(true))
                .andExpect(jsonPath("$.shipment_timeline[0].event_type").value("HUMAN_TAKEOVER"));
        postJson("/api/chat/" + id + "/messages", "{\"text\":\"hello\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(1));
        verifyNoInteractions(llm);

        postJson(BASE + "/" + id + "/takeover", "{\"takeover\":false}")
                .andExpect(jsonPath("$.human_takeover").value(false));
        postJson(BASE + "/" + id + "/takeover", "{}").andExpect(status().isBadRequest());
    }

    @Test
    void opsReplyIsStoredWithoutCallingTheModel() throws Exception {
        shipment("AWB-A", "Plum", "COD_NOT_READY", "Asha Verma");
        String id = conversation("AWB-A", ConversationState.ESCALATED, "en", true);

        postJson(BASE + "/" + id + "/reply", "{\"text\":\"Asha Verma, we will call 9876541521\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].sender").value("OPS"))
                .andExpect(jsonPath("$.shipment_timeline[0].event_type").value("OPS_MSG"));

        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(id).getFirst().getMaskedContent())
                .isEqualTo("[CUSTOMER_NAME], we will call [PHONE]");
        assertThat(timeline.findByAwbOrderByCreatedAtAscIdAsc("AWB-A").getFirst().getDetailJson())
                .doesNotContain("9876541521", "Asha");
        verifyNoInteractions(llm);
        postJson(BASE + "/" + id + "/reply", "{\"text\":\" \"}").andExpect(status().isBadRequest());
    }

    @Test
    void takeoverOrOpsReplyDropsAnUnconfirmedAction() throws Exception {
        shipment("AWB-A", "Plum", "CUSTOMER_REFUSED", "Asha Verma");
        for (String[] call : new String[][] {{"/takeover", "{\"takeover\":true}"}, {"/reply", "{\"text\":\"Tomorrow?\"}"}}) {
            String id = pendingRto(ConversationState.AWAITING_CONFIRMATION);

            postJson(BASE + "/" + id + call[0], call[1])
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.state").value("AWAITING_REPLY"));

            assertThat(conversations.findById(id).orElseThrow().getPendingActionJson()).isNull();
        }
    }

    @Test
    void takeoverKeepsAWriteTheCustomerAlreadyConfirmed() throws Exception {
        shipment("AWB-A", "Plum", "CUSTOMER_REFUSED", "Asha Verma");
        String id = pendingRto(ConversationState.WRITE_PENDING);

        postJson(BASE + "/" + id + "/takeover", "{\"takeover\":true}")
                .andExpect(jsonPath("$.state").value("WRITE_PENDING"));

        assertThat(conversations.findById(id).orElseThrow().getPendingActionJson()).isNotNull();
    }

    private String pendingRto(ConversationState state) {
        String id = conversation("AWB-A", state, "en", false);
        Conversation c = conversations.findById(id).orElseThrow();
        c.setPendingActionJson("{\"type\":\"RTO\"}");
        conversations.save(c);
        return id;
    }

    @Test
    void opsReplyIsRefusedAfterOptOut() throws Exception {
        Shipment s = shipment("AWB-A", "Plum", "COD_NOT_READY", "Asha Verma");
        String optedOut = conversation("AWB-A", ConversationState.OPTED_OUT, "en", false);
        String sibling = conversation("AWB-A", ConversationState.AWAITING_REPLY, "en", false);
        s.setOptedOut(true);
        shipments.save(s);

        for (String id : List.of(optedOut, sibling)) {
            postJson(BASE + "/" + id + "/reply", "{\"text\":\"hi\"}").andExpect(status().isConflict());
        }
        assertThat(messages.count()).isZero();
    }

    @Test
    void metricsAreExact() throws Exception {
        for (String awb : List.of("A", "B", "C", "D", "E", "F")) {
            shipment(awb, "Plum", "COD_NOT_READY", "Asha Verma");
        }
        resolved("A", WriteActionType.REATTEMPT, "1.0000", 60);
        resolved("B", WriteActionType.PREPAID_CONVERSION, "0.5000", 120);
        resolved("C", WriteActionType.RTO, "0.2500", 600);
        conversation("D", ConversationState.AWAITING_REPLY, "en", false);
        conversation("E", ConversationState.ESCALATED, "en", false);
        conversation("F", ConversationState.AWAITING_REPLY, "en", false);

        mvc.perform(get("/api/ops/metrics"))
                .andExpect(jsonPath("$.contacted").value(6))
                .andExpect(jsonPath("$.resolved").value(3))
                .andExpect(jsonPath("$.rescued_count").value(2))
                .andExpect(jsonPath("$.rescued_pct").value(33.33))
                .andExpect(jsonPath("$.median_resolve_seconds").value(120))
                .andExpect(jsonPath("$.total_cost_inr").value(1.75))
                .andExpect(jsonPath("$.cost_per_rescue_inr").value(0.875));
    }

    @Test
    void metricsOnAnEmptyDatabaseDoNotDivideByZero() throws Exception {
        mvc.perform(get("/api/ops/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contacted").value(0))
                .andExpect(jsonPath("$.rescued_pct").isEmpty())
                .andExpect(jsonPath("$.cost_per_rescue_inr").isEmpty());
    }

    @Test
    void chatStartIngestsOnceThenResumes() throws Exception {
        when(tmsClient.findNdr("test-key", "AWB-NEW")).thenReturn(Optional.of(ndr("AWB-NEW")));

        for (int i = 0; i < 2; i++) {
            postJson("/api/chat/start", "{\"awb\":\"AWB-NEW\"}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.messages.length()").value(1));
        }
        assertThat(conversations.count()).isEqualTo(1);

        when(tmsClient.findNdr("test-key", "NOPE")).thenReturn(Optional.empty());
        postJson("/api/chat/start", "{\"awb\":\"NOPE\"}").andExpect(status().isNotFound());
        postJson("/api/chat/start", "{}").andExpect(status().isBadRequest());
        postJson("/api/chat/nope/messages", "{\"text\":\"hi\"}").andExpect(status().isNotFound());
    }

    @Test
    void pollerStopsAtThePageCapAndContactsEachAwbOnce() {
        when(tmsClient.fetchOpenNdrs("test-key", 1))
                .thenReturn(new NdrPageResponse(List.of(ndr("P1")), 1, 50, 150, 2));
        when(tmsClient.fetchOpenNdrs("test-key", 2))
                .thenReturn(new NdrPageResponse(List.of(ndr("P2")), 2, 50, 150, 3));
        NdrPollerService poller = new NdrPollerService(tmsClient, ops, "test-key", 2);

        poller.poll();
        poller.poll();

        assertThat(conversations.count()).isEqualTo(2);
        assertThat(messages.count()).isEqualTo(2);
        verify(tmsClient, never()).fetchOpenNdrs("test-key", 3);
    }

    @Test
    void reminderGoesOnlyToStaleUntouchedConversations() {
        shipment("A", "Plum", "COD_NOT_READY", "Asha Verma");
        shipment("B", "Plum", "COD_NOT_READY", "Asha Verma");
        shipment("C", "Plum", "COD_NOT_READY", "Asha Verma");
        String stale = conversation("A", ConversationState.AWAITING_REPLY, "en", false);
        String takenOver = conversation("B", ConversationState.AWAITING_REPLY, "en", true);
        jdbc.update("update conversations set updated_at = dateadd('HOUR', -1, updated_at)");
        String fresh = conversation("C", ConversationState.AWAITING_REPLY, "en", false);

        new ReminderSchedulerService(conversations, agent, ops, 30).remind();

        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(stale)).hasSize(1);
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(takenOver)).isEmpty();
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(fresh)).isEmpty();
    }

    @Test
    void corsAllowsTheViteDevServer() throws Exception {
        mvc.perform(options(BASE)
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        verify(tmsClient, never()).findNdr(anyString(), any());
    }

    private void only(String param, String value, String awb) throws Exception {
        mvc.perform(get(BASE).param(param, value))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].awb").value(awb));
    }

    private ResultActions postJson(String url, String body) throws Exception {
        return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private Shipment shipment(String awb, String brand, String reason, String name) {
        Shipment s = new Shipment();
        s.setAwb(awb);
        s.setNdrId("NDR-" + awb);
        s.setBrand(brand);
        s.setReasonCode(reason);
        s.setAttemptNo(1);
        s.setAttemptedAt(Instant.parse("2026-12-24T09:30:00Z"));
        s.setPaymentMode("COD");
        s.setCustomerName(name);
        s.setCustomerPhone("9876541521");
        s.setAddressLine1("1 Test Road");
        s.setAddressCity("Pune");
        s.setAddressPincode("411001");
        s.setTmsStatus("NDR");
        return shipments.save(s);
    }

    private String conversation(String awb, ConversationState state, String language, boolean takeover) {
        Conversation c = new Conversation();
        c.setId(UUID.randomUUID().toString());
        c.setAwb(awb);
        c.setTmsApiKey("test-key");
        c.setState(state);
        c.setLanguage(language);
        c.setHumanTakeover(takeover);
        return conversations.save(c).getId();
    }

    /** A resolved conversation that took {@code seconds}, with the write that resolved it. */
    private void resolved(String awb, WriteActionType action, String cost, long seconds) {
        String id = conversation(awb, ConversationState.RESOLVED, "en", false);
        Conversation c = conversations.findById(id).orElseThrow();
        c.setEstimatedCostInr(new BigDecimal(cost));
        c.setResolvedAt(c.getCreatedAt().plusSeconds(seconds));
        conversations.save(c);

        TmsWriteJob job = new TmsWriteJob();
        job.setConversationId(id);
        job.setAwb(awb);
        job.setActionType(action);
        job.setIdempotencyKey("key-" + awb);
        job.setPayloadJson("{}");
        job.setStatus(WriteJobStatus.SUCCEEDED);
        jobs.save(job);
    }

    private void message(String conversationId, MessageSender sender, String content) {
        Message m = new Message();
        m.setConversationId(conversationId);
        m.setSender(sender);
        m.setContent(content);
        messages.save(m);
    }

    private void event(String awb, String conversationId, String type) {
        ShipmentTimeline e = new ShipmentTimeline();
        e.setAwb(awb);
        e.setConversationId(conversationId);
        e.setEventType(type);
        e.setActor(TimelineActor.BOT);
        e.setDetailJson("{\"k\":\"v\"}");
        timeline.save(e);
    }

    private static NdrItem ndr(String awb) {
        return new NdrItem(
                "NDR-" + awb, awb, "Plum", "COD_NOT_READY", "cash not ready", 1,
                Instant.parse("2026-12-24T09:30:00Z"), "COD", new BigDecimal("499"),
                new NdrItem.Customer("Asha Verma", "9000000000", "en"),
                new Address("1 Test Road", null, "Pune", "411001"),
                List.of(new NdrItem.Item("S1", "Cream", 1)), null);
    }
}
