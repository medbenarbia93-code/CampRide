package tn.esprit.campride.communication.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/** Membre d'une conversation. userId = UUID utilisateur (pas de clé étrangère entre services). */
@Entity
@Table(name = "conversation_participant")
@IdClass(ConversationMember.Cle.class)
@Getter
@Setter
@NoArgsConstructor
public class ConversationMember {

    /** Clé composite (conversation, utilisateur) de la table partagée. */
    public record Cle(UUID conversationId, UUID userId) implements Serializable {
    }

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "conversation_id", nullable = false, length = 36)
    private UUID conversationId;

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "utilisateur_id", nullable = false, length = 36)
    private UUID userId;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt = Instant.now();

    public ConversationMember(UUID conversationId, UUID userId) {
        this.conversationId = conversationId;
        this.userId = userId;
    }
}
