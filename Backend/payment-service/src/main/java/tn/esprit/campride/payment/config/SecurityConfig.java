package tn.esprit.campride.payment.config;

import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http.csrf(c -> c.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/actuator/health","/actuator/health/liveness").permitAll()
                .requestMatchers("/api/paiements/health/**").hasRole("ADMINISTRATEUR")
                .requestMatchers(HttpMethod.GET,"/api/paiements","/api/paiements/").hasRole("ADMINISTRATEUR")
                .requestMatchers(HttpMethod.GET,"/api/paiements/**","/api/reservations/*/paiement")
                    .hasAnyRole("MEMBRE","ADMINISTRATEUR")
                .requestMatchers("/api/paiements/**").hasRole("ADMINISTRATEUR")
                .anyRequest().denyAll())
            .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(jwt -> {
                var authorities = new ArrayList<SimpleGrantedAuthority>();
                Map<String,Object> realm=jwt.getClaimAsMap("realm_access");
                if ("campride-web".equals(jwt.getClaimAsString("azp")) && realm != null
                        && realm.get("roles") instanceof List<?> roles) {
                    for (String role : List.of("MEMBRE","ADMINISTRATEUR"))
                        if (roles.contains(role)) authorities.add(new SimpleGrantedAuthority("ROLE_"+role));
                }
                return new JwtAuthenticationToken(jwt,authorities);
            }))).build();
    }
}
