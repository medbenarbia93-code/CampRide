package tn.esprit.campride.user.dto;

import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;

import java.util.List;
import java.util.UUID;

/**
 * Everything a machine caller ever receives about a user (Carpooling's driver verification). Adding a field here
 * discloses it to another service.
 */
public record VerificationConducteurResponseDTO(UUID keycloakSubject, StatutUtilisateur statut,
                                                List<CodeRole> roles) {
}
