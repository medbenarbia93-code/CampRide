package tn.esprit.campride.carpooling.keycloak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import feign.RequestInterceptor;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.openfeign.FeignClientBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

/**
 * Publication against a User Service stub that validates real Keycloak service-account tokens. The provisional
 * contract it plays (audience {@code user-service}, client {@code carpooling-user-reader}, scope
 * {@code users.driver-verification.read}) is an assumption until User Service exists. No token is ever printed:
 * assertions on token values compare booleans.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:keycloak_user_it;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.rabbitmq.port=1"})
@ExtendWith(OutputCaptureExtension.class)
class KeycloakUserServiceClientIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String READER = "carpooling-user-reader";
    private static final String READ_SCOPE = "users.driver-verification.read";
    private static final String DRIVER = "00000000-0000-4000-8000-000000000002";

    private static KeycloakServer keycloak;
    private static Stub stub;

    /** What the stub saw and answered for one lookup. */
    private record Lookup(String path, String authorization, int answered) {
        String token() {
            return authorization == null ? "" : authorization.replaceFirst("^Bearer ", "");
        }
    }

    /** Plays User Service: validates signature, issuer, timestamps, audience, client and scope. */
    private static final class Stub implements AutoCloseable {
        final List<Lookup> lookups = new CopyOnWriteArrayList<>();
        final List<String> unrelated = new CopyOnWriteArrayList<>();
        volatile String driverStatus = "ACTIF";
        volatile int forcedStatus; // 0: decided by the token
        volatile boolean unknownUser;
        final Set<String> revoked = ConcurrentHashMap.newKeySet(); // tokens now refused as invalid_token
        final CountDownLatch releaseSlow = new CountDownLatch(1);
        private final ExecutorService threads = Executors.newCachedThreadPool();
        private final HttpServer server;
        private NimbusJwtDecoder decoder;

        Stub() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(threads);
            server.createContext("/api/utilisateurs/", this::lookup);
            server.createContext("/unrelated", exchange -> {
                unrelated.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
                answer(exchange, 200, "");
            });
            server.createContext("/slow-token", exchange -> {
                try {
                    releaseSlow.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                answer(exchange, 500, "");
            });
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void trust(String issuer) {
            decoder = NimbusJwtDecoder.withJwkSetUri(issuer + "/protocol/openid-connect/certs").build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer),
                    new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains("user-service"))));
        }

        int judge(String authorization) {
            if (authorization == null || !authorization.startsWith("Bearer ")
                    || revoked.contains(authorization.substring(7))) {
                return 401;
            }
            try {
                Jwt jwt = decoder.decode(authorization.substring(7));
                boolean allowed = READER.equals(jwt.getClaimAsString("azp"))
                        && List.of(jwt.getClaimAsString("scope").split(" ")).contains(READ_SCOPE);
                return allowed ? 200 : 403;
            } catch (JwtException e) {
                return 401;
            }
        }

        private void lookup(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            int status = forcedStatus != 0 ? forcedStatus : judge(authorization);
            if (status == 200 && unknownUser) {
                lookups.add(new Lookup(path, authorization, 404));
                answer(exchange, 404, "{\"code\":\"USER_NOT_FOUND\"}");
                return;
            }
            lookups.add(new Lookup(path, authorization, status));
            if (forcedStatus == 0 && (status == 401 || status == 403)) { // as a Spring resource server does
                exchange.getResponseHeaders().add("WWW-Authenticate",
                        "Bearer error=\"" + (status == 401 ? "invalid_token" : "insufficient_scope") + "\"");
            }
            answer(exchange, status, status != 200 ? "" : """
                    {"keycloakSubject":"%s","statut":"%s","roles":["CONDUCTEUR"]}"""
                    .formatted(path.substring(path.lastIndexOf('/') + 1), driverStatus));
        }

        private static void answer(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        }

        @Override
        public void close() {
            releaseSlow.countDown();
            server.stop(0);
            threads.shutdownNow();
        }
    }

    /** A second Feign client, built like any other one in this application. */
    public interface UnrelatedClient {
        @GetMapping("/unrelated")
        void ping();
    }

    @BeforeAll
    static void start() throws IOException {
        keycloak = new KeycloakServer();
        stub = new Stub();
        stub.trust(keycloak.issuer());
    }

    @AfterAll
    static void stop() {
        try {
            stub.close();
        } finally {
            keycloak.close();
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        // registration, scope and timeouts exactly as the production application.yml declares them
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource("src/main/resources/application.yml"));
        Properties production = yaml.getObject();
        production.forEach((k, v) -> {
            String key = k.toString();
            if (key.startsWith("spring.security.") || key.startsWith("carpooling.security.")
                    || key.startsWith("carpooling.user-service.") || key.startsWith("resilience4j.")) {
                registry.add(key, () -> v);
            }
        });
        // only the public variable: the token endpoint is the one production derives from it
        registry.add("CARPOOLING_KEYCLOAK_ISSUER_URI", keycloak::issuer);
        registry.add("spring.security.oauth2.client.registration.user-service.client-secret",
                () -> keycloak.clientSecret(READER));
        registry.add("spring.cloud.discovery.client.simple.instances.user-service[0].uri", () -> stub.url());
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationContext context;
    @Autowired CircuitBreakerRegistry breakers;
    @Autowired OAuth2AuthorizedClientService authorizedClients;
    @SpyBean ClientRegistrationRepository registrations; // the production registration, altered per failure case

    private final HttpClient http = HttpClient.newHttpClient();
    private String driverToken;

    @BeforeEach
    void reset() {
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        authorizedClients.removeAuthorizedClient("user-service", READER); // no cached service token
        stub.lookups.clear();
        stub.unrelated.clear();
        stub.driverStatus = "ACTIF";
        stub.forcedStatus = 0;
        stub.unknownUser = false;
        stub.revoked.clear();
        driverToken = keycloak.userToken("campride-web", "conducteur", null);
    }

    // ------------------------------------------------------------------ helpers

    private HttpResponse<String> call(String method, String path, String body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + driverToken)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode json(HttpResponse<String> response) {
        try {
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String vehicle() {
        HttpResponse<String> response = call("POST", "/api/vehicules", """
                {"marque":"Test","modele":"Car","plaque":"%s","places":4}""".formatted(UUID.randomUUID()));
        assertThat(response.statusCode()).isEqualTo(201);
        return json(response).get("id").asText();
    }

    private HttpResponse<String> publish(String vehicleId) {
        return call("POST", "/api/trajets", """
                {"vehiculeId":"%s","depart":"Tunis","destination":"Tabarka","dateDepart":"%s",
                 "prixParPlace":10,"placesTotales":4}""".formatted(vehicleId,
                LocalDateTime.now().plusDays(2).truncatedTo(ChronoUnit.SECONDS)));
    }

    private List<Object> databaseState() {
        List<Object> state = new ArrayList<>();
        for (String table : List.of("vehicule", "trajet", "etape", "blocage_places", "outbox_event",
                "evenement_traite")) {
            state.add(jdbc.queryForList("select * from " + table + " order by id"));
        }
        return state;
    }

    private int rows(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    /** Publication answers {@code status} with the JSON error body and writes neither a trip nor an event. */
    private void assertPublicationRefused(int status, String vehicleId) {
        List<Object> before = databaseState();
        HttpResponse<String> response = publish(vehicleId);
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(json(response).get("status").asInt()).isEqualTo(status);
        assertThat(databaseState()).as("no trip or outbox write").isEqualTo(before);
    }

    private CircuitBreaker circuit() {
        return breakers.getAllCircuitBreakers().stream()
                .filter(cb -> cb.getName().startsWith("UserServiceClient")).findFirst().orElseThrow();
    }

    private void assertCircuitUntouched() {
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(circuit().getMetrics().getNumberOfBufferedCalls()).isZero();
    }

    private int search() {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/trajets")).build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).join().statusCode();
    }

    /** The reason is logged, and nothing that looks like a token. */
    private static void assertDiagnosed(CapturedOutput output, String reason) {
        assertThat(output.getAll().contains("Service utilisateur indisponible : " + reason))
                .as("diagnostic %s logged", reason).isTrue();
        assertThat(output.getAll().contains("eyJ")).as("a token was logged").isFalse();
    }

    private void useRegistration(UnaryOperator<ClientRegistration.Builder> change) {
        ClientRegistration production = registrations.findByRegistrationId("user-service");
        doReturn(change.apply(ClientRegistration.withClientRegistration(production)).build())
                .when(registrations).findByRegistrationId("user-service");
    }

    // ------------------------------------------------------------------ authenticated lookup

    @Test
    void publication_authenticatesAsTheServiceAccount_andLooksUpTheDriverBySubject() {
        String vehicle = vehicle();
        int trips = rows("trajet");
        int events = rows("outbox_event");

        assertThat(publish(vehicle).statusCode()).isEqualTo(201);

        assertThat(rows("trajet")).isEqualTo(trips + 1);
        assertThat(rows("outbox_event")).isEqualTo(events + 1);
        assertThat(stub.lookups).hasSize(1);
        Lookup lookup = stub.lookups.get(0);
        assertThat(lookup.path()).isEqualTo("/api/utilisateurs/" + DRIVER);
        assertThat(lookup.authorization().startsWith("Bearer ")).isTrue();
        assertThat(lookup.answered()).as("signature, issuer, audience, client and scope accepted").isEqualTo(200);
        assertThat(lookup.token().equals(driverToken)).as("driver token forwarded").isFalse();
        Jwt service = NimbusJwtDecoder.withJwkSetUri(keycloak.issuer() + "/protocol/openid-connect/certs").build()
                .decode(lookup.token());
        assertThat(service.getIssuer().toString()).isEqualTo(keycloak.issuer());
        assertThat(service.getAudience()).containsExactly("user-service");
        assertThat(service.getClaimAsString("azp")).isEqualTo(READER);
        assertThat(service.getClaimAsString("scope").split(" ")).contains(READ_SCOPE);
        assertThat(service.getSubject()).as("the lookup uses the driver's sub, not the account's")
                .isNotEqualTo(DRIVER);
    }

    @Test
    void theTokenEndpoint_isDerivedFromTheConfiguredIssuer() {
        assertThat(registrations.findByRegistrationId("user-service").getProviderDetails().getTokenUri())
                .isEqualTo(keycloak.issuer() + "/protocol/openid-connect/token");
    }

    @Test
    void theStub_reallyRejectsOtherTokens() {
        assertThat(stub.judge(null)).isEqualTo(401);
        assertThat(stub.judge("Bearer " + driverToken)).isEqualTo(401); // audience of carpooling
        assertThat(stub.judge("Bearer " + keycloak.serviceToken("booking-service", null))).isEqualTo(401);
    }

    @Test
    void theToken_isReused_thenRenewedBeforeItExpires() {
        String vehicle = vehicle();
        assertThat(publish(vehicle).statusCode()).isEqualTo(201);
        String first = stub.lookups.get(0).token();
        assertThat(publish(vehicle).statusCode()).isEqualTo(201);
        assertThat(stub.lookups.get(1).token().equals(first)).as("cached token reused").isTrue();

        // Spring renews 60 s before expiry; this client's tokens live 70 s
        Instant renewable = NimbusJwtDecoder.withJwkSetUri(keycloak.issuer() + "/protocol/openid-connect/certs")
                .build().decode(first).getExpiresAt().minusSeconds(59);
        while (Instant.now().isBefore(renewable)) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
        }
        assertThat(publish(vehicle).statusCode()).isEqualTo(201);
        String second = stub.lookups.get(2).token();
        assertThat(second.equals(first)).as("token renewed").isFalse();
        assertThat(publish(vehicle).statusCode()).isEqualTo(201);
        assertThat(stub.lookups.get(3).token().equals(second)).as("renewed token reused").isTrue();
    }

    // ------------------------------------------------------------------ failures: 503, nothing sent, nothing written

    @Test
    void wrongClientSecret_yields503_withoutCallingUserService_norOpeningTheCircuit(CapturedOutput output) {
        String vehicle = vehicle();
        String wrong = "wrong-" + UUID.randomUUID();
        useRegistration(r -> r.clientSecret(wrong));
        for (int i = 0; i < 6; i++) { // more than the 5 calls after which failures would open it
            assertPublicationRefused(503, vehicle);
        }
        assertThat(stub.lookups).isEmpty();
        assertCircuitUntouched();
        assertDiagnosed(output, "INVALID_CLIENT_CREDENTIALS");
        assertThat(output.getAll().contains(wrong)).as("secret logged").isFalse();
    }

    @Test
    void unknownScope_isDiagnosed_andDoesNotOpenTheCircuit(CapturedOutput output) {
        String vehicle = vehicle();
        useRegistration(r -> r.scope("scope.inexistant"));
        for (int i = 0; i < 6; i++) {
            assertPublicationRefused(503, vehicle);
        }
        assertThat(stub.lookups).isEmpty();
        assertCircuitUntouched();
        assertDiagnosed(output, "INVALID_SCOPE");
    }

    @Test
    void missingClientSecret_yields503_andPublicTripsStayAvailable() {
        String vehicle = vehicle();
        useRegistration(r -> r.clientSecret(""));
        assertPublicationRefused(503, vehicle);
        assertThat(stub.lookups).isEmpty();
        assertThat(search()).isEqualTo(200);
    }

    @Test
    void unreachableTokenEndpoint_yields503_andOpensTheCircuit(CapturedOutput output) throws IOException {
        String vehicle = vehicle();
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        useRegistration(r -> r.tokenUri("http://127.0.0.1:" + closedPort + "/token"));
        for (int i = 0; i < 5; i++) {
            assertPublicationRefused(503, vehicle);
        }
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(stub.lookups).isEmpty();
        assertDiagnosed(output, "TOKEN_ENDPOINT_UNAVAILABLE");
    }

    @Test
    void silentTokenEndpoint_isAbandonedAfterTheReadTimeout(CapturedOutput output) {
        String vehicle = vehicle();
        useRegistration(r -> r.tokenUri(stub.url() + "/slow-token"));
        long start = System.nanoTime();
        assertPublicationRefused(503, vehicle);
        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .isBetween(Duration.ofSeconds(2), Duration.ofMillis(4500)); // read-timeout PT2S, under the 5 s budget
        assertThat(stub.lookups).isEmpty();
        assertThat(circuit().getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertDiagnosed(output, "TOKEN_ENDPOINT_TIMEOUT");
    }

    @Test
    void aTokenRefusedByUserService_yields503_withNoUnauthenticatedRetry() {
        String vehicle = vehicle();
        for (int refusal : new int[] {401, 403}) {
            breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
            stub.lookups.clear();
            stub.forcedStatus = refusal;
            assertPublicationRefused(503, vehicle);
            assertThat(stub.lookups).singleElement()
                    .satisfies(l -> assertThat(l.authorization().startsWith("Bearer ")).isTrue());
        }
    }

    @Test
    void anIneligibleDriver_isRefused_withoutAnyWrite() {
        String vehicle = vehicle();
        stub.driverStatus = "SUSPENDU";
        assertPublicationRefused(403, vehicle);
        assertThat(stub.lookups).hasSize(1);
    }

    // ------------------------------------------------------------------ circuit and token recovery

    @Test
    void unknownUser_is403_andNeverOpensTheCircuit() {
        String vehicle = vehicle();
        stub.unknownUser = true;
        for (int i = 0; i < 8; i++) {
            assertPublicationRefused(403, vehicle);
        }
        assertThat(stub.lookups).hasSize(8);
        assertCircuitUntouched();
    }

    @Test
    void outage_opensTheCircuit_searchStaysUp_andPublicationRecovers(CapturedOutput output) {
        String vehicle = vehicle();
        stub.forcedStatus = 500;
        for (int i = 0; i < 5; i++) {
            assertPublicationRefused(503, vehicle);
        }
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        stub.forcedStatus = 0; // recovered, but the circuit is still open
        assertPublicationRefused(503, vehicle);
        assertThat(stub.lookups).hasSize(5);
        assertThat(search()).isEqualTo(200);
        assertDiagnosed(output, "USER_SERVICE_UNAVAILABLE");
        assertDiagnosed(output, "CIRCUIT_OPEN");

        circuit().transitionToHalfOpenState(); // instead of waiting 30 s
        for (int i = 0; i < 3; i++) {
            assertThat(publish(vehicle).statusCode()).isEqualTo(201);
        }
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void rejectedCachedToken_isEvicted_andTheNextPublicationUsesAFreshOne(CapturedOutput output) {
        String vehicle = vehicle();
        assertThat(publish(vehicle).statusCode()).isEqualTo(201);
        String first = stub.lookups.get(0).token();
        stub.revoked.add(first);

        assertPublicationRefused(503, vehicle);
        assertThat(stub.lookups).as("no replay within the request").hasSize(2);
        assertThat(publish(vehicle).statusCode()).isEqualTo(201);

        assertThat(stub.lookups.get(2).token().equals(first)).as("same token sent again").isFalse();
        assertDiagnosed(output, "SERVICE_TOKEN_REJECTED");
        assertThat(output.getAll().contains(first)).as("token logged").isFalse();
    }

    @Test
    void tokenWithoutTheReadScope_isInsufficient_andIsNotRefreshed(CapturedOutput output) {
        String vehicle = vehicle();
        useRegistration(r -> r.scope("basic")); // the read scope is optional: not asked, not granted
        for (int i = 0; i < 6; i++) {
            assertPublicationRefused(503, vehicle);
        }
        assertThat(stub.lookups).hasSize(6).allMatch(l -> l.answered() == 403);
        assertThat(stub.lookups.stream().map(Lookup::token).distinct().count()).as("tokens used").isEqualTo(1);
        assertCircuitUntouched();
        assertDiagnosed(output, "INSUFFICIENT_SCOPE");
    }

    // ------------------------------------------------------------------ isolation

    @Test
    void otherFeignClients_neverReceiveTheToken() {
        assertThat(publish(vehicle()).statusCode()).isEqualTo(201); // a token is now cached
        UnrelatedClient other = new FeignClientBuilder(context)
                .forType(UnrelatedClient.class, "unrelated-service").url(stub.url()).build();

        other.ping();

        assertThat(stub.unrelated).containsExactly("null");
        assertThat(context.getBeansOfType(RequestInterceptor.class)).as("no global interceptor").isEmpty();
    }
}
