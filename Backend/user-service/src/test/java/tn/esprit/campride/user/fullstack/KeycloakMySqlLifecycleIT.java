package tn.esprit.campride.user.fullstack;

import static org.assertj.core.api.Assertions.assertThat;
import static tn.esprit.campride.user.keycloak.KeycloakServer.VERIFICATION_SCOPE;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.esprit.campride.user.keycloak.KeycloakServer;
import tn.esprit.campride.user.keycloak.UserServiceApp;
import tn.esprit.campride.user.mysql.MySqlSupport;

/**
 * Real Keycloak and real MySQL in one application: production configuration, security, repositories and Flyway
 * migrations, spoken to over HTTP. Needs both profiles: {@code -Pmysql-it,keycloak-it}. Each test has its own
 * database; the access tokens are kept while the database changes under them, which is the point of several tests.
 */
@ExtendWith(OutputCaptureExtension.class)
class KeycloakMySqlLifecycleIT {

    private static final String MEMBRE = "00000000-0000-4000-8000-000000000001";
    private static final String CONDUCTEUR = "00000000-0000-4000-8000-000000000002";
    private static final String ADMIN = "00000000-0000-4000-8000-000000000005";
    private static final String SECOND_ADMIN = "00000000-0000-4000-8000-000000000009";

    private static final String SUSPEND = "{\"statut\":\"SUSPENDU\"}";
    private static final String REACTIVATE = "{\"statut\":\"ACTIF\"}";
    private static final String DRIVER = "{\"code\":\"CONDUCTEUR\"}";

    private static KeycloakServer keycloak;

    private String database;
    private JdbcTemplate jdbc;
    private ConfigurableApplicationContext app;

    @BeforeAll
    static void startKeycloak() {
        keycloak = new KeycloakServer();
    }

    @AfterAll
    static void stopKeycloak() {
        keycloak.close();
    }

    @BeforeEach
    void startOnAnEmptyDatabase() {
        database = MySqlSupport.emptyDatabase();
        start();
        jdbc = MySqlSupport.jdbc(database);
    }

    @AfterEach
    void stop(CapturedOutput output) {
        app.close();
        keycloak.assertNothingLeaked(output.getAll());
    }

    private void start(String... extra) {
        List<String> args = new ArrayList<>(List.of("--USER_KEYCLOAK_ISSUER_URI=" + keycloak.issuer()));
        args.addAll(List.of(extra));
        app = MySqlSupport.start(database, args.toArray(new String[0]));
    }

    // --- helpers ---

    private HttpResponse<String> call(String method, String path, String token, String body) {
        return UserServiceApp.call(UserServiceApp.address(app), method, path, token, body);
    }

    private int status(String method, String path, String token, String body) {
        return call(method, path, token, body).statusCode();
    }

    private static String profile(String subject) {
        return "/api/utilisateurs/" + subject;
    }

    private String register(String username) {
        String token = keycloak.userToken(username);
        assertThat(status("POST", "/api/utilisateurs", token, "{}")).isEqualTo(201);
        return token;
    }

    private void grantAdministratorInDatabase(String subject) {
        assertThat(jdbc.update("insert into attribution_role (utilisateur_id, role_id) select u.id, r.id "
                + "from utilisateur u, role r where u.keycloak_subject = ? and r.code = 'ADMINISTRATEUR'", subject))
                .isOne();
    }

    private String id(String subject) {
        return jdbc.queryForObject("select id from utilisateur where keycloak_subject = ?", String.class, subject);
    }

    private String statusInDatabase(String subject) {
        return jdbc.queryForObject("select statut from utilisateur where keycloak_subject = ?", String.class, subject);
    }

    private List<String> rolesInDatabase(String subject) {
        return jdbc.queryForList("select r.code from attribution_role a join role r on r.id = a.role_id "
                + "join utilisateur u on u.id = a.utilisateur_id where u.keycloak_subject = ? order by r.code",
                String.class, subject);
    }

    private List<String> journal() {
        return jdbc.query("select action, acteur_id, cible_id, role_code, ancien_statut, nouveau_statut "
                        + "from journal_administration order by date_action",
                (rs, i) -> String.join(" ", rs.getString(1), rs.getString(2), rs.getString(3),
                        String.valueOf(rs.getString(4)), String.valueOf(rs.getString(5)),
                        String.valueOf(rs.getString(6))));
    }

    /** What Carpooling receives, as "STATUT [roles]". */
    private String verification(String subject) {
        HttpResponse<String> answer = call("GET", profile(subject), keycloak.machineToken(VERIFICATION_SCOPE), null);
        assertThat(answer.statusCode()).isEqualTo(200);
        JsonNode body = UserServiceApp.json(answer);
        assertThat(body.size()).isEqualTo(3);
        return body.path("statut").asText() + " " + texts(body.path("roles"));
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }

    private static List<String> tokenRoles(String token) {
        return texts(UserServiceApp.claims(token).path("realm_access").path("roles"));
    }

    /** Every way of administering someone, plus reading them, is refused and nothing moves. */
    private void assertNoAdministrativePower(String token) {
        String before = MySqlSupport.snapshot(database);

        assertThat(status("GET", profile(MEMBRE), token, null)).isEqualTo(403);
        assertThat(status("GET", profile(MEMBRE) + "/roles", token, null)).isEqualTo(403);
        assertThat(status("POST", profile(MEMBRE) + "/roles", token, DRIVER)).isEqualTo(403);
        assertThat(status("DELETE", profile(MEMBRE) + "/roles/MEMBRE", token, null)).isEqualTo(403);
        assertThat(status("PATCH", profile(MEMBRE) + "/statut", token, SUSPEND)).isEqualTo(403);

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
    }

    // --- lifecycle ---

    @Test
    void fromRegistrationToReactivation() {
        assertThat(MySqlSupport.history(database)).containsExactly(
                "1 SQL true", "2 SQL true", "3 SQL true", "4 SQL true");

        // registration: the profile and MEMBRE, once
        String member = register("membre");
        assertThat(statusInDatabase(MEMBRE)).isEqualTo("ACTIF");
        assertThat(rolesInDatabase(MEMBRE)).containsExactly("MEMBRE");
        String registered = MySqlSupport.snapshot(database);
        assertThat(status("POST", "/api/utilisateurs", member, "{}")).isEqualTo(409);
        assertThat(MySqlSupport.snapshot(database)).isEqualTo(registered);

        // consultation and telephone
        assertThat(status("GET", profile(MEMBRE), member, null)).isEqualTo(200);
        assertThat(status("PATCH", profile(MEMBRE), member, "{\"telephone\":\"+21620000000\"}")).isEqualTo(200);
        assertThat(UserServiceApp.json(call("GET", profile(MEMBRE), member, null)).path("telephone").asText())
                .isEqualTo("+21620000000");

        // the first administrator: registers, then the operator restarts with the bootstrap variable
        String admin = register("administrateur");
        assertThat(tokenRoles(admin)).contains("ADMINISTRATEUR");
        assertThat(status("POST", profile(MEMBRE) + "/roles", admin, DRIVER)).isEqualTo(403);
        assertThat(journal()).isEmpty();
        app.close();
        start("--USER_BOOTSTRAP_ADMIN_SUBJECT=" + ADMIN);
        assertThat(rolesInDatabase(ADMIN)).containsExactlyInAnyOrder("MEMBRE", "ADMINISTRATEUR");

        // roles
        assertThat(verification(MEMBRE)).isEqualTo("ACTIF [MEMBRE]");
        assertThat(status("POST", profile(MEMBRE) + "/roles", admin, DRIVER)).isEqualTo(201);
        assertThat(verification(MEMBRE)).isEqualTo("ACTIF [MEMBRE, CONDUCTEUR]");
        assertThat(status("DELETE", profile(MEMBRE) + "/roles/CONDUCTEUR", admin, null)).isEqualTo(204);
        assertThat(verification(MEMBRE)).isEqualTo("ACTIF [MEMBRE]");

        // suspension: the same member token still reads, and changes nothing
        assertThat(status("PATCH", profile(MEMBRE) + "/statut", admin, SUSPEND)).isEqualTo(200);
        assertThat(status("PATCH", profile(MEMBRE) + "/statut", admin, SUSPEND)).isEqualTo(200); // a no-op
        assertThat(verification(MEMBRE)).isEqualTo("SUSPENDU [MEMBRE]");
        String suspended = MySqlSupport.snapshot(database);
        assertThat(status("GET", profile(MEMBRE), member, null)).isEqualTo(200);
        assertThat(status("GET", profile(MEMBRE) + "/roles", member, null)).isEqualTo(200);
        assertThat(status("PATCH", profile(MEMBRE), member, "{\"telephone\":\"+21620000001\"}")).isEqualTo(403);
        assertThat(status("POST", "/api/utilisateurs", member, "{}")).isEqualTo(409);
        assertThat(MySqlSupport.snapshot(database)).isEqualTo(suspended);

        // reactivation
        assertThat(status("PATCH", profile(MEMBRE) + "/statut", admin, REACTIVATE)).isEqualTo(200);
        assertThat(verification(MEMBRE)).isEqualTo("ACTIF [MEMBRE]");
        assertThat(status("PATCH", profile(MEMBRE), member, "{\"telephone\":\"+21620000001\"}")).isEqualTo(200);

        // one entry per change that happened, none for refusals or no-ops
        String a = id(ADMIN);
        String m = id(MEMBRE);
        assertThat(journal()).containsExactly(
                "INITIALISATION_ADMINISTRATEUR SYSTEM " + a + " ADMINISTRATEUR null null",
                "ATTRIBUTION_ROLE " + a + " " + m + " CONDUCTEUR null null",
                "RETRAIT_ROLE " + a + " " + m + " CONDUCTEUR null null",
                "SUSPENSION " + a + " " + m + " null ACTIF SUSPENDU",
                "REACTIVATION " + a + " " + m + " null SUSPENDU ACTIF");
    }

    // --- tokens older than the database ---

    @Test
    void aDemotedAdministratorKeepsTheTokenButNotThePower() {
        register("membre");
        String admin = register("administrateur");
        String second = register("administrateur2");
        grantAdministratorInDatabase(ADMIN);
        grantAdministratorInDatabase(SECOND_ADMIN);
        assertThat(status("GET", profile(MEMBRE), admin, null)).isEqualTo(200);

        assertThat(status("DELETE", profile(ADMIN) + "/roles/ADMINISTRATEUR", second, null)).isEqualTo(204);

        assertThat(tokenRoles(admin)).contains("ADMINISTRATEUR");
        assertNoAdministrativePower(admin);
        assertThat(status("GET", profile(ADMIN), admin, null)).isEqualTo(200); // still a person with a profile
    }

    @Test
    void aSuspendedAdministratorHasNoPowerUntilReactivated() {
        register("membre");
        String admin = register("administrateur");
        String second = register("administrateur2");
        grantAdministratorInDatabase(ADMIN);
        grantAdministratorInDatabase(SECOND_ADMIN);

        assertThat(status("PATCH", profile(ADMIN) + "/statut", second, SUSPEND)).isEqualTo(200);

        assertNoAdministrativePower(admin);
        String suspended = MySqlSupport.snapshot(database);
        assertThat(status("GET", profile(ADMIN), admin, null)).isEqualTo(200);
        assertThat(status("PATCH", profile(ADMIN), admin, "{\"telephone\":\"+21620000002\"}")).isEqualTo(403);
        assertThat(status("PATCH", profile(ADMIN) + "/statut", admin, REACTIVATE)).isEqualTo(403);
        assertThat(MySqlSupport.snapshot(database)).isEqualTo(suspended);

        assertThat(status("PATCH", profile(ADMIN) + "/statut", second, REACTIVATE)).isEqualTo(200);
        assertThat(status("GET", profile(MEMBRE), admin, null)).isEqualTo(200); // the same token
    }

    @Test
    void theDriverRoleCarpoolingSeesIsTheDatabaseOne() {
        String driverInKeycloakOnly = register("conducteur");
        String driverInDatabaseOnly = register("membre");
        String admin = register("administrateur");
        grantAdministratorInDatabase(ADMIN);

        assertThat(status("POST", profile(MEMBRE) + "/roles", admin, DRIVER)).isEqualTo(201);

        assertThat(tokenRoles(driverInKeycloakOnly)).contains("CONDUCTEUR");
        assertThat(verification(CONDUCTEUR)).isEqualTo("ACTIF [MEMBRE]");
        assertThat(tokenRoles(driverInDatabaseOnly)).doesNotContain("CONDUCTEUR");
        assertThat(tokenRoles(keycloak.userToken("membre"))).doesNotContain("CONDUCTEUR"); // nothing is synchronized
        assertThat(verification(MEMBRE)).isEqualTo("ACTIF [MEMBRE, CONDUCTEUR]");
    }

    @Test
    void aMachineStaysAMachineEvenWithAnAdministratorProfile() {
        register("membre");
        register("administrateur");
        grantAdministratorInDatabase(ADMIN);
        String machine = keycloak.machineToken(VERIFICATION_SCOPE + " roles");
        assertThat(tokenRoles(machine)).contains("ADMINISTRATEUR");
        // the worst case: an active administrator profile under the machine account's own subject
        jdbc.update("update utilisateur set keycloak_subject = ? where keycloak_subject = ?",
                UserServiceApp.claims(machine).path("sub").asText(), ADMIN);
        String before = MySqlSupport.snapshot(database);

        assertThat(status("POST", "/api/utilisateurs", machine, "{}")).isEqualTo(403);
        assertThat(status("PATCH", profile(MEMBRE), machine, "{}")).isEqualTo(403);
        assertThat(status("GET", profile(MEMBRE) + "/roles", machine, null)).isEqualTo(403);
        assertThat(status("POST", profile(MEMBRE) + "/roles", machine, DRIVER)).isEqualTo(403);
        assertThat(status("DELETE", profile(MEMBRE) + "/roles/MEMBRE", machine, null)).isEqualTo(403);
        assertThat(status("PATCH", profile(MEMBRE) + "/statut", machine, SUSPEND)).isEqualTo(403);
        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
    }
}
