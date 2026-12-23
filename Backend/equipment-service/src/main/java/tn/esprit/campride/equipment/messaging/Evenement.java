package tn.esprit.campride.equipment.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Event envelope of contracts/CONTRACTS.md for contribution.updated. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Evenement(UUID eventId, String eventType, Instant occurredAt, UUID userId, List<UUID> recipients,
                        UUID outingId, UUID contributionId, UUID needId, Map<String, Object> data) {
}
