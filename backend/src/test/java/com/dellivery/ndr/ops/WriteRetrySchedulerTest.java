package com.dellivery.ndr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.agent.CostCalculator;
import com.dellivery.ndr.agent.IstDateValidator;
import com.dellivery.ndr.agent.LlmExtractorService;
import com.dellivery.ndr.agent.PiiScrubberService;
import com.dellivery.ndr.agent.SafetyGuardrails;
import com.dellivery.ndr.agent.AgentTurnOutput;
import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Message;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.repository.TmsWriteJobRepository;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsException;
import com.dellivery.ndr.tms.TmsWriteResponse;
import com.dellivery.ndr.tms.TmsWriteService;
import com.dellivery.ndr.tms.WriteCommand;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Real database and write service, so the idempotency key and job rows are real; the TMS is a mock. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@TestPropertySource(properties = "app.poller.enabled=true")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
    WriteRetryScheduler.class,
    TmsWriteService.class,
    AgentOrchestrator.class,
    PiiScrubberService.class,
    SafetyGuardrails.class,
    CostCalculator.class,
    BrandConfigService.class,
    WriteRetrySchedulerTest.ClockConfig.class
})
class WriteRetrySchedulerTest {

    private static final String AWB = "AWBR001";

    @TestConfiguration
    static class ClockConfig {
        @Bean
        IstDateValidator istDateValidator() {
            return new IstDateValidator(Clock.fixed(Instant.parse("2026-12-25T06:00:00Z"), ZoneOffset.UTC));
        }
    }

    @Autowired WriteRetryScheduler scheduler;
    @Autowired TmsWriteService tmsWrites;
    @Autowired ShipmentRepository shipments;
    @Autowired ConversationRepository conversations;
    @Autowired ShipmentTimelineRepository timeline;
    @Autowired TmsWriteJobRepository jobs;
    @Autowired MessageRepository messages;
    @Autowired AgentOrchestrator agent;

    @MockitoBean TmsClient tmsClient;
    @MockitoBean OpsService ops;
    @MockitoBean LlmExtractorService llm;

    @BeforeEach
    void setUp() {
        when(ops.locked(anyString(), any())).thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
        shipments.save(shipment());
    }

    @AfterEach
    void cleanUp() {
        jobs.deleteAll();
        messages.deleteAll();
        timeline.deleteAll();
        conversations.deleteAll();
        shipments.deleteAll();
    }

    @Test
    void successfulRetryResolvesWithTheSameIdempotencyKey() {
        String id = pending("{\"type\":\"RTO\"}");
        when(tmsClient.write(anyString(), anyString(), any(), anyString()))
                .thenThrow(new TmsException("down", 503, 4, null))
                .thenReturn(new TmsClient.WriteOutcome(response(), 1, false));
        failInCustomerTurn(id);

        scheduler.retryPendingWrites();

        Conversation c = conversation(id);
        assertThat(c.getState()).isEqualTo(ConversationState.RESOLVED);
        assertThat(c.getOutcome()).isEqualTo("rto");
        assertThat(c.getResolvedAt()).isNotNull();
        assertThat(c.getPendingActionJson()).isNull();
        assertThat(events()).contains("TMS_WRITE_RETRY_OK");
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(tmsClient, times(2)).write(anyString(), anyString(), any(), keys.capture());
        assertThat(keys.getAllValues().get(1)).isEqualTo(keys.getAllValues().get(0));
        assertThat(botMessages(id)).containsExactly("Done. The parcel will be returned.");
        assertThat(events()).containsOnlyOnce("BOT_MSG");

        scheduler.retryPendingWrites();
        assertThat(botMessages(id)).hasSize(1);
    }

    @Test
    void prepaidRetrySendsThePaymentLink() {
        String id = pending("{\"type\":\"PREPAID_CONVERSION\"}");
        succeed("https://pay.example/retry");

        scheduler.retryPendingWrites();

        assertThat(botMessages(id)).containsExactly("Please pay using this link: https://pay.example/retry");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "{\"type\":\"REATTEMPT\",\"date\":\"2026-12-26\",\"slot\":\"morning\"}|",
        "{\"type\":\"REATTEMPT\",\"date\":\"2026-12-26\",\"slot\":\"evening\"}|",
        "{\"type\":\"ADDRESS_UPDATE\",\"line1\":\"7 Lake View\",\"city\":\"Pune\",\"pincode\":\"411021\"}|",
        "{\"type\":\"PREPAID_CONVERSION\"}|https://pay.example/x",
        "{\"type\":\"PREPAID_CONVERSION\"}|",
        "{\"type\":\"RTO\"}|"
    })
    void retryWordingMatchesTheOrchestratorInEveryLanguage(String action, String link) {
        succeed(link);
        for (String language : List.of("en", "hi", "hinglish", "ta")) {
            when(llm.extract(any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(new LlmExtractorService.Extraction(
                            new AgentTurnOutput("confirm_yes", language, null, null, "ok"), 1, 1));
            String expected = agent.handleCustomerMessage(pending(action, language), "yes").replies().getFirst();
            String retried = pending(action, language);

            scheduler.retryPendingWrites();

            assertThat(botMessages(retried)).as(language).containsExactly(expected);
        }
    }

    @Test
    void optedOutShipmentGetsNoConfirmation() {
        String id = pending("{\"type\":\"RTO\"}");
        Shipment s = shipments.findById(AWB).orElseThrow();
        s.setOptedOut(true);
        shipments.save(s);
        succeed(null);

        scheduler.retryPendingWrites();

        assertThat(conversation(id).getState()).isEqualTo(ConversationState.RESOLVED);
        assertThat(botMessages(id)).isEmpty();
    }

    @Test
    void escalatesAfterFiveFailedAttempts() {
        String id = pending("{\"type\":\"RTO\"}");
        when(tmsClient.write(anyString(), anyString(), any(), anyString()))
                .thenThrow(new TmsException("down", 503, 4, null));
        failInCustomerTurn(id);

        for (int i = 0; i < 3; i++) {
            scheduler.retryPendingWrites();
        }
        assertThat(conversation(id).getState()).isEqualTo(ConversationState.WRITE_PENDING);

        scheduler.retryPendingWrites();
        scheduler.retryPendingWrites();

        assertThat(conversation(id).getState()).isEqualTo(ConversationState.ESCALATED);
        assertThat(conversation(id).getOutcome()).isEqualTo("write_retry_exhausted");
        assertThat(events()).containsOnlyOnce("TMS_WRITE_RETRY_EXHAUSTED");
        verify(tmsClient, times(5)).write(anyString(), anyString(), any(), anyString());
    }

    @Test
    void rejectionEscalatesAtOnceButRateLimitingDoesNot() {
        String id = pending("{\"type\":\"RTO\"}");
        when(tmsClient.write(anyString(), anyString(), any(), anyString()))
                .thenThrow(new TmsException("slow down", 429, 4, null))
                .thenThrow(new TmsException("no", 422, 1, null));

        scheduler.retryPendingWrites();
        assertThat(conversation(id).getState()).isEqualTo(ConversationState.WRITE_PENDING);
        scheduler.retryPendingWrites();

        assertThat(conversation(id).getState()).isEqualTo(ConversationState.ESCALATED);
        assertThat(events()).contains("TMS_WRITE_RETRY_EXHAUSTED");
    }

    @Test
    void passedDateAndHumanTakeoverAreNotWritten() {
        String stale = pending("{\"type\":\"REATTEMPT\",\"date\":\"2026-12-24\",\"slot\":\"morning\"}");
        String takenOver = pending("{\"type\":\"RTO\"}");
        Conversation c = conversation(takenOver);
        c.setHumanTakeover(true);
        conversations.save(c);

        scheduler.retryPendingWrites();

        assertThat(conversation(stale).getState()).isEqualTo(ConversationState.ESCALATED);
        assertThat(conversation(takenOver).getState()).isEqualTo(ConversationState.WRITE_PENDING);
        verifyNoInteractions(tmsClient);
    }

    /** The write the orchestrator made before leaving the conversation in WRITE_PENDING. */
    private void failInCustomerTurn(String id) {
        try {
            tmsWrites.executeWrite(conversation(id), new WriteCommand.Rto("Customer asked to return the shipment"));
        } catch (TmsException expected) {
            // recorded in the job and the timeline
        }
    }

    private void succeed(String paymentLink) {
        when(tmsClient.write(anyString(), anyString(), any(), anyString()))
                .thenReturn(new TmsClient.WriteOutcome(
                        new TmsWriteResponse(AWB, "NDR", null, null, null, paymentLink, false), 1, false));
    }

    private List<String> botMessages(String id) {
        return messages.findByConversationIdOrderByCreatedAtAscIdAsc(id).stream()
                .filter(m -> m.getSender() == MessageSender.BOT)
                .map(Message::getContent)
                .toList();
    }

    private String pending(String action) {
        return pending(action, "en");
    }

    private String pending(String action, String language) {
        Conversation c = new Conversation();
        c.setId(UUID.randomUUID().toString());
        c.setAwb(AWB);
        c.setTmsApiKey("tenant-key");
        c.setState(ConversationState.WRITE_PENDING);
        c.setPendingActionJson(action);
        c.setLanguage(language);
        return conversations.save(c).getId();
    }

    private Conversation conversation(String id) {
        return conversations.findById(id).orElseThrow();
    }

    private List<String> events() {
        return timeline.findByAwbOrderByCreatedAtAscIdAsc(AWB).stream().map(ShipmentTimeline::getEventType).toList();
    }

    private static TmsWriteResponse response() {
        return new TmsWriteResponse(AWB, "RTO", null, null, null, null, false);
    }

    private static Shipment shipment() {
        Shipment s = new Shipment();
        s.setAwb(AWB);
        s.setNdrId("NDR-R1");
        s.setBrand("Plum");
        s.setReasonCode("CUSTOMER_REFUSED");
        s.setAttemptNo(1);
        s.setAttemptedAt(Instant.parse("2026-12-24T09:30:00Z"));
        s.setPaymentMode("COD");
        s.setCustomerName("Asha Verma");
        s.setCustomerPhone("9000000000");
        s.setAddressLine1("1 Test Road");
        s.setAddressCity("Pune");
        s.setAddressPincode("411001");
        s.setTmsStatus("NDR");
        return s;
    }
}
