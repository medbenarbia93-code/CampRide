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
@Table(name = "notification",
        indexes = @Index(name = "idx_notif_user_date", columnList = "user_id,created_at"))
@Getter
@Setter
@NoArgsConstructor
public class Notification {

    @Id
    private UUID id = UUID.randomUUID();

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    /** Type de l'événement source, ex. PaymentSucceeded. */
    @Column(nullable = false, length = 60)
    private String type;

    @Column(nullable = false, length = 150)
    private String titre;

    @Column(nullable = false, length = 500)
    private String contenu;

    @Column(nullable = false)
    private boolean lue = false;

    @Column(name = "sortie_id")
    private UUID sortieId;

    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
