package com.dellivery.ndr.repository;

import com.dellivery.ndr.domain.Conversation;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConversationRepository extends JpaRepository<Conversation, String> {

    List<Conversation> findByAwb(String awb);
}
