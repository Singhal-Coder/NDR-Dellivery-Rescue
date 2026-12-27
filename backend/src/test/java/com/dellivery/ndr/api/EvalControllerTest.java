package com.dellivery.ndr.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dellivery.ndr.agent.AgentTurnOutput;
import com.dellivery.ndr.agent.LlmExtractorService;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.repository.TmsWriteJobRepository;
import com.dellivery.ndr.tms.Address;
import com.dellivery.ndr.tms.NdrItem;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsWriteResponse;
import com.dellivery.ndr.tms.WriteCommand;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/** Real controller, agent, write service and database; the model and the TMS are mocks. */
@SpringBootTest(properties = "app.eval-hooks-enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EvalControllerTest {

    private static final String AWB = "DLVEVAL001";
    private static final String KEY = "tenant-key";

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
    void twoTurnFlowWritesToTheTmsOnTheSecondTurn() throws Exception {
        ndrExists();
        model("prepaid", "confirm_yes");
        when(tmsClient.write(eq(KEY), eq(AWB), any(), anyString())).thenReturn(new TmsClient.WriteOutcome(
                new TmsWriteResponse(AWB, "NDR", null, null, "PREPAID", "https://pay.example/x", false), 1, false));

        String id = start();
        send(id, "I'll pay online").andExpect(status().isOk()).andExpect(jsonPath("$.messages[0].text").isString());
        verify(tmsClient, never()).write(anyString(), anyString(), any(), anyString());

        send(id, "yes").andExpect(status().isOk()).andExpect(jsonPath("$.messages[0].text").isString());
        verify(tmsClient).write(eq(KEY), eq(AWB), eq(new WriteCommand.PrepaidConversion()), anyString());
        assertThat(timeline.findByAwbOrderByCreatedAtAscIdAsc(AWB))
                .extracting(e -> e.getEventType())
                .contains("NDR_INGESTED", "AGENT_STARTED", "TMS_WRITE_OK");
    }

    @Test
    void optedOutConversationStaysSilent() throws Exception {
        ndrExists();
        when(tmsClient.write(eq(KEY), eq(AWB), any(), anyString())).thenReturn(new TmsClient.WriteOutcome(
                new TmsWriteResponse(AWB, "NDR", null, null, null, null, true), 1, false));

        String id = start();
        send(id, "STOP").andExpect(status().isOk()).andExpect(jsonPath("$.messages.length()").value(1));
        send(id, "hello").andExpect(status().isOk()).andExpect(jsonPath("$.messages").isEmpty());

        // A re-ingest must not clear the opt-out.
        postStart().andExpect(status().isOk()).andExpect(jsonPath("$.messages").isEmpty());
        assertThat(shipments.findById(AWB).orElseThrow().isOptedOut()).isTrue();
    }

    @Test
    void concurrentStartsForOneAwbAllSucceed() throws Exception {
        ndrExists();
        for (int round = 0; round < 10; round++) {
            assertThat(inParallel(6, () -> postStart().andReturn().getResponse().getStatus())).containsOnly(200);
            cleanUp();
        }
    }

    /** The STOP waits for the turn in flight, so nothing is written or said after it. */
    @Test
    void stopDuringATurnIsNotOverwritten() throws Exception {
        ndrExists();
        String id = start();
        CountDownLatch modelCalled = new CountDownLatch(1);
        when(llm.extract(any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            modelCalled.countDown();
            Thread.sleep(300);
            return new LlmExtractorService.Extraction(new AgentTurnOutput("rto", "en", null, null, "ok"), 1, 1);
        });
        when(tmsClient.write(eq(KEY), eq(AWB), any(), anyString())).thenReturn(new TmsClient.WriteOutcome(
                new TmsWriteResponse(AWB, "NDR", null, null, null, null, true), 1, false));

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<ResultActions> turn = pool.submit(() -> send(id, "return it"));
            assertThat(modelCalled.await(10, TimeUnit.SECONDS)).isTrue();
            send(id, "STOP").andExpect(status().isOk()).andExpect(jsonPath("$.messages.length()").value(1));
            turn.get().andExpect(status().isOk());
        }

        assertThat(conversations.findById(id).orElseThrow().getState()).isEqualTo(ConversationState.OPTED_OUT);
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(id).getLast().getContent())
                .contains("won't message you again");
    }

    @Test
    void textOverTheLimitIsRejectedBeforeTheModel() throws Exception {
        ndrExists();
        model("unclear");
        String id = start();

        send(id, "a".repeat(4001)).andExpect(status().isBadRequest());
        verifyNoInteractions(llm);
        send(id, "a".repeat(4000)).andExpect(status().isOk()).andExpect(jsonPath("$.messages.length()").value(1));
    }

    private static <T> List<T> inParallel(int count, Callable<T> task) throws Exception {
        List<T> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(count)) {
            for (Future<T> f : pool.invokeAll(Collections.nCopies(count, task))) {
                results.add(f.get());
            }
        }
        return results;
    }

    @Test
    void unknownAwbIsNotFound() throws Exception {
        when(tmsClient.findNdr(KEY, AWB)).thenReturn(Optional.empty());

        postStart().andExpect(status().isNotFound());
        assertThat(shipments.count()).isZero();
    }

    @Test
    void unknownConversationIsNotFound() throws Exception {
        send("no-such-id", "hi").andExpect(status().isNotFound());
        verifyNoInteractions(llm);
    }

    @Test
    void missingFieldsAreRejected() throws Exception {
        mvc.perform(post("/api/eval/conversations").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(tmsClient);
    }

    @Nested
    @SpringBootTest(properties = "app.eval-hooks-enabled=false")
    @AutoConfigureMockMvc
    @ActiveProfiles("test")
    class Disabled {

        @Autowired MockMvc disabled;

        @Test
        void endpointsDoNotExist() throws Exception {
            disabled.perform(post("/api/eval/conversations")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"awb\":\"" + AWB + "\",\"tms_api_key\":\"" + KEY + "\"}"))
                    .andExpect(status().isNotFound());
            disabled.perform(post("/api/eval/conversations/x/messages")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"hi\"}"))
                    .andExpect(status().isNotFound());
        }
    }

    private void ndrExists() {
        when(tmsClient.findNdr(KEY, AWB)).thenReturn(Optional.of(new NdrItem(
                "NDR-1", AWB, "Plum", "COD_NOT_READY", "cash not ready", 1, Instant.parse("2026-12-24T09:30:00Z"),
                "COD", new BigDecimal("499"), new NdrItem.Customer("Asha Verma", "9000000000", "en"),
                new Address("1 Test Road", null, "Pune", "411001"), List.of(new NdrItem.Item("S1", "Cream", 1)),
                "NDR")));
    }

    private ResultActions postStart() throws Exception {
        return mvc.perform(post("/api/eval/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"awb\":\"" + AWB + "\",\"tms_api_key\":\"" + KEY + "\"}"));
    }

    private String start() throws Exception {
        String body = postStart()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversation_id").isString())
                .andExpect(jsonPath("$.messages[0].text").isString())
                .andReturn().getResponse().getContentAsString();
        return JsonMapper.builder().build().readTree(body).get("conversation_id").asString();
    }

    private ResultActions send(String id, String text) throws Exception {
        return mvc.perform(post("/api/eval/conversations/{id}/messages", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"" + text + "\"}"));
    }

    private void model(String... intents) {
        var stubbing = when(llm.extract(any(), any(), any(), any(), any(), any(), any()));
        for (String intent : intents) {
            stubbing = stubbing.thenReturn(new LlmExtractorService.Extraction(
                    new AgentTurnOutput(intent, "en", null, null, "ok"), 1000, 100));
        }
    }
}
