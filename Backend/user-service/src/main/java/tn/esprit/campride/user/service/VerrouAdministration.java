package tn.esprit.campride.user.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.user.entity.InitialisationAdmin;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.InitialisationAdminRepository;

import java.util.Optional;

/**
 * The single serialization point of everything that changes who is an administrator (role changes now, status changes
 * next): the {@code initialisation_admin} row.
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
    private final AttributionRoleRepository attributions;

    public VerrouAdministration(InitialisationAdminRepository initialisations,
                                AttributionRoleRepository attributions) {
        this.initialisations = initialisations;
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
}
