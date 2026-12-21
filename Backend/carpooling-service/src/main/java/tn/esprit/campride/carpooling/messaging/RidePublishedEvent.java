package tn.esprit.campride.carpooling.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/** Provisional contract (routing key {@code ride.published}); outingId is optional and omitted when absent. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RidePublishedEvent(UUID eventId, Instant occurredAt, UUID tripId, UUID outingId, UUID driverId) {
}
