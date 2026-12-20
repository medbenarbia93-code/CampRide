package tn.esprit.campride.user.service;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.user.dto.RolesResponseDTO;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.AttributionRoleId;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.exception.AttributionDejaExistanteException;
import tn.esprit.campride.user.exception.AttributionIntrouvableException;
import tn.esprit.campride.user.exception.ProfilIntrouvableException;
import tn.esprit.campride.user.exception.RegleDeRoleException;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

import java.util.UUID;

/**
 * Business roles in user_db. Nothing is sent to Keycloak or to other services.
 *
 * <p>Changes are serialized by {@link VerrouAdministration}, and the caller's administrator rights are checked again
 * once the locks are held. Refusals are all decided before any write, so they do not roll back: that keeps a
 * bootstrap closure made by the lock.
 */
@Service
public class RoleService {

    private final UtilisateurRepository utilisateurs;
    private final RoleRepository roles;
    private final AttributionRoleRepository attributions;
    private final VerrouAdministration verrou;

    public RoleService(UtilisateurRepository utilisateurs, RoleRepository roles,
                       AttributionRoleRepository attributions, VerrouAdministration verrou) {
        this.utilisateurs = utilisateurs;
        this.roles = roles;
        this.attributions = attributions;
        this.verrou = verrou;
    }

    @Transactional(readOnly = true)
    public RolesResponseDTO consulter(UUID subject) {
        return reponse(utilisateurs.findByKeycloakSubject(subject).orElseThrow(ProfilIntrouvableException::new));
    }

    /**
     * @param appelant the CALLER's subject, from the token
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = {AccessDeniedException.class,
            ProfilIntrouvableException.class, AttributionDejaExistanteException.class})
    public RolesResponseDTO attribuer(UUID appelant, UUID cible, CodeRole code) {
        Utilisateur utilisateur = verrouiller(appelant, cible);
        Role role = role(code);
        if (attributions.existsById(new AttributionRoleId(utilisateur.getId(), role.getId()))) {
            throw new AttributionDejaExistanteException();
        }
        attributions.saveAndFlush(new AttributionRole(utilisateur, role));
        return reponse(utilisateur);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = {AccessDeniedException.class,
            ProfilIntrouvableException.class, AttributionIntrouvableException.class, RegleDeRoleException.class})
    public void retirer(UUID appelant, UUID cible, CodeRole code) {
        Utilisateur utilisateur = verrouiller(appelant, cible);
        if (code == CodeRole.MEMBRE) {
            throw new RegleDeRoleException("Le role MEMBRE ne peut pas etre retire");
        }
        AttributionRole attribution = attributions
                .findById(new AttributionRoleId(utilisateur.getId(), role(code).getId()))
                .orElseThrow(AttributionIntrouvableException::new);
        if (code == CodeRole.ADMINISTRATEUR && utilisateur.getStatut() == StatutUtilisateur.ACTIF
                && !attributions.existsByRoleCodeAndUtilisateurStatutAndUtilisateurIdNot(
                CodeRole.ADMINISTRATEUR, StatutUtilisateur.ACTIF, utilisateur.getId())) {
            throw new RegleDeRoleException("Le dernier administrateur actif ne peut pas perdre ce role");
        }
        attributions.delete(attribution);
        attributions.flush();
    }

    /** Lock order: marker, caller, target. Then the caller's rights, as they are now. */
    private Utilisateur verrouiller(UUID appelant, UUID cible) {
        if (verrou.verrouiller() == VerrouAdministration.Etat.ABSENT) {
            throw new IllegalStateException("The initialisation_admin row is missing: roles cannot be changed");
        }
        utilisateurs.findWithLockByKeycloakSubject(appelant)
                .filter(u -> u.getStatut() == StatutUtilisateur.ACTIF)
                .filter(u -> attributions.existsByUtilisateurKeycloakSubjectAndUtilisateurStatutAndRoleCode(
                        appelant, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR))
                .orElseThrow(() -> new AccessDeniedException("Not an active administrator"));
        return utilisateurs.findWithLockByKeycloakSubject(cible).orElseThrow(ProfilIntrouvableException::new);
    }

    private Role role(CodeRole code) {
        return roles.findByCode(code)
                .orElseThrow(() -> new IllegalStateException("The " + code + " role is missing from user_db"));
    }

    private RolesResponseDTO reponse(Utilisateur utilisateur) {
        return new RolesResponseDTO(utilisateur.getKeycloakSubject(),
                attributions.findByIdUtilisateurId(utilisateur.getId()).stream()
                        .map(attribution -> attribution.getRole().getCode())
                        .sorted()
                        .toList());
    }
}
