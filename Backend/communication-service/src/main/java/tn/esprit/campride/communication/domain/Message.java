package tn.esprit.campride.communication.domain;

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
@Table(name = "chat_message",
        indexes = @Index(name = "idx_message_conv_date", columnList = "conversation_id,created_at"))
@Getter
@Setter
@NoArgsConstructor
public class Message {

    @Id
    private UUID id = UUID.randomUUID();

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    @Column(name = "sender_id", nullable = false)
    private UUID senderId;

    @Column(nullable = false, length = 2000)
    private String contenu;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public Message(UUID conversationId, UUID senderId, String contenu) {
        this.conversationId = conversationId;
        this.senderId = senderId;
        this.contenu = contenu;
    }
}
