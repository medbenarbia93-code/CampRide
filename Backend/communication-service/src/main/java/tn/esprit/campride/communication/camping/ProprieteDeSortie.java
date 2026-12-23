package tn.esprit.campride.communication.camping;

import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/** Camping Service says who organises an outing. Fails closed: without a clear answer, 503. */
@Component
@Slf4j
public class ProprieteDeSortie {

    private final CampingClient camping;
    private final String secret;

    public ProprieteDeSortie(CampingClient camping, @Value(
            "${spring.security.oauth2.client.registration.communication-camping-reader.client-secret:}") String secret) {
        this.camping = camping;
        this.secret = secret;
    }

    public void exigerOrganisateur(UUID sortieId, UUID userId) {
        if (secret.isBlank()) {
            log.warn("No client secret for communication-camping-reader: outing ownership cannot be checked");
            throw indisponible();
        }
        OrganisateurSortie sortie;
        try {
            sortie = camping.organisateur(sortieId);
        } catch (RuntimeException e) {
            if (estIntrouvable(e)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sortie introuvable");
            }
            log.warn("Camping Service unavailable: {}", e.getClass().getSimpleName());
            throw indisponible();
        }
        if (sortie == null || !sortieId.equals(sortie.outingId()) || sortie.organizerId() == null) {
            throw indisponible();
        }
        if (!sortie.organizerId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Seul l'organisateur peut créer cette conversation");
        }
        if (!sortie.active()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cette sortie est annulée ou terminée");
        }
    }

    /** Only Camping's own 404 body means the outing does not exist; a missing route stays a 503. */
    private static boolean estIntrouvable(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof FeignException.NotFound notFound) {
                return notFound.contentUTF8().contains("\"NOT_FOUND\"")
                        && notFound.contentUTF8().contains("Sortie introuvable");
            }
        }
        return false;
    }

    private static ResponseStatusException indisponible() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "La vérification de la sortie est indisponible");
    }
}
