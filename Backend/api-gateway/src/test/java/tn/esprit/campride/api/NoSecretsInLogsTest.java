package tn.esprit.campride.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class NoSecretsInLogsTest extends AbstractGatewayTest {

    @Test
    void tokensNeverReachTheLogs(CapturedOutput output) {
        String valid = Tokens.valid(), expired = Tokens.expired(), other = Tokens.signedByAnotherKey(), wrongIssuer = Tokens.wrongIssuer();
        web.get().uri("/api/utilisateurs/abc/vehicules").headers(h -> h.setBearerAuth(valid)).exchange();
        web.get().uri("/api/utilisateurs/abc").headers(h -> h.setBearerAuth(expired)).exchange();
        web.get().uri("/api/utilisateurs/abc").headers(h -> h.setBearerAuth(other)).exchange();
        web.get().uri("/api/utilisateurs/abc").headers(h -> h.setBearerAuth(wrongIssuer)).exchange();
        web.get().uri("/api/utilisateurs/abc?access_token=" + valid).exchange();
        web.get().uri("/api/utilisateurs/abc").headers(h -> h.setBearerAuth(KEYCLOAK_DOWN_TOKEN)).exchange();
        assertThat(output.getAll()).doesNotContain(valid).doesNotContain(expired).doesNotContain(other)
                .doesNotContain(wrongIssuer).doesNotContain("eyJ").doesNotContain("Bearer ");
    }
}
