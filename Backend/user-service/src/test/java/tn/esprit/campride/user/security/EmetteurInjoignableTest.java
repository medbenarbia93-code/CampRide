package tn.esprit.campride.user.security;

import static org.assertj.core.api.Assertions.assertThat;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

/**
 * Real servlet container. While Keycloak's keys cannot be fetched, a token is neither accepted nor declared invalid:
 * an {@code invalid_token} answer would make Carpooling drop a good service token.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://127.0.0.1:1/realms/campride")
class EmetteurInjoignableTest {

    @Autowired
    private TestRestTemplate http;

    @Test
    void anUnreachableIssuerIsServiceUnavailableWithoutDetails() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(signer(personne(UUID.randomUUID().toString())));

        var reponse = http.exchange("/api/utilisateurs/" + UUID.randomUUID(), HttpMethod.GET,
                new HttpEntity<>(headers), String.class);

        assertThat(reponse.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(reponse.getHeaders().get(HttpHeaders.WWW_AUTHENTICATE)).isNull();
        assertThat(reponse.getBody()).contains("\"message\":\"Service momentanement indisponible\"")
                .doesNotContain("Exception", "127.0.0.1", "trace\":");
    }

    @Test
    void theErrorPageIsNotReachableOnItsOwn() {
        assertThat(http.getForEntity("/error", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
