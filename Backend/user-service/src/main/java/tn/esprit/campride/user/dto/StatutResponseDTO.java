package tn.esprit.campride.user.dto;

import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;

import java.util.List;
import java.util.UUID;

/** The outcome of a status change: no name, email or telephone. The roles are unchanged by it. */
public record StatutResponseDTO(UUID keycloakSubject, StatutUtilisateur statut, List<CodeRole> roles) {
}
