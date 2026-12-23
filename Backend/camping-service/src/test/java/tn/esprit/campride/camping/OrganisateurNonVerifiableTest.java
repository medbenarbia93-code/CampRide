package tn.esprit.campride.camping;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tn.esprit.campride.camping.exception.ErreurMetier;
import tn.esprit.campride.camping.service.VerificationOrganisateur;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Without the interim opt-in, no outing can be created: the default fails closed. */
@SpringBootTest(properties = "camping.organisateur.verification=user-service")
class OrganisateurNonVerifiableTest {

    @Autowired VerificationOrganisateur verification;

    @Test
    void leDefautRefuse() {
        assertThatThrownBy(() -> verification.verifier(UUID.randomUUID())).isInstanceOf(ErreurMetier.class)
                .extracting("statut.value").isEqualTo(503);
    }
}
