package tn.esprit.campride.camping.messaging;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Event envelope of contracts/CONTRACTS.md for the outing.* and participant.* routing keys. */
public record Evenement(UUID eventId, String eventType, Instant occurredAt, UUID userId, List<UUID> recipients,
                        UUID outingId, UUID organizerId, Map<String, Object> data) {
}
