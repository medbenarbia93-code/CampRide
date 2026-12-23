package tn.esprit.campride.camping.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import tn.esprit.campride.camping.dto.Dtos.ErrorResponse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Stateless JWT resource server: issuer and audience are checked by Spring Boot's decoder, roles come from the realm. */
@Configuration
public class SecurityConfig {

    static final String HUMAIN = "CALLER_HUMAN";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper,
                                            OAuth2ResourceServerProperties resourceServer,
                                            @Value("${camping.security.frontend-client-id:campride-web}")
                                            String frontend) throws Exception {
        // Spring Boot silently skips audience validation when none is configured
        List<String> audiences = resourceServer.getJwt().getAudiences();
        Assert.state(!audiences.isEmpty() && audiences.stream().allMatch(StringUtils::hasText),
                "spring.security.oauth2.resourceserver.jwt.audiences must not be empty");
        Assert.state(StringUtils.hasText(frontend), "camping.security.frontend-client-id must not be empty");
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**",
                                "/swagger-ui.html").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/lieux", "/api/sorties", "/api/sorties/{id}")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/lieux").hasAnyRole("ORGANISATEUR", "ADMINISTRATEUR")
                        .requestMatchers(HttpMethod.POST, "/api/sorties").hasRole("ORGANISATEUR")
                        .requestMatchers(HttpMethod.PATCH, "/api/sorties/{id}").hasRole("ORGANISATEUR")
                        .requestMatchers(HttpMethod.DELETE, "/api/sorties/{id}").hasRole("ORGANISATEUR")
                        .requestMatchers(HttpMethod.GET, "/api/sorties/{id}/participations").hasAuthority(HUMAIN)
                        .requestMatchers(HttpMethod.POST, "/api/sorties/{id}/participations").hasAuthority(HUMAIN)
                        .requestMatchers(HttpMethod.DELETE, "/api/sorties/{id}/participations/{userId}")
                        .hasAuthority(HUMAIN)
                        .requestMatchers(HttpMethod.GET, "/internal/sorties/{id}/membres/{userId}")
                        .access(machine("equipment-camping-reader", "camping.participations.read"))
                        .requestMatchers(HttpMethod.GET, "/internal/sorties/{id}/organisateur")
                        .access(machine("communication-camping-reader", "camping.ownership.read"))
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(jwtAuthenticationConverter(frontend)))
                        .authenticationEntryPoint((req, res, ex) -> {
                            res.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                            ecrire(mapper, res, HttpStatus.UNAUTHORIZED, "Authentification requise ou invalide");
                        })
                        .accessDeniedHandler((req, res, ex) ->
                                ecrire(mapper, res, HttpStatus.FORBIDDEN, "Accès refusé")));
        return http.build();
    }

    /** Both the scope and the exact client ({@code azp}) are required of a service. */
    private static AuthorizationManager<RequestAuthorizationContext> machine(String client, String scope) {
        AuthorizationManager<RequestAuthorizationContext> emisPour = (authentication, context) ->
                new AuthorizationDecision(authentication.get() instanceof JwtAuthenticationToken token
                        && client.equals(token.getToken().getClaims().get("azp")));
        return AuthorizationManagers.allOf(
                AuthorityAuthorizationManager.<RequestAuthorizationContext>hasAuthority("SCOPE_" + scope), emisPour);
    }

    /** Realm roles count only for a person signed in through the frontend; a service account gets its scopes only. */
    static Converter<Jwt, AbstractAuthenticationToken> jwtAuthenticationConverter(String frontend) {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        return jwt -> {
            // the standard timestamp validator accepts a token that has no expiry at all
            if (jwt.getExpiresAt() == null) {
                throw new InvalidBearerTokenException("The token has no expiry");
            }
            List<GrantedAuthority> authorities = new ArrayList<>(scopes.convert(jwt));
            if (frontend.equals(jwt.getClaims().get("azp"))) {
                authorities.add(new SimpleGrantedAuthority(HUMAIN));
                authorities.addAll(roles(jwt));
            }
            return new JwtAuthenticationToken(jwt, authorities);
        };
    }

    static Collection<GrantedAuthority> roles(Jwt jwt) {
        if (!(jwt.getClaims().get("realm_access") instanceof Map<?, ?> realm)
                || !(realm.get("roles") instanceof Collection<?> noms)) {
            return List.of();
        }
        return noms.stream().filter(String.class::isInstance)
                .map(n -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + n)).toList();
    }

    private static void ecrire(ObjectMapper mapper, HttpServletResponse response, HttpStatus status, String message)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getOutputStream(), new ErrorResponse(status.name(), message, List.of()));
    }
}
