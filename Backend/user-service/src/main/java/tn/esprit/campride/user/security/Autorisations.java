package tn.esprit.campride.user.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

import java.util.Optional;
import java.util.UUID;

/**
 * The reusable authorization checks. Every one is false for an anonymous or unrecognised caller, and the person-only
 * ones are false for a machine, even when its subject equals the requested one. The database is only ever queried
 * about the CALLER, so a refusal never reveals whether the requested profile exists.
 */
@Component
public class Autorisations {

    static final String SCOPE_VERIFICATION = "SCOPE_users.driver-verification.read";

    private final UtilisateurRepository utilisateurs;
    private final AttributionRoleRepository attributions;

    public Autorisations(UtilisateurRepository utilisateurs, AttributionRoleRepository attributions) {
        this.utilisateurs = utilisateurs;
        this.attributions = attributions;
    }

    public boolean estHumain(Authentication authentication) {
        return possede(authentication, JwtCampRideConverter.APPELANT_HUMAIN);
    }

    /** The camping client with its dedicated scope. Such a caller may only receive the verification fields. */
    public boolean estVerificateurOrganisateur(Authentication auth) {
        return auth instanceof JwtAuthenticationToken jwt
                && "camping-user-reader".equals(jwt.getToken().getClaimAsString("azp"))
                && possede(auth, "SCOPE_users.organizer-verification.read");
    }

    public boolean estVerificateurDeConducteur(Authentication authentication) {
        return possede(authentication, JwtCampRideConverter.APPELANT_VERIFICATEUR)
                && possede(authentication, SCOPE_VERIFICATION);
    }

    /** The driver-verification client, correctly identified, but whose token lacks the scope. */
    public boolean estVerificateurSansScope(Authentication authentication) {
        return possede(authentication, JwtCampRideConverter.APPELANT_VERIFICATEUR)
                && !possede(authentication, SCOPE_VERIFICATION);
    }

    /** @param subject the requested Keycloak subject, as received */
    public boolean estProprietaire(Authentication authentication, String subject) {
        Optional<UUID> appelant = subjectHumain(authentication);
        return appelant.isPresent() && appelant.equals(Uuids.parse(subject));
    }

    /** Owner, with an existing profile that is not suspended. */
    public boolean estProprietaireActif(Authentication authentication, String subject) {
        return estProprietaire(authentication, subject) && utilisateurs.existsByKeycloakSubjectAndStatut(
                subjectHumain(authentication).orElseThrow(), StatutUtilisateur.ACTIF);
    }

    /** ADMINISTRATEUR in the token AND in user_db, with an ACTIF profile. */
    public boolean estAdministrateurActif(Authentication authentication) {
        return estHumain(authentication)
                && possede(authentication, "ROLE_" + CodeRole.ADMINISTRATEUR.name())
                && subjectHumain(authentication)
                .filter(subject -> attributions.existsByUtilisateurKeycloakSubjectAndUtilisateurStatutAndRoleCode(
                        subject, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR))
                .isPresent();
    }

    /**
     * An active administrator acting on somebody else. A malformed subject is nobody's own: the administrator gets
     * past here and is told it is malformed (400) by the controller, which does nothing with it.
     */
    public boolean estAdministrateurActifSurAutrui(Authentication authentication, String subject) {
        return estAdministrateurActif(authentication) && !estProprietaire(authentication, subject);
    }

    private Optional<UUID> subjectHumain(Authentication authentication) {
        return estHumain(authentication) && authentication instanceof JwtAuthenticationToken token
                ? Uuids.parse(token.getToken().getSubject()) : Optional.empty();
    }

    private static boolean possede(Authentication authentication, String authority) {
        return authentication != null && authentication.isAuthenticated()
                && authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).anyMatch(authority::equals);
    }
}
