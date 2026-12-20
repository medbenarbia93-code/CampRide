package tn.esprit.campride.user.service;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.user.dto.StatutResponseDTO;
import tn.esprit.campride.user.entity.JournalAdministration;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.exception.ProfilIntrouvableException;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.JournalAdministrationRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;
import tn.esprit.campride.user.service.VerrouAdministration.Verrouilles;

import java.util.UUID;

/**
 * Business suspension of a profile. Role assignments, the Keycloak account and its sessions are left as they are, and
 * no other service is called.
 *
 * <p>There is always an active administrator afterwards: the caller is one, checked under the lock that every role
 * and status change takes, and is never the profile being changed.
 */
@Service
public class StatutService {

    private final UtilisateurRepository utilisateurs;
    private final AttributionRoleRepository attributions;
    private final VerrouAdministration verrou;
    private final JournalAdministrationRepository journal;

    public StatutService(UtilisateurRepository utilisateurs, AttributionRoleRepository attributions,
                         VerrouAdministration verrou, JournalAdministrationRepository journal) {
        this.utilisateurs = utilisateurs;
        this.attributions = attributions;
        this.verrou = verrou;
        this.journal = journal;
    }

    /**
     * Setting the current status again succeeds, writes nothing to the profile and records nothing. An actual change
     * is recorded in the administration journal in the same transaction.
     *
     * @param appelant the CALLER's subject, from the token
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = {AccessDeniedException.class,
            ProfilIntrouvableException.class})
    public StatutResponseDTO changer(UUID appelant, UUID cible, StatutUtilisateur statut) {
        if (appelant.equals(cible)) {
            throw new AccessDeniedException("Nobody changes their own status");
        }
        Verrouilles profils = verrou.verrouillerPourAdministration(appelant, cible);
        Utilisateur utilisateur = profils.cible();
        StatutUtilisateur ancien = utilisateur.getStatut();
        if (ancien != statut) {
            utilisateur.setStatut(statut);
            utilisateurs.flush();
            journal.saveAndFlush(JournalAdministration.changementStatut(
                    profils.appelant().getId(), utilisateur.getId(), ancien, statut));
        }
        return new StatutResponseDTO(utilisateur.getKeycloakSubject(), utilisateur.getStatut(),
                attributions.findByIdUtilisateurId(utilisateur.getId()).stream()
                        .map(attribution -> attribution.getRole().getCode())
                        .sorted()
                        .toList());
    }
}
