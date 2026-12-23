package tn.esprit.campride.equipment.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;
import java.util.UUID;

/** The fields of the Camping events this service uses. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EvenementCamping(UUID eventId, UUID userId, UUID outingId, UUID organizerId, Map<String, Object> data) {
}
