package tn.esprit.campride.communication.config;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;

/**
 * Le service est un Resource Server : il revérifie le JWT Keycloak (la Gateway l'a déjà validé).
 * Les rôles viennent de realm_access.roles ; ex. "organisateur" -> ROLE_ORGANISATEUR.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, OAuth2ResourceServerProperties resourceServer,
                                    @Value("${communication.security.frontend-client-id:campride-web}")
                                    String frontend) throws Exception {
        // Spring Boot ignore silencieusement l'audience quand aucune n'est configurée
        List<String> audiences = resourceServer.getJwt().getAudiences();
        Assert.state(!audiences.isEmpty() && audiences.stream().allMatch(StringUtils::hasText),
                "spring.security.oauth2.resourceserver.jwt.audiences must not be empty");
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        // l'ASYNC dispatch de SseEmitter n'a plus de contexte de sécurité ; la requête initiale, elle, est authentifiée
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(jwtConverter(frontend))));
        return http.build();
    }

    /** Ce service ne sert que le frontend : un jeton d'un autre client (compte de service) est refusé. */
    static Converter<Jwt, AbstractAuthenticationToken> jwtConverter(String frontend) {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> authorities = new ArrayList<>();
            Map<String, Object> realmAccess = jwt.getClaim("realm_access");
            if (realmAccess != null && realmAccess.get("roles") instanceof Collection<?> roles) {
                for (Object role : roles) {
                    authorities.add(new SimpleGrantedAuthority("ROLE_" + role.toString().toUpperCase()));
                }
            }
            return authorities;
        });
        return jwt -> {
            if (jwt.getExpiresAt() == null || !frontend.equals(jwt.getClaims().get("azp")) || !estUuid(jwt)) {
                throw new InvalidBearerTokenException("The token is not accepted by this service");
            }
            return converter.convert(jwt);
        };
    }

    private static boolean estUuid(Jwt jwt) {
        try {
            UUID.fromString(jwt.getSubject());
            return true;
        } catch (IllegalArgumentException | NullPointerException e) {
            return false;
        }
    }
}
