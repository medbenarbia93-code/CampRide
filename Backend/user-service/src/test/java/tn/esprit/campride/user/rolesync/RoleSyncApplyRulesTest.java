package tn.esprit.campride.user.rolesync;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tn.esprit.campride.testsupport.DevTool.Result;
import tn.esprit.campride.testsupport.RoleSyncTool;

/**
 * The rules of the apply command that hold before anything is read or written: what a plan must be to be accepted, what
 * the writer can physically send, and what the source of the tool can never contain. No Docker, no Keycloak: a refusal
 * (exit 4) on an address where nothing listens proves that the check came first.
 */
class RoleSyncApplyRulesTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ISSUER = "http://127.0.0.1:9/realms/campride";
    private static final String SUBJECT = "00000000-0000-4000-8000-000000000002";
    private static final String ROLE_ID = "11111111-1111-4111-8111-111111111111";

    @TempDir
    Path directory;

    private HttpServer server;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private volatile int writeStatus = 204;

    @BeforeEach
    void stub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] answer = new byte[0];
            int status = writeStatus;
            if (exchange.getRequestURI().getPath().endsWith("/token")) {
                String claims = Base64.getUrlEncoder().withoutPadding().encodeToString(
                        "{\"azp\":\"w\",\"iat\":1,\"exp\":61}".getBytes(StandardCharsets.UTF_8));
                answer = ("{\"access_token\":\"e30." + claims + ".c2ln\"}").getBytes(StandardCharsets.UTF_8);
                status = 200;
            }
            exchange.sendResponseHeaders(status, answer.length == 0 ? -1 : answer.length);
            if (answer.length > 0) {
                exchange.getResponseBody().write(answer);
            }
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    // ------------------------------------------------------------------------------------------ the source

    @Test
    void theSourceOfTheToolCanOnlyEverAddRoleMappingsAndNeverRemovesAnything() throws IOException {
        String source = Files.readString(RoleSyncTool.SOURCE);

        // three POSTs: the token of the reader, the token of the writer, and the one write
        assertThat(count(source, ".POST(")).isEqualTo(3);
        assertThat(source).doesNotContain(".DELETE(").doesNotContain("\"DELETE\"").doesNotContain(".PUT(")
                .doesNotContain("\"PUT\"").doesNotContain(".method(").doesNotContain("HttpMethod");
        // one write call, to one path, adding exactly one role
        assertThat(count(source, "int addRealmRole(")).isEqualTo(1);
        assertThat(source).contains("/role-mappings/realm$");
        // never an administrator's credentials, never a password grant, never a client secret reader
        assertThat(source).doesNotContain("grant_type=password").doesNotContain("admin-cli")
                .doesNotContain("client-secret").doesNotContain("reset-password");
    }

    @Test
    void theProvisioningOfTheWriterIsASeparateDevelopmentToolThatTheApplyToolNeverCalls() throws IOException {
        String apply = Files.readString(RoleSyncTool.SOURCE);
        String provisioner = Files.readString(RoleSyncTool.PROVISIONER);

        assertThat(apply).doesNotContain("PROVISION_KC_").doesNotContain("management/permissions")
                .doesNotContain("authz/resource-server");
        assertThat(provisioner).contains("NOT_A_LOCAL_DEVELOPMENT_SERVER").contains("PREVIEW_NOT_ACCEPTED");
    }

    // ------------------------------------------------------------------------------------------ the writer

    @Test
    void theWriterSendsOneKindOfRequestAndRefusesAnythingElseBeforeSendingAnything() throws Exception {
        Object writer = writer();
        String name = "addRealmRole";
        // an administrator, an unknown role, a malformed subject or role id: nothing leaves the process
        for (Object[] attempt : new Object[][] {
                {SUBJECT, ROLE_ID, "ADMINISTRATEUR"}, {SUBJECT, ROLE_ID, "default-roles-campride"},
                {SUBJECT, ROLE_ID, "realm-admin"}, {"../" + SUBJECT, ROLE_ID, "MEMBRE"},
                {SUBJECT + "/../../x", ROLE_ID, "MEMBRE"}, {SUBJECT, "not-an-id", "MEMBRE"}, {SUBJECT, ROLE_ID, null}}) {
            assertThat(invoke(writer, name, attempt)).isInstanceOf(IllegalStateException.class);
        }
        assertThat(requests).isEmpty();

        assertThat(invoke(writer, name, new Object[] {SUBJECT, ROLE_ID, "CONDUCTEUR"})).isEqualTo(204);
        assertThat(requests).containsExactly("POST /realms/campride/protocol/openid-connect/token",
                "POST /admin/realms/campride/users/" + SUBJECT + "/role-mappings/realm");
        assertThat(JSON.readTree(bodies.get(1)).toString())
                .isEqualTo("[{\"id\":\"" + ROLE_ID + "\",\"name\":\"CONDUCTEUR\"}]");
    }

    @Test
    void aRefusedWriteIsReportedAsItsStatusAndAnExpiredTokenIsRenewedOnce() throws Exception {
        Object writer = writer();
        writeStatus = 403;
        assertThat(invoke(writer, "addRealmRole", new Object[] {SUBJECT, ROLE_ID, "MEMBRE"})).isEqualTo(403);

        writeStatus = 401; // never accepted: renewed once, then the answer is given as it is
        requests.clear();
        assertThat(invoke(writer, "addRealmRole", new Object[] {SUBJECT, ROLE_ID, "MEMBRE"})).isEqualTo(401);
        assertThat(requests.stream().filter(r -> r.endsWith("/token")).count()).isEqualTo(1);
        assertThat(requests.stream().filter(r -> r.contains("role-mappings")).count()).isEqualTo(2);
    }

    // ------------------------------------------------------------------------------------------ the plan

    @Test
    void anExpiredPlanIsRefusedAndSoIsOneFromTheFuture() throws Exception {
        assertThat(refused(plan(p -> p.put("generatedAt", Instant.now().minusSeconds(11 * 60).toString())), false))
                .isEqualTo("PLAN_EXPIRED");
        assertThat(refused(plan(p -> p.put("generatedAt", Instant.now().minusSeconds(9 * 60).toString())
                .put("expiresAt", Instant.now().minusSeconds(1).toString())), false)).isEqualTo("PLAN_EXPIRED");
        assertThat(refused(plan(p -> p.put("generatedAt", Instant.now().plusSeconds(600).toString())), false))
                .isEqualTo("PLAN_FROM_THE_FUTURE");
    }

    @Test
    void aModifiedPlanIsRefusedEvenWhenItIsStillValidJson() throws Exception {
        Path file = plan(p -> { });
        ObjectNode edited = (ObjectNode) JSON.readTree(file.toFile());
        ((ObjectNode) edited.withArray("operations").get(0)).put("subject", "00000000-0000-4000-8000-000000000009");
        Files.writeString(file, edited.toPrettyString(), StandardCharsets.UTF_8); // the fingerprint is the old one

        assertThat(refused(file, false)).isEqualTo("PLAN_MODIFIED");
        ObjectNode forged = (ObjectNode) JSON.readTree(file.toFile());
        forged.put("planFingerprint", "0".repeat(64));
        Files.writeString(file, forged.toPrettyString(), StandardCharsets.UTF_8);
        assertThat(refused(file, false)).isEqualTo("PLAN_MODIFIED");
        Files.writeString(file, "{not json");
        assertThat(refused(file, false)).isEqualTo("PLAN_UNREADABLE");
    }

    @Test
    void aPlanOfAnotherTargetOrSchemaOrWithLooseFilePermissionsIsRefused() throws Exception {
        assertThat(refused(plan(p -> ((ObjectNode) p.get("target")).put("realm", "other")), false))
                .isEqualTo("PLAN_TARGET_MISMATCH");
        assertThat(refused(plan(p -> ((ObjectNode) p.get("target")).put("database", "user_db")), false))
                .isEqualTo("PLAN_TARGET_MISMATCH");
        assertThat(refused(plan(p -> ((ObjectNode) p.get("target")).put("issuer", "http://127.0.0.1:9/realms/x")), false))
                .isEqualTo("PLAN_TARGET_MISMATCH");
        assertThat(refused(plan(p -> p.put("schemaVersion", 1)), false)).isEqualTo("PLAN_SCHEMA_UNSUPPORTED");
        Path loose = plan(p -> { });
        Files.setPosixFilePermissions(loose, PosixFilePermissions.fromString("rw-r--r--"));
        assertThat(refused(loose, false)).isEqualTo("PLAN_FILE_TOO_OPEN");
    }

    @Test
    void aMalformedOrRepeatedOperationRefusesTheWholePlan() throws Exception {
        assertThat(refused(plan(p -> ((ObjectNode) p.withArray("operations").get(0)).put("subject", "not-a-uuid")), false))
                .isEqualTo("PLAN_UNREADABLE");
        assertThat(refused(plan(p -> ((ObjectNode) p.withArray("operations").get(0)).put("role", "ROOT")), false))
                .isEqualTo("PLAN_UNREADABLE");
        assertThat(refused(plan(p -> ((ObjectNode) p.withArray("operations").get(0)).put("action", "REPLACE")), false))
                .isEqualTo("PLAN_UNREADABLE");
        assertThat(refused(plan(p -> p.withArray("operations").add(p.withArray("operations").get(0).deepCopy())), false))
                .isEqualTo("PLAN_UNREADABLE");
    }

    @Test
    void anOversizedPlanIsRefusedNotTruncated() throws Exception {
        Path fifty = plan(p -> additions(p, 50));
        // fifty is accepted by the limit (the run then fails for want of Keycloak, which is not a refusal)
        assertThat(apply(fifty, false, null).exit()).isNotEqualTo(4);

        Path fiftyOne = plan(p -> additions(p, 51));
        Result result = apply(fiftyOne, false, null);
        assertThat(result.exit()).isEqualTo(4);
        assertThat(result.err()).contains("TOO_MANY_OPERATIONS");
        // deferred operations (removals, administrators) do not count against the limit of additions
        assertThat(apply(plan(p -> {
            additions(p, 50);
            for (int i = 0; i < 10; i++) {
                ObjectNode removal = ((ArrayNode) p.get("operations")).addObject();
                removal.put("id", 100 + i).put("subject", subject(500 + i)).put("action", "REMOVE").put("role", "CONDUCTEUR");
            }
        }), false, null).exit()).isNotEqualTo(4);
    }

    @Test
    void executionNeedsTheFullFingerprintOfTheReviewedPlan() throws Exception {
        Path file = plan(p -> { });
        String fingerprint = JSON.readTree(file.toFile()).path("planFingerprint").asText();

        assertThat(refused(file, true, "0".repeat(64))).isEqualTo("APPROVAL_MISMATCH");
        assertThat(refused(file, true, fingerprint.substring(0, 12))).isEqualTo("APPROVAL_MISMATCH");
        assertThat(refused(file, true, fingerprint.toUpperCase())).isEqualTo("APPROVAL_MISMATCH");
        Result missing = apply(file, true, null); // --execute without --approve is not even accepted
        assertThat(missing.exit()).isEqualTo(1);
        assertThat(missing.err()).contains("--approve");
        Result alone = apply(file, false, fingerprint); // and an approval without --execute means nothing
        assertThat(alone.exit()).isEqualTo(1);
        assertThat(alone.err()).contains("only apply with --execute");
    }

    @Test
    void aPlanIsExecutedOnceWhateverHappenedTheFirstTime() throws Exception {
        Path file = plan(p -> { });
        ObjectNode node = (ObjectNode) JSON.readTree(file.toFile());
        Files.createDirectories(directory.resolve("audit"));
        Files.writeString(directory.resolve("audit").resolve("apply-" + node.path("planId").asText() + ".started"), "x",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE);
        assertThat(refused(file, true, node.path("planFingerprint").asText())).isEqualTo("PLAN_ALREADY_EXECUTED");
    }

    @Test
    void aSecretOnTheCommandLineIsRefusedForTheNewOptionsToo() throws Exception {
        Path file = plan(p -> { });
        for (String option : List.of("--writer-secret", "--writer-client-secret", "--approve-token")) {
            Result result = RoleSyncTool.run(Map.of(), "apply", "--keycloak-url", "http://127.0.0.1:9", "--realm", "campride",
                    "--expect-issuer", ISSUER, "--expect-database", "user_db_dev", "--plan", file.toString(), option, "x");
            assertThat(result.exit()).isEqualTo(4);
            assertThat(result.err()).contains("SECRET_ON_COMMAND_LINE");
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private Object writer() throws Exception {
        Class<?> type = RoleSyncTool.type("RoleSync$Writer");
        Constructor<?> constructor = type.getDeclaredConstructor(String.class, String.class, String.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance("http://127.0.0.1:" + server.getAddress().getPort(), "campride", "w", "s");
    }

    /** The result of the call, or the exception it threw. */
    private static Object invoke(Object target, String method, Object[] arguments) throws Exception {
        java.lang.reflect.Method m = target.getClass().getDeclaredMethod(method, String.class, String.class, String.class);
        m.setAccessible(true);
        try {
            return m.invoke(target, arguments);
        } catch (InvocationTargetException e) {
            return e.getCause();
        }
    }

    private static int count(String text, String part) {
        return text.split(Pattern.quote(part), -1).length - 1;
    }

    private static String subject(int n) {
        return String.format("00000000-0000-4000-8000-%012d", n);
    }

    private static void additions(ObjectNode plan, int n) {
        ArrayNode operations = plan.withArray("operations");
        operations.removeAll();
        for (int i = 1; i <= n; i++) {
            operations.addObject().put("id", i).put("subject", subject(i)).put("action", "ADD").put("role", "CONDUCTEUR")
                    .put("phase", 1);
        }
    }

    /** A plan as the tool writes it (schema 2, fingerprint included), changed by {@code change} before it is sealed. */
    private Path plan(Consumer<ObjectNode> change) throws IOException {
        ObjectNode plan = JSON.createObjectNode();
        plan.put("schemaVersion", 2);
        plan.put("tool", "role-sync");
        plan.put("planId", UUID.randomUUID().toString());
        plan.put("mode", "plan-only: nothing was changed");
        plan.put("generatedAt", Instant.now().toString());
        plan.put("expiresAt", Instant.now().plusSeconds(15 * 60).toString());
        ObjectNode target = plan.putObject("target");
        target.put("realm", "campride").put("issuer", ISSUER).put("realmId", UUID.randomUUID().toString());
        target.put("database", "user_db_dev").put("databaseServerUuid", UUID.randomUUID().toString());
        target.put("flywayVersion", 4);
        target.putObject("roles").put("MEMBRE", ROLE_ID).put("CONDUCTEUR", ROLE_ID);
        ObjectNode scope = plan.putObject("scope");
        scope.putArray("subjects");
        scope.put("allProfiles", true).put("maxRemovals", 5).put("allowMissingAccounts", false);
        plan.putObject("baseline").put("fingerprint", "0".repeat(64));
        plan.putObject("adminSafety");
        additions(plan, 1);
        plan.putArray("findings");
        plan.putObject("summary");
        plan.put("exitCode", 2);
        change.accept(plan);
        Path file = Files.createTempFile(directory, "plan-", ".json", PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-------")));
        write(file, plan);
        return file;
    }

    private static void write(Path file, ObjectNode plan) throws IOException {
        plan.remove("planFingerprint");
        plan.put("planFingerprint", RoleSyncTool.fingerprint(plan));
        Files.writeString(file, plan.toPrettyString(), StandardCharsets.UTF_8);
    }

    private Result apply(Path plan, boolean execute, String approve) throws IOException {
        Files.createDirectories(directory.resolve("audit"));
        List<String> arguments = new ArrayList<>(List.of("apply", "--keycloak-url", "http://127.0.0.1:9", "--realm", "campride",
                "--expect-issuer", ISSUER, "--expect-database", "user_db_dev", "--plan", plan.toString(), "--audit-dir",
                directory.resolve("audit").toString(), "--lock-file", directory.resolve("audit/lock").toString()));
        if (execute) {
            arguments.add("--execute");
        }
        if (approve != null) {
            arguments.addAll(List.of("--approve", approve));
        }
        return RoleSyncTool.run(Map.of(), arguments.toArray(new String[0]));
    }

    /** The code of the refusal; fails if the run was not refused (exit 4). */
    private String refused(Path plan, boolean execute) throws IOException {
        return refused(plan, execute, execute ? "0".repeat(64) : null);
    }

    private String refused(Path plan, boolean execute, String approve) throws IOException {
        Result result = apply(plan, execute, approve);
        assertThat(result.exit()).as(result.err()).isEqualTo(4);
        java.util.regex.Matcher code = Pattern.compile("REFUSED \\[([A-Z_]+)]").matcher(result.err());
        assertThat(code.find()).as(result.err()).isTrue();
        return code.group(1);
    }
}
