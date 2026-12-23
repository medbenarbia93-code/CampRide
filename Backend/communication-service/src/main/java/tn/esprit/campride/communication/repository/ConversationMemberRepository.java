package tn.esprit.campride.communication.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import tn.esprit.campride.communication.domain.ConversationMember;

import java.util.List;
import java.util.UUID;

public interface ConversationMemberRepository extends JpaRepository<ConversationMember, ConversationMember.Cle> {

    boolean existsByConversationIdAndUserId(UUID conversationId, UUID userId);

    List<ConversationMember> findByConversationId(UUID conversationId);

    long deleteByConversationIdAndUserId(UUID conversationId, UUID userId);
}
