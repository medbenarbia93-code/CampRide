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
@Table(name = "notification",
        indexes = @Index(name = "idx_notif_user_date", columnList = "destinataire_id,created_at"))
@Getter
@Setter
@NoArgsConstructor
public class Notification {

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id = UUID.randomUUID();

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "destinataire_id", nullable = false, length = 36)
    private UUID userId;

    /** Type de l'événement source, ex. PaymentSucceeded. */
    @Column(nullable = false, length = 60)
    private String type;

    @Column(nullable = false, length = 150)
    private String titre;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String contenu;

    @Column(nullable = false)
    private boolean lue = false;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "sortie_id", length = 36)
    private UUID sortieId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "event_id", length = 36)
    private UUID eventId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
