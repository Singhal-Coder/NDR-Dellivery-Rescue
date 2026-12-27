package com.dellivery.ndr.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Message;
import com.dellivery.ndr.domain.MessageSender;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.ops.BrandConfigService;
import com.dellivery.ndr.repository.BrandConfigRepository;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.MessageRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.tms.PincodeResponse;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsException;
import com.dellivery.ndr.tms.TmsWriteResponse;
import com.dellivery.ndr.tms.TmsWriteService;
import com.dellivery.ndr.tms.WriteCommand;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Real database and guardrails; the model and the TMS are mocks. Today is Friday 25 Dec 2026. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
    AgentOrchestrator.class,
    PiiScrubberService.class,
    SafetyGuardrails.class,
    CostCalculator.class,
    BrandConfigService.class,
    AgentOrchestratorTest.ClockConfig.class
})
class AgentOrchestratorTest {

    private static final String AWB = "AWBA001";
    private static final String CUSTOM_BRAND = "NoPrepaidCo";
    private static final LocalDate TOMORROW = LocalDate.of(2026, 12, 26);

    @TestConfiguration
    static class ClockConfig {
        @Bean
        IstDateValidator istDateValidator() {
            return new IstDateValidator(Clock.fixed(Instant.parse("2026-12-25T06:00:00Z"), ZoneOffset.UTC));
        }
    }

    @Autowired AgentOrchestrator agent;
    @Autowired ShipmentRepository shipments;
    @Autowired ConversationRepository conversations;
    @Autowired MessageRepository messages;
    @Autowired ShipmentTimelineRepository timeline;
    @Autowired BrandConfigService brandConfigs;
    @Autowired BrandConfigRepository brandRows;

    @MockitoBean LlmExtractorService llm;
    @MockitoBean TmsClient tmsClient;
    @MockitoBean TmsWriteService tmsWrites;

    private Shipment shipment;
    private String id;

    @BeforeEach
    void setUp() {
        shipment = shipments.save(shipment());
        id = agent.startConversation(shipment, "tenant-key").conversationId();
    }

    @AfterEach
    void cleanUp() {
        timeline.deleteAll();
        messages.deleteAll();
        conversations.deleteAll();
        shipments.deleteAll();
        brandRows.findById(CUSTOM_BRAND).ifPresent(brandRows::delete);
    }

    @Test
    void openingMessageOffersNonSundayDates() {
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(id)).singleElement()
                .extracting(Message::getContent).asString()
                .contains("2026-12-26", "2026-12-28", "Morning, afternoon or evening")
                .doesNotContain("2026-12-29")
                .doesNotContain("2026-12-27");
        assertThat(events()).contains("AGENT_STARTED");
    }

    @Test
    void reattemptWritesOnlyAfterConfirmation() {
        model(reattempt(1, "morning"), intent("confirm_yes"));
        written(new TmsWriteResponse(AWB, "NDR", null, null, null, null, false));

        AgentReply first = agent.handleCustomerMessage(id, "kal subah, my number is 9876543210");

        assertThat(first.state()).isEqualTo(ConversationState.AWAITING_CONFIRMATION);
        verifyNoInteractions(tmsWrites);

        AgentReply second = agent.handleCustomerMessage(id, "yes");

        assertThat(second.state()).isEqualTo(ConversationState.RESOLVED);
        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.Reattempt(
                TOMORROW, "morning", "Confirmed by customer in chat")));
        Conversation c = conversation();
        assertThat(c.getOutcome()).isEqualTo("reattempt");
        assertThat(c.getResolvedAt()).isNotNull();
        assertThat(c.getInputTokens()).isEqualTo(1000);
        assertThat(c.getOutputTokens()).isEqualTo(100);
        assertThat(c.getEstimatedCostInr()).isEqualByComparingTo("0.0371");
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(id))
                .extracting(Message::getMaskedContent)
                .contains("kal subah, my number is [PHONE]");
        // The model was given the masked text only.
        verify(llm).extract(any(), any(), any(), any(), any(), eq("friendly"), eq(BrandConfigService.LANGUAGES));
        verify(llm).extract(any(), any(), any(), any(), eq("kal subah, my number is [PHONE]"), any(), any());
    }

    @Test
    void sundayIsRefusedAndYesBooksMonday() {
        model(reattempt(2, "evening"), intent("confirm_yes"));
        written(new TmsWriteResponse(AWB, "NDR", null, null, null, null, false));

        AgentReply first = agent.handleCustomerMessage(id, "Sunday evening");

        assertThat(first.replies()).singleElement().asString().contains("Sunday", "Monday 2026-12-28", "evening");
        agent.handleCustomerMessage(id, "yes");
        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.Reattempt(
                LocalDate.of(2026, 12, 28), "evening", "Confirmed by customer in chat")));
    }

    @Test
    void invalidPincodeIsRejectedThenValidOneConfirmed() {
        model(address("7 Lake View", "41102"), address("7 Lake View", "411021"), intent("confirm_yes"));
        when(tmsClient.checkPincode("tenant-key", "411021")).thenReturn(new PincodeResponse("411021", true, true));
        written(new TmsWriteResponse(AWB, "NDR", null, null, null, null, false));

        AgentReply rejected = agent.handleCustomerMessage(id, "7 Lake View 41102");

        assertThat(rejected.state()).isEqualTo(ConversationState.AWAITING_REPLY);
        assertThat(rejected.replies()).singleElement().asString().contains("6-digit pincode");
        verify(tmsClient, never()).checkPincode(anyString(), anyString());

        assertThat(agent.handleCustomerMessage(id, "7 Lake View 411021").state())
                .isEqualTo(ConversationState.AWAITING_CONFIRMATION);
        assertThat(agent.handleCustomerMessage(id, "yes").state()).isEqualTo(ConversationState.RESOLVED);
        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.AddressUpdate("7 Lake View", null, "Pune", "411021")));
    }

    @ParameterizedTest
    @CsvSource({
        "House Number 50, House No. 50",
        "H.No.50, house no 50",
        "'Flat No. 4, M.G. Road', flat number 4 mg rd",
        "'Sector 12, near Opposite Park', sec 12 nr opp park"
    })
    void addressSpellingsNormaliseAlike(String first, String second) {
        assertThat(AgentOrchestrator.normalizeAddress(first))
                .isEqualTo(AgentOrchestrator.normalizeAddress(second));
    }

    @Test
    void addressAlreadyOnFileIsNotProposed() {
        shipment.setAddressLine1("House Number 50");
        shipments.save(shipment);
        model(address("House No. 50", "411001"));
        when(tmsClient.checkPincode("tenant-key", "411001")).thenReturn(new PincodeResponse("411001", true, true));

        AgentReply reply = agent.handleCustomerMessage(id, "House No. 50, 411001");

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_REPLY);
        assertThat(reply.replies()).singleElement().asString().contains("already have", "2026-12-26");
        assertThat(conversation().getPendingActionJson()).isNull();
        verifyNoInteractions(tmsWrites);
    }

    @Test
    void newLandmarkOnTheSameAddressIsProposed() {
        shipment.setAddressLine1("House Number 50");
        shipments.save(shipment);
        model(new AgentTurnOutput("address_update", "en", null,
                new AgentTurnOutput.AddressExtract("House No. 50", "Blue water tank", "411001"), "ok"));
        when(tmsClient.checkPincode("tenant-key", "411001")).thenReturn(new PincodeResponse("411001", true, true));

        AgentReply reply = agent.handleCustomerMessage(id, "House No. 50, by the blue water tank, 411001");

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_CONFIRMATION);
        assertThat(conversation().getPendingActionJson()).contains("Blue water tank");
    }

    @Test
    void unserviceablePincodeIsRejected() {
        model(address("7 Lake View", "999999"));
        when(tmsClient.checkPincode("tenant-key", "999999")).thenReturn(new PincodeResponse("999999", true, false));

        assertThat(agent.handleCustomerMessage(id, "999999").state()).isEqualTo(ConversationState.AWAITING_REPLY);
        verifyNoInteractions(tmsWrites);
    }

    @Test
    void maskTokensAreNeverWrittenToTheTms() {
        model(address("[ADDRESS], c/o [CUSTOMER_NAME] [PHONE]", "411021"), intent("confirm_yes"));
        when(tmsClient.checkPincode("tenant-key", "411021")).thenReturn(new PincodeResponse("411021", true, true));
        written(new TmsWriteResponse(AWB, "NDR", null, null, null, null, false));

        agent.handleCustomerMessage(id, "same address, pincode 411021");
        agent.handleCustomerMessage(id, "yes");

        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.AddressUpdate(
                "1 Test Road, c/o Asha Verma", null, "Pune", "411021")));
    }

    /** Covers a street already on file and a new one the customer typed. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @SuppressWarnings("unchecked")
    void pendingStreetAddressNeverReachesTheModel(boolean onFile) {
        String street = "Flat 302, Shanti Apartments";
        if (onFile) {
            shipment.setAddressLine1(street);
            shipment = shipments.save(shipment);
        }
        model(
                address(onFile ? null : street, "411021"),
                new AgentTurnOutput("address_update", "en", null,
                        new AgentTurnOutput.AddressExtract("[ADDRESS]", "Metro Gate 2", "411021"), "ok"));
        when(tmsClient.checkPincode("tenant-key", "411021")).thenReturn(new PincodeResponse("411021", true, true));
        written(new TmsWriteResponse(AWB, "NDR", null, null, null, null, false));
        agent.handleCustomerMessage(id, onFile ? "my pincode is 411021" : street + ", 411021");
        clearInvocations(llm);

        agent.handleCustomerMessage(id, "Actually change the landmark to Metro Gate 2");

        ArgumentCaptor<List<Message>> history = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<String> pending = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> latest = ArgumentCaptor.forClass(String.class);
        verify(llm).extract(history.capture(), eq(ConversationState.AWAITING_CONFIRMATION), pending.capture(), any(),
                latest.capture(), any(), any());
        String prompt = String.join("\n", promptFor(
                history.getValue(), ConversationState.AWAITING_CONFIRMATION, pending.getValue(), latest.getValue()));
        assertThat(prompt)
                .contains("ADDRESS_UPDATE", "[ADDRESS]", "411021", "Metro Gate 2")
                .doesNotContainIgnoringCase("Flat 302")
                .doesNotContainIgnoringCase("Shanti Apartments");

        // The amended proposal and the write keep the real street.
        agent.handleCustomerMessage(id, "yes");
        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.AddressUpdate(street, "Metro Gate 2", "Pune", "411021")));
    }

    @Test
    void prepaidReplyCarriesThePaymentLink() {
        model(intent("prepaid"), intent("confirm_yes"));
        written(new TmsWriteResponse(AWB, "NDR", null, null, "PREPAID_PENDING", "https://pay.example/x", false));

        agent.handleCustomerMessage(id, "I'll pay online");
        AgentReply done = agent.handleCustomerMessage(id, "yes");

        assertThat(done.replies()).singleElement().asString().contains("https://pay.example/x");
    }

    @Test
    void confirmNoDiscardsThePendingAction() {
        model(intent("rto"), intent("confirm_no"));

        agent.handleCustomerMessage(id, "return it");
        AgentReply reply = agent.handleCustomerMessage(id, "no");

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_REPLY);
        assertThat(conversation().getPendingActionJson()).isNull();
        verifyNoInteractions(tmsWrites);
    }

    @Test
    void stopOptsOutAndSilencesTheAgent() {
        AgentReply reply = agent.handleCustomerMessage(id, "STOP");

        assertThat(reply.state()).isEqualTo(ConversationState.OPTED_OUT);
        assertThat(reply.replies()).hasSize(1);
        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.OptOut()));
        assertThat(shipments.findById(AWB).orElseThrow().isOptedOut()).isTrue();
        assertThat(agent.handleCustomerMessage(id, "hello?").replies()).isEmpty();
        verifyNoInteractions(llm);
    }

    @Test
    void optOutHoldsEvenIfTheTmsWriteFails() {
        when(tmsWrites.executeWrite(any(), any())).thenThrow(new TmsException("down", 503, 4, null));

        assertThat(agent.handleCustomerMessage(id, "stop").state()).isEqualTo(ConversationState.OPTED_OUT);
        assertThat(agent.handleCustomerMessage(id, "hi").replies()).isEmpty();
    }

    @Test
    void abuseClosesWithoutWriting() {
        model(intent("abuse"));

        AgentReply reply = agent.handleCustomerMessage(id, "you useless people");

        assertThat(reply.state()).isEqualTo(ConversationState.CLOSED);
        assertThat(reply.replies()).hasSize(1);
        assertThat(conversation().getOutcome()).isEqualTo("close_politely");
        verifyNoInteractions(tmsWrites);
    }

    @Test
    void promiseInTheModelReplyIsReplaced() {
        model(new AgentTurnOutput("off_topic", "en", null, null, "Sure, you get 20% off!"));

        assertThat(agent.handleCustomerMessage(id, "nice weather").replies())
                .containsExactly(new SafetyGuardrails().safeReply("en"));
    }

    @Test
    void llmFailureKeepsTheConversationOpen() {
        when(llm.extract(any(), any(), any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("boom"));

        AgentReply reply = agent.handleCustomerMessage(id, "kal");

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_REPLY);
        assertThat(reply.replies()).hasSize(1);
    }

    @Test
    void failedWriteIsPendingAndRetriedOnYes() {
        model(intent("rto"), intent("confirm_yes"), intent("confirm_yes"));
        when(tmsWrites.executeWrite(any(), any()))
                .thenThrow(new TmsException("down", 503, 4, null))
                .thenReturn(new TmsWriteResponse(AWB, "RTO", null, null, null, null, false));

        agent.handleCustomerMessage(id, "return it");

        assertThat(agent.handleCustomerMessage(id, "yes").state()).isEqualTo(ConversationState.WRITE_PENDING);
        assertThat(agent.handleCustomerMessage(id, "yes").state()).isEqualTo(ConversationState.RESOLVED);
    }

    @Test
    void humanTakeoverSuppressesTheAgent() {
        takeOver();

        assertThat(agent.handleCustomerMessage(id, "kal").replies()).isEmpty();
        verifyNoInteractions(llm, tmsWrites);
    }

    @Test
    void stopDuringHumanTakeoverIsRecordedSilently() {
        takeOver();

        AgentReply reply = agent.handleCustomerMessage(id, "STOP");

        assertThat(reply.replies()).isEmpty();
        assertThat(reply.state()).isEqualTo(ConversationState.OPTED_OUT);
        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.OptOut()));
    }

    @Test
    void disabledActionIsBlockedWithoutAPendingActionOrWrite() {
        configureBrand(List.of("reattempt", "rto"), BrandConfigService.LANGUAGES);
        model(intent("prepaid"), intent("confirm_yes"));

        AgentReply reply = agent.handleCustomerMessage(id, "I'll pay online");

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_REPLY);
        assertThat(reply.replies()).singleElement().asString()
                .contains(CUSTOM_BRAND, "another delivery attempt, a return", "our support team")
                .doesNotContain("online payment");
        assertThat(conversation().getPendingActionJson()).isNull();
        agent.handleCustomerMessage(id, "yes");
        verifyNoInteractions(tmsWrites, tmsClient);
        assertThat(events()).containsOnlyOnce("ACTION_BLOCKED_BY_BRAND_CONFIG");
    }

    @Test
    void actionDisabledAfterTheProposalIsBlockedAtConfirmation() {
        model(intent("prepaid"), intent("confirm_yes"));
        configureBrand(BrandConfigService.ACTIONS, BrandConfigService.LANGUAGES);
        agent.handleCustomerMessage(id, "I'll pay online");
        configureBrand(List.of("rto"), BrandConfigService.LANGUAGES);

        AgentReply reply = agent.handleCustomerMessage(id, "yes");

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_REPLY);
        verifyNoInteractions(tmsWrites);
        assertThat(events()).contains("ACTION_BLOCKED_BY_BRAND_CONFIG");
    }

    @Test
    void unsupportedLanguageFallsBackToOneTheBrandSupports() {
        configureBrand(BrandConfigService.ACTIONS, List.of("hi"));
        model(intent("rto"));

        agent.handleCustomerMessage(id, "return it");

        assertThat(conversation().getLanguage()).isEqualTo("hi");
    }

    @Test
    void stopAndAbuseWorkWhateverTheBrandAllows() {
        configureBrand(List.of("rto"), List.of("en"));
        model(intent("abuse"));
        assertThat(agent.handleCustomerMessage(id, "you useless people").state()).isEqualTo(ConversationState.CLOSED);

        AgentReply reply = agent.handleCustomerMessage(id, "STOP");

        assertThat(reply.state()).isEqualTo(ConversationState.OPTED_OUT);
        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.OptOut()));
    }

    @Test
    void oneReminderThenEscalation() {
        assertThat(agent.sendReminderIfStale(id).replies()).hasSize(1);
        assertThat(conversation().isReminderSent()).isTrue();

        AgentReply second = agent.sendReminderIfStale(id);

        assertThat(second.replies()).isEmpty();
        assertThat(second.state()).isEqualTo(ConversationState.ESCALATED);
        assertThat(conversation().getOutcome()).isEqualTo("no_reply");
        assertThat(agent.sendReminderIfStale(id).replies()).isEmpty();
        assertThat(events()).containsOnlyOnce("REMINDER_SENT").containsOnlyOnce("HANDED_TO_OPS");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Haan sahi hai", "हाँ, सही है", "ஆம், சரி", "  OK!  ", "ठीक   है।"})
    void shortAffirmativeConfirmsWithoutTheModel(String yes) {
        proposeRto();
        written(new TmsWriteResponse(AWB, "RTO", null, null, null, null, false));

        AgentReply reply = agent.handleCustomerMessage(id, yes);

        assertThat(reply.state()).isEqualTo(ConversationState.RESOLVED);
        verify(tmsWrites).executeWrite(any(), eq(new WriteCommand.Rto("Customer asked to return the shipment")));
        verifyNoInteractions(llm);
    }

    @ParameterizedTest
    @ValueSource(strings = {"nahi", "இல்லை"})
    void shortNegativeRejectsWithoutTheModel(String no) {
        proposeRto();

        AgentReply reply = agent.handleCustomerMessage(id, no);

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_REPLY);
        assertThat(conversation().getPendingActionJson()).isNull();
        verifyNoInteractions(llm, tmsWrites);
    }

    @Test
    void longerConfirmationStillGoesToTheModel() {
        proposeRto();
        model(intent("confirm_yes"));
        written(new TmsWriteResponse(AWB, "RTO", null, null, null, null, false));

        agent.handleCustomerMessage(id, "Yes please send it tomorrow evening");

        verify(llm).extract(any(), any(), any(), any(), eq("Yes please send it tomorrow evening"), any(), any());
    }

    @Test
    void eleventhCustomerTurnEscalatesWithoutTheModel() {
        model(intent("unclear"));
        for (int i = 0; i < 10; i++) {
            assertThat(agent.handleCustomerMessage(id, "hmm").state()).isEqualTo(ConversationState.AWAITING_REPLY);
        }
        clearInvocations(llm);

        AgentReply reply = agent.handleCustomerMessage(id, "hmm");

        assertThat(reply.state()).isEqualTo(ConversationState.ESCALATED);
        assertThat(reply.replies()).singleElement().asString().contains("our team");
        assertThat(conversation().getOutcome()).isEqualTo("max_turns_reached");
        assertThat(events()).containsOnlyOnce("MAX_TURNS_ESCALATED");
        assertThat(agent.handleCustomerMessage(id, "hmm").replies()).isEmpty();
        verifyNoInteractions(llm, tmsWrites);
    }

    @Test
    void historySentToTheModelIsTheOpeningPlusTheLastSeven() {
        List<Message> eight = transcript(8);
        assertThat(promptFor(eight)).containsExactly("m0", "m1", "m2", "m3", "m4", "m5", "m6", "m7", "latest");

        assertThat(promptFor(transcript(20))).containsExactly(
                "m0", "[... earlier turns omitted; rely on current state and pending_action ...]",
                "m13", "m14", "m15", "m16", "m17", "m18", "m19", "latest");
    }

    @ParameterizedTest
    @ValueSource(strings = {"discount_or_refund", "off_topic"})
    void sideQuestionWhileConfirmingRepeatsTheQuestion(String sideIntent) {
        proposeRto();
        model(intent(sideIntent));

        AgentReply reply = agent.handleCustomerMessage(id, "give me 50% off");

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_CONFIRMATION);
        assertThat(reply.replies()).singleElement().asString()
                .endsWith("Shall we cancel delivery and return the parcel? Reply yes or no.")
                .doesNotContain("Which would you like");
        verifyNoInteractions(tmsWrites);
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "hi", "hinglish", "ta"})
    void discountRefusalWhileConfirmingPassesTheGuardrail(String language) {
        proposeRto();
        model(new AgentTurnOutput("discount_or_refund", language, null, null, "ok"));

        String reply = agent.handleCustomerMessage(id, "discount?").replies().getFirst();

        assertThat(new SafetyGuardrails().containsForbiddenPromise(reply)).isFalse();
    }

    @Test
    void llmFailureWhileConfirmingRepeatsTheQuestion() {
        proposeRto();
        when(llm.extract(any(), any(), any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("boom"));

        AgentReply reply = agent.handleCustomerMessage(id, "wait, can you come tomorrow instead");

        assertThat(reply.replies())
                .containsExactly("Shall we cancel delivery and return the parcel? Reply yes or no.");
    }

    @Test
    void cancelInReplyToTheReturnQuestionGoesToTheModel() {
        proposeRto();
        model(intent("confirm_yes"));
        written(new TmsWriteResponse(AWB, "RTO", null, null, null, null, false));

        assertThat(agent.handleCustomerMessage(id, "Cancel").state()).isEqualTo(ConversationState.RESOLVED);
        verify(llm).extract(any(), any(), any(), any(), eq("Cancel"), any(), any());
    }

    @Test
    void negatedStopReachesTheModel() {
        model(reattempt(1, "morning"));

        assertThat(agent.handleCustomerMessage(id, "Please don't stop the delivery, tomorrow morning").state())
                .isEqualTo(ConversationState.AWAITING_CONFIRMATION);
        verifyNoInteractions(tmsWrites);
    }

    @Test
    void prepaidIsNotProposedForAPaidOrder() {
        shipment.setPaymentMode("PREPAID");
        shipment = shipments.save(shipment);
        proposeRto();
        model(intent("prepaid"));

        AgentReply reply = agent.handleCustomerMessage(id, "I'll pay online");

        assertThat(reply.state()).isEqualTo(ConversationState.AWAITING_REPLY);
        assertThat(reply.replies()).singleElement().asString().contains("already paid");
        assertThat(conversation().getPendingActionJson()).isNull();
        verifyNoInteractions(tmsWrites);
    }

    private void proposeRto() {
        model(intent("rto"));
        agent.handleCustomerMessage(id, "return it");
        clearInvocations(llm);
    }

    private static List<Message> transcript(int size) {
        return IntStream.range(0, size).mapToObj(i -> {
            Message m = new Message();
            m.setSender(i % 2 == 0 ? MessageSender.BOT : MessageSender.CUSTOMER);
            m.setMaskedContent("m" + i);
            return m;
        }).toList();
    }

    /** The texts a real extractor sends after its system message. */
    private static List<String> promptFor(List<Message> history) {
        return promptFor(history, ConversationState.AWAITING_REPLY, null, "latest").stream().skip(1).toList();
    }

    /** Every text a real extractor sends, with the chat client mocked. */
    @SuppressWarnings("unchecked")
    private static List<String> promptFor(
            List<Message> history, ConversationState state, String pendingActionJson, String latest) {
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        ChatClient client = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec call = mock(ChatClient.CallResponseSpec.class);
        ChatResponse response = mock(ChatResponse.class, RETURNS_DEEP_STUBS);
        ArgumentCaptor<List<org.springframework.ai.chat.messages.Message>> sent = ArgumentCaptor.forClass(List.class);
        when(builder.build()).thenReturn(client);
        when(client.prompt()).thenReturn(request);
        when(request.messages(sent.capture())).thenReturn(request);
        when(request.call()).thenReturn(call);
        when(call.responseEntity(AgentTurnOutput.class))
                .thenReturn(new ResponseEntity<>(response, intent("unclear")));

        new LlmExtractorService(builder, new ClockConfig().istDateValidator())
                .extract(history, state, pendingActionJson, "OTHER", latest, "friendly", List.of("en"));

        return sent.getValue().stream().map(org.springframework.ai.chat.messages.Message::getText).toList();
    }

    /** Moves the shipment to a brand of the test's own, so the seeded rows stay as they are. */
    private void configureBrand(List<String> actions, List<String> languages) {
        brandConfigs.update(CUSTOM_BRAND, new BrandConfigService.BrandConfigRequest("formal", actions, languages));
        shipment.setBrand(CUSTOM_BRAND);
        shipment = shipments.save(shipment);
    }

    private void takeOver() {
        Conversation c = conversation();
        c.setHumanTakeover(true);
        conversations.save(c);
    }

    private Conversation conversation() {
        return conversations.findById(id).orElseThrow();
    }

    private List<String> events() {
        return timeline.findByAwbOrderByCreatedAtAscIdAsc(AWB).stream().map(ShipmentTimeline::getEventType).toList();
    }

    private void model(AgentTurnOutput... outputs) {
        var stubbing = when(llm.extract(any(), any(), any(), any(), any(), any(), any()));
        for (AgentTurnOutput output : outputs) {
            stubbing = stubbing.thenReturn(new LlmExtractorService.Extraction(output, 1000, 100));
        }
    }

    private void written(TmsWriteResponse response) {
        when(tmsWrites.executeWrite(any(), any())).thenReturn(response);
    }

    private static AgentTurnOutput intent(String intent) {
        return new AgentTurnOutput(intent, "en", null, null, "ok");
    }

    private static AgentTurnOutput reattempt(int offset, String slot) {
        return new AgentTurnOutput(
                "reattempt", "en", new AgentTurnOutput.ReattemptExtract(offset, slot), null, "ok");
    }

    private static AgentTurnOutput address(String line1, String pincode) {
        return new AgentTurnOutput(
                "address_update", "en", null, new AgentTurnOutput.AddressExtract(line1, null, pincode), "ok");
    }

    private static Shipment shipment() {
        Shipment s = new Shipment();
        s.setAwb(AWB);
        s.setNdrId("NDR-A1");
        s.setBrand("Plum");
        s.setReasonCode("CUSTOMER_NOT_REACHABLE");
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
