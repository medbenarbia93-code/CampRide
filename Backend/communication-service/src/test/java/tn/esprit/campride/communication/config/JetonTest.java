package tn.esprit.campride.communication.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JetonTest {

    private static Jwt jeton(String client, Instant expiration) {
        Jwt.Builder jeton = Jwt.withTokenValue("t").header("alg", "none").subject(UUID.randomUUID().toString())
                .claim("azp", client).claim("realm_access", Map.of("roles", List.of("ORGANISATEUR")));
        return expiration == null ? jeton.build() : jeton.expiresAt(expiration).build();
    }

    @Test
    void seulUnJetonDuFrontendAvecExpirationEstAccepte() {
        var convertisseur = SecurityConfig.jwtConverter("campride-web");
        Instant plusTard = Instant.now().plusSeconds(60);

        assertThat(convertisseur.convert(jeton("campride-web", plusTard)).getAuthorities())
                .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_ORGANISATEUR");
        assertThatThrownBy(() -> convertisseur.convert(jeton("booking-service", plusTard)))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> convertisseur.convert(jeton("campride-web", null)))
                .isInstanceOf(InvalidBearerTokenException.class);
    }
}
