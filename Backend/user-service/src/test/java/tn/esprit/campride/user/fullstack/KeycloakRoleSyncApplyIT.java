package tn.esprit.campride.user.fullstack;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import tn.esprit.campride.testsupport.DevTool;
import tn.esprit.campride.testsupport.DevTool.Result;
import tn.esprit.campride.testsupport.HttpGate;
import tn.esprit.campride.testsupport.RoleSyncTool;
import tn.esprit.campride.user.keycloak.KeycloakServer;
import tn.esprit.campride.user.mysql.MySqlSupport;

/**
 * The apply command of tools/role-sync (additions of MEMBRE, CONDUCTEUR and ORGANISATEUR) against what it really talks to:
 * a disposable Keycloak 25.0 started with the PREVIEW feature admin-fine-grained-authz, provisioned by
 * tools/role-sync/ProvisionWriter.java, and a disposable MySQL 8.4 with the migrated and seeded {@code user_db_dev}.
 * Privileged role assignments are attempted here, on synthetic accounts of a disposable container, to prove that Keycloak
 * itself refuses them; nothing of the kind ever runs against another environment. Needs {@code -Pmysql-it,keycloak-it}.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class KeycloakRoleSyncApplyIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DB = "user_db_dev";
    private static final String MEMBER = "00000000-0000-4000-8000-000000000001";
    private static final String DRIVER = "00000000-0000-4000-8000-000000000002";
    private static final String SUSPENDED = "00000000-0000-4000-8000-000000000003";
    private static final String ORGANIZER = "00000000-0000-4000-8000-000000000004";
    private static final String ADMIN = "00000000-0000-4000-8000-000000000005";
    private static final String READER = "campride-role-sync";
    private static final String WRITER = "campride-role-sync-writer";
    private static final String FEATURE = "admin-fine-grained-authz";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir
    static Path generated;
    @TempDir
    static Path work;
    @TempDir
    static Path keycloakData;

    private static KeycloakServer keycloak;
    private static ConfigurableApplicationContext app;
    private static String readerSecret;
    private static String writerSecret;
    private static String dbPassword;
    private static final String DB_ACCOUNT = "campride_rolesync_apply_ro"; // not the one of KeycloakRoleSyncIT: one MySQL container serves both
    private static int counter;
    private static Path AUDIT;
    private static Path LOCK;

    @BeforeAll
    static void buildTheEnvironment() throws Exception {
        AUDIT = work.resolve("audit");
        LOCK = work.resolve("apply.lock");
        DevTool.Result tool = DevTool.run(Map.of(), "init", "--out", generated.toString(), "--with-role-sync");
        assertThat(tool.exit()).as(tool.err()).isZero();
        Map<String, String> credentials = new HashMap<>();
        for (String line : Files.readAllLines(generated.resolve("credentials.env"))) {
            if (!line.startsWith("#") && line.contains("=")) {
                credentials.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
            }
        }
        readerSecret = credentials.get("DEV_ROLESYNC_SECRET");
        keycloak = KeycloakServer.developmentWithFeatures(generated, FEATURE, keycloakData);

        MySqlSupport.recreate(DB);
        String url = "--USER_KEYCLOAK_ISSUER_URI=" + keycloak.issuer();
        MySqlSupport.start(DB, url).close();
        MySqlSupport.MYSQL.copyFileToContainer(org.testcontainers.utility.MountableFile
                .forHostPath(generated.resolve("dev-seed.sql")), "/tmp/dev-seed.sql");
        var seeded = MySqlSupport.MYSQL.execInContainer("sh", "-c", "MYSQL_PWD=campride mysql -u campride "
                + "--init-command=\"SET @campride_dev_seed='development-database'\" " + DB + " < /tmp/dev-seed.sql");
        assertThat(seeded.getExitCode()).as(seeded.getStderr()).isZero();
        app = MySqlSupport.start(DB, url, "--USER_BOOTSTRAP_ADMIN_SUBJECT=" + ADMIN);

        Result sql = RoleSyncTool.run(Map.of(), "print-db-account-sql", "--database", DB, "--account", DB_ACCOUNT);
        assertThat(sql.exit()).as(sql.err()).isZero();
        try (Connection root = rootConnection(); Statement statement = root.createStatement()) {
            statement.execute("DROP USER IF EXISTS '" + DB_ACCOUNT + "'@'%'");
            for (String command : sql.out().replaceAll("(?m)^--.*$", "").split(";\\s*\\n")) {
                if (!command.isBlank() && statement.execute(command) && command.contains("CREATE USER")) {
                    try (ResultSet generatedPassword = statement.getResultSet()) {
                        assertThat(generatedPassword.next()).isTrue();
                        dbPassword = generatedPassword.getString("generated password");
                    }
                }
            }
        }
        assertThat(dbPassword).isNotBlank();
    }

    @AfterAll
    static void destroyTheEnvironment() {
        try (Connection root = rootConnection(); Statement statement = root.createStatement()) {
            statement.execute("DROP USER IF EXISTS '" + DB_ACCOUNT + "'@'%'");
        } catch (Exception e) {
            // the container is disposable anyway
        }
        if (app != null) {
            app.close();
        }
        if (keycloak != null) {
            keycloak.close();
        }
    }

    // ------------------------------------------------------------------------------------------ the tools

    private static Connection rootConnection() throws Exception {
        return DriverManager.getConnection(MySqlSupport.url(DB), "root", MySqlSupport.MYSQL.getPassword());
    }

    private static Map<String, String> adminEnv(KeycloakServer server) {
        return Map.of("PROVISION_KC_ADMIN_USER", "admin", "PROVISION_KC_ADMIN_PASSWORD", server.adminPassword());
    }

    private static Result provision(KeycloakServer server, String command, String... extra) {
        List<String> arguments = new ArrayList<>(List.of(command, "--keycloak-url", server.baseUrl(), "--realm", "campride"));
        arguments.addAll(List.of(extra));
        Result result = RoleSyncTool.provision(adminEnv(server), arguments.toArray(new String[0]));
        server.assertNothingLeaked(result.out() + result.err());
        assertThat(result.out() + result.err()).doesNotContain(server.adminPassword()).doesNotContain("eyJ");
        return result;
    }

    private static Result provisionCommand(String command, String... extra) {
        return provision(keycloak, command, extra);
    }

    private static Map<String, String> env(boolean withWriter) {
        Map<String, String> env = new HashMap<>();
        env.put("ROLESYNC_KC_CLIENT_ID", READER);
        env.put("ROLESYNC_KC_CLIENT_SECRET", readerSecret);
        env.put("ROLESYNC_DB_URL", MySqlSupport.url(DB));
        env.put("ROLESYNC_DB_USER", DB_ACCOUNT);
        env.put("ROLESYNC_DB_PASSWORD", dbPassword);
        if (withWriter) {
            env.put("ROLESYNC_WRITER_CLIENT_ID", WRITER);
            env.put("ROLESYNC_WRITER_CLIENT_SECRET", writerSecret);
        }
        return env;
    }

    private static Result guarded(Result result) {
        String all = result.out() + result.err();
        keycloak.assertNothingLeaked(all);
        assertThat(all).doesNotContain(readerSecret).doesNotContain(dbPassword).doesNotContain("eyJ")
                .doesNotContain("@campride.test");
        if (writerSecret != null) {
            assertThat(all).doesNotContain(writerSecret);
        }
        return result;
    }

    private static Path planAt(String base, String issuer, String... extra) {
        Path out = work.resolve("plan-" + (++counter) + ".json");
        List<String> arguments = new ArrayList<>(List.of("plan", "--keycloak-url", base, "--realm", "campride",
                "--expect-issuer", issuer, "--expect-database", DB, "--out", out.toString()));
        arguments.addAll(List.of(extra));
        guarded(RoleSyncTool.run(env(false), arguments.toArray(new String[0])));
        return out;
    }

    private static Path plan(String... extra) {
        return planAt(keycloak.baseUrl(), keycloak.issuer(), extra);
    }

    private static String fingerprint(Path plan) throws Exception {
        return JSON.readTree(plan.toFile()).path("planFingerprint").asText();
    }

    private static Result apply(String base, String issuer, Path plan, boolean execute, String... extra) throws Exception {
        List<String> arguments = new ArrayList<>(List.of("apply", "--keycloak-url", base, "--realm", "campride",
                "--expect-issuer", issuer, "--expect-database", DB, "--plan", plan.toString(), "--audit-dir",
                AUDIT.toString(), "--lock-file", LOCK.toString()));
        if (execute) {
            arguments.addAll(List.of("--execute", "--approve", fingerprint(plan)));
        }
        arguments.addAll(List.of(extra));
        return guarded(RoleSyncTool.run(env(execute), arguments.toArray(new String[0])));
    }

    private static Result apply(Path plan, boolean execute, String... extra) throws Exception {
        return apply(keycloak.baseUrl(), keycloak.issuer(), plan, execute, extra);
    }

    private static JsonNode auditOf(Path plan) throws Exception {
        String id = JSON.readTree(plan.toFile()).path("planId").asText();
        Path report = AUDIT.resolve("apply-" + id + ".json");
        assertThat(report).exists();
        assertThat(Files.getPosixFilePermissions(report)).as("the report is for its owner only")
                .containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        String text = Files.readString(report);
        assertThat(text).doesNotContain(writerSecret).doesNotContain(readerSecret).doesNotContain("eyJ")
                .doesNotContain("@campride.test").doesNotContain("password");
        return JSON.readTree(text);
    }

    private static List<String> results(JsonNode audit) {
        List<String> list = new ArrayList<>();
        audit.path("operations").forEach(op -> list.add(op.path("result").asText() + " " + op.path("role").asText() + " "
                + op.path("subject").asText().substring(24)));
        return list;
    }

    // ------------------------------------------------------------------------------- the world, as the setup admin

    private static JsonNode role(String name) {
        return keycloak.setup("GET", "/roles/" + name, null);
    }

    private static void revoke(String user, String role) {
        keycloak.setup("DELETE", "/users/" + user + "/role-mappings/realm", List.of(role(role)));
    }

    private static void grant(String user, String role) {
        keycloak.setup("POST", "/users/" + user + "/role-mappings/realm", List.of(role(role)));
    }

    private static Set<String> direct(String user) {
        Set<String> names = new TreeSet<>();
        keycloak.setup("GET", "/users/" + user + "/role-mappings/realm", null).forEach(r -> {
            if (Set.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR").contains(r.path("name").asText())) {
                names.add(r.path("name").asText());
            }
        });
        return names;
    }

    private static void sql(String statement, Object... arguments) {
        MySqlSupport.jdbc(DB).update(statement, arguments);
    }

    private static void restoreTheFixture() {
        for (String[] pair : new String[][] {{MEMBER, "MEMBRE"}, {DRIVER, "MEMBRE"}, {DRIVER, "CONDUCTEUR"},
                {SUSPENDED, "MEMBRE"}, {SUSPENDED, "CONDUCTEUR"}, {ORGANIZER, "MEMBRE"}, {ORGANIZER, "ORGANISATEUR"},
                {ADMIN, "MEMBRE"}, {ADMIN, "ADMINISTRATEUR"}}) {
            if (!direct(pair[0]).contains(pair[1])) {
                grant(pair[0], pair[1]);
            }
        }
        if (direct(MEMBER).contains("ORGANISATEUR")) {
            revoke(MEMBER, "ORGANISATEUR");
        }
        sql("update utilisateur set statut = 'SUSPENDU' where keycloak_subject = ?", SUSPENDED);
    }

    private static void enableWriter() {
        assertThat(provisionCommand("enable").exit()).isZero();
    }

    private static void disableWriter() {
        assertThat(provisionCommand("disable").exit()).isZero();
    }

    private static int status(String method, String path, String token, Object body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(keycloak.baseUrl() + "/admin/realms/campride" + path))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    // =========================================================================================== the provisioning

    @Test
    @Order(1)
    void theWriterIsProvisionedOnAFreshRealmDisabledAndWithoutAnyAdministrativeRole() throws Exception {
        // the preview feature is never accepted by default, and never anywhere but on the loopback interface
        Result unaccepted = provisionCommand("provision");
        assertThat(unaccepted.exit()).isEqualTo(4);
        assertThat(unaccepted.err()).contains("PREVIEW_NOT_ACCEPTED");
        Result remote = RoleSyncTool.provision(adminEnv(keycloak), "provision", "--keycloak-url", "http://keycloak.example.org",
                "--realm", "campride", "--accept-preview-feature");
        assertThat(remote.exit()).isEqualTo(4);
        assertThat(remote.err()).contains("NOT_A_LOCAL_DEVELOPMENT_SERVER");

        Path secretFile = work.resolve("writer-secret");
        Result result = provisionCommand("provision", "--accept-preview-feature", "--secret-out", secretFile.toString());
        assertThat(result.exit()).as(result.out() + result.err()).isZero();
        writerSecret = Files.readString(secretFile).strip();
        assertThat(result.out() + result.err()).doesNotContain(writerSecret);
        assertThat(Files.getPosixFilePermissions(secretFile)).containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE);
        assertThat(result.out()).contains("writer client created (disabled)").contains("configuration is the approved one");

        // activation stays with the operator: a disabled client obtains nothing
        var token = keycloak.clientCredentials(WRITER, writerSecret, null);
        assertThat(token.access()).isNull();
        assertThat(token.error()).isNotBlank();

        // a second run changes nothing and a secret file is never overwritten
        Result again = provisionCommand("provision", "--accept-preview-feature");
        assertThat(again.exit()).as(again.out() + again.err()).isZero();
        assertThat(again.out()).contains("already exists").doesNotContain("created");
        Result overwrite = provisionCommand("provision", "--accept-preview-feature", "--secret-out", secretFile.toString());
        assertThat(overwrite.exit()).isEqualTo(4);
        assertThat(overwrite.err()).contains("SECRET_FILE_EXISTS");
        assertThat(Files.readString(secretFile).strip()).isEqualTo(writerSecret);
        assertThat(provisionCommand("verify").exit()).isZero();
    }

    @Test
    @Order(2)
    void theReadOnlyClientIsUntouchedByTheProvisioning() throws Exception {
        Result check = guarded(RoleSyncTool.run(env(false), "check-access", "--keycloak-url", keycloak.baseUrl(), "--realm",
                "campride", "--expect-issuer", keycloak.issuer(), "--expect-database", DB));
        assertThat(check.exit()).as(check.err()).isZero();
        assertThat(check.out()).contains("the client is read-only and sufficient");
    }

    @Test
    @Order(3)
    void whatKeycloakItselfAllowsTheEnabledWriterToDoOnSyntheticAccounts() throws Exception {
        enableWriter();
        try {
            var tokens = keycloak.clientCredentials(WRITER, writerSecret, null);
            JsonNode claims = JSON.readTree(java.util.Base64.getUrlDecoder().decode(tokens.access().split("\\.")[1]));
            assertThat(claims.path("azp").asText()).isEqualTo(WRITER);
            assertThat(claims.has("resource_access")).as("no administrative role of any kind").isFalse();
            assertThat(claims.has("aud")).isFalse();
            assertThat(claims.path("exp").asLong() - claims.path("iat").asLong()).isLessThanOrEqualTo(60);
            String token = tokens.access();

            keycloak.setup("POST", "/users", Map.of("username", "canary-a", "enabled", true));
            String canary = keycloak.setup("GET", "/users?username=canary-a&exact=true", null).get(0).path("id").asText();
            String path = "/users/" + canary + "/role-mappings/realm";
            // the three roles: allowed
            for (String role : List.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR")) {
                assertThat(status("POST", path, token, List.of(role(role)))).as("add " + role).isEqualTo(204);
            }
            assertThat(direct(canary)).containsExactlyInAnyOrder("MEMBRE", "CONDUCTEUR", "ORGANISATEUR");
            // the administrator role, any other role, the default role, a management role: refused by Keycloak itself
            assertThat(status("POST", path, token, List.of(role("ADMINISTRATEUR")))).as("add ADMINISTRATEUR").isEqualTo(403);
            JsonNode defaultRole = keycloak.setup("GET", "", null).path("defaultRole");
            assertThat(status("POST", path, token, List.of(defaultRole))).as("add the default role").isEqualTo(403);
            String managementId = keycloak.setup("GET", "/clients?clientId=realm-management", null).get(0).path("id").asText();
            JsonNode realmAdmin = keycloak.setup("GET", "/clients/" + managementId + "/roles/realm-admin", null);
            assertThat(status("POST", "/users/" + canary + "/role-mappings/clients/" + managementId, token, List.of(realmAdmin)))
                    .isEqualTo(403);
            assertThat(direct(canary)).doesNotContain("ADMINISTRATEUR");
            // and nothing else at all: no read, no account, no password, no group, no role, no client, no realm
            assertThat(status("GET", "/users/" + canary, token, null)).isEqualTo(403);
            assertThat(status("GET", "/users/" + canary + "/role-mappings", token, null)).isEqualTo(403);
            assertThat(status("GET", "/users?max=1", token, null)).isEqualTo(403);
            assertThat(status("GET", "/roles/MEMBRE", token, null)).isEqualTo(403);
            assertThat(status("GET", "/clients", token, null)).isEqualTo(403);
            assertThat(status("GET", "", token, null)).isEqualTo(403);
            assertThat(status("POST", "/users", token, Map.of("username", "canary-b"))).isEqualTo(403);
            assertThat(status("PUT", "/users/" + canary, token, Map.of("enabled", false))).isEqualTo(403);
            assertThat(status("DELETE", "/users/" + canary, token, null)).isEqualTo(403);
            assertThat(status("PUT", "/users/" + canary + "/reset-password", token,
                    Map.of("type", "password", "value", "x", "temporary", false))).isEqualTo(403);
            assertThat(status("POST", "/groups", token, Map.of("name", "canary-group"))).isEqualTo(403);
            assertThat(status("POST", "/roles", token, Map.of("name", "canary-role"))).isEqualTo(403);
            assertThat(status("POST", "/roles/CONDUCTEUR/composites", token, List.of(role("MEMBRE")))).isEqualTo(403);
            // the removal is the same permission as the addition: Keycloak allows it, which is why the tool has no code for it
            assertThat(status("DELETE", path, token, List.of(role("CONDUCTEUR")))).as("Keycloak permits removals")
                    .isEqualTo(204);
            keycloak.setup("DELETE", "/users/" + canary, null);
        } finally {
            disableWriter();
        }
    }

    @Test
    @Order(4)
    void disablingTheWriterStopsATokenAlreadyIssued() throws Exception {
        enableWriter();
        String token = keycloak.clientCredentials(WRITER, writerSecret, null).access();
        disableWriter();
        keycloak.setup("POST", "/users", Map.of("username", "canary-c", "enabled", true));
        String canary = keycloak.setup("GET", "/users?username=canary-c&exact=true", null).get(0).path("id").asText();
        assertThat(status("POST", "/users/" + canary + "/role-mappings/realm", token, List.of(role("MEMBRE"))))
                .as("the kill switch takes effect at once").isEqualTo(401);
        assertThat(keycloak.clientCredentials(WRITER, writerSecret, null).access()).isNull();
        keycloak.setup("DELETE", "/users/" + canary, null);
    }

    // ============================================================================================ the apply command

    @Test
    @Order(10)
    void aDryRunChangesNothingAndTheExecutionAddsOnlyWhatWasApprovedAndVerified() throws Exception {
        Path convergedPlan = plan();
        assertThat(JSON.readTree(convergedPlan.toFile()).path("operations")).isEmpty();

        revoke(MEMBER, "MEMBRE");
        revoke(DRIVER, "CONDUCTEUR");
        revoke(ORGANIZER, "ORGANISATEUR");
        revoke(SUSPENDED, "CONDUCTEUR");
        enableWriter();
        try {
            Path plan = plan();
            assertThat(JSON.readTree(plan.toFile()).path("operations")).hasSize(4);

            Result dry = apply(plan, false);
            assertThat(dry.exit()).as(dry.out() + dry.err()).isEqualTo(2);
            assertThat(dry.out()).contains("DRY RUN: nothing is written").contains("WOULD ADD CONDUCTEUR")
                    .contains("WOULD ADD ORGANISATEUR").contains("WOULD ADD MEMBRE").contains("SKIPPED_SUSPENDED CONDUCTEUR")
                    .contains(fingerprint(plan));
            assertThat(direct(DRIVER)).doesNotContain("CONDUCTEUR");
            assertThat(AUDIT.resolve("apply-" + JSON.readTree(plan.toFile()).path("planId").asText() + ".started"))
                    .as("a dry run leaves no record of an execution").doesNotExist();

            Result done = apply(plan, true);
            assertThat(done.exit()).as(done.out() + done.err()).isEqualTo(2); // the suspended profile is left out
            assertThat(direct(MEMBER)).contains("MEMBRE");
            assertThat(direct(DRIVER)).contains("CONDUCTEUR");
            assertThat(direct(ORGANIZER)).contains("ORGANISATEUR");
            assertThat(direct(SUSPENDED)).as("never added for a suspended profile without acknowledgement")
                    .doesNotContain("CONDUCTEUR");
            JsonNode audit = auditOf(plan);
            assertThat(audit.path("outcome").asText()).isEqualTo("COMPLETED");
            assertThat(results(audit)).containsExactlyInAnyOrder("ADDED_VERIFIED MEMBRE 000000000001",
                    "ADDED_VERIFIED CONDUCTEUR 000000000002", "SKIPPED_SUSPENDED CONDUCTEUR 000000000003",
                    "ADDED_VERIFIED ORGANISATEUR 000000000004");

            // the same plan is never executed twice
            Result replay = apply(plan, true);
            assertThat(replay.exit()).isEqualTo(4);
            assertThat(replay.err()).contains("PLAN_ALREADY_EXECUTED");

            // an acknowledgement must name an account that needs it; with the right one the addition is made
            Path rest = plan();
            Result wrong = apply(rest, true, "--acknowledge-suspended", MEMBER);
            assertThat(wrong.exit()).isEqualTo(4);
            assertThat(wrong.err()).contains("ACKNOWLEDGEMENT_UNUSED");
            assertThat(direct(SUSPENDED)).doesNotContain("CONDUCTEUR");
            Result acknowledged = apply(rest, true, "--acknowledge-suspended", SUSPENDED);
            assertThat(acknowledged.exit()).as(acknowledged.out() + acknowledged.err()).isZero();
            assertThat(direct(SUSPENDED)).contains("CONDUCTEUR");
            assertThat(JSON.readTree(plan().toFile()).path("operations")).as("converged again").isEmpty();
        } finally {
            disableWriter();
            restoreTheFixture();
        }
    }

    @Test
    @Order(11)
    void administratorAdditionsAndEveryRemovalAreReportedAndLeftAlone() throws Exception {
        revoke(DRIVER, "CONDUCTEUR");
        revoke(ADMIN, "ADMINISTRATEUR");
        grant(MEMBER, "ORGANISATEUR"); // held in Keycloak, not granted by user_db: a removal in the plan
        enableWriter();
        try {
            Path plan = plan();
            assertThat(JSON.readTree(Files.readString(plan)).path("operations").findValuesAsText("action"))
                    .contains("ADD", "REMOVE");

            Result done = apply(plan, true);
            assertThat(done.exit()).as(done.out() + done.err()).isEqualTo(2);
            assertThat(direct(DRIVER)).contains("CONDUCTEUR");
            assertThat(direct(ADMIN)).as("no administrator assignment in this phase").doesNotContain("ADMINISTRATEUR");
            assertThat(direct(MEMBER)).as("no removal in this phase").contains("ORGANISATEUR");
            assertThat(results(auditOf(plan))).contains("DEFERRED_ADMINISTRATOR ADMINISTRATEUR 000000000005",
                    "DEFERRED_REMOVAL ORGANISATEUR 000000000001", "ADDED_VERIFIED CONDUCTEUR 000000000002");
        } finally {
            disableWriter();
            restoreTheFixture();
        }
    }

    @Test
    @Order(12)
    void aPlanThatTheWorldHasMovedAwayFromIsRefusedAndNothingIsWritten() throws Exception {
        revoke(DRIVER, "CONDUCTEUR");
        enableWriter();
        try {
            Path plan = plan();
            revoke(ORGANIZER, "ORGANISATEUR"); // Keycloak changed after the plan
            Result keycloakChanged = apply(plan, true);
            assertThat(keycloakChanged.exit()).isEqualTo(4);
            assertThat(keycloakChanged.err()).contains("PLAN_STALE");
            grant(ORGANIZER, "ORGANISATEUR");

            sql("update utilisateur set statut = 'ACTIF' where keycloak_subject = ?", SUSPENDED); // user_db changed after
            Result databaseChanged = apply(plan, true);
            assertThat(databaseChanged.exit()).isEqualTo(4);
            assertThat(databaseChanged.err()).contains("PLAN_STALE");
            sql("update utilisateur set statut = 'SUSPENDU' where keycloak_subject = ?", SUSPENDED);

            assertThat(direct(DRIVER)).doesNotContain("CONDUCTEUR");
            // a dry run says the same while the world differs, and the plan is valid again once it does not:
            // validity is a matter of state and age, never of a record kept somewhere
            revoke(ORGANIZER, "ORGANISATEUR");
            assertThat(apply(plan, false).err()).contains("PLAN_STALE");
            grant(ORGANIZER, "ORGANISATEUR");
            assertThat(apply(plan, false).exit()).isEqualTo(2);
        } finally {
            disableWriter();
            restoreTheFixture();
        }
    }

    @Test
    @Order(13)
    void oneExecutionAtATimeOnTheMachineAndOnTheDatabase() throws Exception {
        revoke(DRIVER, "CONDUCTEUR");
        enableWriter();
        try {
            Path plan = plan();
            // another execution holds the database lock
            String name = "rolesync-" + sha256(DB).substring(0, 32);
            try (Connection holder = rootConnection(); Statement s = holder.createStatement()) {
                try (ResultSet rs = s.executeQuery("SELECT GET_LOCK('" + name + "', 0)")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                }
                Result blocked = apply(plan, true);
                assertThat(blocked.exit()).isEqualTo(4);
                assertThat(blocked.err()).contains("LOCK_HELD");
            }
            // another execution holds the lock of this machine
            Files.createDirectories(LOCK.getParent());
            try (FileChannel channel = FileChannel.open(LOCK, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock held = channel.tryLock()) {
                assertThat(held).isNotNull();
                Result blocked = apply(plan, true);
                assertThat(blocked.exit()).isEqualTo(4);
                assertThat(blocked.err()).contains("LOCK_HELD");
            }
            assertThat(direct(DRIVER)).doesNotContain("CONDUCTEUR");
            // a refused start does not use the plan up
            Result done = apply(plan, true);
            assertThat(done.exit()).as(done.out() + done.err()).isZero();
            assertThat(direct(DRIVER)).contains("CONDUCTEUR");
        } finally {
            disableWriter();
            restoreTheFixture();
        }
    }

    // --- changes between the verification and the writing, lost locks, lost answers, a kill switch ---

    /** The check of one role by its identifier, made right before an addition (the plan's reads end in /composites). */
    private static boolean isRoleCheck(String path) {
        return path.matches(".*/roles-by-id/[0-9a-f-]{36}");
    }

    private static boolean isWrite(String method, String path) {
        return method.equals("POST") && path.contains("/role-mappings/realm");
    }

    @Test
    @Order(20)
    void aProfileThatChangedBetweenTheVerificationAndTheWriteStopsTheExecutionAtOnce() throws Exception {
        revoke(DRIVER, "CONDUCTEUR");
        revoke(ORGANIZER, "ORGANISATEUR");
        enableWriter();
        try (HttpGate gate = new HttpGate("localhost", Integer.parseInt(keycloak.baseUrl().replaceAll(".*:", "")))) {
            String issuer = gate.baseUrl() + "/realms/campride";
            Path plan = planAt(gate.baseUrl(), issuer);
            AtomicInteger roleChecks = new AtomicInteger();
            gate.before((method, path) -> {
                if (isRoleCheck(path) && roleChecks.incrementAndGet() == 2) { // the second addition is next
                    sql("delete a from attribution_role a join utilisateur u on u.id = a.utilisateur_id join role r on "
                            + "r.id = a.role_id where u.keycloak_subject = ? and r.code = 'ORGANISATEUR'", ORGANIZER);
                }
            });
            Result result = apply(gate.baseUrl(), issuer, plan, true);

            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(1);
            assertThat(result.err()).contains("STATE_CHANGED");
            assertThat(direct(DRIVER)).as("the first addition was made and verified").contains("CONDUCTEUR");
            assertThat(direct(ORGANIZER)).as("the second one never happened").doesNotContain("ORGANISATEUR");
            JsonNode audit = auditOf(plan);
            assertThat(audit.path("outcome").asText()).isEqualTo("STOPPED");
            assertThat(audit.path("stopCode").asText()).isEqualTo("STATE_CHANGED");
            assertThat(results(audit)).containsExactlyInAnyOrder("ADDED_VERIFIED CONDUCTEUR 000000000002",
                    "NOT_ATTEMPTED ORGANISATEUR 000000000004");
        } finally {
            disableWriter();
            restoreTheFixture();
            sql("insert ignore into attribution_role (utilisateur_id, role_id) select u.id, r.id from utilisateur u, role r "
                    + "where u.keycloak_subject = ? and r.code = 'ORGANISATEUR'", ORGANIZER);
        }
    }

    @Test
    @Order(21)
    void aRoleThatBecameCompositeIsNotAssigned() throws Exception {
        revoke(DRIVER, "CONDUCTEUR");
        enableWriter();
        try (HttpGate gate = new HttpGate("localhost", Integer.parseInt(keycloak.baseUrl().replaceAll(".*:", "")))) {
            String issuer = gate.baseUrl() + "/realms/campride";
            Path plan = planAt(gate.baseUrl(), issuer);
            gate.before((method, path) -> {
                if (isRoleCheck(path)) {
                    keycloak.setup("POST", "/roles/CONDUCTEUR/composites", List.of(role("MEMBRE")));
                }
            });
            Result result = apply(gate.baseUrl(), issuer, plan, true);

            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(1);
            assertThat(result.err()).contains("ROLE_IS_COMPOSITE");
            assertThat(direct(DRIVER)).doesNotContain("CONDUCTEUR");
            assertThat(auditOf(plan).path("stopCode").asText()).isEqualTo("ROLE_IS_COMPOSITE");
        } finally {
            keycloak.setup("DELETE", "/roles/CONDUCTEUR/composites", List.of(role("MEMBRE")));
            disableWriter();
            restoreTheFixture();
        }
    }

    @Test
    @Order(22)
    void lostOwnershipOfTheDatabaseLockOrOfTheLocalLockAbortsBeforeTheNextWrite() throws Exception {
        for (String lock : List.of("database", "local")) {
            revoke(DRIVER, "CONDUCTEUR");
            revoke(ORGANIZER, "ORGANISATEUR");
            enableWriter();
            try (HttpGate gate = new HttpGate("localhost", Integer.parseInt(keycloak.baseUrl().replaceAll(".*:", "")))) {
                String issuer = gate.baseUrl() + "/realms/campride";
                Path plan = planAt(gate.baseUrl(), issuer);
                AtomicInteger writes = new AtomicInteger();
                gate.before((method, path) -> {
                    if (isWrite(method, path) && writes.incrementAndGet() == 1) {
                        try {
                            if (lock.equals("database")) {
                                try (Connection root = rootConnection(); Statement s = root.createStatement();
                                     ResultSet rs = s.executeQuery("SELECT id FROM information_schema.processlist "
                                             + "WHERE user = '" + DB_ACCOUNT + "'")) {
                                    List<Long> sessions = new ArrayList<>();
                                    while (rs.next()) {
                                        sessions.add(rs.getLong(1));
                                    }
                                    for (long id : sessions) {
                                        s.execute("KILL " + id);
                                    }
                                }
                            } else {
                                Files.move(LOCK, work.resolve("moved-lock-" + (++counter))); // replaced under its feet
                                Files.createFile(LOCK);
                            }
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }
                });
                Result result = apply(gate.baseUrl(), issuer, plan, true);

                assertThat(result.exit()).as(lock + ": " + result.out() + result.err()).isEqualTo(1);
                assertThat(result.err()).contains("LOCK_LOST");
                assertThat(direct(DRIVER)).as(lock + ": the write in flight completed and was verified").contains("CONDUCTEUR");
                assertThat(direct(ORGANIZER)).as(lock + ": nothing after the loss").doesNotContain("ORGANISATEUR");
                assertThat(results(auditOf(plan))).containsExactlyInAnyOrder("ADDED_VERIFIED CONDUCTEUR 000000000002",
                        "NOT_ATTEMPTED ORGANISATEUR 000000000004");
            } finally {
                disableWriter();
                restoreTheFixture();
            }
        }
    }

    @Test
    @Order(23)
    void aLostAnswerIsNeverAssumedItIsReadBackAndOnlyThenRepeated() throws Exception {
        // the write reaches Keycloak and the answer is lost: the role is there, so nothing is repeated
        revoke(DRIVER, "CONDUCTEUR");
        enableWriter();
        try (HttpGate gate = new HttpGate("localhost", Integer.parseInt(keycloak.baseUrl().replaceAll(".*:", "")))) {
            String issuer = gate.baseUrl() + "/realms/campride";
            Path plan = planAt(gate.baseUrl(), issuer);
            gate.dropAnswerWhen(KeycloakRoleSyncApplyIT::isWrite);
            Result result = apply(gate.baseUrl(), issuer, plan, true);

            assertThat(result.exit()).as(result.out() + result.err()).isZero();
            assertThat(direct(DRIVER)).contains("CONDUCTEUR");
            assertThat(results(auditOf(plan))).containsExactly("ADDED_VERIFIED_AFTER_UNCERTAIN CONDUCTEUR 000000000002");
            assertThat(gate.requests().stream().filter(r -> r.startsWith("POST") && r.contains("role-mappings")).count())
                    .as("not repeated: the read-back showed the assignment").isEqualTo(1);
        } finally {
            disableWriter();
            restoreTheFixture();
        }

        // the write never reaches Keycloak the first time: the read-back finds nothing, so it is repeated once
        revoke(DRIVER, "CONDUCTEUR");
        enableWriter();
        try (HttpGate gate = new HttpGate("localhost", Integer.parseInt(keycloak.baseUrl().replaceAll(".*:", "")))) {
            String issuer = gate.baseUrl() + "/realms/campride";
            Path plan = planAt(gate.baseUrl(), issuer);
            AtomicInteger writes = new AtomicInteger();
            gate.before((method, path) -> {
                if (isWrite(method, path) && writes.incrementAndGet() == 1) {
                    throw new IllegalStateException("the connection is lost before Keycloak sees the request");
                }
            });
            Result result = apply(gate.baseUrl(), issuer, plan, true);

            assertThat(result.exit()).as(result.out() + result.err()).isZero();
            assertThat(direct(DRIVER)).contains("CONDUCTEUR");
            assertThat(results(auditOf(plan))).containsExactly("ADDED_VERIFIED CONDUCTEUR 000000000002");
        } finally {
            disableWriter();
            restoreTheFixture();
        }

        // and when it never works, the execution stops with the outcome unestablished rather than guessing
        revoke(DRIVER, "CONDUCTEUR");
        enableWriter();
        try (HttpGate gate = new HttpGate("localhost", Integer.parseInt(keycloak.baseUrl().replaceAll(".*:", "")))) {
            String issuer = gate.baseUrl() + "/realms/campride";
            Path plan = planAt(gate.baseUrl(), issuer);
            gate.before((method, path) -> {
                if (isWrite(method, path)) {
                    throw new IllegalStateException("the connection is lost before Keycloak sees the request");
                }
            });
            Result result = apply(gate.baseUrl(), issuer, plan, true);

            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(1);
            assertThat(result.err()).contains("UNCERTAIN_RESPONSE");
            assertThat(direct(DRIVER)).doesNotContain("CONDUCTEUR");
            assertThat(auditOf(plan).path("stopCode").asText()).isEqualTo("UNCERTAIN_RESPONSE");
        } finally {
            disableWriter();
            restoreTheFixture();
        }
    }

    @Test
    @Order(24)
    void theOperatorCanStopTheWriterInTheMiddleOfAnExecution() throws Exception {
        revoke(DRIVER, "CONDUCTEUR");
        revoke(ORGANIZER, "ORGANISATEUR");
        enableWriter();
        try (HttpGate gate = new HttpGate("localhost", Integer.parseInt(keycloak.baseUrl().replaceAll(".*:", "")))) {
            String issuer = gate.baseUrl() + "/realms/campride";
            Path plan = planAt(gate.baseUrl(), issuer);
            AtomicInteger writes = new AtomicInteger();
            gate.before((method, path) -> {
                if (isWrite(method, path) && writes.incrementAndGet() == 2) {
                    disableWriter(); // the kill switch, pulled while the second write is on its way
                }
            });
            Result result = apply(gate.baseUrl(), issuer, plan, true);

            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(1);
            assertThat(direct(DRIVER)).contains("CONDUCTEUR");
            assertThat(direct(ORGANIZER)).doesNotContain("ORGANISATEUR");
            JsonNode audit = auditOf(plan);
            assertThat(audit.path("outcome").asText()).isEqualTo("STOPPED");
            assertThat(results(audit)).containsExactlyInAnyOrder("ADDED_VERIFIED CONDUCTEUR 000000000002",
                    "NOT_ATTEMPTED ORGANISATEUR 000000000004");
        } finally {
            disableWriter();
            restoreTheFixture();
        }
    }

    @Test
    @Order(25)
    void aWriterThatIsNotTheWriterIsRefusedBeforeAnythingIsWritten() throws Exception {
        revoke(DRIVER, "CONDUCTEUR");
        Path plan = plan();
        Map<String, String> reader = env(true);
        reader.put("ROLESYNC_WRITER_CLIENT_ID", READER); // the read-only client offered as the writer
        reader.put("ROLESYNC_WRITER_CLIENT_SECRET", readerSecret);
        Result result = guarded(RoleSyncTool.run(reader, "apply", "--keycloak-url", keycloak.baseUrl(), "--realm", "campride",
                "--expect-issuer", keycloak.issuer(), "--expect-database", DB, "--plan", plan.toString(), "--audit-dir",
                AUDIT.toString(), "--lock-file", LOCK.toString(), "--execute", "--approve", fingerprint(plan)));
        assertThat(result.exit()).isEqualTo(4);
        assertThat(result.err()).containsAnyOf("WRITER_IS_READER");
        assertThat(direct(DRIVER)).doesNotContain("CONDUCTEUR");

        // a client with a standard administrative role is refused as a writer, whatever it could do
        String impostorSecret = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID();
        keycloak.setup("POST", "/clients", Map.of("clientId", "impostor", "enabled", true, "publicClient", false, "secret",
                impostorSecret, "serviceAccountsEnabled", true, "standardFlowEnabled", false,
                "fullScopeAllowed", true, "defaultClientScopes", List.of("basic", "roles")));
        Map<String, String> impostor = env(true);
        impostor.put("ROLESYNC_WRITER_CLIENT_ID", "impostor");
        impostor.put("ROLESYNC_WRITER_CLIENT_SECRET", impostorSecret);
        String uuid = keycloak.setup("GET", "/clients?clientId=impostor", null).get(0).path("id").asText();
        String account = keycloak.setup("GET", "/clients/" + uuid + "/service-account-user", null).path("id").asText();
        String managementId = keycloak.setup("GET", "/clients?clientId=realm-management", null).get(0).path("id").asText();
        keycloak.setup("POST", "/users/" + account + "/role-mappings/clients/" + managementId,
                List.of(keycloak.setup("GET", "/clients/" + managementId + "/roles/manage-users", null)));
        Result excess = guarded(RoleSyncTool.run(impostor, "apply", "--keycloak-url", keycloak.baseUrl(), "--realm", "campride",
                "--expect-issuer", keycloak.issuer(), "--expect-database", DB, "--plan", plan.toString(), "--audit-dir",
                AUDIT.toString(), "--lock-file", LOCK.toString(), "--execute", "--approve", fingerprint(plan)));
        assertThat(excess.exit()).isEqualTo(4);
        assertThat(excess.err()).contains("WRITER_EXCESS_PRIVILEGES");
        assertThat(direct(DRIVER)).as("manage-users was never used: the tool refuses such a writer").doesNotContain("CONDUCTEUR");
        keycloak.setup("DELETE", "/clients/" + uuid, null);
        restoreTheFixture();
    }

    // ============================================================= reproducibility and restart behaviour

    @Test
    @Order(30)
    void theConfigurationIsReproducibleOnAFreshRealmAndFailsClosedWhenTheFeatureIsOff() throws Exception {
        Path data = Files.createTempDirectory(work, "kcdata");
        String secret;
        try (KeycloakServer fresh = KeycloakServer.developmentWithFeatures(generated, FEATURE, data)) {
            Path secretFile = work.resolve("fresh-secret");
            Result provisioned = provision(fresh, "provision", "--accept-preview-feature", "--secret-out", secretFile.toString());
            assertThat(provisioned.exit()).as(provisioned.out() + provisioned.err()).isZero();
            secret = Files.readString(secretFile).strip();
            assertThat(provision(fresh, "enable").exit()).isZero();
            assertThat(writeOn(fresh, secret, "MEMBRE")).isEqualTo(204);
            assertThat(writeOn(fresh, secret, "ADMINISTRATEUR")).isEqualTo(403);
        }
        // the same realm, restarted WITHOUT the preview feature: the permissions do not apply, the writer can do nothing
        try (KeycloakServer without = KeycloakServer.developmentWithFeatures(generated, null, data)) {
            assertThat(writeOn(without, secret, "MEMBRE")).as("fail closed").isEqualTo(403);
            assertThat(writeOn(without, secret, "CONDUCTEUR")).isEqualTo(403);
        }
        // and with the feature again, from the same database: the configuration is still there
        try (KeycloakServer again = KeycloakServer.developmentWithFeatures(generated, FEATURE, data)) {
            assertThat(writeOn(again, secret, "ORGANISATEUR")).isEqualTo(204);
            assertThat(writeOn(again, secret, "ADMINISTRATEUR")).isEqualTo(403);
            Result verify = provision(again, "verify");
            assertThat(verify.exit()).as(verify.out() + verify.err()).isZero();
        }
    }

    @Test
    @Order(31)
    void aRealmWithoutThePreviewFeatureCannotBeProvisioned() throws Exception {
        try (KeycloakServer plain = KeycloakServer.developmentWithFeatures(generated, null, Files.createTempDirectory(work, "kcplain"))) {
            Result result = provision(plain, "provision", "--accept-preview-feature");
            assertThat(result.exit()).as(result.out() + result.err()).isEqualTo(1);
            assertThat(result.err()).contains("admin-fine-grained-authz");
        }
    }

    /** One addition by the writer of {@code server} to a synthetic account of that server; the HTTP status. */
    private static int writeOn(KeycloakServer server, String secret, String role) throws Exception {
        String user = "canary-" + (++counter);
        server.setup("POST", "/users", Map.of("username", user, "enabled", true));
        String id = server.setup("GET", "/users?username=" + user + "&exact=true", null).get(0).path("id").asText();
        String token = server.clientCredentials(WRITER, secret, null).access();
        if (token == null) {
            return 0;
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(server.baseUrl() + "/admin/realms/campride/users/" + id
                        + "/role-mappings/realm")).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(List.of(
                        server.setup("GET", "/roles/" + role, null))))).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static String sha256(String text) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
