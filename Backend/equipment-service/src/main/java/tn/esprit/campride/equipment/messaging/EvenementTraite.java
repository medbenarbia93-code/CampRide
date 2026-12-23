package tn.esprit.campride.equipment.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.UUID;

/** Deduplication of consumed events. */
@Entity
@Table(name = "processed_event")
public class EvenementTraite {

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "event_id", length = 36)
    private UUID eventId;

    @Column(nullable = false)
    private LocalDateTime processedAt;

    protected EvenementTraite() {
    }

    EvenementTraite(UUID eventId, LocalDateTime processedAt) {
        this.eventId = eventId;
        this.processedAt = processedAt;
    }
}
