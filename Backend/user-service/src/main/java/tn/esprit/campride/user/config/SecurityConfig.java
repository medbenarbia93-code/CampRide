package tn.esprit.campride.user.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import tn.esprit.campride.user.security.Autorisations;
import tn.esprit.campride.user.security.FiltreClesIndisponibles;
import tn.esprit.campride.user.security.JwtCampRideConverter;
import tn.esprit.campride.user.security.RecuperationDesCles;
import tn.esprit.campride.user.security.ReponsesErreurSecurite;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Stateless JWT resource server, deny by default. Signature, issuer, timestamps and audience are checked by Spring
 * Boot's decoder ({@code spring.security.oauth2.resourceserver.jwt.*}); who may call what is decided here.
 * {@code {subject}} is a Keycloak subject. A request that no rule lists is refused.
 */
@Configuration
public class SecurityConfig {

    private static final String PROFILS = "/api/utilisateurs";
    private static final String PROFIL = "/api/utilisateurs/{subject}";
    private static final String ROLES = "/api/utilisateurs/{subject}/roles";
    private static final String ROLE = "/api/utilisateurs/{subject}/roles/{code}";
    private static final String STATUT = "/api/utilisateurs/{subject}/statut";

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http, ObjectMapper mapper, Autorisations acces,
            OAuth2ResourceServerProperties resourceServer,
            RecuperationDesCles recuperation,
            @Value("${user.security.frontend-client-id:campride-web}") String frontendClientId,
            @Value("${user.security.driver-verification-client-id:carpooling-user-reader}")
            String verificationClientId) throws Exception {
        requireValidConfiguration(resourceServer.getJwt().getIssuerUri(), resourceServer.getJwt().getJwkSetUri(),
                resourceServer.getJwt().getAudiences(), frontendClientId, verificationClientId);
        var erreurs = new ReponsesErreurSecurite(mapper);
        http
                .csrf(AbstractHttpConfigurer::disable)   // no cookie authentication
                .logout(AbstractHttpConfigurer::disable) // else /logout would be answered outside the rules
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        // the container's error page, never reachable as a request of its own
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**",
                                "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // registration: a person who may have no profile yet
                        .requestMatchers(HttpMethod.POST, PROFILS)
                        .access(siAppelant(acces::estHumain))
                        .requestMatchers(HttpMethod.GET, PROFIL).access(consultation(acces))
                        .requestMatchers(HttpMethod.PATCH, PROFIL)
                        .access(siCible(acces::estProprietaireActif))
                        .requestMatchers(HttpMethod.GET, ROLES)
                        .access(siCible((qui, subject) -> acces.estProprietaire(qui, subject)
                                || acces.estAdministrateurActif(qui)))
                        .requestMatchers(HttpMethod.POST, ROLES).access(siAppelant(acces::estAdministrateurActif))
                        .requestMatchers(HttpMethod.DELETE, ROLE).access(siAppelant(acces::estAdministrateurActif))
                        .requestMatchers(HttpMethod.PATCH, STATUT)
                        .access(siCible(acces::estAdministrateurActifSurAutrui))
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(
                                new JwtCampRideConverter(frontendClientId, verificationClientId)))
                        .authenticationEntryPoint(erreurs)
                        .accessDeniedHandler(erreurs))
                .addFilterBefore(new FiltreClesIndisponibles(erreurs, recuperation),
                        BearerTokenAuthenticationFilter.class)
                .exceptionHandling(e -> e.authenticationEntryPoint(erreurs).accessDeniedHandler(erreurs));
        return http.build();
    }

    /** The one rule with a scope: a verification client without it is told so (403 insufficient_scope). */
    private static AuthorizationManager<RequestAuthorizationContext> consultation(Autorisations acces) {
        AuthorizationManager<RequestAuthorizationContext> regle = siCible((qui, subject) ->
                acces.estVerificateurDeConducteur(qui) || acces.estVerificateurOrganisateur(qui) || acces.estProprietaire(qui, subject)
                        || acces.estAdministrateurActif(qui));
        return (authentication, context) -> {
            if (acces.estVerificateurSansScope(authentication.get())) {
                context.getRequest().setAttribute(ReponsesErreurSecurite.SCOPE_MANQUANT, true);
            }
            return regle.check(authentication, context);
        };
    }

    private static AuthorizationManager<RequestAuthorizationContext> siAppelant(
            Predicate<Authentication> regle) {
        return (authentication, context) -> new AuthorizationDecision(regle.test(authentication.get()));
    }

    private static AuthorizationManager<RequestAuthorizationContext> siCible(
            BiPredicate<Authentication, String> regle) {
        return (authentication, context) -> new AuthorizationDecision(
                regle.test(authentication.get(), context.getVariables().get("subject")));
    }

    /**
     * Fails startup on a blank or malformed value: Spring Boot silently skips audience validation when no audience
     * is configured. Rejected values are never repeated, they could carry credentials.
     */
    static void requireValidConfiguration(String issuerUri, String jwkSetUri, List<String> audiences,
                                          String frontendClientId, String verificationClientId) {
        String issuer = "spring.security.oauth2.resourceserver.jwt.issuer-uri (USER_KEYCLOAK_ISSUER_URI)";
        requireHttpUrl(issuer, issuerUri);
        Assert.state(!issuerUri.endsWith("/") && issuerUri.indexOf('?') < 0,
                issuer + " must not end with a slash or carry a query");
        if (jwkSetUri != null) {
            requireHttpUrl("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", jwkSetUri);
        }
        Assert.state(!audiences.isEmpty() && audiences.stream().allMatch(SecurityConfig::isName),
                "spring.security.oauth2.resourceserver.jwt.audiences (USER_JWT_AUDIENCE) must not be empty or blank");
        Assert.state(isName(frontendClientId), "user.security.frontend-client-id must be a client id");
        Assert.state(isName(verificationClientId),
                "user.security.driver-verification-client-id must be a client id");
        Assert.state(!"camping-user-reader".equals(frontendClientId) && !"camping-user-reader".equals(verificationClientId),
                "camping-user-reader has a dedicated machine identity");
        Assert.state(!frontendClientId.equals(verificationClientId),
                "the frontend and driver-verification clients must be different: a machine would act as a person");
    }

    private static boolean isName(String value) {
        return StringUtils.hasText(value) && !StringUtils.containsWhitespace(value);
    }

    private static void requireHttpUrl(String name, String value) {
        URI uri = null;
        if (StringUtils.hasText(value)) {
            try {
                uri = new URI(value);
            } catch (URISyntaxException e) {
                // not chained: its message quotes the value
            }
        }
        Assert.state(uri != null && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                        && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null,
                name + " must be an absolute http(s) URL without credentials or fragment");
    }
}
