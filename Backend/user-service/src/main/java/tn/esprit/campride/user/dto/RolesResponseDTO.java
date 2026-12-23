package tn.esprit.campride.user.dto;

import tn.esprit.campride.user.enums.CodeRole;

import java.util.List;
import java.util.UUID;

/** The business roles user_db holds for a user, which a token may not yet reflect. */
public record RolesResponseDTO(UUID keycloakSubject, List<CodeRole> roles) {
}
