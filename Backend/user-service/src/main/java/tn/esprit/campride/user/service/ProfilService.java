package tn.esprit.campride.user.service;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.user.dto.ModificationProfilRequestDTO;
import tn.esprit.campride.user.dto.ProfilResponseDTO;
import tn.esprit.campride.user.dto.VerificationConducteurResponseDTO;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.exception.ProfilIntrouvableException;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

import java.util.List;
import java.util.UUID;

/** Reading and updating profiles. Who may call is decided before; entities never leave the transaction. */
@Service
public class ProfilService {

    private final UtilisateurRepository utilisateurs;
    private final AttributionRoleRepository attributions;

    public ProfilService(UtilisateurRepository utilisateurs, AttributionRoleRepository attributions) {
        this.utilisateurs = utilisateurs;
        this.attributions = attributions;
    }

    @Transactional(readOnly = true)
    public ProfilResponseDTO consulter(UUID subject) {
        Utilisateur utilisateur = trouver(subject);
        return ProfilResponseDTO.de(utilisateur, roles(utilisateur));
    }

    @Transactional(readOnly = true)
    public VerificationConducteurResponseDTO verifier(UUID subject) {
        Utilisateur utilisateur = trouver(subject);
        return new VerificationConducteurResponseDTO(utilisateur.getKeycloakSubject(), utilisateur.getStatut(),
                roles(utilisateur));
    }

    /**
     * @param subject the CALLER's subject, from the token. The status is checked again here, on the locked row: it
     *                may have changed since the request was authorized.
     */
    @Transactional
    public ProfilResponseDTO modifier(UUID subject, ModificationProfilRequestDTO modification) {
        Utilisateur utilisateur = utilisateurs.findWithLockByKeycloakSubject(subject)
                .filter(u -> u.getStatut() == StatutUtilisateur.ACTIF)
                .orElseThrow(() -> new AccessDeniedException("The profile is not active"));
        if (modification.telephoneFourni()) {
            utilisateur.setTelephone(modification.getTelephone());
            utilisateurs.flush();
        }
        return ProfilResponseDTO.de(utilisateur, roles(utilisateur));
    }

    private Utilisateur trouver(UUID subject) {
        return utilisateurs.findByKeycloakSubject(subject).orElseThrow(ProfilIntrouvableException::new);
    }

    /** One query, roles included, in the order of the enum. */
    private List<CodeRole> roles(Utilisateur utilisateur) {
        return attributions.findByIdUtilisateurId(utilisateur.getId()).stream()
                .map(attribution -> attribution.getRole().getCode())
                .sorted()
                .toList();
    }
}
