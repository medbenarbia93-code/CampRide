package tn.esprit.campride.carpooling.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;
import java.util.UUID;

/** Processed-event ledger; the unique event_id makes consumption idempotent per delivery. */
@Entity
@Table(name = "evenement_traite",
        uniqueConstraints = @UniqueConstraint(name = "uk_evenement_traite_event", columnNames = "event_id"))
public class EvenementTraite {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @NotNull
    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @NotNull
    @Column(nullable = false, length = 50)
    private String type;

    @NotNull
    @Column(nullable = false)
    private UUID reservationId;

    @NotNull
    @Column(nullable = false)
    private LocalDateTime traiteAt;

    public UUID getId() { return id; }
    public UUID getEventId() { return eventId; }
    public void setEventId(UUID eventId) { this.eventId = eventId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public UUID getReservationId() { return reservationId; }
    public void setReservationId(UUID reservationId) { this.reservationId = reservationId; }
    public LocalDateTime getTraiteAt() { return traiteAt; }
    public void setTraiteAt(LocalDateTime traiteAt) { this.traiteAt = traiteAt; }
}
