package tn.esprit.campride.carpooling.config;

import tn.esprit.campride.carpooling.dto.ErrorResponseDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Stateless JWT resource server. Keycloak realm roles drive authorization.
 *
 * <p>Provisional Keycloak requirement for the internal seat-blocking endpoint: Booking Service
 * authenticates with a client-credentials client whose access token carries the scope
 * {@code carpooling.blocages.write} (authority {@code SCOPE_carpooling.blocages.write}). The authority
 * is configurable through {@code carpooling.security.booking-service-authority}.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper,
                                    @Value("${carpooling.security.booking-service-authority:SCOPE_carpooling.blocages.write}")
                                    String bookingServiceAuthority) throws Exception {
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
                        .hasAuthority(bookingServiceAuthority)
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
