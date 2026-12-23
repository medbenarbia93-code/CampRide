package tn.esprit.campride.camping.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import tn.esprit.campride.camping.dto.Dtos.ErrorResponse;

import java.io.IOException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Stateless JWT resource server: issuer and audience are checked by Spring Boot's decoder, roles come from the realm. */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper,
                                            OAuth2ResourceServerProperties resourceServer) throws Exception {
        // Spring Boot silently skips audience validation when none is configured
        List<String> audiences = resourceServer.getJwt().getAudiences();
        Assert.state(!audiences.isEmpty() && audiences.stream().allMatch(StringUtils::hasText),
                "spring.security.oauth2.resourceserver.jwt.audiences must not be empty");
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**",
                                "/swagger-ui.html").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/sorties", "/api/sorties/{id}").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/lieux").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/lieux").hasAnyRole("ORGANISATEUR", "ADMINISTRATEUR")
                        .requestMatchers(HttpMethod.POST, "/api/sorties").hasRole("ORGANISATEUR")
                        .requestMatchers(HttpMethod.PATCH, "/api/sorties/{id}").hasRole("ORGANISATEUR")
                        .requestMatchers(HttpMethod.DELETE, "/api/sorties/{id}").hasRole("ORGANISATEUR")
                        .requestMatchers(HttpMethod.GET, "/api/sorties/{id}/participations").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/sorties/{id}/participations").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/sorties/{id}/participations/{userId}")
                        .authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint((req, res, ex) -> {
                            res.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                            ecrire(mapper, req, res, HttpStatus.UNAUTHORIZED, "Authentification requise ou invalide");
                        })
                        .accessDeniedHandler((req, res, ex) ->
                                ecrire(mapper, req, res, HttpStatus.FORBIDDEN, "Accès refusé")));
        return http.build();
    }

    static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(SecurityConfig::roles);
        return converter;
    }

    static Collection<GrantedAuthority> roles(Jwt jwt) {
        if (!(jwt.getClaims().get("realm_access") instanceof Map<?, ?> realm)
                || !(realm.get("roles") instanceof Collection<?> noms)) {
            return List.of();
        }
        return noms.stream().filter(String.class::isInstance)
                .map(n -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + n)).toList();
    }

    private static void ecrire(ObjectMapper mapper, HttpServletRequest request, HttpServletResponse response,
                               HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getOutputStream(), new ErrorResponse(Instant.now(), status.value(),
                status.getReasonPhrase(), message, request.getRequestURI(), List.of()));
    }
}
