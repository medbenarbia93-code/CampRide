package tn.esprit.campride.communication.domain;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "message",
        indexes = @Index(name = "idx_message_conv_date", columnList = "conversation_id,created_at"))
@Getter
@Setter
@NoArgsConstructor
public class Message {

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id = UUID.randomUUID();

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "conversation_id", nullable = false, length = 36)
    private UUID conversationId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "expediteur_id", nullable = false, length = 36)
    private UUID senderId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String contenu;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public Message(UUID conversationId, UUID senderId, String contenu) {
        this.conversationId = conversationId;
        this.senderId = senderId;
        this.contenu = contenu;
    }
}
