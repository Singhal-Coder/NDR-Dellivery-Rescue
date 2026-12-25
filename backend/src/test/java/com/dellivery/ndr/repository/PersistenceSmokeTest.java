package com.dellivery.ndr.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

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
import org.flywaydb.core.Flyway;
import org.json.JSONException;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

/** Context startup also proves that Hibernate's {@code ddl-auto: validate} accepts the Flyway schema. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class PersistenceSmokeTest {

    private static final String AWB = "AWB0001";

    @Autowired Flyway flyway;
    @Autowired TestEntityManager entityManager;
    @Autowired ShipmentRepository shipments;
    @Autowired ConversationRepository conversations;
    @Autowired MessageRepository messages;
    @Autowired TmsWriteJobRepository writeJobs;
    @Autowired ShipmentTimelineRepository timeline;

    @Test
    void flywayAppliesAllMigrations() {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("2");
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Test
    void fullAggregateRoundTrips() {
        Shipment shipment = shipments.save(shipment());
        Conversation conversation = conversations.save(conversation());

        Message message = new Message();
        message.setConversationId(conversation.getId());
        message.setSender(MessageSender.CUSTOMER);
        message.setContent("हाँ, परसों शाम में आ जाइए");
        message.setMaskedContent("हाँ, परसों शाम में आ जाइए");
        messages.save(message);

        TmsWriteJob job = writeJobs.save(writeJob(conversation.getId(), "key-1"));

        ShipmentTimeline event = new ShipmentTimeline();
        event.setAwb(AWB);
        event.setConversationId(conversation.getId());
        event.setEventType("WRITE_QUEUED");
        event.setActor(TimelineActor.SYSTEM);
        event.setDetailJson("{\"jobId\":" + job.getId() + "}");
        timeline.save(event);

        // Force real SQL so the assertions read from the database, not the persistence context.
        entityManager.flush();
        entityManager.clear();

        Shipment savedShipment = shipments.findById(AWB).orElseThrow();
        assertSameJson(savedShipment.getItemsJson(), shipment.getItemsJson());
        assertThat(savedShipment.getCodAmount()).isEqualByComparingTo("499.00");
        assertThat(savedShipment.getAttemptedAt()).isEqualTo(shipment.getAttemptedAt());
        assertThat(savedShipment.getPreferredLanguage()).isNull();
        assertThat(savedShipment.getCreatedAt()).isNotNull();
        assertThat(savedShipment.getUpdatedAt()).isNotNull();

        assertThat(conversations.findByAwb(AWB)).singleElement().satisfies(c -> {
            assertThat(c.getState()).isEqualTo(ConversationState.AWAITING_CONFIRMATION);
            assertSameJson(c.getPendingActionJson(), "{\"action\":\"reattempt\",\"day_offset\":2}");
            assertThat(c.getEstimatedCostInr()).isEqualByComparingTo(BigDecimal.ZERO);
            assertThat(c.getResolvedAt()).isNull();
        });
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(conversation.getId()))
                .singleElement()
                .satisfies(m -> assertThat(m.getContent()).isEqualTo("हाँ, परसों शाम में आ जाइए"));
        assertThat(writeJobs.findByIdempotencyKey("key-1")).hasValueSatisfying(j -> {
            assertThat(j.getActionType()).isEqualTo(WriteActionType.REATTEMPT);
            assertThat(j.getStatus()).isEqualTo(WriteJobStatus.PENDING);
            assertSameJson(j.getPayloadJson(), "{\"slot\":\"evening\"}");
            assertThat(j.getResponseJson()).isNull();
        });
        assertThat(timeline.findByAwbOrderByCreatedAtAscIdAsc(AWB))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.getActor()).isEqualTo(TimelineActor.SYSTEM);
                    assertSameJson(e.getDetailJson(), "{\"jobId\":" + job.getId() + "}");
                });
    }

    @Test
    void duplicateIdempotencyKeyIsRejected() {
        shipments.save(shipment());
        Conversation conversation = conversations.save(conversation());
        writeJobs.saveAndFlush(writeJob(conversation.getId(), "same-key"));

        assertThatThrownBy(() -> writeJobs.saveAndFlush(writeJob(conversation.getId(), "same-key")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** MySQL reorders keys and re-spaces JSON columns, so compare the values rather than the text. */
    private static void assertSameJson(String actual, String expected) {
        try {
            JSONAssert.assertEquals(expected, actual, JSONCompareMode.STRICT);
        } catch (JSONException e) {
            throw new AssertionError("Not valid JSON: " + actual, e);
        }
    }

    private static Shipment shipment() {
        Shipment s = new Shipment();
        s.setAwb(AWB);
        s.setNdrId("NDR-1");
        s.setBrand("Plum");
        s.setReasonCode("CUSTOMER_NOT_REACHABLE");
        s.setAttemptNo(1);
        s.setAttemptedAt(Instant.parse("2026-12-24T09:30:00Z"));
        s.setPaymentMode("COD");
        s.setCodAmount(new BigDecimal("499.00"));
        s.setCustomerName("Test Customer");
        s.setCustomerPhone("9000000000");
        s.setAddressLine1("Flat 302, Shanti Apartments");
        s.setAddressCity("Mumbai");
        s.setAddressPincode("400021");
        s.setItemsJson("[{\"sku\":\"SKU-1\",\"qty\":1}]");
        s.setTmsStatus("NDR");
        return s;
    }

    private static Conversation conversation() {
        Conversation c = new Conversation();
        c.setId(UUID.randomUUID().toString());
        c.setAwb(AWB);
        c.setTmsApiKey("test-key");
        c.setState(ConversationState.AWAITING_CONFIRMATION);
        c.setPendingActionJson("{\"action\":\"reattempt\",\"day_offset\":2}");
        return c;
    }

    private static TmsWriteJob writeJob(String conversationId, String idempotencyKey) {
        TmsWriteJob job = new TmsWriteJob();
        job.setConversationId(conversationId);
        job.setAwb(AWB);
        job.setActionType(WriteActionType.REATTEMPT);
        job.setIdempotencyKey(idempotencyKey);
        job.setPayloadJson("{\"slot\":\"evening\"}");
        job.setStatus(WriteJobStatus.PENDING);
        return job;
    }
}
