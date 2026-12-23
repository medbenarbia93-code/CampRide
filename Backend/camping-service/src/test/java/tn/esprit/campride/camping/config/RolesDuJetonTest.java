package tn.esprit.campride.camping.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RolesDuJetonTest {

    @Test
    void lesRolesViennentDuRealmUniquement() {
        Jwt avec = Jwt.withTokenValue("t").header("alg", "none")
                .claim("realm_access", Map.of("roles", List.of("ORGANISATEUR"))).build();
        Jwt sans = Jwt.withTokenValue("t").header("alg", "none").claim("scope", "ORGANISATEUR").build();

        assertThat(SecurityConfig.roles(avec)).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_ORGANISATEUR");
        assertThat(SecurityConfig.roles(sans)).isEmpty();
    }

    @Test
    void unCompteDeServiceNObtientAucunRole() {
        Jwt machine = jeton("equipment-camping-reader", Instant.now().plusSeconds(60));
        Jwt personne = jeton("campride-web", Instant.now().plusSeconds(60));

        assertThat(SecurityConfig.jwtAuthenticationConverter("campride-web").convert(machine).getAuthorities())
                .extracting(GrantedAuthority::getAuthority).containsExactly("SCOPE_openid");
        assertThat(SecurityConfig.jwtAuthenticationConverter("campride-web").convert(personne).getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("SCOPE_openid", "CALLER_HUMAN", "ROLE_ORGANISATEUR");
    }

    @Test
    void unJetonSansExpirationEstRefuse() {
        assertThatThrownBy(() -> SecurityConfig.jwtAuthenticationConverter("campride-web")
                .convert(jeton("campride-web", null))).isInstanceOf(InvalidBearerTokenException.class);
    }

    private static Jwt jeton(String client, Instant expiration) {
        Jwt.Builder jeton = Jwt.withTokenValue("t").header("alg", "none").claim("azp", client).claim("scope", "openid")
                .claim("realm_access", Map.of("roles", List.of("ORGANISATEUR")));
        return expiration == null ? jeton.build() : jeton.expiresAt(expiration).build();
    }
}
