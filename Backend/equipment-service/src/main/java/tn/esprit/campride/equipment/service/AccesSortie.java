package tn.esprit.campride.equipment.service;

import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tn.esprit.campride.equipment.client.CampingClient;
import tn.esprit.campride.equipment.client.Membre;
import tn.esprit.campride.equipment.exception.ErreurMetier;

import java.util.UUID;

/** What Camping Service allows a user to change. Fails closed: without a clear answer, 503. */
@Component
public class AccesSortie {

    private static final Logger log = LoggerFactory.getLogger(AccesSortie.class);

    private final CampingClient camping;
    private final String secret;

    public AccesSortie(CampingClient camping, @Value(
            "${spring.security.oauth2.client.registration.equipment-camping-reader.client-secret:}") String secret) {
        this.camping = camping;
        this.secret = secret;
    }

    public Membre exigerOrganisateur(UUID sortieId, UUID userId) {
        Membre membre = membreDUneSortieActive(sortieId, userId);
        if (!userId.equals(membre.organizerId())) {
            throw ErreurMetier.interdit("Seul l'organisateur gère les besoins de la sortie");
        }
        return membre;
    }

    public Membre exigerParticipant(UUID sortieId, UUID userId) {
        Membre membre = membreDUneSortieActive(sortieId, userId);
        if (!membre.confirmed()) {
            throw ErreurMetier.interdit("Seuls les participants de la sortie peuvent contribuer");
        }
        return membre;
    }

    private Membre membreDUneSortieActive(UUID sortieId, UUID userId) {
        if (secret.isBlank()) {
            log.warn("No client secret for equipment-camping-reader: participation cannot be checked");
            throw indisponible();
        }
        Membre membre;
        try {
            membre = camping.membre(sortieId, userId);
        } catch (RuntimeException e) {
            if (sortieInconnue(e)) {
                throw ErreurMetier.introuvable("Sortie introuvable");
            }
            log.warn("Camping Service unavailable: {}", e.getClass().getSimpleName());
            throw indisponible();
        }
        if (membre == null || !sortieId.equals(membre.outingId()) || !userId.equals(membre.userId())
                || membre.organizerId() == null) {
            throw indisponible();
        }
        if (!membre.active()) {
            throw ErreurMetier.conflit("Cette sortie est annulée ou terminée");
        }
        return membre;
    }

    /** Only Camping's own 404 body means the outing does not exist; a missing route stays a 503. */
    private static boolean sortieInconnue(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof FeignException.NotFound notFound) {
                return notFound.contentUTF8().contains("Sortie introuvable");
            }
        }
        return false;
    }

    private static ErreurMetier indisponible() {
        return new ErreurMetier(HttpStatus.SERVICE_UNAVAILABLE, "La vérification de la sortie est indisponible");
    }
}
