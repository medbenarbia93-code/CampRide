package tn.esprit.campride.camping.service;

import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tn.esprit.campride.camping.client.ProfilVerification;
import tn.esprit.campride.camping.client.UserServiceClient;
import tn.esprit.campride.camping.exception.ErreurMetier;

import java.util.UUID;

/**
 * Before an outing is created, User Service must say the organiser is ACTIF and has the ORGANISATEUR role. Fails
 * closed: whatever prevents a clear answer is a 503.
 */
@Component
public class VerificationOrganisateur {

    private static final Logger log = LoggerFactory.getLogger(VerificationOrganisateur.class);

    private final UserServiceClient utilisateurs;
    private final String secret;

    public VerificationOrganisateur(UserServiceClient utilisateurs, @Value(
            "${spring.security.oauth2.client.registration.camping-user-reader.client-secret:}") String secret) {
        this.utilisateurs = utilisateurs;
        this.secret = secret;
    }

    public void verifier(UUID organisateurId) {
        if (secret.isBlank()) {
            log.warn("No client secret for camping-user-reader: organisers cannot be verified");
            throw indisponible();
        }
        ProfilVerification profil;
        try {
            profil = utilisateurs.consulter(organisateurId);
        } catch (RuntimeException e) {
            if (profilInconnu(e)) {
                throw refuse();
            }
            log.warn("User Service unavailable: {}", e.getClass().getSimpleName());
            throw indisponible();
        }
        if (profil == null || !organisateurId.equals(profil.keycloakSubject()) || profil.statut() == null
                || profil.roles() == null) {
            log.warn("Unusable answer from User Service");
            throw indisponible();
        }
        if (!"ACTIF".equals(profil.statut()) || !profil.roles().contains("ORGANISATEUR")) {
            throw refuse();
        }
    }

    /** A 404 means "no such user" only with User Service's own code; a missing route stays a 503. */
    private static boolean profilInconnu(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof FeignException.NotFound notFound) {
                return notFound.contentUTF8().contains("USER_NOT_FOUND");
            }
        }
        return false;
    }

    private static ErreurMetier refuse() {
        return ErreurMetier.interdit("Seul un organisateur actif peut créer une sortie");
    }

    private static ErreurMetier indisponible() {
        return new ErreurMetier(HttpStatus.SERVICE_UNAVAILABLE,
                "La vérification de l'organisateur est indisponible");
    }
}
