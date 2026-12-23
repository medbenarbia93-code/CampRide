package tn.esprit.campride.camping.client;

import java.util.List;
import java.util.UUID;

/** Restricted answer of User Service to a verification client. */
public record ProfilVerification(UUID keycloakSubject, String statut, List<String> roles) {
}
