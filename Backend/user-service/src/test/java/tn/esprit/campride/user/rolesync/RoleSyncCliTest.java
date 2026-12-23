package tn.esprit.campride.user.rolesync;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tn.esprit.campride.testsupport.DevTool.Result;
import tn.esprit.campride.testsupport.RoleSyncTool;

/** The command line of tools/role-sync, with a fake Keycloak: transport, secrets, client checks, and what it sends. */
class RoleSyncCliTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SECRET = "unit-test-client-secret-0123456789";
    private static final String[] COMMON = {"--realm", "campride", "--expect-database", "user_db_dev"};

    private HttpServer server;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile String issuer;
    private volatile Map<String, Object> claims;
    private volatile int adminStatus = 200;
    private volatile int tokenStatus = 200;
    private String token;

    @BeforeEach
    void startFakeKeycloak() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        issuer = "http://127.0.0.1:" + server.getAddress().getPort() + "/realms/campride";
        claims = Map.of("azp", "campride-role-sync", "aud", "realm-management",
                "resource_access", Map.of("realm-management", Map.of("roles", List.of("view-users", "view-realm"))));
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            byte[] body;
            int status = 200;
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/.well-known/openid-configuration")) {
                body = ("{\"issuer\":\"" + issuer + "\"}").getBytes(StandardCharsets.UTF_8);
            } else if (path.endsWith("/protocol/openid-connect/token")) {
                status = tokenStatus;
                token = "eyJhbGciOiJub25lIn0." + Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(JSON.writeValueAsBytes(claims)) + ".c2ln";
                body = status == 200 ? ("{\"access_token\":\"" + token + "\"}").getBytes(StandardCharsets.UTF_8)
                        : "{\"error\":\"unauthorized_client\"}".getBytes(StandardCharsets.UTF_8);
            } else {
                status = adminStatus;
                body = (adminStatus == 200 ? "{\"realm\":\"campride\",\"id\":\"x\",\"defaultRole\":{\"id\":\"d\",\"name\":\"d\"}}"
                        : "{}").getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private Result checkAccess(String... extra) {
        String[] arguments = new String[3 + COMMON.length + 2 + extra.length];
        arguments[0] = "check-access";
        arguments[1] = "--keycloak-url";
        arguments[2] = url();
        System.arraycopy(COMMON, 0, arguments, 3, COMMON.length);
        arguments[3 + COMMON.length] = "--expect-issuer";
        arguments[4 + COMMON.length] = issuer;
        System.arraycopy(extra, 0, arguments, 5 + COMMON.length, extra.length);
        return RoleSyncTool.run(Map.of("ROLESYNC_KC_CLIENT_ID", "campride-role-sync",
                "ROLESYNC_KC_CLIENT_SECRET", SECRET), arguments);
    }

    private static void assertNoSecretIn(Result result, String... more) {
        String all = result.out() + result.err();
        assertThat(all).doesNotContain(SECRET).doesNotContain("eyJ").doesNotContain("Bearer");
        for (String value : more) {
            assertThat(all).doesNotContain(value);
        }
    }

    // --- usage and transport ---

    @Test
    void noArgumentsOrAnUnknownCommandIsAUsageError() {
        assertThat(RoleSyncTool.run(Map.of()).exit()).isEqualTo(1);
        assertThat(RoleSyncTool.run(Map.of(), "apply").exit()).isEqualTo(1); // there is no apply command yet
        assertThat(RoleSyncTool.run(Map.of(), "plan", "--unknown", "x").exit()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"--client-secret", "--secret", "--password", "--db-password", "--token", "--client-credentials"})
    void aSecretOnTheCommandLineIsRefusedAndNeverEchoed(String option) {
        Result result = RoleSyncTool.run(Map.of(), "plan", option, "hunter2-value-of-a-secret");

        assertThat(result.exit()).isEqualTo(4);
        assertThat(result.err()).contains("SECRET_ON_COMMAND_LINE");
        assertThat(result.out() + result.err()).doesNotContain("hunter2-value-of-a-secret");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://keycloak.example.com:8180", "http://10.1.2.3:8180", "http://localhost.evil.example",
            "http://192.168.0.10", "http://[2001:db8::1]:8180", "http://127.0.0.1.evil.example"})
    void plainHttpOutsideTheLoopbackInterfaceIsRefused(String address) {
        Result result = RoleSyncTool.run(Map.of(), "plan", "--keycloak-url", address, "--realm", "campride",
                "--expect-issuer", address + "/realms/campride", "--expect-database", "user_db_dev");

        assertThat(result.exit()).isEqualTo(4);
        assertThat(result.err()).contains("INSECURE_TRANSPORT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8180", "http://127.0.0.1:8180", "http://127.5.5.5", "http://[::1]:8180",
            "https://keycloak.example.com", "https://10.1.2.3:8443"})
    void loopbackHttpAndAnyHttpsPassTheTransportCheck(String address) {
        Result result = RoleSyncTool.run(Map.of(), "plan", "--keycloak-url", address, "--realm", "campride",
                "--expect-issuer", address + "/realms/campride", "--expect-database", "user_db_dev");

        assertThat(result.exit()).isEqualTo(1); // it got as far as the missing credentials
        assertThat(result.err()).contains("ROLESYNC_KC_CLIENT_ID is not set");
    }

    @Test
    void aUrlWithCredentialsAPathOrAQueryIsNotAKeycloakAddress() {
        for (String address : List.of("https://user:pw@keycloak.example.com", "https://keycloak.example.com/auth",
                "https://keycloak.example.com?x=1", "ftp://keycloak.example.com")) {
            Result result = RoleSyncTool.run(Map.of(), "plan", "--keycloak-url", address, "--realm", "campride",
                    "--expect-issuer", "x", "--expect-database", "user_db_dev");
            assertThat(result.exit()).as(address).isIn(1, 4);
            assertThat(result.out() + result.err()).doesNotContain("pw@");
        }
    }

    @Test
    void theTargetIsAlwaysNamedExplicitly() {
        assertThat(RoleSyncTool.run(Map.of(), "plan", "--keycloak-url", "https://k.example.com", "--realm", "campride",
                "--expect-issuer", "x").err()).contains("--expect-database is required");
        assertThat(RoleSyncTool.run(Map.of(), "plan", "--keycloak-url", "https://k.example.com", "--realm", "campride",
                "--expect-database", "user_db_dev").err()).contains("--expect-issuer is required");
    }

    // --- secrets ---

    @Test
    void aSecretFileThatOthersCanReadIsRefused(@TempDir Path directory) throws IOException {
        Path file = Files.writeString(directory.resolve("secret"), SECRET);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));

        Result result = RoleSyncTool.run(Map.of("ROLESYNC_KC_CLIENT_ID", "campride-role-sync",
                "ROLESYNC_KC_CLIENT_SECRET_FILE", file.toString()), "check-access", "--keycloak-url", url(),
                "--realm", "campride", "--expect-issuer", issuer, "--expect-database", "user_db_dev");

        assertThat(result.exit()).isEqualTo(4);
        assertThat(result.err()).contains("SECRET_FILE_TOO_OPEN");
        assertNoSecretIn(result);
        assertThat(requests).as("nothing was sent").isEmpty();
    }

    @Test
    void aSecretFileOnlyItsOwnerCanReadIsUsedAndTwoSourcesAreRefused(@TempDir Path directory) throws IOException {
        Path file = Files.writeString(directory.resolve("secret"), SECRET + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        Map<String, String> env = Map.of("ROLESYNC_KC_CLIENT_ID", "campride-role-sync",
                "ROLESYNC_KC_CLIENT_SECRET_FILE", file.toString());
        String[] arguments = {"check-access", "--keycloak-url", url(), "--realm", "campride", "--expect-issuer", issuer,
                "--expect-database", "user_db_dev"};

        Result used = RoleSyncTool.run(env, arguments);

        assertThat(used.err()).doesNotContain("SECRET_FILE");
        assertThat(requests).anyMatch(r -> r.startsWith("POST /realms/campride/protocol/openid-connect/token"));
        assertNoSecretIn(used);

        Map<String, String> both = new java.util.HashMap<>(env);
        both.put("ROLESYNC_KC_CLIENT_SECRET", SECRET);
        Result refused = RoleSyncTool.run(both, arguments);
        assertThat(refused.exit()).isEqualTo(1);
        assertThat(refused.err()).contains("both set");
        assertNoSecretIn(refused);
    }

    // --- the client and the target ---

    @Test
    void aRealmWhoseIssuerIsNotTheExpectedOneIsRefusedBeforeAnythingIsRead() {
        Result result = checkAccess("--keycloak-url", url()); // duplicate on purpose is rejected: use another expectation
        assertThat(result.exit()).isEqualTo(1);

        requests.clear();
        String[] arguments = {"check-access", "--keycloak-url", url(), "--realm", "campride", "--expect-issuer",
                "https://another.example.com/realms/campride", "--expect-database", "user_db_dev"};
        Result wrong = RoleSyncTool.run(Map.of("ROLESYNC_KC_CLIENT_ID", "campride-role-sync",
                "ROLESYNC_KC_CLIENT_SECRET", SECRET), arguments);

        assertThat(wrong.exit()).isEqualTo(4);
        assertThat(wrong.err()).contains("WRONG_ISSUER");
        assertThat(requests).noneMatch(r -> r.contains("/admin/"));
        assertNoSecretIn(wrong);
    }

    @Test
    void aClientHoldingAnythingBeyondReadingIsRefused() {
        claims = Map.of("azp", "campride-role-sync", "aud", "realm-management", "resource_access",
                Map.of("realm-management", Map.of("roles", List.of("view-users", "view-realm", "manage-users", "view-clients"))));

        Result result = checkAccess();

        assertThat(result.exit()).isEqualTo(4);
        assertThat(result.err()).contains("EXCESS_PRIVILEGES").contains("manage-users").contains("view-clients");
        assertThat(requests).noneMatch(r -> r.contains("/admin/"));
        assertNoSecretIn(result);
    }

    @Test
    void aClientWithABusinessRoleOrAServiceAudienceIsNotADedicatedClient() {
        claims = Map.of("azp", "campride-role-sync", "aud", "realm-management", "realm_access",
                Map.of("roles", List.of("ADMINISTRATEUR")), "resource_access",
                Map.of("realm-management", Map.of("roles", List.of("view-users", "view-realm"))));
        Result business = checkAccess();
        assertThat(business.exit()).isEqualTo(4);
        assertThat(business.err()).contains("BUSINESS_ROLES_ON_SYNC_CLIENT");

        claims = Map.of("azp", "campride-role-sync", "aud", List.of("realm-management", "user-service"),
                "resource_access", Map.of("realm-management", Map.of("roles", List.of("view-users", "view-realm"))));
        Result audience = checkAccess();
        assertThat(audience.exit()).isEqualTo(4);
        assertThat(audience.err()).contains("AUDIENCE_NOT_ISOLATED").contains("user-service");

        claims = Map.of("azp", "someone-else", "aud", "realm-management");
        assertThat(checkAccess().err()).contains("CLIENT_MISMATCH");
    }

    @Test
    void aClientThatLacksPermissionsIsToldWhichOnesAndNothingIsWritten() {
        adminStatus = 403;

        Result result = checkAccess();

        assertThat(result.exit()).isEqualTo(4);
        assertThat(result.out()).contains("DENIED realm").contains("DENIED account");
        assertThat(result.err()).contains("MISSING_PERMISSION").contains("view-users and view-realm");
        assertNoSecretIn(result);
    }

    @Test
    void aRefusedTokenRequestIsReportedWithoutTheSecretOrTheResponse() {
        tokenStatus = 401;

        Result result = checkAccess();

        assertThat(result.exit()).isEqualTo(1);
        assertThat(result.err()).contains("token request was refused");
        assertNoSecretIn(result, "unauthorized_client");
    }

    @Test
    void onlyReadsAndTheTokenRequestAreEverSent() {
        Result result = checkAccess(); // the fake answers 200 everywhere; the database is then missing

        assertThat(result.exit()).isEqualTo(1);
        assertThat(result.err()).contains("ROLESYNC_DB_URL is not set");
        assertThat(requests).isNotEmpty();
        assertThat(requests).allMatch(r -> r.startsWith("GET ")
                || r.startsWith("POST /realms/campride/protocol/openid-connect/token"));
        assertThat(requests.stream().filter(r -> r.startsWith("POST "))).hasSize(1);
        // only the allowed probes, and only for the nil account: no real person is ever asked about
        assertThat(requests.stream().filter(r -> r.contains("/users/") || r.contains("/groups/")))
                .allMatch(r -> r.contains("00000000-0000-0000-0000-000000000000"));
        assertNoSecretIn(result);
    }

    // --- the read-only database account ---

    @Test
    void theAccountSqlGrantsOnlySelectOnTheColumnsTheToolReadsAndContainsNoPassword() {
        Result result = RoleSyncTool.run(Map.of(), "print-db-account-sql", "--database", "user_db_dev", "--account",
                "campride_rolesync_ro", "--host", "localhost");

        assertThat(result.exit()).isZero();
        String sql = result.out();
        assertThat(sql).contains("IDENTIFIED BY RANDOM PASSWORD").doesNotContain("IDENTIFIED BY '");
        assertThat(sql.lines().filter(l -> l.startsWith("GRANT"))).hasSize(6).allMatch(l -> l.startsWith("GRANT SELECT ("));
        assertThat(sql).doesNotContain("email", "nom", "prenom", "telephone", "created_at", "ALL PRIVILEGES", "INSERT",
                "UPDATE", "DELETE", "GRANT OPTION", "*.*");
        assertThat(sql).contains("`user_db_dev`.`utilisateur`").contains("(id, keycloak_subject, statut)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"x'; DROP USER root", "a b", "", "name-with-dash", "x`y"})
    void theAccountSqlRefusesNamesThatCouldInjectStatements(String account) {
        Result result = RoleSyncTool.run(Map.of(), "print-db-account-sql", "--database", "user_db_dev", "--account", account);

        assertThat(result.exit()).isEqualTo(1);
        assertThat(result.out()).isEmpty();
    }
}
