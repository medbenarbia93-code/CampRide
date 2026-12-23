package tn.esprit.campride.user.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import tn.esprit.campride.user.enums.CodeRole;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Turns a validated JWT into authorities, according to the client it was issued to ({@code azp}):
 * <ul>
 *   <li>the frontend client: a person. Scopes, CampRide realm roles and {@link #APPELANT_HUMAIN};</li>
 *   <li>the driver-verification client: a machine. Scopes and {@link #APPELANT_VERIFICATEUR} only, never a role,
 *       whatever the token carries;</li>
 *   <li>any other client: scopes only, which no rule accepts on its own.</li>
 * </ul>
 */
public class JwtCampRideConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    static final String APPELANT_HUMAIN = "CALLER_HUMAN";
    static final String APPELANT_VERIFICATEUR = "CALLER_DRIVER_VERIFIER";

    private final String frontendClientId;
    private final String verificationClientId;
    private final JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();

    public JwtCampRideConverter(String frontendClientId, String verificationClientId) {
        this.frontendClientId = frontendClientId;
        this.verificationClientId = verificationClientId;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        // the standard timestamp validator accepts a token that has no expiry at all
        if (jwt.getExpiresAt() == null) {
            throw new InvalidBearerTokenException("The token has no expiry");
        }
        List<GrantedAuthority> authorities = new ArrayList<>(scopes.convert(jwt));
        Object client = jwt.getClaims().get("azp");
        if (frontendClientId.equals(client)) {
            if (Uuids.parse(jwt.getSubject()).isEmpty()) {
                throw new InvalidBearerTokenException("The token subject is not a UUID");
            }
            authorities.addAll(realmRoles(jwt));
            authorities.add(new SimpleGrantedAuthority(APPELANT_HUMAIN));
        } else if (verificationClientId.equals(client)) {
            authorities.add(new SimpleGrantedAuthority(APPELANT_VERIFICATEUR));
        }
        return new JwtAuthenticationToken(jwt, authorities);
    }

    /** {@code realm_access.roles}, exact CampRide codes only; client roles are ignored. */
    private static List<GrantedAuthority> realmRoles(Jwt jwt) {
        if (!(jwt.getClaims().get("realm_access") instanceof Map<?, ?> realmAccess)
                || !(realmAccess.get("roles") instanceof Collection<?> roles)) {
            return List.of();
        }
        List<GrantedAuthority> authorities = new ArrayList<>();
        for (CodeRole code : CodeRole.values()) {
            if (roles.contains(code.name())) {
                authorities.add(new SimpleGrantedAuthority("ROLE_" + code.name()));
            }
        }
        return authorities;
    }
}
