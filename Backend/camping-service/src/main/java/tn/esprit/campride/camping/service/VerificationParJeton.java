package tn.esprit.campride.camping.service;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Interim opt-in: trusts the ORGANISATEUR role of the validated token and does not ask User Service, so a user
 * suspended there can still create an outing.
 */
@Component
@ConditionalOnProperty(name = "camping.organisateur.verification", havingValue = "jeton")
class VerificationParJeton implements VerificationOrganisateur {

    VerificationParJeton() {
        LoggerFactory.getLogger(VerificationParJeton.class)
                .warn("Organiser verification relies on the token only: account suspension is not checked");
    }

    @Override
    public void verifier(UUID organisateurId) {
        // the role was already required by the security rules
    }
}
