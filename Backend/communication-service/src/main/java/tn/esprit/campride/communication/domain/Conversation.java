package tn.esprit.campride.communication.domain;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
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

/** Conversation de groupe : une seule par sortie camping (sortieId = UUID du Camping Service). */
@Entity
@Table(name = "conversation",
        uniqueConstraints = @UniqueConstraint(name = "uk_conversation_sortie", columnNames = "sortie_id"))
@Getter
@Setter
@NoArgsConstructor
public class Conversation {

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id = UUID.randomUUID();

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "sortie_id", nullable = false, length = 36)
    private UUID sortieId;

    @Column(nullable = false, length = 150)
    private String titre;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public Conversation(UUID sortieId, String titre) {
        this.sortieId = sortieId;
        this.titre = titre;
    }
}
