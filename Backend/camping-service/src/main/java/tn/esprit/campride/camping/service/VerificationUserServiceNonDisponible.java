package tn.esprit.campride.camping.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tn.esprit.campride.camping.exception.ErreurMetier;

import java.util.UUID;

/** Default: fails closed (503), as the dossier requires when User Service cannot answer. */
@Component
@ConditionalOnProperty(name = "camping.organisateur.verification", havingValue = "user-service",
        matchIfMissing = true)
class VerificationUserServiceNonDisponible implements VerificationOrganisateur {

    @Override
    public void verifier(UUID organisateurId) {
        throw new ErreurMetier(HttpStatus.SERVICE_UNAVAILABLE,
                "La vérification de l'organisateur est indisponible");
    }
}
