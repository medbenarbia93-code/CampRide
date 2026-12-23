package tn.esprit.campride.equipment.client;

import java.util.UUID;

/** Camping's answer about one user of one outing. */
public record Membre(UUID outingId, UUID userId, UUID organizerId, boolean confirmed, boolean active) {
}
