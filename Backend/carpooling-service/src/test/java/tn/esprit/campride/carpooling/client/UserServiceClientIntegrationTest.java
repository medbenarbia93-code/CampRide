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
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Real Feign client + LoadBalancer (static discovery instance) + Resilience4j against a local HTTP stub.
 * Security is untouched; only the JwtDecoder is mocked since no issuer is configured in tests.
 */
@SpringBootTest
class UserServiceClientIntegrationTest {

    private static final HttpServer SERVER = start();
    private static volatile int status = 200;
    private static volatile String body = "";
    private static volatile long delayMs = 0;
    private static final AtomicInteger HITS = new AtomicInteger();
    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();

    @MockBean JwtDecoder jwtDecoder;
    @Autowired UserServiceClient client;
    @Autowired DriverVerificationService verification;
    @Autowired CircuitBreakerRegistry registry;

    private final UUID id = UUID.randomUUID();

    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/", ex -> {
                HITS.incrementAndGet();
                REQUESTS.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath()
                        + (ex.getRequestHeaders().containsKey("Authorization") ? " [auth]" : ""));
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
    }

    private String user(String subject, String statut, String roles) {
        return "{\"keycloakSubject\":\"" + subject + "\",\"statut\":\"" + statut + "\",\"roles\":" + roles
                + ",\"champInconnu\":1}";
    }

    @Test
    void mapsRequestAndResponseWithoutForwardingCredentials() {
        body = user(id.toString(), "ACTIF", "[\"MEMBRE\",\"CONDUCTEUR\"]");

        var dto = client.getUtilisateur(id);

        assertThat(REQUESTS).containsExactly("GET /api/utilisateurs/" + id);
        assertThat(dto.getKeycloakSubject()).isEqualTo(id.toString());
        assertThat(dto.getStatut()).isEqualTo("ACTIF");
        assertThat(dto.getRoles()).containsExactly("MEMBRE", "CONDUCTEUR");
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
