package tn.esprit.campride.carpooling.keycloak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tn.esprit.campride.carpooling.client.UserServiceClient;
import tn.esprit.campride.carpooling.dto.UserResponseDTO;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static tn.esprit.campride.carpooling.keycloak.KeycloakServer.WRITE_SCOPE;

/**
 * Real Keycloak tokens against the production filter chain, JWT decoder and converters, over real HTTP. Only User
 * Service is stubbed. Refusals are checked against the database: nothing may move.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:keycloak_it;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.rabbitmq.port=1"}) // never reaches a local broker; publisher, listener and expiry are already off
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class KeycloakSecurityIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String USER_ID = "00000000-0000-4000-8000-%012d";
    private static final List<String> REPORT = new ArrayList<>();
    private static final String AUDIENCES = "spring.security.oauth2.resourceserver.jwt.audiences";

    private static KeycloakServer keycloak;
    /** Minted first, checked last: it must be older than the decoder's 60 s clock skew. */
    private static String longExpired;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        // the security settings of the production application.yml (the test one shadows it), except the issuer
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource("src/main/resources/application.yml"));
        Properties production = yaml.getObject();
        production.forEach((k, v) -> {
            String key = k.toString();
            if (key.startsWith("spring.security.") || key.startsWith("carpooling.security.")) {
                registry.add(key, () -> v);
            }
        });
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", keycloak::issuer);
        // never fall back to the test application.yml: without it in production, startup must fail here
        registry.add(AUDIENCES, () -> production.getProperty(AUDIENCES, ""));
    }

    @BeforeAll // runs before the application context is loaded, hence before properties()
    static void start() {
        keycloak = new KeycloakServer();
        longExpired = keycloak.userToken("short-lived-web", "conducteur", null);
    }

    @AfterAll
    static void stop() throws IOException {
        try {
            Files.write(Path.of("target/keycloak-security-report.txt"), REPORT);
        } finally {
            keycloak.close();
        }
    }

    @MockBean UserServiceClient userService;
    @Autowired JwtDecoder decoder; // the production one, built from the issuer
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;

    private final HttpClient http = HttpClient.newHttpClient();
    /** Authorities the production converter produced, seen on the request thread when User Service is called. */
    private final ConcurrentLinkedQueue<List<String>> authoritiesSeen = new ConcurrentLinkedQueue<>();

    @BeforeEach
    void eligibleDrivers() {
        authoritiesSeen.clear();
        when(userService.getUtilisateur(any())).thenAnswer(call -> {
            authoritiesSeen.add(SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority).toList());
            UserResponseDTO user = new UserResponseDTO();
            user.setKeycloakSubject(call.getArgument(0).toString());
            user.setStatut("ACTIF");
            user.setRoles(List.of("CONDUCTEUR"));
            return user;
        });
    }

    // ------------------------------------------------------------------ helpers

    private record Response(int status, JsonNode body, String challenge) {
    }

    private Response call(String method, String path, String token, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<String> r = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(r.statusCode(), r.body().isEmpty() ? null : JSON.readTree(r.body()),
                    r.headers().firstValue("WWW-Authenticate").orElse(null));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String user(int n) {
        return USER_ID.formatted(n);
    }

    private static String driver() {
        return keycloak.userToken("campride-web", "conducteur", null);
    }

    private static String vehicleBody() {
        return """
                {"marque":"Test","modele":"Car","plaque":"%s","places":4}""".formatted(UUID.randomUUID());
    }

    private static String tripBody(String vehicleId) {
        return """
                {"vehiculeId":"%s","depart":"Tunis","destination":"Tabarka","dateDepart":"%s",
                 "prixParPlace":10,"placesTotales":4}""".formatted(vehicleId,
                LocalDateTime.now().plusDays(2).truncatedTo(ChronoUnit.SECONDS));
    }

    private static String holdBody() {
        return """
                {"reservationId":"%s","nombrePlaces":1}""".formatted(UUID.randomUUID());
    }

    private String vehicle(String token) {
        Response r = call("POST", "/api/vehicules", token, vehicleBody());
        assertThat(r.status()).as("vehicle creation").isEqualTo(201);
        return r.body().get("id").asText();
    }

    private String trip() {
        String token = driver();
        Response r = call("POST", "/api/trajets", token, tripBody(vehicle(token)));
        assertThat(r.status()).as("publication").isEqualTo(201);
        return r.body().get("id").asText();
    }

    private Response hold(String token, String tripId) {
        return call("POST", "/api/trajets/" + tripId + "/blocages", token, holdBody());
    }

    private static JsonNode claims(String token) {
        return part(token, 1);
    }

    private static JsonNode part(String token, int index) {
        try {
            return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[index]));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> strings(JsonNode node) { // "aud" may be a string or an array
        List<String> values = new ArrayList<>();
        if (node.isTextual()) {
            values.add(node.asText());
        } else {
            node.forEach(v -> values.add(v.asText()));
        }
        return values;
    }

    private static List<String> realmRoles(String token) {
        return strings(claims(token).path("realm_access").path("roles"));
    }

    private static List<String> scopes(String token) {
        return List.of(claims(token).path("scope").asText().split(" "));
    }

    /** Refused for authentication: 401 with a Bearer challenge, and the production decoder says why. */
    private void assertUnauthenticated(String token, String decoderReason) {
        for (Response r : List.of(call("POST", "/api/vehicules", token, vehicleBody()),
                call("GET", "/api/trajets", token, null))) {
            assertThat(r.status()).isEqualTo(401);
            assertThat(r.challenge()).isEqualTo("Bearer");
        }
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class)
                .hasMessageContaining(decoderReason);
    }

    private static void record(String id, String outcome) {
        REPORT.add(id + " | " + outcome);
    }

    private List<Object> databaseState() {
        List<Object> state = new ArrayList<>();
        for (String table : List.of("vehicule", "trajet", "etape", "blocage_places", "outbox_event",
                "evenement_traite")) {
            state.add(jdbc.queryForList("select * from " + table + " order by id"));
        }
        return state;
    }

    /** Refused with the JSON error body, and nothing in the database moves. */
    private void assertRefused(int status, String what, String method, String path, String token, String body) {
        List<Object> before = databaseState();
        Response r = call(method, path, token, body);
        assertThat(r.status()).as(what).isEqualTo(status);
        assertThat(r.body().get("status").asInt()).isEqualTo(status);
        assertThat(r.body().get("path").asText()).isEqualTo(path);
        assertThat(r.body().get("message").asText()).isNotBlank();
        if (status == 401) {
            assertThat(r.challenge()).isEqualTo("Bearer");
        }
        assertThat(databaseState()).as("database after refusing " + what).isEqualTo(before);
    }

    // ------------------------------------------------------------------ claims

    @Test
    void realTokens_carryTheExpectedClaims() {
        String token = driver();
        JsonNode c = claims(token);
        assertThat(c.get("iss").asText()).isEqualTo(keycloak.issuer());
        assertThat(c.get("sub").asText()).isEqualTo(user(2));
        assertThat(strings(c.get("aud"))).containsExactly("carpooling-service");
        assertThat(c.get("azp").asText()).isEqualTo("campride-web");
        assertThat(c.get("exp").asLong()).isGreaterThan(Instant.now().getEpochSecond());
        assertThat(realmRoles(token)).contains("MEMBRE", "CONDUCTEUR");

        String booking = keycloak.serviceToken("booking-service", WRITE_SCOPE + " carpooling-audience");
        assertThat(claims(booking).get("azp").asText()).isEqualTo("booking-service");
        assertThat(strings(claims(booking).get("aud"))).containsExactly("carpooling-service");
        assertThat(scopes(booking)).contains(WRITE_SCOPE);
        assertThat(UUID.fromString(claims(booking).get("sub").asText())).isNotNull();
        assertThat(realmRoles(booking)).doesNotContain("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR");
        assertThat(scopes(keycloak.serviceToken("booking-service", null))).doesNotContain(WRITE_SCOPE);
        assertThat(claims(keycloak.userToken("no-basic-web", "conducteur", null)).has("sub")).isFalse();
        record("claims", "iss/sub/aud/azp/scope/realm_access.roles as expected; 'sub' comes from the basic scope");
    }

    // ------------------------------------------------------------------ 1-2. anonymous

    @Test
    void publicSearchAndConsultation_needNoToken() {
        String id = trip();
        Response search = call("GET", "/api/trajets", null, null);
        assertThat(search.status()).isEqualTo(200);
        assertThat(search.body().findValuesAsText("id")).contains(id);
        assertThat(call("GET", "/api/trajets/" + id, null, null).status()).isEqualTo(200);
        record("1. anonymous search and consultation", "200");
    }

    @Test
    void protectedEndpoints_refuseAnonymousCalls() {
        String id = trip();
        List<String[]> requests = List.of(
                new String[] {"POST", "/api/vehicules"}, new String[] {"POST", "/api/trajets"},
                new String[] {"PATCH", "/api/trajets/" + id}, new String[] {"DELETE", "/api/trajets/" + id},
                new String[] {"GET", "/api/utilisateurs/" + id + "/vehicules"},
                new String[] {"POST", "/api/trajets/" + id + "/blocages"});
        for (String[] q : requests) {
            assertRefused(401, q[0] + " " + q[1], q[0], q[1], null,
                    q[0].equals("GET") || q[0].equals("DELETE") ? null : "{}");
        }
        record("2. six protected endpoints without a token", "401");
    }

    // ------------------------------------------------------------------ 3-4. invalid tokens

    @Test
    void tamperedAndUnsignedTokens_areRejected() throws Exception {
        String valid = keycloak.userToken("campride-web", "membre", null);
        String[] p = valid.split("\\.");
        int middle = p[2].length() / 2;
        String badSignature = p[0] + "." + p[1] + "." + p[2].substring(0, middle)
                + (p[2].charAt(middle) == 'A' ? 'B' : 'A') + p[2].substring(middle + 1);
        assertUnauthenticated(badSignature, "Invalid signature");

        ObjectNode escalated = (ObjectNode) claims(valid);
        ((ArrayNode) escalated.get("realm_access").get("roles")).add("CONDUCTEUR");
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsBytes(escalated));
        assertUnauthenticated(p[0] + "." + payload + "." + p[2], "Invalid signature");

        String none = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        assertUnauthenticated(none + "." + p[1] + ".", "Unsupported algorithm");
        record("3a. altered signature, self-added role, alg=none", "401, also on the public search");
    }

    @Test
    void aTokenWithAnotherIssuer_isRejected_evenThoughTheSignatureIsValid() {
        String token = keycloak.userTokenFrom(keycloak.alternateIssuer(), "campride-web", "conducteur");
        assertThat(claims(token).get("iss").asText()).isEqualTo(keycloak.alternateIssuer());
        assertThat(part(token, 0).get("kid")).isEqualTo(part(driver(), 0).get("kid")); // same signing key
        assertUnauthenticated(token, "iss");
        record("4. same realm and key, other issuer host", "401 (iss)");
    }

    @Test
    @Order(Integer.MAX_VALUE) // last, so that most of the wait overlaps the other tests
    void expiredTokens_areRejected_afterTheDefaultClockSkew() {
        String justExpired = keycloak.userToken("short-lived-web", "conducteur", null);
        awaitEpochSecond(claims(justExpired).get("exp").asLong() + 2);
        assertThat(call("GET", "/api/utilisateurs/" + user(2) + "/vehicules", justExpired, null).status())
                .as("Spring's default 60 s clock skew").isEqualTo(200);

        awaitEpochSecond(claims(longExpired).get("exp").asLong() + 62);
        assertUnauthenticated(longExpired, "expired");
        record("3b. expired token", "still accepted within 60 s of exp (Spring default), 401 after");
    }

    private static void awaitEpochSecond(long second) {
        while (Instant.now().getEpochSecond() < second) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(200));
        }
    }

    // ------------------------------------------------------------------ 5-6, 13. roles

    @Test
    void usersWithoutTheConducteurRole_areForbiddenOnDriverEndpoints() {
        String id = trip();
        for (String name : List.of("membre", "organisateur", "administrateur")) {
            String token = keycloak.userToken("campride-web", name, null);
            assertRefused(403, name, "POST", "/api/vehicules", token, vehicleBody());
            assertRefused(403, name, "POST", "/api/trajets", token, tripBody(UUID.randomUUID().toString()));
            assertRefused(403, name, "PATCH", "/api/trajets/" + id, token, "{\"prixParPlace\":1}");
            assertRefused(403, name, "DELETE", "/api/trajets/" + id, token, null);
        }
        assertThat(call("GET", "/api/trajets/" + id, null, null).body().get("statut").asText()).isEqualTo("PUBLIE");
        record("5. MEMBRE, ORGANISATEUR, ADMINISTRATEUR on driver endpoints", "403, trip unchanged");
    }

    @Test
    void aConducteur_canPublishUpdateAndCancel() {
        String token = driver();
        String vehicle = vehicle(token);
        Response published = call("POST", "/api/trajets", token, tripBody(vehicle));
        assertThat(published.status()).isEqualTo(201);
        String id = published.body().get("id").asText();
        assertThat(call("PATCH", "/api/trajets/" + id, token, "{\"prixParPlace\":12}").status()).isEqualTo(200);
        assertThat(call("DELETE", "/api/trajets/" + id, token, null).status()).isEqualTo(204);
        record("6. CONDUCTEUR: vehicle, publish, update, cancel", "201, 201, 200, 204");
    }

    @Test
    void rolesComeFromRealmAccessOnly() {
        vehicleAndTrip(driver());
        assertThat(authoritiesSeen).singleElement().satisfies(authorities ->
                assertThat(authorities).contains("ROLE_MEMBRE", "ROLE_CONDUCTEUR")
                        .filteredOn(a -> a.startsWith("ROLE_")).containsExactlyInAnyOrder("ROLE_MEMBRE",
                                "ROLE_CONDUCTEUR"));

        String clientRole = keycloak.userToken("campride-web", "clientrole", null);
        assertThat(strings(claims(clientRole).path("resource_access").path("carpooling-service").path("roles")))
                .containsExactly("CONDUCTEUR");
        assertThat(realmRoles(clientRole)).doesNotContain("CONDUCTEUR");
        assertRefused(403, "client role only", "POST", "/api/vehicules", clientRole, vehicleBody());
        record("13. realm_access.roles vs client role CONDUCTEUR", "only realm roles grant; other Keycloak roles "
                + "are not mapped");
    }

    private void vehicleAndTrip(String token) {
        assertThat(call("POST", "/api/trajets", token, tripBody(vehicle(token))).status()).isEqualTo(201);
    }

    @Test
    void aBusinessFailure_isDistinctFromAnAuthenticationOrRoleFailure() {
        String token = driver();
        String body = tripBody(vehicle(token));
        doThrow(new IllegalStateException("user-service down")).when(userService).getUtilisateur(any());

        assertThat(call("POST", "/api/trajets", null, body).status()).isEqualTo(401);
        assertThat(call("POST", "/api/trajets", keycloak.userToken("campride-web", "membre", null), body).status())
                .isEqualTo(403);
        Response r = call("POST", "/api/trajets", token, body);
        assertThat(r.status()).isEqualTo(503);
        assertThat(r.body().get("message").asText()).containsIgnoringCase("utilisateur");
        record("6b. same publication: anonymous / MEMBRE / CONDUCTEUR with User Service down", "401 / 403 / 503");
    }

    // ------------------------------------------------------------------ 7-8, 14. ownership and identity

    @Test
    void oneDriver_cannotTouchAnotherDriversTripOrVehicle() {
        String owner = driver();
        String vehicle = vehicle(owner);
        String id = call("POST", "/api/trajets", owner, tripBody(vehicle)).body().get("id").asText();
        String other = keycloak.userToken("campride-web", "conducteur2", null);

        assertRefused(403, "update", "PATCH", "/api/trajets/" + id, other, "{\"prixParPlace\":1}");
        assertRefused(403, "cancel", "DELETE", "/api/trajets/" + id, other, null);
        assertRefused(403, "publish with the owner's vehicle", "POST", "/api/trajets", other, tripBody(vehicle));
        assertThat(call("GET", "/api/trajets/" + id, null, null).body().get("statut").asText()).isEqualTo("PUBLIE");
        record("7. another CONDUCTEUR: update, cancel, publish with the owner's vehicle", "403");
    }

    @Test
    void vehicleLists_areReservedToTheirOwner_andTheIdentityIsTheSubject() {
        String owner = driver();
        String vehicle = vehicle(owner);
        String path = "/api/utilisateurs/" + user(2) + "/vehicules";

        Response own = call("GET", path, owner, null);
        assertThat(own.status()).isEqualTo(200);
        assertThat(own.body().findValuesAsText("id")).contains(vehicle);
        assertThat(own.body().findValuesAsText("proprietaireId")).containsOnly(user(2));
        for (String name : List.of("conducteur2", "administrateur", "membre")) {
            assertThat(call("GET", path, keycloak.userToken("campride-web", name, null), null).status())
                    .as(name).isEqualTo(403);
        }
        Response published = call("POST", "/api/trajets", owner, tripBody(vehicle));
        assertThat(published.body().get("conducteurId").asText()).isEqualTo(user(2));
        record("8. own vehicle list / someone else's (also ADMINISTRATEUR)", "200 / 403");
        record("14. owner and driver ids", "equal the token's UUID sub");
    }

    @Test
    void aTokenWithoutSubject_cannotActAsAUser() {
        String token = keycloak.userToken("no-basic-web", "conducteur", null);
        List<Object> before = databaseState();
        // refused after the filter chain (AuthenticatedUser): JSON 401, without a Bearer challenge
        Response r = call("POST", "/api/vehicules", token, vehicleBody());
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.body().get("status").asInt()).isEqualTo(401);
        assertThat(databaseState()).isEqualTo(before);
        record("14b. CONDUCTEUR token without sub (no basic scope)", "401");
    }

    // ------------------------------------------------------------------ 9-12. service authorization and audience

    private static final String AUDIENCE = "carpooling-audience";
    private static final String BOOKING = WRITE_SCOPE + " " + AUDIENCE;

    private static String bookingToken() {
        return keycloak.serviceToken("booking-service", BOOKING);
    }

    private static String holdPath(String tripId) {
        return "/api/trajets/" + tripId + "/blocages";
    }

    @Test
    void theBookingClient_withScopeAndAudience_blocksSeats() {
        String id = trip();
        String token = bookingToken();
        assertThat(claims(token).get("azp").asText()).isEqualTo("booking-service");
        assertThat(strings(claims(token).get("aud"))).containsExactly("carpooling-service");
        assertThat(scopes(token)).contains(WRITE_SCOPE);

        assertThat(hold(token, id).status()).isEqualTo(201);

        assertThat(call("GET", "/api/trajets/" + id, null, null).body().get("placesDisponibles").asInt()).isEqualTo(3);
        record("9. booking-service, scope and audience", "201, one seat taken");
    }

    @Test
    void theBookingClient_stillNeedsTheScope_andUsersCannotGetIt() {
        String id = trip();
        String noScope = keycloak.serviceToken("booking-service", AUDIENCE);
        assertThat(claims(noScope).get("azp").asText()).isEqualTo("booking-service");
        assertThat(scopes(noScope)).doesNotContain(WRITE_SCOPE);
        assertRefused(403, "booking-service without the scope", "POST", holdPath(id), noScope, holdBody());
        for (String name : List.of("conducteur", "membre", "administrateur")) {
            assertRefused(403, name, "POST", holdPath(id), keycloak.userToken("campride-web", name, null), holdBody());
        }
        assertThatThrownBy(() -> keycloak.userToken("campride-web", "membre", WRITE_SCOPE))
                .isInstanceOf(KeycloakServer.TokenRefused.class).hasMessage("invalid_scope");
        record("10. booking-service without the scope, end users", "403; web client asking for it: invalid_scope");
    }

    @Test
    void anotherClient_cannotBlockSeats_evenWithTheScopeAndAudience() {
        String id = trip();
        for (String token : List.of(keycloak.serviceToken("other-service", BOOKING),
                keycloak.userToken("other-web", "membre", BOOKING),
                keycloak.userToken("other-web", "conducteur", BOOKING))) {
            // right scope, right audience: only the client differs
            assertThat(scopes(token)).contains(WRITE_SCOPE);
            assertThat(strings(claims(token).get("aud"))).containsExactly("carpooling-service");
            assertThat(claims(token).get("azp").asText()).isNotEqualTo("booking-service");
            assertRefused(403, claims(token).get("azp").asText(), "POST", holdPath(id), token, holdBody());
        }
        record("11. other service / MEMBRE / CONDUCTEUR token with scope and audience", "403, database unchanged");
    }

    @Test
    void aSeatHold_withoutTheRightAudience_isUnauthenticated() {
        String id = trip();
        String missing = keycloak.serviceToken("booking-service", WRITE_SCOPE);
        String wrong = keycloak.serviceToken("booking-service", WRITE_SCOPE + " other-audience");
        assertThat(claims(missing).has("aud")).isFalse();
        assertThat(strings(claims(wrong).get("aud"))).containsExactly("payment-service");
        for (String token : List.of(missing, wrong)) {
            // right client, right scope: only the audience is wrong
            assertThat(claims(token).get("azp").asText()).isEqualTo("booking-service");
            assertThat(scopes(token)).contains(WRITE_SCOPE);
            assertRefused(401, "audience", "POST", holdPath(id), token, holdBody());
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class)
                    .hasMessageContaining("aud claim");
        }
        record("12a. booking-service with scope, audience missing / another service", "401, database unchanged");
    }

    @Test
    void userEndpoints_withoutTheRightAudience_areUnauthenticated() {
        String id = trip();
        String missing = keycloak.userToken("other-web", "conducteur", null);
        String wrong = keycloak.userToken("other-web", "conducteur", "other-audience");
        assertThat(claims(missing).has("aud")).isFalse();
        assertThat(strings(claims(wrong).get("aud"))).containsExactly("payment-service");
        for (String token : List.of(missing, wrong)) {
            assertThat(realmRoles(token)).contains("CONDUCTEUR");
            assertRefused(401, "audience", "POST", "/api/vehicules", token, vehicleBody());
            assertRefused(401, "audience", "PATCH", "/api/trajets/" + id, token, "{\"prixParPlace\":1}");
            assertRefused(401, "audience", "DELETE", "/api/trajets/" + id, token, null);
            assertUnauthenticated(token, "aud claim"); // the public search too
        }
        record("12b. CONDUCTEUR token, audience missing / another service", "401, also on the public search");
    }

    @Test
    void severalAudiences_areAccepted_whenCarpoolingIsOneOfThem() {
        String id = trip();
        String booking = keycloak.serviceToken("booking-service", BOOKING + " other-audience");
        assertThat(strings(claims(booking).get("aud")))
                .containsExactlyInAnyOrder("carpooling-service", "payment-service");
        assertThat(hold(booking, id).status()).isEqualTo(201);

        String driver = keycloak.userToken("other-web", "conducteur", AUDIENCE + " other-audience");
        assertThat(strings(claims(driver).get("aud"))).hasSize(2);
        assertThat(call("POST", "/api/vehicules", driver, vehicleBody()).status()).isEqualTo(201);

        // a second audience does not help the wrong client
        assertRefused(403, "other client", "POST", holdPath(id),
                keycloak.serviceToken("other-service", BOOKING + " other-audience"), holdBody());
        record("12c. two audiences including carpooling-service", "accepted; client check unaffected");
    }

    @Test
    void theBookingClient_cannotAuthenticateUsers() {
        assertThat(keycloak.bookingUserLoginError("conducteur")).isEqualTo("unauthorized_client");
        assertThat(keycloak.bookingDeviceFlowError()).isEqualTo("unauthorized_client");
        record("booking-service: password grant and device flow", "refused by Keycloak");
    }
}
