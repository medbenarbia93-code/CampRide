package tn.esprit.campride.carpooling.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.exception.ConducteurNonEligibleException;
import tn.esprit.campride.carpooling.exception.ServiceUtilisateurIndisponibleException;
import tn.esprit.campride.carpooling.service.DriverVerificationService;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Real Feign client + LoadBalancer (static discovery instance) + Resilience4j against a local HTTP stub.
 * Security is untouched; only the JwtDecoder is mocked since no issuer is configured in tests. The stub also plays the
 * token endpoint (real Keycloak tokens are covered by KeycloakUserServiceClientIT).
 */
@SpringBootTest
class UserServiceClientIntegrationTest {

    private static final HttpServer SERVER = start();
    private static volatile int status = 200;
    private static volatile String body = "";
    private static volatile long delayMs = 0;
    private static final AtomicInteger HITS = new AtomicInteger();
    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();
    private static volatile int tokenStatus = 200;
    private static final AtomicInteger ISSUED = new AtomicInteger();
    private static final List<String> TOKEN_REQUESTS = new CopyOnWriteArrayList<>();
    private static final String SECRET = UUID.randomUUID().toString();

    @MockBean JwtDecoder jwtDecoder;
    @Autowired UserServiceClient client;
    @Autowired DriverVerificationService verification;
    @Autowired CircuitBreakerRegistry registry;
    @Autowired OAuth2AuthorizedClientService authorizedClients;

    private final UUID id = UUID.randomUUID();

    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/", ex -> {
                HITS.incrementAndGet();
                REQUESTS.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath()
                        + " " + ex.getRequestHeaders().getOrDefault("Authorization", List.of()));
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
                if (bytes.length > 0) {
                    ex.getResponseBody().write(bytes);
                }
                ex.close();
            });
            s.createContext("/token", ex -> {
                String form = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                TOKEN_REQUESTS.add(ex.getRequestHeaders().getFirst("Authorization") + " " + form);
                byte[] bytes = (tokenStatus == 200
                        ? "{\"access_token\":\"svc-" + ISSUED.incrementAndGet()
                                + "\",\"token_type\":\"Bearer\",\"expires_in\":300}"
                        : "{\"error\":\"invalid_client\"}").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(tokenStatus, bytes.length);
                ex.getResponseBody().write(bytes);
                ex.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.cloud.discovery.client.simple.instances.user-service[0].uri",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        String registration = "spring.security.oauth2.client.registration.user-service.";
        r.add(registration + "authorization-grant-type", () -> "client_credentials");
        r.add(registration + "client-id", () -> "carpooling-user-reader");
        r.add(registration + "client-secret", () -> SECRET);
        r.add(registration + "scope", () -> "users.driver-verification.read");
        r.add("spring.security.oauth2.client.provider.user-service.token-uri",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort() + "/token");
    }

    @AfterAll
    static void stop() {
        SERVER.stop(0);
    }

    @BeforeEach
    void reset() {
        registry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        status = 200;
        delayMs = 0;
        body = "";
        HITS.set(0);
        REQUESTS.clear();
        tokenStatus = 200;
        ISSUED.set(0);
        TOKEN_REQUESTS.clear();
        authorizedClients.removeAuthorizedClient("user-service", "carpooling-user-reader");
    }

    private String user(String subject, String statut, String roles) {
        return "{\"keycloakSubject\":\"" + subject + "\",\"statut\":\"" + statut + "\",\"roles\":" + roles
                + ",\"champInconnu\":1}";
    }

    @Test
    void sendsTheServiceToken_neverTheCallers_andMapsTheResponse() {
        var driver = Jwt.withTokenValue("driver-token").header("alg", "RS256").subject(id.toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(driver));
        body = user(id.toString(), "ACTIF", "[\"MEMBRE\",\"CONDUCTEUR\"]");

        var dto = client.getUtilisateur(id);
        SecurityContextHolder.clearContext();
        client.getUtilisateur(id);

        String expected = "GET /api/utilisateurs/" + id + " [Bearer svc-1]";
        assertThat(REQUESTS).containsExactly(expected, expected); // one token, reused
        String basic = "Basic " + Base64.getEncoder()
                .encodeToString(("carpooling-user-reader:" + SECRET).getBytes(StandardCharsets.UTF_8));
        assertThat(TOKEN_REQUESTS).singleElement().satisfies(request -> assertThat(request).startsWith(basic)
                .contains("grant_type=client_credentials", "scope=users.driver-verification.read"));
        assertThat(dto.getKeycloakSubject()).isEqualTo(id.toString());
        assertThat(dto.getStatut()).isEqualTo("ACTIF");
        assertThat(dto.getRoles()).containsExactly("MEMBRE", "CONDUCTEUR");
    }

    @Test
    void withoutAToken_userServiceIsNeverCalled() {
        tokenStatus = 401;
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);
        assertThat(TOKEN_REQUESTS).hasSize(1);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void verificationOutcomesThroughRealClient() {
        body = user(id.toString(), "ACTIF", "[\"CONDUCTEUR\"]");
        assertThatCode(() -> verification.verifierConducteurActif(id)).doesNotThrowAnyException();

        body = user(id.toString(), "SUSPENDU", "[\"CONDUCTEUR\"]");
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ConducteurNonEligibleException.class);
    }

    @Test
    void missingEndpointServerErrorInvalidBodyAndTimeoutYieldUnavailable() {
        status = 404;
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);

        status = 503;
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);
        reset();

        body = "not json";
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);
        reset();

        body = user(id.toString(), "ACTIF", "[\"CONDUCTEUR\"]");
        delayMs = 2500; // beyond the 1.5 s read timeout
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);
    }

    @Test
    void circuitOpensAfterRepeatedFailuresAndShortCircuitsCalls() {
        status = 500;
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                    .isInstanceOf(ServiceUtilisateurIndisponibleException.class);
        }
        int hitsWhenOpened = HITS.get();
        assertThat(hitsWhenOpened).isEqualTo(2);
        assertThat(registry.getAllCircuitBreakers())
                .anyMatch(cb -> cb.getState() == CircuitBreaker.State.OPEN);

        // even though the service would now answer correctly, the open circuit blocks the call
        status = 200;
        body = user(id.toString(), "ACTIF", "[\"CONDUCTEUR\"]");
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);
        assertThat(HITS.get()).isEqualTo(hitsWhenOpened);
    }
}
