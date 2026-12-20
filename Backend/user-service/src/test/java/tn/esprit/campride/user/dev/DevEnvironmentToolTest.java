package tn.esprit.campride.user.dev;

import static org.assertj.core.api.Assertions.assertThat;
import static tn.esprit.campride.testsupport.DevTool.MODULE;
import static tn.esprit.campride.testsupport.DevTool.Result;
import static tn.esprit.campride.testsupport.DevTool.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The development tooling, without Docker: what dev/DevEnvironment.java generates (realm, seed, credentials) and
 * that none of it is part of the service. The Keycloak and MySQL behaviour of the same files is checked by
 * KeycloakDevEnvironmentIT.
 */
@Timeout(120)
class DevEnvironmentToolTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String READER_CLIENT = "carpooling-user-reader";
    private static final Map<String, String> NO_ENVIRONMENT = Map.of();

    @TempDir
    static Path generated;

    private static Result first;
    private static String userPassword;
    private static String readerSecret;
    private static String adminPassword;
    private static JsonNode realm;
    private static String seed;

    @BeforeAll
    static void generate() throws IOException {
        first = run(NO_ENVIRONMENT, "init", "--out", generated.toString());
        assertThat(first.exit()).as(first.err()).isZero();
        userPassword = value("credentials.env", "DEV_USER_PASSWORD");
        readerSecret = value("credentials.env", "DEV_READER_SECRET");
        adminPassword = value("keycloak-admin.env", "KEYCLOAK_ADMIN_PASSWORD");
        realm = JSON.readTree(generated.resolve("campride-dev-realm.json").toFile());
        seed = Files.readString(generated.resolve("dev-seed.sql"));
    }

    private static String value(String file, String name) throws IOException {
        return Files.readAllLines(generated.resolve(file)).stream().filter(line -> line.startsWith(name + "="))
                .map(line -> line.substring(name.length() + 1)).findFirst().orElseThrow();
    }

    private static JsonNode named(JsonNode array, String field, String name) {
        for (JsonNode element : array) {
            if (name.equals(element.path(field).asText())) {
                return element;
            }
        }
        throw new AssertionError("no " + name);
    }

    private static List<String> texts(List<JsonNode> nodes) {
        return nodes.stream().map(JsonNode::asText).toList();
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(element -> values.add(element.asText()));
        return values;
    }

    // --- credentials ---

    @Test
    void credentialsAreGeneratedPrivateAndNeverPrinted() throws IOException {
        assertThat(userPassword).hasSizeGreaterThanOrEqualTo(32);
        assertThat(readerSecret).hasSizeGreaterThanOrEqualTo(32);
        assertThat(adminPassword).hasSizeGreaterThanOrEqualTo(32);
        assertThat(Set.of(userPassword, readerSecret, adminPassword)).hasSize(3);
        for (String file : List.of("credentials.env", "keycloak-admin.env", "campride-dev-realm.json")) {
            if (Files.getFileStore(generated).supportsFileAttributeView("posix")) {
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(generated.resolve(file))))
                        .as(file).isEqualTo("rw-------");
            }
        }
        for (String secret : List.of(userPassword, readerSecret, adminPassword)) {
            assertThat(first.out() + first.err()).doesNotContain(secret);
            assertThat(seed).doesNotContain(secret);
        }
    }

    @Test
    void aSecondRunKeepsTheCredentialsAndRegeneratesTheSameFiles(@TempDir Path other) throws IOException {
        Path realmBefore = Files.createTempFile(other, "realm", ".json");
        Files.copy(generated.resolve("campride-dev-realm.json"), realmBefore,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        String credentials = Files.readString(generated.resolve("credentials.env"));

        Result second = run(NO_ENVIRONMENT, "init", "--out", generated.toString());

        assertThat(second.exit()).isZero();
        assertThat(Files.readString(generated.resolve("credentials.env"))).isEqualTo(credentials);
        assertThat(Files.readString(generated.resolve("campride-dev-realm.json")))
                .isEqualTo(Files.readString(realmBefore));
        assertThat(Files.readString(generated.resolve("dev-seed.sql"))).isEqualTo(seed);
    }

    @Test
    void credentialsFromTheEnvironmentWinAndAreWrittenNowhereElse(@TempDir Path out) throws IOException {
        String supplied = "supplied-by-the-environment-123";

        Result result = run(Map.of("DEV_USER_PASSWORD", supplied), "init", "--out", out.toString());

        assertThat(result.exit()).as(result.err()).isZero();
        assertThat(Files.readString(out.resolve("campride-dev-realm.json"))).contains(supplied);
        assertThat(Files.readString(out.resolve("credentials.env"))).doesNotContain(supplied)
                .contains("DEV_READER_SECRET=").doesNotContain("DEV_USER_PASSWORD=");
        assertThat(result.out() + result.err()).doesNotContain(supplied);
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "has a space 123456", "quote\"in-it-1234567", "dollar$in-it-1234567",
            "this-value-is-fine-but-it-is-far-too-long-xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"})
    void aWeakOrUnsafeSuppliedCredentialIsRefusedWithoutBeingEchoed(String bad, @TempDir Path out) {
        Result result = run(Map.of("DEV_READER_SECRET", bad), "init", "--out", out.toString());

        assertThat(result.exit()).isNotZero();
        assertThat(result.out() + result.err()).doesNotContain(bad).contains("DEV_READER_SECRET");
        assertThat(out.resolve("campride-dev-realm.json")).doesNotExist();
    }

    @Test
    void itMustBeRunFromTheServiceAndKnowsItsCommands(@TempDir Path elsewhere) {
        Result outside = run(elsewhere, MODULE.resolve("dev/DevEnvironment.java"), NO_ENVIRONMENT, "init");
        assertThat(outside.exit()).isNotZero();
        assertThat(outside.err()).contains("Backend/user-service");
        assertThat(run(NO_ENVIRONMENT, "reset").exit()).isNotZero();
        assertThat(run(NO_ENVIRONMENT).exit()).isNotZero();
        assertThat(run(NO_ENVIRONMENT, "init", "--out", MODULE.resolve("src/main/resources/x").toString()).exit())
                .isNotZero();
    }

    // --- the realm ---

    @Test
    void theRealmHasTheFourRolesAndExactlyTheFourClients() {
        assertThat(realm.path("realm").asText()).isEqualTo("campride");
        assertThat(realm.path("sslRequired").asText()).isEqualTo("external");
        assertThat(texts(realm.path("roles").path("realm").findValues("name")))
                .containsExactly("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR");
        assertThat(texts(realm.path("clients").findValues("clientId")))
                .containsExactly("campride-web", "user-service", "carpooling-service", "carpooling-user-reader");
    }

    @Test
    void theFrontendIsAPublicCodeClientWithPkceAndNoOtherWayIn() {
        JsonNode web = named(realm.path("clients"), "clientId", "campride-web");

        assertThat(web.path("publicClient").asBoolean()).isTrue();
        assertThat(web.path("standardFlowEnabled").asBoolean()).isTrue();
        assertThat(web.path("directAccessGrantsEnabled").asBoolean()).isFalse();
        assertThat(web.path("implicitFlowEnabled").asBoolean()).isFalse();
        assertThat(web.path("serviceAccountsEnabled").asBoolean()).isFalse();
        assertThat(web.has("secret")).isFalse();
        assertThat(web.path("attributes").path("pkce.code.challenge.method").asText()).isEqualTo("S256");
        assertThat(texts(web.path("redirectUris"))).containsExactly("http://localhost:4200/*");
        assertThat(texts(web.path("webOrigins"))).containsExactly("http://localhost:4200");
        assertThat(texts(web.path("defaultClientScopes"))).containsExactlyInAnyOrder(
                "basic", "roles", "email", "profile", "user-service-audience", "carpooling-service-audience");
        assertThat(texts(web.path("optionalClientScopes"))).isEmpty();
    }

    @Test
    void theVerificationClientCanOnlyUseClientCredentialsAndHasNoPrivilege() {
        JsonNode reader = named(realm.path("clients"), "clientId", "carpooling-user-reader");

        assertThat(reader.path("publicClient").asBoolean()).isFalse();
        assertThat(reader.path("serviceAccountsEnabled").asBoolean()).isTrue();
        assertThat(reader.path("standardFlowEnabled").asBoolean()).isFalse();
        assertThat(reader.path("directAccessGrantsEnabled").asBoolean()).isFalse();
        assertThat(reader.path("implicitFlowEnabled").asBoolean()).isFalse();
        assertThat(reader.path("fullScopeAllowed").asBoolean()).isFalse();
        assertThat(texts(reader.path("defaultClientScopes"))).containsExactlyInAnyOrder("basic", "user-service-audience");
        assertThat(texts(reader.path("optionalClientScopes"))).containsExactly("users.driver-verification.read");
        // no account is declared for the service account: it gets no role, administrative or business
        assertThat(realm.path("users").findValues("serviceAccountClientId")).isEmpty();
        assertThat(realm.has("scopeMappings")).isFalse();
        assertThat(realm.path("roles").has("client")).isFalse();
    }

    @Test
    void theResourceServersAreBearerOnly() {
        for (String name : List.of("user-service", "carpooling-service")) {
            JsonNode client = named(realm.path("clients"), "clientId", name);
            assertThat(client.path("bearerOnly").asBoolean()).as(name).isTrue();
            assertThat(client.path("serviceAccountsEnabled").asBoolean()).isFalse();
            assertThat(client.has("secret")).isFalse();
        }
    }

    @Test
    void theAudiencesAndTheDriverScopeAreDefinedAndNothingFromTheNegativeFixturesIsHere() {
        JsonNode scopes = realm.path("clientScopes");

        List<String> scopeNames = new ArrayList<>();
        scopes.forEach(scope -> scopeNames.add(scope.path("name").asText()));
        assertThat(scopeNames.stream().filter(n -> n.endsWith("-audience")))
                .containsExactlyInAnyOrder("user-service-audience", "carpooling-service-audience");
        assertThat(named(scopes, "name", "user-service-audience").path("protocolMappers").get(0).path("config")
                .path("included.client.audience").asText()).isEqualTo("user-service");
        assertThat(named(scopes, "name", "carpooling-service-audience").path("protocolMappers").get(0).path("config")
                .path("included.client.audience").asText()).isEqualTo("carpooling-service");
        assertThat(named(scopes, "name", "users.driver-verification.read").path("attributes")
                .path("include.in.token.scope").asText()).isEqualTo("true");
        assertThat(realm.toString()).doesNotContain("test-other-web", "nonverifie", "sansnom");
    }

    @Test
    void theFiveSyntheticAccountsHaveVerifiedEmailsNamesRolesAndFixedSubjects() {
        JsonNode users = realm.path("users");
        assertThat(users).hasSize(5);
        Map<String, String> expected = Map.of(
                "membre", "00000000-0000-4000-8000-000000000001",
                "conducteur", "00000000-0000-4000-8000-000000000002",
                "conducteur-suspendu", "00000000-0000-4000-8000-000000000003",
                "organisateur", "00000000-0000-4000-8000-000000000004",
                "administrateur", "00000000-0000-4000-8000-000000000005");
        expected.forEach((username, subject) -> {
            JsonNode user = named(users, "username", username);
            assertThat(user.path("id").asText()).isEqualTo(subject);
            assertThat(user.path("emailVerified").asBoolean()).isTrue();
            assertThat(user.path("enabled").asBoolean()).isTrue();
            assertThat(user.path("firstName").asText()).isNotBlank();
            assertThat(user.path("lastName").asText()).isNotBlank();
            assertThat(user.path("email").asText()).endsWith("@campride.test");
            assertThat(user.path("credentials")).hasSize(1);
            assertThat(user.path("credentials").get(0).path("value").asText()).isEqualTo(userPassword);
            assertThat(user.path("credentials").get(0).path("temporary").asBoolean()).isFalse();
        });
        assertThat(texts(named(users, "username", "membre").path("realmRoles"))).containsExactly("MEMBRE");
        assertThat(texts(named(users, "username", "conducteur").path("realmRoles")))
                .containsExactly("MEMBRE", "CONDUCTEUR");
        assertThat(texts(named(users, "username", "conducteur-suspendu").path("realmRoles")))
                .containsExactly("MEMBRE", "CONDUCTEUR"); // a suspension never touches Keycloak
        assertThat(texts(named(users, "username", "organisateur").path("realmRoles")))
                .containsExactly("MEMBRE", "ORGANISATEUR");
        assertThat(texts(named(users, "username", "administrateur").path("realmRoles")))
                .containsExactly("MEMBRE", "ADMINISTRATEUR");
        assertThat(users.findValues("realmRoles").stream().flatMap(roles -> texts(roles).stream())
                .filter("ADMINISTRATEUR"::equals)).hasSize(1);
    }

    @Test
    void theCredentialsAppearOnlyWhereKeycloakNeedsThem() throws IOException {
        String text = Files.readString(generated.resolve("campride-dev-realm.json"));

        assertThat(text.split(java.util.regex.Pattern.quote(userPassword), -1)).hasSize(5 + 1);
        assertThat(text.split(java.util.regex.Pattern.quote(readerSecret), -1)).hasSize(1 + 1);
        assertThat(text).doesNotContain(adminPassword).doesNotContain("__");
        // no credential is a Keycloak ${VARIABLE}: left unresolved, it would stay a known, literal password
        assertThat(realm.path("users").findValues("credentials").stream().flatMap(c -> c.findValues("value").stream())
                .map(JsonNode::asText)).doesNotContain("").allMatch(v -> !v.contains("$"));
        assertThat(named(realm.path("clients"), "clientId", READER_CLIENT).path("secret").asText()).doesNotContain("$");
    }

    // --- the seed ---

    @Test
    void theSeedOnlyInsertsMissingProfilesAndRolesAndTouchesNeitherTheJournalNorTheMarker() {
        String statements = seed.lines().filter(line -> !line.startsWith("--")).reduce("", (a, b) -> a + b + "\n");

        assertThat(statements).doesNotContainPattern("(?i)\\b(UPDATE|DELETE|TRUNCATE|ALTER|REPLACE|IGNORE|DUPLICATE|GRANT)\\b");
        // it never selects, creates or drops a database: the one it runs in is the one it was given
        assertThat(statements).doesNotContainPattern("(?i)\\bUSE\\b")
                .doesNotContainPattern("(?i)\\b(CREATE|DROP)\\s+(DATABASE|SCHEMA)\\b")
                .doesNotContainPattern("(?i)\\bunhex|set\\s+(global|persist)|\\bsource\\b");
        assertThat(statements).doesNotContainPattern("(?i)DROP\\s+(?!TEMPORARY TABLE dev_seed_)");
        assertThat(statements).doesNotContain("journal_administration").doesNotContain("initialisation_admin");
        // the service grants it itself, at startup: it is only ever named by the guard on the role table
        assertThat(statements.lines().filter(line -> line.contains("ADMINISTRATEUR")).toList()).hasSize(1)
                .allMatch(line -> line.contains("SELECT COUNT(*) FROM role"));
        java.util.regex.Matcher inserts = java.util.regex.Pattern.compile("(?i)INSERT INTO (\\w+)").matcher(statements);
        List<String> targets = new ArrayList<>();
        while (inserts.find()) {
            targets.add(inserts.group(1));
        }
        assertThat(targets).filteredOn(t -> !t.startsWith("dev_seed_")).containsExactly("utilisateur", "attribution_role");
    }

    @Test
    void theSeedRefusesToRunUnlessTheSessionOptedIn() {
        assertThat(seed).contains("@campride_dev_seed = 'development-database'")
                .contains("refused_the_session_did_not_opt_in_to_the_development_seed");
        // the opt-in is checked before anything else is created
        assertThat(seed.indexOf("dev_seed_guard_optin")).isLessThan(seed.indexOf("dev_seed_identities"));
    }

    @Test
    void theSeedOnlyRunsInTheDedicatedDevelopmentDatabaseAndChecksItFirst() {
        String first = seed.lines().filter(line -> !line.startsWith("--") && !line.isBlank()).findFirst().orElseThrow();

        assertThat(first).contains("dev_seed_guard_database").contains("refused_the_selected_database_is_not_user_db_dev");
        // exact, case-sensitive and unpadded whatever the connection's collation; an unselected database is NULL
        assertThat(seed).contains("CAST(DATABASE() AS BINARY) = CAST('user_db_dev' AS BINARY)");
        assertThat(seed.indexOf("dev_seed_guard_database")).isLessThan(seed.indexOf("dev_seed_guard_optin"));
        assertThat(seed.lines().filter(line -> !line.startsWith("--")).filter(line -> line.contains("user_db")))
                .allMatch(line -> line.contains("user_db_dev") && !line.matches(".*user_db(?!_dev).*"));
        assertThat(seed.indexOf("START TRANSACTION")).isGreaterThan(seed.indexOf("dev_seed_guard_database"));
        assertThat(seed.indexOf("START TRANSACTION")).isGreaterThan(seed.indexOf("dev_seed_guard_internal_id"));
    }

    // --- development only: nothing of it is in the service ---

    @Test
    void theToolingIsOutsideEverythingMavenCompilesOrPackages() throws IOException {
        assertThat(MODULE.resolve("dev/DevEnvironment.java")).exists();
        assertThat(MODULE.resolve("dev/.gitignore")).content().contains(".generated/");
        try (Stream<Path> files = Files.walk(MODULE.resolve("src/main"))) {
            assertThat(files.filter(Files::isRegularFile).map(Path::toString))
                    .noneMatch(name -> name.contains("DevEnvironment") || name.contains("dev-seed")
                            || name.contains("campride-dev-realm"));
        }
        // the only migrations are V1 to V4, and the seed is not one of them
        try (Stream<Path> migrations = Files.list(MODULE.resolve("src/main/resources/db/migration"))) {
            assertThat(migrations.map(p -> p.getFileName().toString()).sorted()).containsExactly(
                    "V1__initial_user_schema.sql", "V2__seed_missing_roles.sql", "V3__initialisation_admin.sql",
                    "V4__journal_administration.sql");
        }
        String production = Files.readString(MODULE.resolve("src/main/resources/application.yml"));
        assertThat(production).doesNotContain("dev-seed", "campride_dev_seed", "dev/", "user_db_dev");
        // the production datasource still targets user_db, and only an explicit override can change that
        assertThat(production).contains("jdbc:mysql://localhost:3306/user_db?createDatabaseIfNotExist=true");
        assertThat(Files.readString(MODULE.resolve("pom.xml"))).doesNotContain("DevEnvironment", "dev-seed");
    }

    private static Result git(Path directory, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
        String out = new String(process.getInputStream().readAllBytes());
        String err = new String(process.getErrorStream().readAllBytes());
        return new Result(process.waitFor(), out, err);
    }

    @Test
    void everyGeneratedFileIsIgnoredByGitAndNeverShowsUpAsUntracked(@TempDir Path repository)
            throws IOException, InterruptedException {
        Files.createDirectories(repository.resolve("dev"));
        Files.copy(MODULE.resolve("dev/.gitignore"), repository.resolve("dev/.gitignore"));
        Files.createDirectories(repository.resolve("dev/keycloak"));
        Files.copy(MODULE.resolve("dev/keycloak/campride-dev-realm.template.json"),
                repository.resolve("dev/keycloak/campride-dev-realm.template.json"));
        Files.copy(MODULE.resolve("dev/DevEnvironment.java"), repository.resolve("dev/DevEnvironment.java"));
        assertThat(git(repository, "init", "-q").exit()).isZero();
        // the tool as a developer runs it: from the service directory, into its default dev/.generated
        Result tool = run(repository, repository.resolve("dev/DevEnvironment.java"), NO_ENVIRONMENT, "init");
        assertThat(tool.exit()).as(tool.err()).isZero();
        assertThat(repository.resolve("dev/.generated")).isDirectory();

        for (String file : List.of("credentials.env", "keycloak-admin.env", "campride-dev-realm.json", "dev-seed.sql")) {
            assertThat(repository.resolve("dev/.generated").resolve(file)).exists();
            assertThat(git(repository, "check-ignore", "-q", "dev/.generated/" + file).exit()).as(file).isZero();
        }
        Result status = git(repository, "status", "--porcelain", "--untracked-files=all");
        assertThat(status.out().lines().toList()).isNotEmpty().noneMatch(line -> line.contains(".generated"))
                .anyMatch(line -> line.endsWith("dev/.gitignore"));
        assertThat(git(repository, "add", "--all").exit()).isZero();
        assertThat(git(repository, "ls-files").out()).doesNotContain(".generated", "credentials", "campride-dev-realm.json",
                "dev-seed.sql");
    }

    @Test
    void theRepositoryItselfIgnoresThemToo() throws IOException, InterruptedException {
        Result inside = git(MODULE, "rev-parse", "--is-inside-work-tree");
        org.junit.jupiter.api.Assumptions.assumeTrue(inside.exit() == 0, "run from a copy without .git");

        for (String file : List.of("credentials.env", "keycloak-admin.env", "campride-dev-realm.json", "dev-seed.sql")) {
            assertThat(git(MODULE, "check-ignore", "-q", "dev/.generated/" + file).exit()).as(file).isZero();
        }
        // what Git would add from dev/, tracked or not yet, wherever the service sits in the repository
        assertThat(git(MODULE, "ls-files", "--cached", "--others", "--exclude-standard", "dev").out().lines().toList())
                .containsExactlyInAnyOrder("dev/.gitignore", "dev/DevEnvironment.java",
                        "dev/keycloak/campride-dev-realm.template.json");
    }

    @Test
    void nothingGeneratedOrDevelopmentOnlyReachesTheBuildOutputOrTheImage() throws IOException {
        // what Maven packages is target/classes (resources of src/main and its compiled classes), nothing else
        Path classes = MODULE.resolve("target/classes");
        assertThat(classes).isDirectory();
        try (Stream<Path> files = Files.walk(classes)) {
            assertThat(files.map(p -> p.getFileName().toString())).noneMatch(name -> name.contains("DevEnvironment")
                    || name.contains("dev-seed") || name.contains("campride-dev-realm") || name.endsWith(".env")
                    || name.equals("credentials.env") || name.equals("keycloak-admin.env"));
        }
        String pom = Files.readString(MODULE.resolve("pom.xml"));
        assertThat(pom).doesNotContain("<resources>", "<resource>", "<directory>dev", "dev/");
        // the image only receives the jar
        assertThat(Files.readAllLines(MODULE.resolve("Dockerfile")).stream().filter(l -> l.startsWith("COPY")))
                .containsExactly("COPY target/user-service-0.0.1-SNAPSHOT.jar app.jar");
        try (Stream<Path> files = Files.walk(MODULE.resolve("src/main"))) {
            assertThat(files.filter(Files::isRegularFile).map(p -> p.getFileName().toString()))
                    .noneMatch(name -> name.endsWith(".env") || name.startsWith("dev-"));
        }
    }

    // --- one fixture, one README ---

    @Test
    void theReadmeListsTheFixtureAccountsExactlyAsTheToolPrintsThem() throws IOException {
        Result table = run(NO_ENVIRONMENT, "identities");
        String readme = Files.readString(MODULE.resolve("README.md"));

        assertThat(table.exit()).isZero();
        assertThat(table.out().lines().toList()).isNotEmpty().allSatisfy(line -> assertThat(readme).contains(line));
    }
    // --- --with-role-sync: the read-only client of tools/role-sync, only on request ---

    @Test
    void withoutTheOptionThereIsNoSynchronizationClientNorCredential() throws IOException {
        assertThat(realm.path("clients")).hasSize(4);
        assertThat(Files.readString(generated.resolve("campride-dev-realm.json"))).doesNotContain("campride-role-sync");
        assertThat(Files.readString(generated.resolve("credentials.env"))).doesNotContain("DEV_ROLESYNC_SECRET");
        assertThat(first.out() + first.err()).doesNotContain("ROLESYNC");
    }

    @Test
    void theSynchronizationClientIsReadOnlyIsolatedAndItsSecretIsGeneratedAndPrivate(@TempDir Path out) throws IOException {
        Result result = run(Map.of(), "init", "--out", out.toString(), "--with-role-sync");

        assertThat(result.exit()).as(result.err()).isZero();
        JsonNode other = JSON.readTree(out.resolve("campride-dev-realm.json").toFile());
        assertThat(texts(other.path("clients").findValues("clientId"))).containsExactlyInAnyOrder("campride-web",
                "user-service", "carpooling-service", READER_CLIENT, "campride-role-sync");
        JsonNode client = named(other.path("clients"), "clientId", "campride-role-sync");
        assertThat(client.path("publicClient").asBoolean()).isFalse();
        assertThat(client.path("serviceAccountsEnabled").asBoolean()).isTrue();
        assertThat(client.path("standardFlowEnabled").asBoolean()).isFalse();
        assertThat(client.path("implicitFlowEnabled").asBoolean()).isFalse();
        assertThat(client.path("directAccessGrantsEnabled").asBoolean()).isFalse();
        assertThat(client.path("fullScopeAllowed").asBoolean()).isFalse();
        assertThat(client.path("attributes").path("access.token.lifespan").asText()).isEqualTo("60");
        assertThat(texts(client.path("defaultClientScopes"))).containsExactly("basic", "roles"); // no audience of a service
        assertThat(client.path("optionalClientScopes")).isEmpty();
        // exactly view-users and view-realm, as scope mapping and on the service account; never manage-* or view-clients
        JsonNode mappings = other.path("clientScopeMappings").path("realm-management");
        assertThat(mappings).hasSize(1);
        assertThat(texts(mappings.get(0).path("roles"))).containsExactly("view-users", "view-realm");
        JsonNode serviceAccount = named(other.path("users"), "username", "service-account-campride-role-sync");
        assertThat(texts(serviceAccount.path("clientRoles").path("realm-management"))).containsExactly("view-users", "view-realm");
        assertThat(serviceAccount.has("realmRoles")).isFalse();
        assertThat(Files.readString(out.resolve("campride-dev-realm.json"))).doesNotContain("view-clients")
                .doesNotContain("manage-");
        // its secret: generated, long, only in the private realm file and credentials.env, never printed
        String secret = value(out.resolve("credentials.env").toString(), "DEV_ROLESYNC_SECRET");
        assertThat(secret).hasSizeGreaterThanOrEqualTo(32);
        assertThat(client.path("secret").asText()).isEqualTo(secret);
        assertThat(result.out() + result.err()).doesNotContain(secret);
        assertThat(Files.getPosixFilePermissions(out.resolve("credentials.env")))
                .isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThat(Files.readString(out.resolve("dev-seed.sql"))).doesNotContain(secret);
        // a second run keeps it, and a run without the option does not drop it
        run(Map.of(), "init", "--out", out.toString(), "--with-role-sync");
        assertThat(value(out.resolve("credentials.env").toString(), "DEV_ROLESYNC_SECRET")).isEqualTo(secret);
        run(Map.of(), "init", "--out", out.toString());
        assertThat(value(out.resolve("credentials.env").toString(), "DEV_ROLESYNC_SECRET")).isEqualTo(secret);
    }

    @Test
    void theSynchronizationSecretFromTheEnvironmentWinsAndIsWrittenNowhereElse(@TempDir Path out) throws IOException {
        String supplied = "supplied-role-sync-secret-123456789";

        Result result = run(Map.of("DEV_ROLESYNC_SECRET", supplied), "init", "--out", out.toString(), "--with-role-sync");

        assertThat(result.exit()).as(result.err()).isZero();
        assertThat(JSON.readTree(out.resolve("campride-dev-realm.json").toFile()).path("clients").toString())
                .contains(supplied);
        assertThat(Files.readString(out.resolve("credentials.env"))).doesNotContain(supplied);
        assertThat(result.out() + result.err()).doesNotContain(supplied);
    }

    @Test
    void aGeneratedSecretThatContainsTwoUnderscoresIsNotMistakenForAPlaceholder(@TempDir Path out) {
        // base64url secrets contain "_": about one in a hundred of them has two in a row
        Result result = run(Map.of("DEV_USER_PASSWORD", "abc__def__ghi-0123456789-0123456789",
                "DEV_READER_SECRET", "__0123456789012345678901234567890123__",
                "DEV_ROLESYNC_SECRET", "x__RESERVED__y-0123456789-0123456789"), "init", "--out", out.toString(),
                "--with-role-sync");

        assertThat(result.exit()).as(result.err()).isZero();
        assertThat(Files.exists(out.resolve("campride-dev-realm.json"))).isTrue();
    }
}
