package com.dellivery.ndr.repository;

import com.dellivery.ndr.domain.Conversation;
import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ConversationRepository extends JpaRepository<Conversation, String> {

    List<Conversation> findByAwb(String awb);

    /** Unanswered since {@code cutoff}, not taken over by ops, and not opted out. */
    @Query("select c.id from Conversation c, Shipment s where s.awb = c.awb"
            + " and c.state = com.dellivery.ndr.domain.ConversationState.AWAITING_REPLY"
            + " and c.updatedAt < :cutoff and c.humanTakeover = false and s.optedOut = false")
    List<String> findStaleIds(Instant cutoff);
}
