package tn.esprit.campride.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import tn.esprit.campride.api.config.SecurityConfig;

class CorsTest extends AbstractGatewayTest {

    static final String ANGULAR = "http://localhost:4200";

    @ParameterizedTest(name = "preflight for {0}")
    @ValueSource(strings = {"POST", "PATCH", "DELETE", "PUT", "GET"})
    void preflightFromAngularIsAnsweredWithoutAToken(String method) {
        web.options().uri("/api/trajets")
                .header(HttpHeaders.ORIGIN, ANGULAR)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type,idempotency-key")
                .exchange().expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ANGULAR)
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, v -> assertThat(v).contains(method))
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS,
                        v -> assertThat(v.toLowerCase()).contains("authorization").contains("content-type").contains("idempotency-key"))
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "3600")
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS);
        assertNothingForwarded(); // answered by the Gateway, never by a service
    }

    @Test
    void preflightIsAnsweredOnEveryApiPrefix() {
        for (String p : List.of("/api/utilisateurs/abc/vehicules", "/api/reservations", "/api/paiements/1", "/api/sorties/1",
                "/api/sorties/1/besoins-materiel", "/api/notifications/flux", "/api/trajets/abc")) {
            web.options().uri(p).header(HttpHeaders.ORIGIN, ANGULAR)
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization").exchange().expectStatus().isOk();
        }
        assertNothingForwarded();
    }

    @ParameterizedTest(name = "refused origin {0}")
    @ValueSource(strings = {"http://evil.example", "https://localhost:4200", "http://localhost:4201", "http://localhost",
            "http://localhost:4200.evil.example", "null"})
    void preflightFromAnotherOriginIsRefused(String origin) {
        web.options().uri("/api/trajets").header(HttpHeaders.ORIGIN, origin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type")
                .exchange().expectStatus().isForbidden()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
        assertNothingForwarded();
    }

    @Test
    void preflightAsksForAMethodOrHeaderNotAllowedIsRefused() {
        web.options().uri("/api/trajets").header(HttpHeaders.ORIGIN, ANGULAR)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "TRACE").exchange().expectStatus().isForbidden();
        web.options().uri("/api/trajets").header(HttpHeaders.ORIGIN, ANGULAR)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "x-forwarded-user").exchange().expectStatus().isForbidden();
        assertNothingForwarded();
    }

    @Test
    void actualRequestFromAngularCarriesTheCorsHeadersOnSuccessAndOnErrors() {
        // success on a public endpoint
        web.get().uri("/api/trajets").header(HttpHeaders.ORIGIN, ANGULAR).exchange().expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ANGULAR)
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, v -> assertThat(v).contains("Location"))
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS);
        // the browser must be able to READ the 401 (otherwise Angular sees an opaque network error)
        web.get().uri("/api/utilisateurs/abc").header(HttpHeaders.ORIGIN, ANGULAR).exchange().expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ANGULAR);
        // ... and the Gateway's own 403 on an internal endpoint
        web.post().uri("/api/trajets/abc/blocages").header(HttpHeaders.ORIGIN, ANGULAR).exchange().expectStatus().isForbidden()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ANGULAR);
        // ... and a downstream answer
        web.get().uri("/api/utilisateurs/abc/vehicules").header(HttpHeaders.ORIGIN, ANGULAR)
                .headers(h -> h.setBearerAuth(Tokens.valid())).exchange().expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ANGULAR);
    }

    @Test
    void actualRequestFromAnotherOriginIsRefusedAndNeverForwarded() {
        web.get().uri("/api/trajets").header(HttpHeaders.ORIGIN, "http://evil.example").exchange().expectStatus().isForbidden()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
        web.post().uri("/api/trajets").header(HttpHeaders.ORIGIN, "http://evil.example")
                .headers(h -> h.setBearerAuth(Tokens.valid())).exchange().expectStatus().isForbidden();
        assertNothingForwarded();
    }

    @Test
    void aRequestWithoutOriginIsNotACorsRequest() {
        web.get().uri("/api/trajets").exchange().expectStatus().isOk()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
    }

    @Test
    void theOriginIsNeverAWildcardAndNotDuplicatedWhenADownstreamAddsItsOwn() {
        web.get().uri("/api/trajets").header(HttpHeaders.ORIGIN, ANGULAR).header("X-Stub-Cors", "1").exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ANGULAR);
    }

    @Test
    void aBarePreflightLookalikeWithoutOriginIsNotAnsweredAsCors() {
        // OPTIONS without Origin is not a preflight: it is a protected request like any other
        web.method(HttpMethod.OPTIONS).uri("/api/utilisateurs/abc").exchange().expectStatus().isUnauthorized();
        assertNothingForwarded();
    }

    // ---- configuration safety ----------------------------------------------------------------------------------------

    @Test
    void wildcardsAndSloppyOriginsAreRejectedAtStartup() {
        for (String bad : List.of("*", "http://*.example.com", "http://localhost:4200/", "http://localhost:4200/app",
                "localhost:4200", "ftp://localhost", "http://user:pw@localhost:4200", "http://localhost:4200?x=1")) {
            assertThatThrownBy(() -> SecurityConfigAccess.origins(List.of(bad))).as(bad).isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> SecurityConfigAccess.origins(List.of())).isInstanceOf(IllegalStateException.class);
        SecurityConfigAccess.origins(List.of("http://localhost:4200", "https://app.campride.tn")); // accepted
    }

    @Test
    void issuerMustBeAnExactHttpUrl() {
        for (String bad : List.of("", "localhost:8180/realms/campride", "http://localhost:8180/realms/campride/",
                "http://localhost:8180/realms/campride?x=1", "http://user:pw@localhost:8180/realms/campride", "file:///etc/passwd")) {
            assertThatThrownBy(() -> SecurityConfigAccess.issuer(bad)).as(bad).isInstanceOf(IllegalStateException.class);
        }
        SecurityConfigAccess.issuer("http://localhost:8180/realms/campride");
    }

    /** The validators are package-private in production code: reached through the public configuration bean. */
    static final class SecurityConfigAccess {
        static void origins(List<String> origins) {
            var props = new tn.esprit.campride.api.config.GatewayProperties();
            props.getCors().setAllowedOrigins(origins);
            new SecurityConfig().corsConfigurationSource(props);
        }

        static void issuer(String issuer) {
            SecurityConfig.requireValidIssuer(issuer);
        }
    }
}
