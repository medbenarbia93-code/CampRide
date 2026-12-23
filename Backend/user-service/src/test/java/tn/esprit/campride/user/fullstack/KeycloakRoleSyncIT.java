package tn.esprit.campride.user.fullstack;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import tn.esprit.campride.testsupport.HttpGate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.esprit.campride.testsupport.DevTool;
import tn.esprit.campride.testsupport.DevTool.Result;
import tn.esprit.campride.testsupport.RoleSyncTool;
import tn.esprit.campride.user.keycloak.KeycloakServer;
import tn.esprit.campride.user.keycloak.UserServiceApp;
import tn.esprit.campride.user.mysql.MySqlSupport;

/**
 * tools/role-sync against what it really talks to: a disposable Keycloak 25 with the development realm and a disposable
 * MySQL 8.4 with the migrated and seeded {@code user_db_dev}. Fixtures (extra clients, groups, composite roles,
 * assignments) are provisioned with the setup administrator of the container, never with the tool's own credentials.
 * Needs both profiles: {@code -Pmysql-it,keycloak-it}.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class KeycloakRoleSyncIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DB = "user_db_dev";
    private static final String MEMBER = "00000000-0000-4000-8000-000000000001";
    private static final String DRIVER = "00000000-0000-4000-8000-000000000002";
    private static final String SUSPENDED = "00000000-0000-4000-8000-000000000003";
    private static final String ORGANIZER = "00000000-0000-4000-8000-000000000004";
    private static final String ADMIN = "00000000-0000-4000-8000-000000000005";
    private static final String NIL = "00000000-0000-0000-0000-000000000000";
    private static final String CLIENT = "campride-role-sync";

    @TempDir
    static Path generated;
    @TempDir
    static Path reports;

    private static KeycloakServer keycloak;
    private static ConfigurableApplicationContext app;
    private static String syncSecret;
    private static String readerSecret;
    private static String dbPassword;
    private static String dbAccount;
    private static int reportNumber;
    private static String realmManagementId;

    @BeforeAll
    static void buildTheEnvironment() throws Exception {
        DevTool.Result tool = DevTool.run(Map.of(), "init", "--out", generated.toString(), "--with-role-sync");
        assertThat(tool.exit()).as(tool.err()).isZero();
        Map<String, String> credentials = new HashMap<>();
        for (String line : Files.readAllLines(generated.resolve("credentials.env"))) {
            if (!line.startsWith("#") && line.contains("=")) {
                credentials.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
            }
        }
        syncSecret = credentials.get("DEV_ROLESYNC_SECRET");
        readerSecret = credentials.get("DEV_READER_SECRET");
        keycloak = KeycloakServer.development(generated, null);

        MySqlSupport.recreate(DB);
        String url = "--USER_KEYCLOAK_ISSUER_URI=" + keycloak.issuer();
        MySqlSupport.start(DB, url).close(); // the service itself migrates the empty database
        MySqlSupport.MYSQL.copyFileToContainer(org.testcontainers.utility.MountableFile
                .forHostPath(generated.resolve("dev-seed.sql")), "/tmp/dev-seed.sql");
        var seeded = MySqlSupport.MYSQL.execInContainer("sh", "-c", "MYSQL_PWD=campride mysql -u campride "
                + "--init-command=\"SET @campride_dev_seed='development-database'\" " + DB + " < /tmp/dev-seed.sql");
        assertThat(seeded.getExitCode()).as(seeded.getStderr()).isZero();
        app = MySqlSupport.start(DB, url, "--USER_BOOTSTRAP_ADMIN_SUBJECT=" + ADMIN);

        // the dedicated read-only account, created exactly as documented: the tool prints the SQL, a DBA runs it
        dbAccount = "campride_rolesync_ro";
        Result sql = RoleSyncTool.run(Map.of(), "print-db-account-sql", "--database", DB, "--account", dbAccount);
        assertThat(sql.exit()).as(sql.err()).isZero();
        try (Connection root = DriverManager.getConnection(MySqlSupport.url(DB), "root", MySqlSupport.MYSQL.getPassword());
             Statement statement = root.createStatement()) {
            for (String command : sql.out().replaceAll("(?m)^--.*$", "").split(";\\s*\\n")) {
                if (command.isBlank()) {
                    continue;
                }
                if (statement.execute(command) && command.contains("CREATE USER")) {
                    try (ResultSet generatedPassword = statement.getResultSet()) {
                        assertThat(generatedPassword.next()).isTrue();
                        dbPassword = generatedPassword.getString("generated password");
                    }
                }
            }
        }
        assertThat(dbPassword).isNotBlank();
        realmManagementId = keycloak.setup("GET", "/clients?clientId=realm-management", null).get(0).path("id").asText();
    }

    @AfterAll
    static void destroyTheEnvironment() {
        if (app != null) {
            app.close();
        }
        if (keycloak != null) {
            keycloak.close();
        }
    }

    // --- running the tool ---

    private static Map<String, String> env(String clientId, String clientSecret, String dbUser, String dbSecret) {
        Map<String, String> env = new HashMap<>();
        env.put("ROLESYNC_KC_CLIENT_ID", clientId);
        env.put("ROLESYNC_KC_CLIENT_SECRET", clientSecret);
        env.put("ROLESYNC_DB_URL", MySqlSupport.url(DB));
        env.put("ROLESYNC_DB_USER", dbUser);
        env.put("ROLESYNC_DB_PASSWORD", dbSecret);
        return env;
    }

    private static List<String> target(String command, String... extra) {
        List<String> arguments = new ArrayList<>(List.of(command, "--keycloak-url", keycloak.baseUrl(), "--realm",
                "campride", "--expect-issuer", keycloak.issuer(), "--expect-database", DB));
        arguments.addAll(List.of(extra));
        return arguments;
    }

    private static Result run(Map<String, String> env, String command, String... extra) {
        Result result = RoleSyncTool.run(env, target(command, extra).toArray(new String[0]));
        keycloak.assertNothingLeaked(result.out() + result.err());
        assertThat(result.out() + result.err()).doesNotContain(syncSecret).doesNotContain(dbPassword)
                .doesNotContain("eyJ").doesNotContain("@campride.test");
        return result;
    }

    private static Result check(String... extra) {
        return run(env(CLIENT, syncSecret, dbAccount, dbPassword), "check-access", extra);
    }

    private static Path lastReport;

    private static Result plan(String... extra) {
        lastReport = reports.resolve("plan-" + (++reportNumber) + ".json");
        List<String> arguments = new ArrayList<>(List.of("--out", lastReport.toString()));
        arguments.addAll(List.of(extra));
        return run(env(CLIENT, syncSecret, dbAccount, dbPassword), "plan", arguments.toArray(new String[0]));
    }

    private static JsonNode report() throws Exception {
        return JSON.readTree(Files.readString(lastReport));
    }

    private static JsonNode finding(JsonNode report, String code) {
        for (JsonNode f : report.path("findings")) {
            if (f.path("code").asText().equals(code)) {
                return f;
            }
        }
        throw new AssertionError("no " + code + " in " + report.path("findings"));
    }

    private static List<String> operations(JsonNode report) {
        List<String> list = new ArrayList<>();
        report.path("operations").forEach(op -> list.add(op.path("action").asText() + " " + op.path("role").asText()
                + " " + op.path("subject").asText().substring(24)));
        return list;
    }

    // --- fixtures, with the setup administrator of the disposable container ---

    private static JsonNode role(String name) {
        return keycloak.setup("GET", "/roles/" + name, null);
    }

    private static void grant(String user, String role) {
        keycloak.setup("POST", "/users/" + user + "/role-mappings/realm", List.of(role(role)));
    }

    private static void revoke(String user, String role) {
        keycloak.setup("DELETE", "/users/" + user + "/role-mappings/realm", List.of(role(role)));
    }

    private static String groupId(String name) {
        return keycloak.setup("GET", "/groups?search=" + name + "&exact=true", null).get(0).path("id").asText();
    }

    private static String clientUuid(String clientId) {
        return keycloak.setup("GET", "/clients?clientId=" + clientId, null).get(0).path("id").asText();
    }

    /** A disposable service-account client with exactly these realm-management roles; returns its secret. */
    private static String clientWith(String clientId, boolean fullScope, List<String> managementRoles) {
        String secret = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientId", clientId);
        body.put("enabled", true);
        body.put("publicClient", false);
        body.put("secret", secret);
        body.put("serviceAccountsEnabled", true);
        body.put("standardFlowEnabled", false);
        body.put("directAccessGrantsEnabled", false);
        body.put("fullScopeAllowed", fullScope);
        body.put("defaultClientScopes", List.of("basic", "roles"));
        keycloak.setup("POST", "/clients", body);
        String uuid = clientUuid(clientId);
        String serviceAccount = keycloak.setup("GET", "/clients/" + uuid + "/service-account-user", null).path("id").asText();
        List<JsonNode> roles = new ArrayList<>();
        for (String name : managementRoles) {
            roles.add(keycloak.setup("GET", "/clients/" + realmManagementId + "/roles/" + name, null));
        }
        if (!roles.isEmpty()) {
            keycloak.setup("POST", "/users/" + serviceAccount + "/role-mappings/clients/" + realmManagementId, roles);
            if (!fullScope) {
                keycloak.setup("POST", "/clients/" + uuid + "/scope-mappings/clients/" + realmManagementId, roles);
            }
        }
        return secret;
    }

    private static String serviceAccountOf(String clientId) {
        return keycloak.setup("GET", "/clients/" + clientUuid(clientId) + "/service-account-user", null).path("id").asText();
    }

    // === the permission matrix ===

    @Test
    @Order(1)
    void theDedicatedClientHasExactlyWhatReadingNeedsAndTheTargetIsVerified() {
        Result result = check();

        assertThat(result.exit()).as(result.err()).isZero();
        assertThat(result.out()).contains("OK     realm").contains("OK     account effective roles")
                .contains("OK     database user_db_dev").doesNotContain("DENIED")
                .contains("the client is read-only and sufficient");
    }

    @Test
    @Order(2)
    void theTokenOfTheSyncClientCarriesNothingButReadingAndTheServiceRefusesIt() throws Exception {
        var token = keycloak.clientCredentials(CLIENT, syncSecret, null);
        JsonNode claims = JSON.readTree(java.util.Base64.getUrlDecoder().decode(token.access().split("\\.")[1]));

        assertThat(claims.path("azp").asText()).isEqualTo(CLIENT);
        assertThat(claims.has("realm_access")).isFalse();
        List<String> roles = new ArrayList<>();
        claims.path("resource_access").path("realm-management").path("roles").forEach(r -> roles.add(r.asText()));
        assertThat(roles).containsExactlyInAnyOrder("view-users", "view-realm", "query-users", "query-groups");
        assertThat(claims.path("aud").toString()).isEqualTo("\"realm-management\"");
        assertThat(claims.path("exp").asLong() - claims.path("iat").asLong()).isLessThanOrEqualTo(60);
        // and the User Service, which would accept a token for it, accepts none of this one
        int status = UserServiceApp.call(UserServiceApp.address(app), "GET", "/api/utilisateurs/" + MEMBER,
                token.access(), null).statusCode();
        assertThat(status).isIn(401, 403);
    }

    @Test
    @Order(3)
    void everyOtherPermissionSetIsRefusedWithItsOwnReason() {
        Map<String, List<String>> insufficient = new LinkedHashMap<>();
        insufficient.put("rs-none", List.of());
        insufficient.put("rs-realm-only", List.of("view-realm"));
        insufficient.put("rs-users-only", List.of("view-users"));
        insufficient.put("rs-query-only", List.of("query-users", "query-groups"));
        for (var entry : insufficient.entrySet()) {
            String secret = clientWith(entry.getKey(), false, entry.getValue());
            Result result = run(env(entry.getKey(), secret, dbAccount, dbPassword), "check-access");
            assertThat(result.exit()).as(entry.getKey() + ": " + result.err()).isEqualTo(4);
            assertThat(result.err()).as(entry.getKey()).contains("MISSING_PERMISSION");
        }
        Map<String, List<String>> excessive = new LinkedHashMap<>();
        excessive.put("rs-with-clients", List.of("view-users", "view-realm", "view-clients")); // would show every client secret
        excessive.put("rs-with-manage", List.of("view-users", "view-realm", "manage-users"));
        excessive.put("rs-with-groups", List.of("view-users", "view-realm", "manage-realm"));
        for (var entry : excessive.entrySet()) {
            String secret = clientWith(entry.getKey(), false, entry.getValue());
            Result result = run(env(entry.getKey(), secret, dbAccount, dbPassword), "check-access");
            assertThat(result.exit()).as(entry.getKey() + ": " + result.err()).isEqualTo(4);
            assertThat(result.err()).as(entry.getKey()).contains("EXCESS_PRIVILEGES");
            assertThat(result.out() + result.err()).doesNotContain(secret);
        }
    }

    @Test
    @Order(4)
    void aClientCarryingABusinessRoleOrAServiceAudienceIsNotADedicatedClient() {
        String secret = clientWith("rs-with-business-role", true, List.of("view-users", "view-realm"));
        keycloak.setup("POST", "/users/" + serviceAccountOf("rs-with-business-role") + "/role-mappings/realm",
                List.of(role("CONDUCTEUR")));
        Result business = run(env("rs-with-business-role", secret, dbAccount, dbPassword), "check-access");
        assertThat(business.exit()).isEqualTo(4);
        assertThat(business.err()).contains("BUSINESS_ROLES_ON_SYNC_CLIENT");
        // (the account of that client now holds a business role without a profile: that is also what a plan would report)
        keycloak.setup("DELETE", "/clients/" + clientUuid("rs-with-business-role"), null);

        // Carpooling's own machine client: its token is meant for the User Service
        Result reader = run(env(KeycloakServer.READER, readerSecret, dbAccount, dbPassword), "check-access");
        assertThat(reader.exit()).isEqualTo(4);
        assertThat(reader.err()).containsAnyOf("AUDIENCE_NOT_ISOLATED", "MISSING_PERMISSION");

        // the secret of one client is never accepted for another
        Result mixed = run(env(CLIENT, readerSecret, dbAccount, dbPassword), "check-access");
        assertThat(mixed.exit()).isEqualTo(1);
        assertThat(mixed.err()).contains("token request was refused");
    }

    @Test
    @Order(5)
    void aWriteCapableClientCanWriteButTheReadOnlyOneCannotWhichWeCheckThroughKeycloakAdminEvents() throws Exception {
        // positive control: with manage-users a role mapping is written and Keycloak records it
        keycloak.setup("PUT", "", Map.of("adminEventsEnabled", true, "adminEventsDetailsEnabled", false));
        String writer = clientWith("rs-writer", false, List.of("manage-users", "view-users", "view-realm"));
        String viewer = syncSecret;
        String writerToken = keycloak.clientCredentials("rs-writer", writer, null).access();
        String viewerToken = keycloak.clientCredentials(CLIENT, viewer, null).access();
        String path = keycloak.issuer().replace("/realms/campride", "/admin/realms/campride") + "/users/" + MEMBER
                + "/role-mappings/realm";
        String body = JSON.writeValueAsString(List.of(role("ORGANISATEUR")));
        assertThat(rawStatus("POST", path, viewerToken, body)).isEqualTo(403);
        assertThat(rawStatus("POST", path, writerToken, body)).isEqualTo(204);
        assertThat(rawStatus("DELETE", path, writerToken, body)).isEqualTo(204);
        assertThat(eventsOf("rs-writer")).as("the control shows that writes are recorded").isGreaterThanOrEqualTo(2);
        assertThat(eventsOf(CLIENT)).as("a refused write leaves no trace").isZero();
    }

    private static int rawStatus(String method, String url, String token, String body) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method(method, java.net.http.HttpRequest.BodyPublishers.ofString(body)).build();
        return java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString())
                .statusCode();
    }

    private static int eventsOf(String clientId) {
        return keycloak.setup("GET", "/admin-events?authClient=" + clientUuid(clientId) + "&max=500", null).size();
    }

    // === plans ===

    @Test
    @Order(10)
    void aConvergedDevelopmentRealmNeedsNothingAndTheReportIsPrivate() throws Exception {
        String before = MySqlSupport.snapshot(DB);

        Result result = plan();

        assertThat(result.exit()).as(result.err() + result.out()).isZero();
        JsonNode report = report();
        assertThat(report.path("operations")).isEmpty();
        assertThat(report.path("findings")).isEmpty();
        assertThat(report.path("mode").asText()).contains("nothing was changed");
        assertThat(report.path("target").path("database").asText()).isEqualTo(DB);
        assertThat(report.path("target").path("flywayVersion").asText()).isNotBlank();
        assertThat(report.path("adminSafety").path("usableNow").asInt()).isEqualTo(1);
        assertThat(report.path("baseline").path("fingerprint").asText()).hasSize(64);
        assertThat(report.path("baseline").path("administrationJournal").path("entries").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(report.path("baseline").path("administrationJournal").path("note").asText())
                .contains("informational").contains("does not prove");
        assertThat(java.time.Instant.parse(report.path("expiresAt").asText()))
                .isEqualTo(java.time.Instant.parse(report.path("generatedAt").asText()).plusSeconds(15 * 60));
        assertThat(Files.getPosixFilePermissions(lastReport))
                .containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        // nothing a person could be recognised by, and nothing secret
        String text = Files.readString(lastReport);
        assertThat(text).doesNotContain("@").doesNotContain("campride.test").doesNotContain("Dev ").doesNotContain("Membre")
                .doesNotContain("Conducteur ").doesNotContain(syncSecret).doesNotContain(dbPassword).doesNotContain("eyJ")
                .doesNotContain("password").doesNotContain("secret");
        assertThat(MySqlSupport.snapshot(DB)).as("the plan read user_db and wrote nothing").isEqualTo(before);

        // an existing report is never silently replaced
        String content = Files.readString(lastReport);
        Map<String, String> env = env(CLIENT, syncSecret, dbAccount, dbPassword);
        Result again = run(env, "plan", "--out", lastReport.toString());
        assertThat(again.exit()).isEqualTo(1);
        assertThat(again.err()).contains("--overwrite");
        assertThat(Files.readString(lastReport)).isEqualTo(content);
        assertThat(run(env, "plan", "--out", lastReport.toString(), "--overwrite").exit()).isZero();
    }

    @Test
    @Order(11)
    void differencesAreProposedInTheRightOrderAndNothingIsChanged() throws Exception {
        revoke(DRIVER, "CONDUCTEUR");
        grant(MEMBER, "ORGANISATEUR");
        try {
            Result result = plan();

            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(2);
            JsonNode report = report();
            assertThat(operations(report)).containsExactly("ADD CONDUCTEUR 000000000002", "REMOVE ORGANISATEUR 000000000001");
            assertThat(report.path("operations").get(0).path("phase").asInt())
                    .isLessThan(report.path("operations").get(1).path("phase").asInt());
            assertThat(result.out()).contains("ADD").contains("REMOVE");
            // still exactly as the test left it: the tool did not touch Keycloak
            assertThat(keycloak.setup("GET", "/users/" + DRIVER + "/role-mappings/realm", null).toString())
                    .doesNotContain("CONDUCTEUR");
            assertThat(keycloak.setup("GET", "/users/" + MEMBER + "/role-mappings/realm", null).toString())
                    .contains("ORGANISATEUR");
            // a subject filter limits the operations, not the safety analysis
            Result filtered = plan("--subject", DRIVER);
            assertThat(filtered.exit()).isEqualTo(2);
            assertThat(operations(report())).containsExactly("ADD CONDUCTEUR 000000000002");
            assertThat(report().path("adminSafety").path("usableNow").asInt()).isEqualTo(1);
            // redaction hides the identifiers in the printed summary, not in the report
            Result redacted = plan("--redact");
            assertThat(redacted.out()).doesNotContain(DRIVER);
        } finally {
            grant(DRIVER, "CONDUCTEUR");
            revoke(MEMBER, "ORGANISATEUR");
        }
        assertThat(plan().exit()).isZero();
    }

    @Test
    @Order(12)
    void aRoleHeldThroughNestedGroupsIsReportedWithItsSourceAndNeverProposedForRemoval() throws Exception {
        keycloak.setup("POST", "/groups", Map.of("name", "rs-parent"));
        String parent = groupId("rs-parent");
        keycloak.setup("POST", "/groups/" + parent + "/children", Map.of("name", "rs-child"));
        String child = keycloak.setup("GET", "/groups/" + parent + "/children", null).get(0).path("id").asText();
        try {
            keycloak.setup("POST", "/groups/" + parent + "/role-mappings/realm", List.of(role("ORGANISATEUR")));
            keycloak.setup("PUT", "/users/" + MEMBER + "/groups/" + child, null);

            Result result = plan();

            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(3);
            JsonNode report = report();
            assertThat(operations(report)).isEmpty();
            JsonNode conflict = finding(report, "INHERITED_ONLY_NOT_IN_DATABASE");
            assertThat(conflict.path("subject").asText()).isEqualTo(MEMBER);
            assertThat(conflict.path("role").asText()).isEqualTo("ORGANISATEUR");
            assertThat(conflict.path("sources").toString()).contains("/rs-parent"); // found on the ancestor of its group
        } finally {
            keycloak.setup("PUT", "/users/" + MEMBER, Map.of("enabled", true)); // no-op: keeps the call shape simple
            keycloak.setup("DELETE", "/users/" + MEMBER + "/groups/" + child, null);
            keycloak.setup("DELETE", "/groups/" + parent, null);
        }
        assertThat(plan().exit()).isZero();
    }

    @Test
    @Order(13)
    void aRoleHeldThroughNestedCompositeRolesIsReported() throws Exception {
        keycloak.setup("POST", "/roles", Map.of("name", "rs-inner", "composite", false));
        keycloak.setup("POST", "/roles", Map.of("name", "rs-outer", "composite", false));
        try {
            keycloak.setup("POST", "/roles/rs-inner/composites", List.of(role("CONDUCTEUR")));
            keycloak.setup("POST", "/roles/rs-outer/composites", List.of(role("rs-inner")));
            grant(ORGANIZER, "rs-outer");

            Result result = plan();

            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(3);
            JsonNode conflict = finding(report(), "INHERITED_ONLY_NOT_IN_DATABASE");
            assertThat(conflict.path("subject").asText()).isEqualTo(ORGANIZER);
            assertThat(conflict.path("role").asText()).isEqualTo("CONDUCTEUR");
            assertThat(conflict.path("sources").toString()).contains("rs-outer");
            assertThat(operations(report())).isEmpty();
        } finally {
            revoke(ORGANIZER, "rs-outer");
            keycloak.setup("DELETE", "/roles/rs-outer", null);
            keycloak.setup("DELETE", "/roles/rs-inner", null);
        }
        assertThat(plan().exit()).isZero();
    }

    @Test
    @Order(14)
    void aRoleHeldThroughAClientCompositeIsStillSeenEvenThoughItCannotBeOpened() throws Exception {
        String clientUuid = clientUuid("user-service");
        keycloak.setup("POST", "/clients/" + clientUuid + "/roles", Map.of("name", "rs-bundle"));
        JsonNode bundle = keycloak.setup("GET", "/clients/" + clientUuid + "/roles/rs-bundle", null);
        try {
            keycloak.setup("POST", "/clients/" + clientUuid + "/roles/rs-bundle/composites", List.of(role("ADMINISTRATEUR")));
            keycloak.setup("POST", "/users/" + MEMBER + "/role-mappings/clients/" + clientUuid, List.of(bundle));

            Result result = plan();

            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(3);
            JsonNode conflict = finding(report(), "INHERITED_ONLY_NOT_IN_DATABASE");
            assertThat(conflict.path("subject").asText()).isEqualTo(MEMBER);
            assertThat(conflict.path("role").asText()).isEqualTo("ADMINISTRATEUR");
            assertThat(operations(report())).isEmpty();
        } finally {
            keycloak.setup("DELETE", "/users/" + MEMBER + "/role-mappings/clients/" + clientUuid, List.of(bundle));
            keycloak.setup("DELETE", "/clients/" + clientUuid + "/roles/rs-bundle", null);
        }
        assertThat(plan().exit()).isZero();
    }

    @Test
    @Order(15)
    void aRealmWhoseDefaultRoleOrCompositesGrantManagedRolesIsBlockedAsAWhole() throws Exception {
        String defaultRoleId = JSON.readTree(keycloak.setup("GET", "", null).toString()).path("defaultRole").path("id").asText();
        keycloak.setup("POST", "/roles-by-id/" + defaultRoleId + "/composites", List.of(role("CONDUCTEUR")));
        try {
            Result result = plan();
            assertThat(result.exit()).isEqualTo(3);
            assertThat(finding(report(), "REALM_INHERITANCE_DEFAULT_ROLE").path("severity").asText()).isEqualTo("BLOCKED");
            assertThat(operations(report())).isEmpty();
        } finally {
            keycloak.setup("DELETE", "/roles-by-id/" + defaultRoleId + "/composites", List.of(role("CONDUCTEUR")));
        }
        keycloak.setup("POST", "/roles/ADMINISTRATEUR/composites", List.of(role("MEMBRE")));
        try {
            Result result = plan();
            assertThat(result.exit()).isEqualTo(3);
            assertThat(finding(report(), "REALM_INHERITANCE_COMPOSITE").path("role").asText()).isEqualTo("ADMINISTRATEUR");
        } finally {
            keycloak.setup("DELETE", "/roles/ADMINISTRATEUR/composites", List.of(role("MEMBRE")));
        }
        assertThat(plan().exit()).isZero();
    }

    @Test
    @Order(16)
    void administratorSafetyIsGlobalAndNeverDemotesWithoutAUsableAdministrator() throws Exception {
        keycloak.setup("PUT", "/users/" + ADMIN, Map.of("enabled", false));
        grant(MEMBER, "ADMINISTRATEUR");
        try {
            for (String[] filter : new String[][] {{}, {"--subject", MEMBER}}) {
                Result result = plan(filter);

                assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(3);
                JsonNode report = report();
                assertThat(operations(report)).as("no administrator removal without a usable administrator").isEmpty();
                assertThat(finding(report, "ADMIN_REMOVAL_REFUSED_NO_USABLE_ADMIN").path("subject").asText()).isEqualTo(MEMBER);
                assertThat(report.path("adminSafety").path("usableNow").asInt()).isZero();
            }
        } finally {
            keycloak.setup("PUT", "/users/" + ADMIN, Map.of("enabled", true));
            revoke(MEMBER, "ADMINISTRATEUR");
        }
        // with the administrator usable, the same extra grant is an ordinary, acknowledged removal
        grant(MEMBER, "ADMINISTRATEUR");
        try {
            Result result = plan("--subject", MEMBER);
            assertThat(result.exit()).isEqualTo(2);
            JsonNode removal = report().path("operations").get(0);
            assertThat(removal.path("action").asText()).isEqualTo("REMOVE");
            assertThat(removal.path("requires").toString()).contains("admin:" + MEMBER);
        } finally {
            revoke(MEMBER, "ADMINISTRATEUR");
        }
    }

    @Test
    @Order(17)
    void profilesWithoutAKeycloakAccountAreReportedAndAMismatchedTargetIsRefused() throws Exception {
        JdbcTemplate jdbc = MySqlSupport.jdbc(DB);
        List<String> strangers = new ArrayList<>();
        try {
            addProfile(jdbc, strangers);
            Result result = plan();
            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(3);
            assertThat(finding(report(), "MISSING_KEYCLOAK_ACCOUNT").path("subject").asText()).isEqualTo(strangers.get(0));
            assertThat(plan("--allow-missing-accounts").exit()).isZero();
            for (int i = 0; i < 6; i++) {
                addProfile(jdbc, strangers);
            }
            // most profiles unknown to this realm: this is another realm or another database, not a few leavers
            Result wrong = plan();
            assertThat(wrong.exit()).as(wrong.out() + wrong.err()).isEqualTo(4);
            assertThat(wrong.err()).contains("TARGET_MISMATCH_SUSPECTED");
            assertThat(Files.exists(lastReport)).as("no report is written for a refused target").isFalse();
        } finally {
            for (String subject : strangers) {
                jdbc.update("delete a from attribution_role a join utilisateur u on u.id = a.utilisateur_id "
                        + "where u.keycloak_subject = ?", subject);
                jdbc.update("delete from utilisateur where keycloak_subject = ?", subject);
            }
        }
        assertThat(plan().exit()).isZero();
    }

    private static void addProfile(JdbcTemplate jdbc, List<String> strangers) {
        String subject = UUID.randomUUID().toString();
        jdbc.update("insert into utilisateur (id, keycloak_subject, prenom, nom, email, statut) "
                + "values (uuid(), ?, 'Etranger', 'Inconnu', ?, 'ACTIF')", subject, subject + "@campride.test");
        jdbc.update("insert into attribution_role (utilisateur_id, role_id) select u.id, r.id from utilisateur u, role r "
                + "where u.keycloak_subject = ? and r.code = 'MEMBRE'", subject);
        strangers.add(subject);
    }

    @Test
    @Order(18)
    void aRoleHolderUnknownToUserDbIsOnlyReported() throws Exception {
        keycloak.setup("POST", "/users", Map.of("username", "rs-stranger", "enabled", true));
        String stranger = keycloak.setup("GET", "/users?username=rs-stranger&exact=true", null).get(0).path("id").asText();
        try {
            grant(stranger, "CONDUCTEUR");
            Result result = plan();
            assertThat(result.exit()).as(result.out() + result.err()).isZero();
            assertThat(finding(report(), "ORPHAN_ROLE_HOLDER").path("severity").asText()).isEqualTo("WARN");
            assertThat(operations(report())).isEmpty();
            assertThat(Files.readString(lastReport)).doesNotContain("rs-stranger");
        } finally {
            keycloak.setup("DELETE", "/users/" + stranger, null);
        }
    }

    // === targets ===

    @Test
    @Order(20)
    void aTargetThatIsNotTheExpectedOneIsRefusedBeforeAnythingIsRead() {
        Map<String, String> env = env(CLIENT, syncSecret, dbAccount, dbPassword);
        Result issuer = RoleSyncTool.run(env, "plan", "--keycloak-url", keycloak.baseUrl(), "--realm", "campride",
                "--expect-issuer", "https://login.example.org/realms/campride", "--expect-database", DB, "--out",
                reports.resolve("x1.json").toString());
        assertThat(issuer.exit()).isEqualTo(4);
        assertThat(issuer.err()).contains("WRONG_ISSUER");

        Result realm = RoleSyncTool.run(env, "plan", "--keycloak-url", keycloak.baseUrl(), "--realm", "master",
                "--expect-issuer", keycloak.issuer().replace("/realms/campride", "/realms/master"), "--expect-database", DB,
                "--out", reports.resolve("x2.json").toString());
        assertThat(realm.exit()).isNotZero(); // the client does not exist in master: no token, nothing read
        assertThat(realm.err()).doesNotContain(syncSecret);

        Result database = RoleSyncTool.run(env, "plan", "--keycloak-url", keycloak.baseUrl(), "--realm", "campride",
                "--expect-issuer", keycloak.issuer(), "--expect-database", "user_db", "--out",
                reports.resolve("x3.json").toString());
        assertThat(database.exit()).isEqualTo(4);
        assertThat(database.err()).containsAnyOf("WRONG_DATABASE", "PRIVILEGES_NOT_READ_ONLY", "MISSING_DB_PRIVILEGES");
        assertThat(Files.exists(reports.resolve("x1.json")) || Files.exists(reports.resolve("x3.json"))).isFalse();
    }

    // === the database account ===

    @Test
    @Order(30)
    void theApplicationAccountOrAnyAccountWithMorePrivilegesIsRefused() {
        Result result = run(env(CLIENT, syncSecret, "campride", "campride"), "check-access");

        assertThat(result.exit()).isEqualTo(4);
        assertThat(result.err()).contains("PRIVILEGES_NOT_READ_ONLY");
    }

    @Test
    @Order(31)
    void theDedicatedAccountCanReadTheNeededColumnsAndNothingElse() throws Exception {
        try (Connection connection = DriverManager.getConnection(MySqlSupport.url(DB), dbAccount, dbPassword);
             Statement statement = connection.createStatement()) {
            try (ResultSet rows = statement.executeQuery("select keycloak_subject, statut from utilisateur")) {
                assertThat(rows.next()).isTrue();
            }
            for (String denied : List.of("select email from utilisateur", "select nom from utilisateur",
                    "select telephone from utilisateur", "select * from utilisateur",
                    "select acteur_id from journal_administration", "insert into role (id, code) values (uuid(), 'X')",
                    "update utilisateur set statut = 'SUSPENDU'", "delete from attribution_role",
                    "drop table role", "create table zz (a int)", "create user zz identified by 'x'")) {
                try {
                    statement.execute(denied);
                    throw new AssertionError("the account could run: " + denied);
                } catch (SQLException expected) {
                    assertThat(expected.getErrorCode()).as(denied).isIn(1142, 1143, 1044, 1227, 1370, 1045);
                }
            }
        }
    }

    @Test
    @Order(32)
    void everyStatementTheToolSendsToMysqlIsReadOnly() throws Exception {
        try (Connection root = DriverManager.getConnection(MySqlSupport.url(DB), "root", MySqlSupport.MYSQL.getPassword());
             Statement statement = root.createStatement()) {
            statement.execute("TRUNCATE mysql.general_log");
            statement.execute("SET GLOBAL log_output = 'TABLE'");
            statement.execute("SET GLOBAL general_log = 'ON'");
            try {
                assertThat(check().exit()).isZero();
                assertThat(plan().exit()).isZero();
            } finally {
                statement.execute("SET GLOBAL general_log = 'OFF'");
            }
            List<String> sent = new ArrayList<>();
            try (ResultSet log = statement.executeQuery("select command_type, convert(argument using utf8mb4) "
                    + "from mysql.general_log where user_host like '" + dbAccount + "%'")) {
                while (log.next()) {
                    sent.add(log.getString(1) + " " + log.getString(2));
                }
            }
            assertThat(sent).as("the tool's statements were logged").hasSizeGreaterThan(10);
            for (String entry : sent) {
                String type = entry.substring(0, entry.indexOf(' '));
                String argument = entry.substring(entry.indexOf(' ') + 1).strip().toLowerCase();
                if (type.equals("Query")) {
                    assertThat(argument).as(entry).matches("(?s)(select|show grants|set |start transaction|commit|rollback|"
                            + "/\\* mysql-connector-j.*\\*/select|/\\* mysql-connector-j.*\\*/show).*");
                    assertThat(argument).as(entry).doesNotContainPattern("\\b(insert|update|delete|create|drop|alter|grant)\\b"
                            .replace("grant", "grant option"));
                } else {
                    assertThat(type).as(entry).isIn("Connect", "Quit", "Init DB", "Ping", "Prepare", "Execute", "Close stmt",
                            "Reset stmt", "Change user", "Reset connection");
                }
            }
        }
    }

    // === state changes while a plan is being built ===

    /**
     * Runs {@code plan} through the relay and holds the tool at the n-th request whose path contains {@code marker}.
     * At that moment the test performs {@code change}, then lets the tool go on. Nothing here sleeps: the tool waits
     * on a latch, and the test waits on the tool reaching it. The 2-minute limits only turn a hang into a failure.
     */
    private Result planDuring(String marker, int occurrence, Runnable change, String... extra) throws Exception {
        try (HttpGate gate = new HttpGate("localhost", Integer.parseInt(keycloak.baseUrl().replaceAll(".*:", "")))) {
            CountDownLatch reached = new CountDownLatch(1);
            CountDownLatch released = new CountDownLatch(1);
            AtomicInteger seen = new AtomicInteger();
            gate.before((method, path) -> {
                if (path.contains(marker) && seen.incrementAndGet() == occurrence) {
                    reached.countDown();
                    try {
                        released.await(2, TimeUnit.MINUTES);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            lastReport = reports.resolve("plan-" + (++reportNumber) + ".json");
            List<String> arguments = new ArrayList<>(List.of("plan", "--keycloak-url", gate.baseUrl(), "--realm", "campride",
                    "--expect-issuer", gate.baseUrl() + "/realms/campride", "--expect-database", DB, "--out",
                    lastReport.toString()));
            arguments.addAll(List.of(extra));
            Map<String, String> env = env(CLIENT, syncSecret, dbAccount, dbPassword);
            CompletableFuture<Result> tool = CompletableFuture.supplyAsync(
                    () -> RoleSyncTool.run(env, arguments.toArray(new String[0])));
            try {
                assertThat(reached.await(2, TimeUnit.MINUTES)).as("the tool reached request #" + occurrence + " " + marker
                        + " (" + gate.requests() + ")").isTrue();
                change.run();
            } finally {
                released.countDown();
            }
            Result result = tool.get(2, TimeUnit.MINUTES);
            assertThat(result.out() + result.err()).doesNotContain(syncSecret).doesNotContain(dbPassword);
            return result;
        }
    }

    private static final String EFFECTIVE = "/role-mappings/realm/composite";

    private static void sql(String statement, Object... arguments) {
        MySqlSupport.jdbc(DB).update(statement, arguments);
    }

    private static void assertRefusedAsStale(Result result) {
        assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(1);
        assertThat(result.err()).contains("the state changed while the plan was being built");
        assertThat(Files.exists(lastReport)).as("no plan file, usable or not").isFalse();
        assertThat(lastReport.getParent().toFile().list((dir, name) -> name.startsWith(".plan-"))).as("no leftovers").isEmpty();
    }

    @Test
    @Order(50)
    void anUnchangedStateGivesAValidPlanEvenThoughTheToolWasHeldInTheMiddle() throws Exception {
        Result result = planDuring(EFFECTIVE, 1, () -> { });

        assertThat(result.exit()).as(result.out() + result.err()).isZero();
        assertThat(report().path("operations")).isEmpty();
        assertThat(report().path("exitCode").asInt()).isZero();
    }

    @Test
    @Order(51)
    void aRoleAddedInUserDbDuringThePlanRefusesIt() throws Exception {
        Runnable add = () -> sql("insert into attribution_role (utilisateur_id, role_id) select u.id, r.id from utilisateur u, "
                + "role r where u.keycloak_subject = ? and r.code = 'CONDUCTEUR'", MEMBER);
        try {
            assertRefusedAsStale(planDuring(EFFECTIVE, 1, add));
        } finally {
            sql("delete a from attribution_role a join utilisateur u on u.id = a.utilisateur_id join role r on r.id = a.role_id "
                    + "where u.keycloak_subject = ? and r.code = 'CONDUCTEUR'", MEMBER);
        }
    }

    @Test
    @Order(52)
    void aRoleRemovedInUserDbDuringThePlanRefusesIt() throws Exception {
        Runnable remove = () -> sql("delete a from attribution_role a join utilisateur u on u.id = a.utilisateur_id join role r "
                + "on r.id = a.role_id where u.keycloak_subject = ? and r.code = 'CONDUCTEUR'", DRIVER);
        try {
            assertRefusedAsStale(planDuring(EFFECTIVE, 1, remove));
        } finally {
            sql("insert into attribution_role (utilisateur_id, role_id) select u.id, r.id from utilisateur u, role r "
                    + "where u.keycloak_subject = ? and r.code = 'CONDUCTEUR'", DRIVER);
        }
    }

    @Test
    @Order(53)
    void anAdministratorSuspendedDuringThePlanRefusesIt() throws Exception {
        try {
            assertRefusedAsStale(planDuring(EFFECTIVE, 1,
                    () -> sql("update utilisateur set statut = 'SUSPENDU' where keycloak_subject = ?", ADMIN)));
        } finally {
            sql("update utilisateur set statut = 'ACTIF' where keycloak_subject = ?", ADMIN);
        }
    }

    @Test
    @Order(54)
    void aKeycloakAssignmentChangedDuringThePlanRefusesIt() throws Exception {
        try {
            assertRefusedAsStale(planDuring(EFFECTIVE, 1, () -> grant(MEMBER, "ORGANISATEUR")));
        } finally {
            revoke(MEMBER, "ORGANISATEUR");
        }
    }

    @Test
    @Order(55)
    void aChangeOfEffectiveRolesThroughAGroupDuringThePlanRefusesItToo() throws Exception {
        keycloak.setup("POST", "/groups", Map.of("name", "rs-late"));
        String group = groupId("rs-late");
        keycloak.setup("POST", "/groups/" + group + "/role-mappings/realm", List.of(role("CONDUCTEUR")));
        try {
            // no direct assignment changes: only what an account already read holds in effect (held at the last account of the first pass)
            assertRefusedAsStale(planDuring(EFFECTIVE, 5, () -> keycloak.setup("PUT", "/users/" + MEMBER + "/groups/" + group, null)));
        } finally {
            keycloak.setup("DELETE", "/users/" + MEMBER + "/groups/" + group, null);
            keycloak.setup("DELETE", "/groups/" + group, null);
        }
    }

    @Test
    @Order(56)
    void aChangeDuringTheSecondReadOfKeycloakOrAfterItIsCaughtToo() throws Exception {
        int accounts = 5;
        try {
            // held at the first request of the second pass over the accounts
            assertRefusedAsStale(planDuring(EFFECTIVE, accounts + 1, () -> grant(MEMBER, "ORGANISATEUR")));
        } finally {
            revoke(MEMBER, "ORGANISATEUR");
        }
        // held at the last request of the second pass, just before user_db is read again
        try {
            assertRefusedAsStale(planDuring(EFFECTIVE, 2 * accounts, () -> sql(
                    "update utilisateur set statut = 'SUSPENDU' where keycloak_subject = ?", ADMIN)));
        } finally {
            sql("update utilisateur set statut = 'ACTIF' where keycloak_subject = ?", ADMIN);
        }
    }

    @Test
    @Order(57)
    void anEarlierPlanAtTheSamePathIsNeverLeftBehindByARefusedRun() throws Exception {
        Path stale = reports.resolve("earlier.json");
        assertThat(run(env(CLIENT, syncSecret, dbAccount, dbPassword), "plan", "--out", stale.toString()).exit()).isZero();
        assertThat(Files.exists(stale)).isTrue();
        lastReport = stale;
        try {
            assertRefusedAsStale(planDuring(EFFECTIVE, 1, () -> grant(MEMBER, "ORGANISATEUR"), "--overwrite"));
        } finally {
            revoke(MEMBER, "ORGANISATEUR");
        }
    }

    @Test
    @Order(58)
    void theSecondReadOfUserDbIsAFreshSnapshotNotTheFirstOnesRepeatedByRepeatableRead() throws Exception {
        // the tool's own two reads are on one connection under REPEATABLE READ: the change made between them must be
        // seen by the second one, which is exactly what makes test 51 refuse; here the same fact on its own, with a
        // plain connection mimicking the tool's settings
        try (Connection connection = DriverManager.getConnection(MySqlSupport.url(DB), dbAccount, dbPassword)) {
            connection.setAutoCommit(false);
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            assertThat(activeProfiles(connection)).isEqualTo(4);
            sql("update utilisateur set statut = 'SUSPENDU' where keycloak_subject = ?", ADMIN);
            try {
                assertThat(activeProfiles(connection)).as("same transaction: the old snapshot, as REPEATABLE READ promises").isEqualTo(4);
                connection.commit();
                assertThat(suspended(connection)).as("after the commit the tool's next read is a new snapshot").isEqualTo(1);
            } finally {
                sql("update utilisateur set statut = 'ACTIF' where keycloak_subject = ?", ADMIN);
            }
        }
    }

    private static int activeProfiles(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("select count(*) from utilisateur where statut = 'ACTIF'")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static int suspended(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("select count(*) from utilisateur where statut = 'SUSPENDU' and "
                     + "keycloak_subject = '" + ADMIN + "'")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    // === inheritance that cannot be opened ===

    private static String planShows(String code) throws Exception {
        Result result = plan();
        assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(3);
        assertThat(operations(report())).as("no removal when the effect of a removal is unknown").noneMatch(o -> o.startsWith("REMOVE"));
        return finding(report(), code).toString();
    }

    @Test
    @Order(60)
    void aRoleHeldDirectlyAndThroughAClientCompositeNeverGetsARemovalProposed() throws Exception {
        String client = clientUuid("user-service");
        keycloak.setup("POST", "/clients/" + client + "/roles", Map.of("name", "rs-hidden"));
        JsonNode hidden = keycloak.setup("GET", "/clients/" + client + "/roles/rs-hidden", null);
        keycloak.setup("POST", "/clients/" + client + "/roles/rs-hidden/composites", List.of(role("ORGANISATEUR")));
        grant(MEMBER, "ORGANISATEUR");
        keycloak.setup("POST", "/users/" + MEMBER + "/role-mappings/clients/" + client, List.of(hidden));
        try {
            String finding = planShows("INHERITANCE_UNVERIFIABLE");
            assertThat(finding).contains(MEMBER).contains("ORGANISATEUR");
            // without the client composite the same direct role is an ordinary removal again
            keycloak.setup("DELETE", "/users/" + MEMBER + "/role-mappings/clients/" + client, List.of(hidden));
            assertThat(plan().exit()).isEqualTo(2);
            assertThat(operations(report())).containsExactly("REMOVE ORGANISATEUR 000000000001");
        } finally {
            keycloak.setup("DELETE", "/users/" + MEMBER + "/role-mappings/clients/" + client, List.of(hidden));
            revoke(MEMBER, "ORGANISATEUR");
            keycloak.setup("DELETE", "/clients/" + client + "/roles/rs-hidden", null);
        }
    }

    @Test
    @Order(61)
    void aClientCompositeBelowARealmCompositeIsNotMissedEither() throws Exception {
        String client = clientUuid("user-service");
        keycloak.setup("POST", "/clients/" + client + "/roles", Map.of("name", "rs-deep"));
        JsonNode deep = keycloak.setup("GET", "/clients/" + client + "/roles/rs-deep", null);
        keycloak.setup("POST", "/clients/" + client + "/roles/rs-deep/composites", List.of(role("ORGANISATEUR")));
        keycloak.setup("POST", "/roles", Map.of("name", "rs-wrapper", "composite", false));
        keycloak.setup("POST", "/roles/rs-wrapper/composites", List.of(deep));
        grant(MEMBER, "ORGANISATEUR");
        grant(MEMBER, "rs-wrapper");
        try {
            planShows("INHERITANCE_UNVERIFIABLE");
        } finally {
            revoke(MEMBER, "rs-wrapper");
            revoke(MEMBER, "ORGANISATEUR");
            keycloak.setup("DELETE", "/roles/rs-wrapper", null);
            keycloak.setup("DELETE", "/clients/" + client + "/roles/rs-deep", null);
        }
    }

    @Test
    @Order(62)
    void aGroupWhoseRoleComesFromAClientCompositeIsFullyVisibleThroughItsEffectiveRoles() throws Exception {
        String client = clientUuid("user-service");
        keycloak.setup("POST", "/clients/" + client + "/roles", Map.of("name", "rs-grouped"));
        JsonNode grouped = keycloak.setup("GET", "/clients/" + client + "/roles/rs-grouped", null);
        keycloak.setup("POST", "/clients/" + client + "/roles/rs-grouped/composites", List.of(role("ORGANISATEUR")));
        keycloak.setup("POST", "/groups", Map.of("name", "rs-hidden-group"));
        String group = groupId("rs-hidden-group");
        keycloak.setup("POST", "/groups/" + group + "/role-mappings/clients/" + client, List.of(grouped));
        keycloak.setup("PUT", "/users/" + MEMBER + "/groups/" + group, null);
        grant(MEMBER, "ORGANISATEUR");
        try {
            // not unverifiable: Keycloak itself says what the group grants, and it is the reason the removal is useless
            String finding = planShows("REMOVAL_INEFFECTIVE_INHERITED");
            assertThat(finding).contains("/rs-hidden-group");
        } finally {
            revoke(MEMBER, "ORGANISATEUR");
            keycloak.setup("DELETE", "/users/" + MEMBER + "/groups/" + group, null);
            keycloak.setup("DELETE", "/groups/" + group, null);
            keycloak.setup("DELETE", "/clients/" + client + "/roles/rs-grouped", null);
        }
    }

    @Test
    @Order(63)
    void aDefaultRoleThatHidesAClientCompositeBlocksRemovalsOnlyWhereNoAccountProvesItGrantsNothing() throws Exception {
        // the stock default role contains the composite client role account/manage-account, which cannot be opened
        String account = clientUuid("account");
        JsonNode manage = keycloak.setup("GET", "/clients/" + account + "/roles/manage-account", null);
        assertThat(manage.path("composite").asBoolean()).as("the default role does hide a client composite").isTrue();
        String defaultRole = keycloak.setup("GET", "", null).path("defaultRole").path("name").asText();
        for (String person : List.of(MEMBER, DRIVER, SUSPENDED, ORGANIZER, ADMIN)) {
            grant(person, defaultRole); // what a real account has: the default role, mapped when it was created
        }
        grant(MEMBER, "ORGANISATEUR");
        try {
            // proof: DRIVER holds the default role and not ORGANISATEUR, so the default role does not grant it
            Result proven = plan();
            assertThat(proven.exit()).as(proven.out() + proven.err()).isEqualTo(2);
            assertThat(operations(report())).containsExactly("REMOVE ORGANISATEUR 000000000001");

            // now the hidden composite grants ORGANISATEUR to everybody: no account can prove otherwise
            keycloak.setup("POST", "/clients/" + account + "/roles/manage-account/composites", List.of(role("ORGANISATEUR")));
            try {
                Result unproven = plan();
                assertThat(unproven.exit()).as(unproven.out() + unproven.err()).isEqualTo(3);
                assertThat(operations(report())).noneMatch(o -> o.startsWith("REMOVE"));
                assertThat(finding(report(), "INHERITANCE_UNVERIFIABLE").path("subject").asText()).isEqualTo(MEMBER);
                assertThat(report().path("findings").toString()).contains("INHERITED_ONLY_NOT_IN_DATABASE");
            } finally {
                keycloak.setup("DELETE", "/clients/" + account + "/roles/manage-account/composites", List.of(role("ORGANISATEUR")));
            }
        } finally {
            revoke(MEMBER, "ORGANISATEUR");
            for (String person : List.of(MEMBER, DRIVER, SUSPENDED, ORGANIZER, ADMIN)) {
                revoke(person, defaultRole);
            }
        }
        assertThat(plan().exit()).isZero();
    }

    // === the account SQL and the diagnostics never carry a credential ===

    @Test
    @Order(70)
    void noFailureOfTheToolEverPrintsACredentialOrTheAccountName() {
        String badPassword = "wrong-db-password-" + UUID.randomUUID();
        String badSecret = "wrong-client-secret-" + UUID.randomUUID();
        Map<String, Map<String, String>> cases = new LinkedHashMap<>();
        cases.put("wrong database password", env(CLIENT, syncSecret, dbAccount, badPassword));
        cases.put("wrong client secret", env(CLIENT, badSecret, dbAccount, dbPassword));
        Map<String, String> unreachable = env(CLIENT, syncSecret, dbAccount, dbPassword);
        unreachable.put("ROLESYNC_DB_URL", "jdbc:mysql://127.0.0.1:1/" + DB + "?connectTimeout=1000");
        cases.put("database unreachable", unreachable);
        Map<String, String> malformed = env(CLIENT, syncSecret, dbAccount, dbPassword);
        malformed.put("ROLESYNC_DB_URL", "jdbc:mysql://[bad");
        cases.put("malformed url", malformed);
        Map<String, String> inUrl = env(CLIENT, syncSecret, dbAccount, dbPassword);
        inUrl.put("ROLESYNC_DB_URL", MySqlSupport.url(DB) + "&password=" + badPassword);
        cases.put("password in the url", inUrl);
        for (var entry : cases.entrySet()) {
            for (String command : List.of("check-access", "plan")) {
                Result result = RoleSyncTool.run(entry.getValue(), target(command, "--out",
                        reports.resolve("never.json").toString()).toArray(new String[0]));
                String all = result.out() + result.err();
                assertThat(result.exit()).as(entry.getKey()).isNotZero();
                assertThat(all).as(entry.getKey()).doesNotContain(badPassword).doesNotContain(badSecret)
                        .doesNotContain(syncSecret).doesNotContain(dbPassword).doesNotContain("eyJ")
                        .doesNotContain("Access denied").doesNotContain("Exception");
            }
        }
        assertThat(Files.exists(reports.resolve("never.json"))).isFalse();
    }

    @Test
    @Order(71)
    void thePrintedAccountSqlHoldsNoPasswordAndIgnoresEveryCredentialInTheEnvironment() {
        Map<String, String> env = env(CLIENT, syncSecret, dbAccount, dbPassword);

        Result result = RoleSyncTool.run(env, "print-db-account-sql", "--database", DB, "--account", "other_account");

        assertThat(result.exit()).isZero();
        assertThat(result.out() + result.err()).doesNotContain(syncSecret).doesNotContain(dbPassword)
                .doesNotContain(dbAccount).doesNotContainIgnoringCase("password '").contains("RANDOM PASSWORD");
        assertThat(result.err()).isEmpty();
    }

    // === the whole thing, as one last statement ===

    @Test
    @Order(40)
    void afterAllOfThisNothingInKeycloakOrUserDbWasWrittenByTheTool() {
        assertThat(eventsOf(CLIENT)).isZero();
        assertThat(keycloak.setup("GET", "/users/" + DRIVER + "/role-mappings/realm", null).toString()).contains("CONDUCTEUR");
        assertThat(MySqlSupport.jdbc(DB).queryForObject("select count(*) from utilisateur", Long.class)).isEqualTo(5L);
        assertThat(NIL).isNotEmpty();
    }
}
