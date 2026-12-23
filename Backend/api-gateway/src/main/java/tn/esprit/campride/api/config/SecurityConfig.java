package tn.esprit.campride.api.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.WebFilterChainProxy;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.savedrequest.NoOpServerRequestCache;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import tn.esprit.campride.api.security.JsonSecurityErrors;
import tn.esprit.campride.api.security.KeycloakRealmRoles;
import tn.esprit.campride.api.security.OriginGuardFilter;
import tn.esprit.campride.api.security.PathGuardFilter;

/**
 * Reactive resource server (Spring Cloud Gateway is WebFlux): stateless, deny by default.
 *
 * <p>The Gateway only answers "is there a valid Keycloak token": signature, issuer and timestamps (Spring Boot's
 * decoder, {@code spring.security.oauth2.resourceserver.jwt.issuer-uri}). It deliberately does not look at roles,
 * scopes, {@code azp} or {@code aud}: ownership, role, scope and audience rules stay in each service, which receives
 * the caller's original {@code Authorization} header untouched (no token relay, no token exchange). The only role
 * decision taken here: refund requests ({@code POST /api/paiements/{id}/remboursements}) need {@code ADMINISTRATEUR},
 * because Payment Service does not authorize them itself yet.
 */
@Configuration
@EnableWebFluxSecurity
@EnableConfigurationProperties(GatewayProperties.class)
public class SecurityConfig {

    /** Everything an API client may call; the rest is refused. Each service applies its own finer rules. */
    static final String[] API_PREFIXES = {
            "/api/utilisateurs/**", "/api/trajets/**", "/api/vehicules/**", "/api/reservations/**",
            "/api/paiements/**", "/api/sorties/**", "/api/lieux/**", "/api/besoins-materiel/**",
            "/api/contributions/**", "/api/conversations/**", "/api/notifications/**"};

    @Bean
    JsonSecurityErrors jsonSecurityErrors(ObjectMapper mapper) {
        return new JsonSecurityErrors(mapper);
    }

    /**
     * Spring Security's strict firewall already refuses dot segments, "//", ";", encoded separators and NUL (400, empty
     * body). Spring Security 6.3 does not pick up a handler bean for that refusal, hence this post-processor: it gives
     * the refusal the same JSON shape as every other error of the Gateway ({@link PathGuardFilter} stays as a second
     * line for the same patterns).
     */
    @Bean
    static BeanPostProcessor jsonExchangeRejection(ObjectProvider<JsonSecurityErrors> errors) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof WebFilterChainProxy proxy) {
                    proxy.setExchangeRejectedHandler((exchange, rejected) ->
                            errors.getObject().write(exchange, HttpStatus.BAD_REQUEST, JsonSecurityErrors.BAD_PATH, null));
                }
                return bean;
            }
        };
    }

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, JsonSecurityErrors errors,
                                                  GatewayProperties properties,
                                                  CorsConfigurationSource corsConfigurationSource,
                                                  @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri:}")
                                                  String issuerUri) {
        requireValidIssuer(issuerUri);
        String[] extraPublic = properties.getSecurity().getExtraPublicGetPaths().stream()
                .filter(StringUtils::hasText).map(String::trim).toArray(String[]::new);
        http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)            // bearer tokens only, no cookie authentication
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .requestCache(c -> c.requestCache(NoOpServerRequestCache.getInstance()))
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                // CORS first: a preflight carries no token and is answered here; 401/403 stay readable by the browser
                .addFilterBefore(new OriginGuardFilter(errors), SecurityWebFiltersOrder.CORS)
                .cors(c -> c.configurationSource(corsConfigurationSource))
                .addFilterAfter(new PathGuardFilter(errors), SecurityWebFiltersOrder.CORS)
                .authorizeExchange(a -> {
                    a.pathMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll();
                    a.pathMatchers(PathGuardFilter.INTERNAL_PATTERNS.toArray(String[]::new)).denyAll(); // also in the filter
                    a.pathMatchers(HttpMethod.GET, "/api/trajets", "/api/trajets/*").permitAll(); // public search + consultation
                    if (extraPublic.length > 0) {
                        a.pathMatchers(HttpMethod.GET, extraPublic).permitAll();
                    }
                    // public consultation of outings (dossier: "consultation publique des trajets et sorties"). Exactly
                    // these two shapes: never /api/sorties/** (participations and equipment needs stay protected).
                    a.pathMatchers(HttpMethod.GET, "/api/sorties", "/api/sorties/*", "/api/lieux").permitAll();
                    // refund requests: administrators from outside; Payment's event-driven refunds do not use the Gateway
                    a.pathMatchers(HttpMethod.POST, "/api/paiements/*/remboursements", "/api/paiements/*/remboursements/**")
                            .hasRole("ADMINISTRATEUR");
                    a.pathMatchers(API_PREFIXES).authenticated();
                    a.anyExchange().denyAll();
                })
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(KeycloakRealmRoles.converter())) // decoder: Spring Boot, from issuer-uri
                        .authenticationEntryPoint(errors)
                        .accessDeniedHandler(errors))
                .exceptionHandling(e -> e.authenticationEntryPoint(errors).accessDeniedHandler(errors));
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(GatewayProperties properties) {
        List<String> origins = properties.getCors().getAllowedOrigins().stream()
                .filter(StringUtils::hasText).map(String::trim).toList();
        requireExactOrigins(origins);
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT,
                "Last-Event-ID", "Idempotency-Key"));
        cors.setExposedHeaders(List.of(HttpHeaders.LOCATION, HttpHeaders.WWW_AUTHENTICATE));
        cors.setAllowCredentials(false);   // the token travels in a header, not in a cookie
        cors.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);
        return source;
    }

    /** No wildcard, no path, no credentials: an origin is scheme://host[:port] and nothing else. */
    public static void requireExactOrigins(List<String> origins) {
        Assert.state(!origins.isEmpty(), "campride.gateway.cors.allowed-origins must not be empty");
        for (String origin : origins) {
            URI uri = null;
            try {
                uri = new URI(origin);
            } catch (URISyntaxException e) {
                // not chained: the message quotes the value
            }
            Assert.state(uri != null && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                            && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                            && uri.getRawFragment() == null && (uri.getRawPath() == null || uri.getRawPath().isEmpty())
                            && !origin.contains("*"),
                    "campride.gateway.cors.allowed-origins must list exact origins (scheme://host[:port]), no wildcard");
        }
    }

    /** The issuer is compared character for character with the tokens' iss: no trailing slash, no query. */
    public static void requireValidIssuer(String issuerUri) {
        URI uri = null;
        if (StringUtils.hasText(issuerUri)) {
            try {
                uri = new URI(issuerUri);
            } catch (URISyntaxException e) {
                // not chained: the message quotes the value
            }
        }
        Assert.state(uri != null && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                        && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                        && uri.getRawQuery() == null && !issuerUri.endsWith("/"),
                "spring.security.oauth2.resourceserver.jwt.issuer-uri (GATEWAY_KEYCLOAK_ISSUER_URI) must be an absolute "
                        + "http(s) URL without credentials, query, fragment or trailing slash");
    }
}
