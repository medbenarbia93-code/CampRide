package tn.esprit.campride.camping.service;

import java.util.UUID;

/**
 * Checks, before an outing is created, that the organiser is an active user. The call to User Service waits for the
 * shared service-to-service authentication specification.
 */
public interface VerificationOrganisateur {

    void verifier(UUID organisateurId);
}
