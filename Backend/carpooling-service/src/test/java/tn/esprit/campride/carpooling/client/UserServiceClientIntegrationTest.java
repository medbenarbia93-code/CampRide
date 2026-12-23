package tn.esprit.campride.carpooling.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tn.esprit.campride.carpooling.client.UserServiceException.Reason;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.jayway.jsonpath.JsonPath;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.cloud.openfeign.FeignClientBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.core.io.FileSystemResource;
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
@AutoConfigureMockMvc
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
    private static volatile String challenge; // WWW-Authenticate of the lookup responses
    private static final Set<String> REJECTED = ConcurrentHashMap.newKeySet(); // tokens answered 401 invalid_token
    private static volatile CountDownLatch holdFirst; // when set, parks the first lookup until counted down
    private static volatile CountDownLatch firstArrived;

    @MockBean JwtDecoder jwtDecoder;
    @Autowired UserServiceClient client;
    @Autowired DriverVerificationService verification;
    @Autowired CircuitBreakerRegistry registry;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationContext context;
    @Autowired OAuth2AuthorizedClientService authorizedClients;

    private final UUID id = UUID.randomUUID();

    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.setExecutor(Executors.newCachedThreadPool(task -> {
                Thread thread = new Thread(task);
                thread.setDaemon(true);
                return thread;
            }));
            s.createContext("/", ex -> {
                HITS.incrementAndGet();
                REQUESTS.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath()
                        + " " + ex.getRequestHeaders().getOrDefault("Authorization", List.of()));
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                CountDownLatch hold = holdFirst;
                if (hold != null && firstArrived.getCount() > 0) {
                    firstArrived.countDown();
                    try {
                        hold.await(1200, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                int answer = status;
                String authorization = ex.getRequestHeaders().getFirst("Authorization");
                if (authorization != null && REJECTED.contains(authorization.substring("Bearer ".length()))) {
                    answer = 401;
                    ex.getResponseHeaders().add("WWW-Authenticate", "Bearer error=\"invalid_token\"");
                } else if (challenge != null) {
                    ex.getResponseHeaders().add("WWW-Authenticate", challenge);
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(answer, bytes.length == 0 ? -1 : bytes.length);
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
        // the production list, so that removing it from application.yml fails here
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource("src/main/resources/application.yml"));
        String ignored = "resilience4j.circuitbreaker.configs.default.ignore-exceptions[0]";
        String exception = yaml.getObject().getProperty(ignored, "");
        r.add(ignored, () -> exception);
        r.add("resilience4j.circuitbreaker.configs.default.permitted-number-of-calls-in-half-open-state", () -> 2);
        String retry = "spring.cloud.loadbalancer.clients.user-service.retry.max-retries-on-next-service-instance";
        Object resends = yaml.getObject().get(retry); // absent from application.yml: the default, one resend
        r.add(retry, () -> String.valueOf(resends == null ? 1 : resends));
        r.add("spring.cloud.discovery.client.simple.instances.unrelated-service[0].uri",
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
        tokenStatus = 200;
        ISSUED.set(0);
        TOKEN_REQUESTS.clear();
        challenge = null;
        REJECTED.clear();
        holdFirst = null;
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
        assertUnavailable(Reason.INVALID_CLIENT_CREDENTIALS);
        assertThat(TOKEN_REQUESTS).hasSize(1);
        assertThat(REQUESTS).isEmpty();
        assertCircuitUntouched();

        tokenStatus = 503;
        assertUnavailable(Reason.TOKEN_ENDPOINT_UNAVAILABLE);
        assertThat(circuit().getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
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

    private CircuitBreaker circuit() {
        return registry.getAllCircuitBreakers().stream()
                .filter(cb -> cb.getName().startsWith("UserServiceClient")).findFirst().orElseThrow();
    }

    private void assertUnavailable(Reason reason) {
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class)
                .hasMessage("Service utilisateur indisponible : " + reason);
    }

    private void assertCircuitUntouched() {
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(circuit().getMetrics().getNumberOfBufferedCalls()).isZero();
    }

    @Test
    void confirmedUnknownUser_isIneligible_andNeverMovesTheCircuit() {
        status = 404;
        body = "{\"code\":\"USER_NOT_FOUND\"}";
        for (int i = 0; i < 6; i++) {
            assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                    .isInstanceOf(ConducteurNonEligibleException.class).hasMessage("Utilisateur inconnu");
        }
        assertThat(HITS.get()).isEqualTo(6);
        assertCircuitUntouched();
    }

    @Test
    void anyOther404_isAnUnavailableDependency_andCounts() {
        status = 404;
        for (String unrecognised : List.of("", "<html>Not Found</html>", "{\"status\":404,\"error\":\"Not Found\"}",
                "{\"code\":\"ROUTE_NOT_FOUND\"}", "[]")) {
            circuit().reset();
            body = unrecognised;
            assertUnavailable(Reason.USER_SERVICE_UNAVAILABLE);
            assertThat(circuit().getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        }
    }

    @Test
    void invalidToken_isEvicted_andOnlyTheNextCallUsesANewOne() {
        body = user(id.toString(), "ACTIF", "[\"CONDUCTEUR\"]");
        REJECTED.add("svc-1");

        assertUnavailable(Reason.SERVICE_TOKEN_REJECTED);
        assertThat(HITS.get()).as("the rejected request is not replayed").isEqualTo(1);

        assertThatCode(() -> verification.verifierConducteurActif(id)).doesNotThrowAnyException();
        assertThat(REQUESTS).last().asString().endsWith("[Bearer svc-2]");
        assertThat(TOKEN_REQUESTS).hasSize(2);
    }

    @Test
    void lateRejectionOfAnOldToken_doesNotEvictTheNewerOne() throws Exception {
        body = user(id.toString(), "ACTIF", "[\"CONDUCTEUR\"]");
        client.getUtilisateur(id); // svc-1 cached
        REJECTED.add("svc-1");
        firstArrived = new CountDownLatch(1);
        holdFirst = new CountDownLatch(1);

        var slow = CompletableFuture.runAsync(() -> client.getUtilisateur(id)); // sent with svc-1, answered last
        assertThat(firstArrived.await(2, TimeUnit.SECONDS)).isTrue();
        assertUnavailable(Reason.SERVICE_TOKEN_REJECTED);                       // evicts svc-1
        circuit().reset(); // the test window is 2 calls: one success and one rejection had opened it
        assertThatCode(() -> client.getUtilisateur(id)).doesNotThrowAnyException(); // obtains svc-2
        holdFirst.countDown();
        assertThatThrownBy(() -> slow.get(3, TimeUnit.SECONDS)).hasRootCauseMessage("SERVICE_TOKEN_REJECTED");

        circuit().reset();
        client.getUtilisateur(id);
        assertThat(REQUESTS).last().asString().endsWith("[Bearer svc-2]");
        assertThat(TOKEN_REQUESTS).hasSize(2);
    }

    @Test
    void insufficientScope_neverRefreshesTheToken_norMovesTheCircuit() {
        status = 403;
        challenge = "Bearer error=\"insufficient_scope\", scope=\"users.driver-verification.read\"";
        for (int i = 0; i < 4; i++) {
            assertUnavailable(Reason.INSUFFICIENT_SCOPE);
        }
        assertThat(TOKEN_REQUESTS).hasSize(1);
        assertThat(REQUESTS).hasSize(4).allMatch(r -> r.endsWith("[Bearer svc-1]"));
        assertCircuitUntouched();
    }

    @Test
    void anUnexplained401Or403_isUnavailable_andKeepsTheToken() {
        body = "{\"error\":\"invalid_token\"}"; // only the standard challenge header is trusted
        status = 401;
        assertUnavailable(Reason.ACCESS_DENIED);
        status = 403;
        assertUnavailable(Reason.ACCESS_DENIED);
        assertThat(TOKEN_REQUESTS).hasSize(1);
    }

    @Test
    void outage_opensTheCircuit_whichClosesAgainOnceUserServiceRecovers() {
        status = 500;
        assertUnavailable(Reason.USER_SERVICE_UNAVAILABLE);
        assertUnavailable(Reason.USER_SERVICE_UNAVAILABLE);
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertUnavailable(Reason.CIRCUIT_OPEN);

        circuit().transitionToHalfOpenState(); // instead of waiting out the open state
        status = 404;
        body = "{\"code\":\"USER_NOT_FOUND\"}";
        assertThatThrownBy(() -> verification.verifierConducteurActif(id))
                .isInstanceOf(ConducteurNonEligibleException.class);
        assertThat(circuit().getState()).as("a business answer decides nothing")
                .isEqualTo(CircuitBreaker.State.HALF_OPEN);

        status = 200;
        body = user(id.toString(), "ACTIF", "[\"CONDUCTEUR\"]");
        verification.verifierConducteurActif(id);
        verification.verifierConducteurActif(id);
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void readableButIncompleteResponse_isUnavailable_andCountsAsACircuitFailure() {
        String subject = "\"keycloakSubject\":\"" + id + "\"";
        for (String incomplete : List.of("", "null", "{}",
                "{" + subject + ",\"roles\":[\"CONDUCTEUR\"]}",
                "{" + subject + ",\"statut\":\"ACTIF\"}",
                "{\"keycloakSubject\":\" \",\"statut\":\"ACTIF\",\"roles\":[]}")) {
            registry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
            body = incomplete;
            assertUnavailable(Reason.INVALID_USER_SERVICE_RESPONSE);
            assertThat(circuit().getMetrics().getNumberOfFailedCalls()).as(incomplete).isEqualTo(1);
            assertThat(circuit().getMetrics().getNumberOfSuccessfulCalls()).as(incomplete).isZero();
        }
        assertUnavailable(Reason.INVALID_USER_SERVICE_RESPONSE);
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    private static RequestPostProcessor driver(UUID subject) {
        return jwt().jwt(token -> token.subject(subject.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_CONDUCTEUR"));
    }

    private int rows(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    @Test
    void timedOutOrIncompleteLookup_is503_sentOnce_writesNothing_andTheNextPublicationSucceeds() throws Exception {
        String vehicle = JsonPath.read(mvc.perform(post("/api/vehicules").with(driver(id))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"marque\":\"Test\",\"modele\":\"Car\",\"plaque\":\"" + UUID.randomUUID()
                                + "\",\"places\":4}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        var publication = post("/api/trajets").with(driver(id)).contentType(MediaType.APPLICATION_JSON)
                .content(("{\"vehiculeId\":\"%s\",\"depart\":\"Tunis\",\"destination\":\"Tabarka\","
                        + "\"dateDepart\":\"%s\",\"prixParPlace\":10,\"placesTotales\":4}").formatted(vehicle,
                        LocalDateTime.now().plusDays(2).truncatedTo(ChronoUnit.SECONDS)));
        int trips = rows("trajet");
        int events = rows("outbox_event");

        body = user(id.toString(), "ACTIF", "[\"CONDUCTEUR\"]");
        delayMs = 2500; // beyond the 1.5 s read timeout
        mvc.perform(publication).andExpect(status().isServiceUnavailable());
        assertThat(HITS.get()).as("lookups sent for one timed-out publication").isEqualTo(1);

        registry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        delayMs = 0;
        body = "{}";
        mvc.perform(publication).andExpect(status().isServiceUnavailable());
        assertThat(rows("trajet")).isEqualTo(trips);
        assertThat(rows("outbox_event")).isEqualTo(events);

        body = user(id.toString(), "ACTIF", "[\"CONDUCTEUR\"]");
        mvc.perform(publication).andExpect(status().isCreated());
        assertThat(HITS.get()).isEqualTo(3);
        assertThat(rows("trajet")).isEqualTo(trips + 1);
        assertThat(rows("outbox_event")).isEqualTo(events + 1);
    }

    public interface UnrelatedClient {
        @GetMapping("/unrelated")
        String ping();
    }

    @Test
    void otherLoadBalancedClients_keepTheirRetry() {
        UnrelatedClient other = new FeignClientBuilder(context)
                .forType(UnrelatedClient.class, "unrelated-service").build();
        delayMs = 2500;

        assertThatThrownBy(other::ping).isInstanceOf(RuntimeException.class);

        assertThat(REQUESTS).containsExactly("GET /unrelated []", "GET /unrelated []");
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
