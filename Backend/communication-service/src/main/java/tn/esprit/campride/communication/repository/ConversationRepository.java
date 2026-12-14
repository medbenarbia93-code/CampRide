package tn.esprit.campride.communication.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tn.esprit.campride.communication.domain.Conversation;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConversationRepository extends JpaRepository<Conversation, UUID> {

    Optional<Conversation> findBySortieId(UUID sortieId);

    @Query("select c from Conversation c where c.id in "
            + "(select m.conversationId from ConversationMember m where m.userId = :userId) "
            + "order by c.createdAt desc")
    List<Conversation> findForUser(@Param("userId") UUID userId);
}
