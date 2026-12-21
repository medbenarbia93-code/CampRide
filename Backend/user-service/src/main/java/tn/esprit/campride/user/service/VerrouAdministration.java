package tn.esprit.campride.user.service;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.user.entity.InitialisationAdmin;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.exception.ProfilIntrouvableException;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.InitialisationAdminRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

import java.util.Optional;
import java.util.UUID;

/**
 * The single serialization point of everything that changes who is an administrator (role and status changes, the
 * bootstrap): the {@code initialisation_admin} row.
 *
 * <p>Lock order, for every such transaction: this row first, then the caller's profile, then the target's, then write.
 * The transaction should be READ COMMITTED, so that what is read after the lock is the current state.
 */
@Component
public class VerrouAdministration {

    public enum Etat {
        /** The row is missing: nothing may be changed. */
        ABSENT,
        INCHANGE,
        /** This call closed a pending bootstrap, because an administrator already exists. */
        FERME
    }

    private final InitialisationAdminRepository initialisations;
    private final UtilisateurRepository utilisateurs;
    private final AttributionRoleRepository attributions;

    public VerrouAdministration(InitialisationAdminRepository initialisations, UtilisateurRepository utilisateurs,
                                AttributionRoleRepository attributions) {
        this.initialisations = initialisations;
        this.utilisateurs = utilisateurs;
        this.attributions = attributions;
    }

    /**
     * Locks the row until the end of the current transaction. An administrator assignment seen here, even a suspended
     * holder's, closes a still pending bootstrap for good. Never grants anything.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Etat verrouiller() {
        Optional<InitialisationAdmin> marqueur = initialisations.findWithLockById(InitialisationAdmin.ID);
        if (marqueur.isEmpty()) {
            return Etat.ABSENT;
        }
        if (marqueur.get().estConsommee() || !attributions.existsByRoleCode(CodeRole.ADMINISTRATEUR)) {
            return Etat.INCHANGE;
        }
        marqueur.get().consommer();
        return Etat.FERME;
    }

    /** The two profiles a change involves, both locked. */
    public record Verrouilles(Utilisateur appelant, Utilisateur cible) {
    }

    /**
     * For a change requested by an administrator: takes the three locks in order and checks the caller's rights as
     * they are now.
     *
     * @return the caller and the target, locked
     * @throws AccessDeniedException      the caller is not (or no longer) an active administrator
     * @throws ProfilIntrouvableException no profile has the target subject
     */
    // neither refusal follows a write: the caller's transaction may commit and keep a bootstrap closure
    @Transactional(propagation = Propagation.MANDATORY,
            noRollbackFor = {AccessDeniedException.class, ProfilIntrouvableException.class})
    public Verrouilles verrouillerPourAdministration(UUID appelant, UUID cible) {
        if (verrouiller() == Etat.ABSENT) {
            throw new IllegalStateException("The initialisation_admin row is missing: nothing can be changed");
        }
        Utilisateur administrateur = utilisateurs.findWithLockByKeycloakSubject(appelant)
                .filter(u -> u.getStatut() == StatutUtilisateur.ACTIF)
                .filter(u -> attributions.existsByUtilisateurKeycloakSubjectAndUtilisateurStatutAndRoleCode(
                        appelant, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR))
                .orElseThrow(() -> new AccessDeniedException("Not an active administrator"));
        return new Verrouilles(administrateur,
                utilisateurs.findWithLockByKeycloakSubject(cible).orElseThrow(ProfilIntrouvableException::new));
    }
}
