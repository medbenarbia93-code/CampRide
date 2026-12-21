package tn.esprit.campride.carpooling.messaging;

import java.time.Instant;
import java.util.UUID;

/** Provisional contract (routing key {@code reservation.confirmed}); to be confirmed with Booking Service. */
public record ReservationConfirmedEvent(UUID eventId, Instant occurredAt, UUID reservationId, UUID tripId) {
}
