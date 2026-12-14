package tn.esprit.campride.communication.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** Membre d'une conversation. userId = UUID utilisateur (pas de clé étrangère entre services). */
@Entity
@Table(name = "conversation_member",
        uniqueConstraints = @UniqueConstraint(name = "uk_member", columnNames = {"conversation_id", "user_id"}))
@Getter
@Setter
@NoArgsConstructor
public class ConversationMember {

    @Id
    private UUID id = UUID.randomUUID();

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt = Instant.now();

    public ConversationMember(UUID conversationId, UUID userId) {
        this.conversationId = conversationId;
        this.userId = userId;
    }
}
