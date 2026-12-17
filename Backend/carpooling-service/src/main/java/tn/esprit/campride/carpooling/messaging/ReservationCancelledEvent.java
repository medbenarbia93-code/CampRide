package tn.esprit.campride.carpooling.messaging;

import java.time.Instant;
import java.util.UUID;

/** Provisional contract (routing key {@code reservation.cancelled}); to be confirmed with Booking Service. */
public record ReservationCancelledEvent(UUID eventId, Instant occurredAt, UUID reservationId, UUID tripId,
                                        int nombrePlaces, String motif) {
}
