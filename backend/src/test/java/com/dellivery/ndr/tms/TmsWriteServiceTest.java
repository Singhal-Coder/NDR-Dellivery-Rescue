package com.dellivery.ndr.tms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.domain.ShipmentTimeline;
import com.dellivery.ndr.domain.TmsWriteJob;
import com.dellivery.ndr.domain.WriteJobStatus;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.repository.ShipmentTimelineRepository;
import com.dellivery.ndr.repository.TmsWriteJobRepository;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

/** Not transactional, so that the service commits for real, as it does in production. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({TmsWriteService.class, TmsWriteServiceTest.ClientConfig.class})
class TmsWriteServiceTest {

    private static final String AWB = "AWBW001";
    private static final String URL = "http://tms.test/v1/shipments/" + AWB + "/payment-mode";
    private static final String LINK = "https://pay.example/" + AWB;

    @TestConfiguration
    static class ClientConfig {
        @Bean
        RestClient.Builder tmsBuilder() {
            return RestClient.builder().baseUrl("http://tms.test");
        }

        @Bean
        MockRestServiceServer tmsServer(RestClient.Builder tmsBuilder) {
            return MockRestServiceServer.bindTo(tmsBuilder).build();
        }

        @Bean
        TmsClient tmsClient(RestClient.Builder tmsBuilder, MockRestServiceServer tmsServer) {
            return new TmsClient(
                    tmsBuilder.build(), new PerKeyRateLimiter(Clock.systemUTC(), d -> {}), d -> {});
        }
    }

    @Autowired TmsWriteService service;
    @Autowired MockRestServiceServer server;
    @Autowired ShipmentRepository shipments;
    @Autowired ConversationRepository conversations;
    @Autowired TmsWriteJobRepository jobs;
    @Autowired ShipmentTimelineRepository timeline;

    private Conversation conversation;

    @BeforeEach
    void setUp() {
        server.reset();
        shipments.save(shipment());
        Conversation c = new Conversation();
        c.setId(UUID.randomUUID().toString());
        c.setAwb(AWB);
        c.setTmsApiKey("tenant-key");
        c.setState(ConversationState.WRITE_PENDING);
        conversation = conversations.save(c);
    }

    @AfterEach
    void cleanUp() {
        timeline.deleteAll();
        jobs.deleteAll();
        conversations.deleteAll();
        shipments.deleteAll();
    }

    @Test
    void lostResponseIsReplayedAndThenServedFromTheDatabase() {
        String key = TmsWriteService.idempotencyKey(conversation.getId(), new WriteCommand.PrepaidConversion());
        List<WriteJobStatus> statusDuringCall = new ArrayList<>();
        ResponseCreator timeout = request -> {
            statusDuringCall.add(jobs.findByIdempotencyKey(key).orElseThrow().getStatus());
            return withException(new SocketTimeoutException("Read timed out")).createResponse(request);
        };
        server.expect(once(), requestTo(URL)).andExpect(header("Idempotency-Key", key)).andRespond(timeout);
        server.expect(once(), requestTo(URL))
                .andExpect(header("Idempotency-Key", key))
                .andRespond(withSuccess(body(), MediaType.APPLICATION_JSON).header("idempotent-replay", "true"));

        TmsWriteResponse first = service.executeWrite(conversation, new WriteCommand.PrepaidConversion());
        TmsWriteResponse second = service.executeWrite(conversation, new WriteCommand.PrepaidConversion());

        server.verify(); // exactly two HTTP calls, both from the first executeWrite
        assertThat(statusDuringCall).containsExactly(WriteJobStatus.IN_PROGRESS);
        assertThat(first.payment_link()).isEqualTo(LINK);
        assertThat(second).isEqualTo(first);
        TmsWriteJob job = jobs.findByIdempotencyKey(key).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(WriteJobStatus.SUCCEEDED);
        assertThat(job.getAttempts()).isEqualTo(2);
        assertThat(timeline.findByAwbOrderByCreatedAtAscIdAsc(AWB))
                .extracting(ShipmentTimeline::getEventType)
                .containsExactly("TMS_WRITE_OK");
    }

    @Test
    void failedWriteIsRecordedAndRetriedWithTheSameKey() {
        WriteCommand command = new WriteCommand.PrepaidConversion();
        String key = TmsWriteService.idempotencyKey(conversation.getId(), command);
        server.expect(times(4), requestTo(URL))
                .andExpect(header("Idempotency-Key", key))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(once(), requestTo(URL))
                .andExpect(header("Idempotency-Key", key))
                .andRespond(withSuccess(body(), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.executeWrite(conversation, command)).isInstanceOf(TmsException.class);
        TmsWriteJob failed = jobs.findByIdempotencyKey(key).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(WriteJobStatus.FAILED);
        assertThat(failed.getAttempts()).isEqualTo(4);
        assertThat(failed.getLastError()).isNotBlank().doesNotContain("tenant-key");

        service.executeWrite(conversation, command);

        server.verify();
        TmsWriteJob succeeded = jobs.findByIdempotencyKey(key).orElseThrow();
        assertThat(succeeded.getStatus()).isEqualTo(WriteJobStatus.SUCCEEDED);
        assertThat(succeeded.getAttempts()).isEqualTo(5);
        assertThat(succeeded.getLastError()).isNull();
        assertThat(timeline.findByAwbOrderByCreatedAtAscIdAsc(AWB))
                .extracting(ShipmentTimeline::getEventType)
                .containsExactly("TMS_WRITE_FAILED", "TMS_WRITE_OK");
    }

    @Test
    void keyDependsOnBusinessFieldsNotFreeTextOrFormatting() {
        LocalDate date = LocalDate.of(2026, 12, 26);
        String key = TmsWriteService.idempotencyKey("c1", new WriteCommand.Reattempt(date, "morning", "a"));

        assertThat(key).hasSize(64)
                .isEqualTo(TmsWriteService.idempotencyKey("c1", new WriteCommand.Reattempt(date, "Morning ", "b")))
                .isNotEqualTo(TmsWriteService.idempotencyKey("c1", new WriteCommand.Reattempt(date, "evening", "a")))
                .isNotEqualTo(TmsWriteService.idempotencyKey("c2", new WriteCommand.Reattempt(date, "morning", "a")));
    }

    private static String body() {
        return "{\"awb\":\"%s\",\"status\":\"NDR\",\"payment_mode\":\"PREPAID_PENDING\",\"payment_link\":\"%s\",\"opted_out\":false}"
                .formatted(AWB, LINK);
    }

    private static Shipment shipment() {
        Shipment s = new Shipment();
        s.setAwb(AWB);
        s.setNdrId("NDR-W1");
        s.setBrand("Plum");
        s.setReasonCode("COD_NOT_READY");
        s.setAttemptNo(1);
        s.setAttemptedAt(Instant.parse("2026-12-24T09:30:00Z"));
        s.setPaymentMode("COD");
        s.setCustomerName("Test Customer");
        s.setCustomerPhone("9000000000");
        s.setAddressLine1("1 Test Road");
        s.setAddressCity("Mumbai");
        s.setAddressPincode("400021");
        s.setTmsStatus("NDR");
        return s;
    }
}
