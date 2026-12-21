package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.client.UserServiceClient;
import tn.esprit.campride.carpooling.client.UserServiceException;
import tn.esprit.campride.carpooling.client.UserServiceException.Reason;
import tn.esprit.campride.carpooling.dto.UserResponseDTO;
import tn.esprit.campride.carpooling.exception.ConducteurNonEligibleException;
import tn.esprit.campride.carpooling.exception.ServiceUtilisateurIndisponibleException;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Checks driver eligibility against User Service. All provisional contract assumptions
 * (status value, role name, subject matching) are isolated here and in {@link UserServiceClient}.
 */
@Service
public class DriverVerificationService {

    static final String STATUT_ACTIF = "ACTIF";
    static final String ROLE_CONDUCTEUR = "CONDUCTEUR";

    private final UserServiceClient userServiceClient;

    public DriverVerificationService(UserServiceClient userServiceClient) {
        this.userServiceClient = userServiceClient;
    }

    /**
     * @throws ConducteurNonEligibleException            driver known but not eligible (403)
     * @throws ServiceUtilisateurIndisponibleException   verification impossible (503); never assumes eligibility
     */
    public void verifierConducteurActif(UUID conducteurId) {
        UserResponseDTO user = fetch(conducteurId);

        if (user == null || !user.estComplet()) { // the client already rejects this; never assume eligibility
            throw new ServiceUtilisateurIndisponibleException(
                    "Service utilisateur indisponible : " + Reason.INVALID_USER_SERVICE_RESPONSE, null);
        }
        if (!user.getKeycloakSubject().trim().equalsIgnoreCase(conducteurId.toString())) {
            throw new ConducteurNonEligibleException("Identite du conducteur non concordante");
        }
        if (!STATUT_ACTIF.equalsIgnoreCase(user.getStatut().trim())) {
            throw new ConducteurNonEligibleException("Compte conducteur non actif");
        }
        if (user.getRoles().stream().noneMatch(r -> ROLE_CONDUCTEUR.equals(r))) {
            throw new ConducteurNonEligibleException("Role CONDUCTEUR requis");
        }
    }

    private UserResponseDTO fetch(UUID conducteurId) {
        try {
            return userServiceClient.getUtilisateur(conducteurId);
        } catch (RuntimeException e) { // Feign errors, timeouts, open circuit, decoding failures
            Reason reason = UserServiceException.reasonOf(e);
            if (reason == Reason.USER_NOT_FOUND) {
                throw new ConducteurNonEligibleException("Utilisateur inconnu");
            }
            // the reason only: exception messages from below may quote payloads
            throw new ServiceUtilisateurIndisponibleException("Service utilisateur indisponible : " + reason, e);
        }
    }
}
