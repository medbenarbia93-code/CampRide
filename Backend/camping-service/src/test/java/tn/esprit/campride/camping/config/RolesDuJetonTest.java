package tn.esprit.campride.camping.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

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
}
