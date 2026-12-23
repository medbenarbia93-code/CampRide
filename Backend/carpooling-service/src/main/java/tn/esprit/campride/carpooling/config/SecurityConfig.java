package tn.esprit.campride.carpooling.config;

import tn.esprit.campride.carpooling.dto.ErrorResponseDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * Stateless JWT resource server. Keycloak realm roles drive authorization.
 *
 * <p>Every token must name this service in {@code aud} ({@code spring.security.oauth2.resourceserver.jwt.audiences},
 * validated by Spring Boot's decoder next to signature, issuer and timestamps).
 *
 * <p>Provisional Keycloak requirement for the internal seat-blocking endpoint: Booking Service
 * authenticates with a client-credentials client whose access token carries the scope
 * {@code carpooling.blocages.write} (authority {@code SCOPE_carpooling.blocages.write}) and whose {@code azp}
 * is that client. Both are required; they are configurable through
 * {@code carpooling.security.booking-service-authority} and {@code carpooling.security.booking-client-id}.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper,
                                    OAuth2ResourceServerProperties resourceServer,
                                    @Value("${carpooling.security.booking-service-authority:SCOPE_carpooling.blocages.write}")
                                    String bookingServiceAuthority,
                                    @Value("${carpooling.security.booking-client-id:booking-service}")
                                    String bookingClientId,
                                    ObjectProvider<ClientRegistrationRepository> clients) throws Exception {
        requireConfigured(resourceServer.getJwt().getAudiences(), bookingClientId);
        requireKeycloakAddresses(resourceServer.getJwt().getIssuerUri(), resourceServer.getJwt().getJwkSetUri(),
                clients.getIfAvailable());
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**",
                                "/swagger-ui.html").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/trajets", "/api/trajets/{id}").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/trajets", "/api/vehicules").hasRole("CONDUCTEUR")
                        .requestMatchers(HttpMethod.PATCH, "/api/trajets/{id}").hasRole("CONDUCTEUR")
                        .requestMatchers(HttpMethod.DELETE, "/api/trajets/{id}").hasRole("CONDUCTEUR")
                        .requestMatchers(HttpMethod.GET, "/api/utilisateurs/{id}/vehicules").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/trajets/{id}/blocages")
                        .access(bookingService(bookingServiceAuthority, bookingClientId))
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint((req, res, ex) -> {
                            res.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                            write(mapper, req.getRequestURI(), res, HttpStatus.UNAUTHORIZED,
                                    "Authentification requise ou invalide");
                        })
                        .accessDeniedHandler((req, res, ex) ->
                                write(mapper, req.getRequestURI(), res, HttpStatus.FORBIDDEN, "Acces refuse")));
        return http.build();
    }

    /** Scope authorities (SCOPE_*) are preserved; realm roles are added as ROLE_*. */
    /** Fail closed: Spring Boot silently skips audience validation when no audience is configured. */
    static void requireConfigured(List<String> audiences, String bookingClientId) {
        Assert.state(!audiences.isEmpty() && audiences.stream().allMatch(StringUtils::hasText),
                "spring.security.oauth2.resourceserver.jwt.audiences must not be empty");
        Assert.state(StringUtils.hasText(bookingClientId),
                "carpooling.security.booking-client-id must not be empty");
    }

    /**
     * Fails startup on an unusable Keycloak address. The issuer is compared character for character with each token's
     * {@code iss} and is the base of the default token endpoint, hence no trailing slash or query. The rejected value
     * is never repeated: it could carry credentials.
     */
    static void requireKeycloakAddresses(String issuerUri, String jwkSetUri, ClientRegistrationRepository clients) {
        if (issuerUri != null) { // absent only where the decoder is provided otherwise (tests)
            String name = "spring.security.oauth2.resourceserver.jwt.issuer-uri (CARPOOLING_KEYCLOAK_ISSUER_URI)";
            requireHttpUrl(name, issuerUri);
            Assert.state(!issuerUri.endsWith("/") && issuerUri.indexOf('?') < 0,
                    name + " must not end with a slash or carry a query");
        }
        if (jwkSetUri != null) {
            requireHttpUrl("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", jwkSetUri);
        }
        ClientRegistration userService = clients == null ? null : clients.findByRegistrationId("user-service");
        if (userService != null) {
            requireHttpUrl("the user-service token-uri (CARPOOLING_USER_SERVICE_TOKEN_URI)",
                    userService.getProviderDetails().getTokenUri());
        }
    }

    private static void requireHttpUrl(String name, String value) {
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            uri = null; // not chained: its message quotes the value
        }
        Assert.state(uri != null && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                        && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null,
                name + " must be an absolute http(s) URL without credentials or fragment");
    }

    /** The authority AND a token issued to that very client ({@code azp}: exact string, anything else is refused). */
    private static AuthorizationManager<RequestAuthorizationContext> bookingService(String authority, String clientId) {
        AuthorizationManager<RequestAuthorizationContext> issuedToClient = (authentication, context) ->
                new AuthorizationDecision(authentication.get() instanceof JwtAuthenticationToken token
                        && clientId.equals(token.getToken().getClaims().get("azp")));
        return AuthorizationManagers.allOf(
                AuthorityAuthorizationManager.<RequestAuthorizationContext>hasAuthority(authority), issuedToClient);
    }

    static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        KeycloakRealmRoleConverter roles = new KeycloakRealmRoleConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> authorities = new ArrayList<>(scopes.convert(jwt));
            authorities.addAll(roles.convert(jwt));
            return authorities;
        });
        return converter;
    }

    private static void write(ObjectMapper mapper, String path, HttpServletResponse res, HttpStatus status,
                              String message) throws IOException {
        res.setStatus(status.value());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(res.getOutputStream(), new ErrorResponseDTO(
                Instant.now(), status.value(), status.getReasonPhrase(), message, path, List.of()));
    }
}
