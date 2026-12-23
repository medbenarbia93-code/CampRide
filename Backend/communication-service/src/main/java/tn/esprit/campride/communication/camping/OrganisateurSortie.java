package tn.esprit.campride.communication.camping;

import java.util.UUID;

public record OrganisateurSortie(UUID outingId, UUID organizerId, boolean active) {
}
