package tn.esprit.campride.carpooling.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** Maps recognized Keycloak realm roles (realm_access.roles) to ROLE_* authorities. */
public class KeycloakRealmRoleConverter implements Converter<Jwt, Collection<GrantedAuthority>> {

    static final Set<String> RECOGNIZED_ROLES = Set.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR");

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        if (!(jwt.getClaim("realm_access") instanceof Map<?, ?> realmAccess)
                || !(realmAccess.get("roles") instanceof Collection<?> roles)) {
            return authorities;
        }
        for (Object role : roles) {
            if (role instanceof String r && RECOGNIZED_ROLES.contains(r)) {
                SimpleGrantedAuthority authority = new SimpleGrantedAuthority("ROLE_" + r);
                if (!authorities.contains(authority)) {
                    authorities.add(authority);
                }
            }
        }
        return authorities;
    }
}
