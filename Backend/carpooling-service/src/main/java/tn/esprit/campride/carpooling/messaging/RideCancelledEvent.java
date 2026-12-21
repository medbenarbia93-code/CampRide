package tn.esprit.campride.carpooling.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/** Provisional contract (routing key {@code ride.cancelled}); outingId is optional and omitted when absent. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RideCancelledEvent(UUID eventId, Instant occurredAt, UUID tripId, UUID outingId, UUID driverId) {
}
