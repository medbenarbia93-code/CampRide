package tn.esprit.campride.api.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import reactor.core.publisher.Mono;

/**
 * Exposes Keycloak realm roles ({@code realm_access.roles}) as {@code ROLE_*} authorities, next to the scopes
 * ({@code SCOPE_*}). The Gateway uses them for the few operations it reserves to a role itself (see SecurityConfig);
 * every other role decision stays in the services.
 */
public final class KeycloakRealmRoles {

    private KeycloakRealmRoles() {
    }

    public static Converter<Jwt, Mono<AbstractAuthenticationToken>> converter() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> authorities = new ArrayList<>(scopes.convert(jwt));
            authorities.addAll(roles(jwt));
            return authorities;
        });
        return new ReactiveJwtAuthenticationConverterAdapter(converter);
    }

    static List<GrantedAuthority> roles(Jwt jwt) {
        if (!(jwt.getClaim("realm_access") instanceof Map<?, ?> realm) || !(realm.get("roles") instanceof Collection<?> names)) {
            return List.of();
        }
        return names.stream().filter(String.class::isInstance).map(n -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + n)).toList();
    }
}
