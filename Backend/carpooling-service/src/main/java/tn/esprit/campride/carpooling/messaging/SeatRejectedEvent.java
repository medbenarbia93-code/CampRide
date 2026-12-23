package tn.esprit.campride.carpooling.messaging;

import java.time.Instant;
import java.util.UUID;

/**
 * Routing key {@code seat.rejected}: a confirmed reservation whose hold had already expired or been released. Booking
 * answers by cancelling the reservation, which triggers the refund of the payment.
 */
public record SeatRejectedEvent(UUID eventId, String eventType, Instant occurredAt, UUID reservationId, UUID tripId) {
}
