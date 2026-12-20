package tn.esprit.campride.user.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static tn.esprit.campride.user.keycloak.KeycloakServer.OTHER_WEB;
import static tn.esprit.campride.user.keycloak.KeycloakServer.READER;
import static tn.esprit.campride.user.keycloak.KeycloakServer.VERIFICATION_SCOPE;
import static tn.esprit.campride.user.keycloak.KeycloakServer.WEB;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.esprit.campride.user.UserServiceApplication;

/**
 * Access tokens issued by a real Keycloak, sent over real HTTP to the application started with its PRODUCTION
 * application.yml: the decoder, its discovery and key download, the security rules and the services are the real
 * ones. Only the database (H2 here; MySQL is covered by the {@code MySql*IT} tests) and the issuer address differ.
 */
@ExtendWith(OutputCaptureExtension.class)
class KeycloakAuthenticationIT {

    // the fixed ids of the test realm; the first four are Carpooling's too
    private static final String MEMBRE = "00000000-0000-4000-8000-000000000001";
    private static final String CONDUCTEUR = "00000000-0000-4000-8000-000000000002";
    private static final String ORGANISATEUR = "00000000-0000-4000-8000-000000000004";
    private static final String ADMINISTRATEUR = "00000000-0000-4000-8000-000000000005";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private static KeycloakServer keycloak;
    private static ConfigurableApplicationContext app;
    private static JdbcTemplate jdbc;
    private static String racine;

    @BeforeAll
    static void start() throws IOException {
        keycloak = new KeycloakServer();
        app = new SpringApplicationBuilder(UserServiceApplication.class).run(
                "--spring.config.location=" + productionConfig(),
                "--spring.datasource.url=jdbc:h2:mem:keycloak_it;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.flyway.enabled=false",
                "--spring.jpa.hibernate.ddl-auto=create-drop",
                "--USER_KEYCLOAK_ISSUER_URI=" + keycloak.issuer(), // the variable production reads
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--spring.cloud.config.enabled=false",
                "--spring.cloud.config.import-check.enabled=false",
                "--eureka.client.enabled=false");
        jdbc = app.getBean(JdbcTemplate.class);
        racine = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
        for (String code : List.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR")) {
            jdbc.update("insert into role (id, code, libelle) values (?, ?, ?)",
                    UUID.randomUUID().toString(), code, code);
        }
    }

    private static String productionConfig() throws IOException {
        Enumeration<URL> all = KeycloakAuthenticationIT.class.getClassLoader().getResources("application.yml");
        while (all.hasMoreElements()) {
            URL url = all.nextElement();
            if (url.getPath().contains("/classes/") && !url.getPath().contains("/test-classes/")) {
                return url.toExternalForm();
            }
        }
        throw new IllegalStateException("production application.yml not found on the classpath");
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            app.close();
        }
        if (keycloak != null) {
            keycloak.close();
        }
    }

    @BeforeEach
    void emptyDatabase() {
        jdbc.update("delete from journal_administration");
        jdbc.update("delete from attribution_role");
        jdbc.update("delete from utilisateur");
        jdbc.update("update initialisation_admin set initialise_le = null");
    }

    @AfterEach
    void nothingSensitiveWasLogged(CapturedOutput output) {
        keycloak.assertNothingLeaked(output.getAll());
    }

    // --- helpers ---

    private static HttpResponse<String> call(String method, String path, String token, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(racine + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        try {
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static int status(String method, String path, String token, String body) {
        return call(method, path, token, body).statusCode();
    }

    private static JsonNode json(HttpResponse<String> response) throws IOException {
        return JSON.readTree(response.body());
    }

    private static JsonNode claims(String token) throws IOException {
        return part(token, 1);
    }

    private static JsonNode part(String token, int index) throws IOException {
        return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[index]));
    }

    private static List<String> texts(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(value -> values.add(value.asText()));
        } else if (node.isTextual()) {
            values.add(node.asText());
        }
        return values;
    }

    private static String profile(String subject) {
        return "/api/utilisateurs/" + subject;
    }

    private static void register(String username) {
        assertThat(status("POST", "/api/utilisateurs", keycloak.userToken(username), "{}")).isEqualTo(201);
    }

    private static void grantInDatabase(String subject, String role) {
        assertThat(jdbc.update("insert into attribution_role (utilisateur_id, role_id) select u.id, r.id "
                + "from utilisateur u, role r where u.keycloak_subject = ? and r.code = ?", subject, role)).isOne();
    }

    // --- claim shapes ---

    @Test
    void accessTokensHaveTheClaimsTheServiceReads() throws IOException {
        String person = keycloak.userToken("conducteur");
        String machine = keycloak.machineToken(VERIFICATION_SCOPE);

        JsonNode header = part(person, 0);
        assertThat(header.path("alg").asText()).isEqualTo("RS256");
        assertThat(header.path("typ").asText()).isEqualTo("JWT");
        assertThat(header.path("kid").asText()).isNotBlank();

        JsonNode human = claims(person);
        assertThat(human.path("iss").asText()).isEqualTo(keycloak.issuer());
        assertThat(human.path("sub").asText()).isEqualTo(CONDUCTEUR);
        assertThat(human.path("azp").asText()).isEqualTo(WEB);
        assertThat(texts(human.path("aud"))).containsExactlyInAnyOrder("user-service", "carpooling-service");
        assertThat(human.path("email").asText()).isEqualTo("conducteur@campride.test");
        assertThat(human.path("email_verified").isBoolean()).isTrue();
        assertThat(human.path("email_verified").asBoolean()).isTrue();
        assertThat(human.path("given_name").asText()).isEqualTo("Test");
        assertThat(human.path("family_name").asText()).isEqualTo("conducteur");
        assertThat(texts(human.path("realm_access").path("roles"))).containsExactlyInAnyOrder("MEMBRE", "CONDUCTEUR");

        JsonNode service = claims(machine);
        assertThat(service.path("azp").asText()).isEqualTo(READER);
        assertThat(service.path("aud").isTextual()).as("a single audience is a string").isTrue();
        assertThat(service.path("aud").asText()).isEqualTo("user-service");
        assertThat(service.path("sub").asText()).isNotBlank();
        assertThat(service.path("scope").asText().split(" ")).contains(VERIFICATION_SCOPE);
        assertThat(service.has("realm_access")).isFalse();
        assertThat(service.has("email")).isFalse();

        writeShapes("person (campride-web)", human, "machine (carpooling-user-reader)", service);
    }

    /** Names and types for the report, with values only for claims that identify no one and grant nothing. */
    private static void writeShapes(String firstName, JsonNode first, String secondName, JsonNode second)
            throws IOException {
        List<String> shown = List.of("aud", "azp", "scope", "typ", "realm_access", "email_verified", "acr");
        StringBuilder out = new StringBuilder();
        for (var entry : List.of(java.util.Map.entry(firstName, first), java.util.Map.entry(secondName, second))) {
            out.append(entry.getKey()).append('\n');
            var names = new TreeMap<String, JsonNode>();
            entry.getValue().fields().forEachRemaining(f -> names.put(f.getKey(), f.getValue()));
            names.forEach((name, value) -> out.append("  ").append(name).append(": ")
                    .append(value.getNodeType().name().toLowerCase())
                    .append(shown.contains(name) ? " " + value : "").append('\n'));
        }
        Files.writeString(Path.of("target", "keycloak-claim-shapes.txt"), out, StandardCharsets.UTF_8);
    }

    // --- registration and roles ---

    @Test
    void registrationBuildsTheProfileFromTheToken() throws IOException {
        String token = keycloak.userToken("membre");

        HttpResponse<String> created = call("POST", "/api/utilisateurs", token, "{}");

        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode body = json(created);
        assertThat(body.path("keycloakSubject").asText()).isEqualTo(MEMBRE);
        assertThat(body.path("email").asText()).isEqualTo("membre@campride.test");
        assertThat(body.path("prenom").asText()).isEqualTo("Test");
        assertThat(body.path("nom").asText()).isEqualTo("membre");
        assertThat(texts(body.path("roles"))).containsExactly("MEMBRE");
        assertThat(status("GET", profile(MEMBRE), token, null)).isEqualTo(200);
        assertThat(status("POST", "/api/utilisateurs", token, "{}")).isEqualTo(409);
    }

    @Test
    void realmRolesNeverBecomeBusinessRoles() throws IOException {
        register("membre");
        register("administrateur");
        String admin = keycloak.userToken("administrateur"); // ADMINISTRATEUR in the token only

        assertThat(texts(json(call("GET", profile(ADMINISTRATEUR), admin, null)).path("roles")))
                .containsExactly("MEMBRE");
        assertThat(status("GET", profile(MEMBRE), admin, null)).isEqualTo(403);
        assertThat(status("POST", profile(MEMBRE) + "/roles", admin, "{\"code\":\"CONDUCTEUR\"}")).isEqualTo(403);
    }

    @Test
    void anAdministratorInBothTheRealmAndTheDatabaseActs() throws IOException {
        register("membre");
        register("administrateur");
        register("organisateur");
        grantInDatabase(ADMINISTRATEUR, "ADMINISTRATEUR");
        grantInDatabase(ORGANISATEUR, "ADMINISTRATEUR"); // in the database only
        String admin = keycloak.userToken("administrateur");

        assertThat(status("POST", profile(MEMBRE) + "/roles", admin, "{\"code\":\"CONDUCTEUR\"}")).isEqualTo(201);
        assertThat(status("PATCH", profile(MEMBRE) + "/statut", admin, "{\"statut\":\"SUSPENDU\"}")).isEqualTo(200);
        assertThat(status("GET", profile(MEMBRE), keycloak.userToken("organisateur"), null)).isEqualTo(403);

        JsonNode seenByCarpooling = json(call("GET", profile(MEMBRE),
                keycloak.machineToken(VERIFICATION_SCOPE), null));
        assertThat(seenByCarpooling.path("statut").asText()).isEqualTo("SUSPENDU");
        assertThat(texts(seenByCarpooling.path("roles"))).containsExactly("MEMBRE", "CONDUCTEUR");
    }

    @Test
    void anUnverifiedEmailCannotRegister() throws IOException {
        String token = keycloak.userToken("nonverifie");

        assertThat(claims(token).path("email_verified").asBoolean(true)).isFalse();
        assertThat(status("POST", "/api/utilisateurs", token, "{}")).isEqualTo(403);
        assertThat(jdbc.queryForObject("select count(*) from utilisateur", Long.class)).isZero();
    }

    @Test
    void keycloakItselfAsksForMissingNamesBeforeIssuingAToken() {
        var outcome = keycloak.signIn(keycloak.issuer(), WEB, "sansnom", null);

        assertThat(outcome.access()).isNull();
        assertThat(outcome.error()).isEqualTo("required_action_VERIFY_PROFILE");
    }

    // --- the machine client ---

    @Test
    void theVerificationClientReceivesOnlyTheVerificationFields() throws IOException {
        register("conducteur");
        String machine = keycloak.machineToken(VERIFICATION_SCOPE);

        HttpResponse<String> found = call("GET", profile(CONDUCTEUR), machine, null);

        assertThat(found.statusCode()).isEqualTo(200);
        assertThat(json(found)).isEqualTo(JSON.readTree("{\"keycloakSubject\":\"" + CONDUCTEUR
                + "\",\"statut\":\"ACTIF\",\"roles\":[\"MEMBRE\"]}"));
        HttpResponse<String> unknown = call("GET", profile(MEMBRE), machine, null);
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(json(unknown).path("code").asText()).isEqualTo("USER_NOT_FOUND");
    }

    @Test
    void withoutTheScopeTheVerificationClientIsToldSo() {
        HttpResponse<String> refused = call("GET", profile(MEMBRE), keycloak.machineToken(null), null);

        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(refused.headers().firstValue("www-authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).contains("insufficient_scope"));
    }

    @Test
    void aMachineIsNeverAPersonEvenWithAnAdministratorRole() throws IOException {
        register("membre");
        String machine = keycloak.machineToken(VERIFICATION_SCOPE + " roles");
        assertThat(texts(claims(machine).path("realm_access").path("roles"))).contains("ADMINISTRATEUR");

        assertThat(status("POST", "/api/utilisateurs", machine, "{}")).isEqualTo(403);
        assertThat(status("GET", profile(MEMBRE) + "/roles", machine, null)).isEqualTo(403);
        assertThat(status("POST", profile(MEMBRE) + "/roles", machine, "{\"code\":\"CONDUCTEUR\"}")).isEqualTo(403);
        assertThat(status("DELETE", profile(MEMBRE) + "/roles/MEMBRE", machine, null)).isEqualTo(403);
        assertThat(status("PATCH", profile(MEMBRE) + "/statut", machine, "{\"statut\":\"SUSPENDU\"}")).isEqualTo(403);
        assertThat(status("PATCH", profile(MEMBRE), machine, "{}")).isEqualTo(403);
        assertThat(json(call("GET", profile(MEMBRE), machine, null)).has("email")).isFalse();
    }

    // --- refused tokens ---

    private static void assertInvalidToken(String token) {
        HttpResponse<String> refused = call("GET", profile(MEMBRE), token, null);
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(refused.headers().firstValue("www-authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).contains("invalid_token"));
    }

    @Test
    void anotherAudienceIsRefused() throws IOException {
        var tokens = keycloak.signIn(keycloak.issuer(), OTHER_WEB, "membre", null);
        assertThat(texts(claims(tokens.access()).path("aud"))).containsExactly("carpooling-service");

        assertInvalidToken(tokens.access());
        // an ID token of the frontend is addressed to the frontend, not to this service
        assertInvalidToken(keycloak.signIn(keycloak.issuer(), WEB, "membre", null).id());
    }

    @Test
    void anotherClientIsNobodyEvenWithTheRightAudience() throws IOException {
        register("membre");
        String token = keycloak.signIn(keycloak.issuer(), OTHER_WEB, "membre", "user-service-audience").access();
        assertThat(texts(claims(token).path("aud"))).contains("user-service");

        assertThat(status("GET", profile(MEMBRE), token, null)).isEqualTo(403);
        assertThat(status("PATCH", profile(MEMBRE), token, "{}")).isEqualTo(403);
        assertThat(status("POST", "/api/utilisateurs", token, "{}")).isEqualTo(403);
    }

    @Test
    void anotherIssuerIsRefused() throws IOException {
        String token = keycloak.signIn(keycloak.alternateIssuer(), WEB, "membre", null).access();
        assertThat(claims(token).path("iss").asText()).isEqualTo(keycloak.alternateIssuer());

        assertInvalidToken(token);
    }

    @Test
    void alteredTokensAreRefused() throws IOException {
        register("membre");
        String token = keycloak.userToken("membre");
        assertThat(status("GET", profile(MEMBRE), token, null)).isEqualTo(200);
        String[] parts = token.split("\\.");

        ObjectNode promoted = (ObjectNode) claims(token);
        ((ArrayNode) promoted.with("realm_access").withArray("roles")).add("ADMINISTRATEUR");
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsBytes(promoted));
        assertInvalidToken(parts[0] + "." + payload + "." + parts[2]);

        byte[] signature = Base64.getUrlDecoder().decode(parts[2]);
        signature[0] ^= 1;
        assertInvalidToken(parts[0] + "." + parts[1] + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(signature));

        String none = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        assertInvalidToken(none + "." + parts[1] + ".");
    }

    // --- what the realm itself refuses ---

    @Test
    void theRealmAllowsEachClientOnlyItsOwnFlow() {
        assertThat(keycloak.passwordGrant(WEB, "membre").access()).isNull();
        assertThat(keycloak.clientCredentials(WEB, "none", null).access()).isNull();
        assertThat(keycloak.errorWithoutPkce(WEB)).isEqualTo("invalid_request");
        assertThat(keycloak.signIn(keycloak.issuer(), WEB, "membre", VERIFICATION_SCOPE).error())
                .isEqualTo("invalid_scope");
        assertThat(keycloak.clientCredentials(READER, "wrong", VERIFICATION_SCOPE).access()).isNull();
    }
}
