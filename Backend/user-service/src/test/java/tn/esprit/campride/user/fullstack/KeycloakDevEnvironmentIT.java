package tn.esprit.campride.user.fullstack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tn.esprit.campride.user.keycloak.KeycloakServer.READER;
import static tn.esprit.campride.user.keycloak.KeycloakServer.VERIFICATION_SCOPE;
import static tn.esprit.campride.user.keycloak.KeycloakServer.WEB;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.utility.MountableFile;
import tn.esprit.campride.testsupport.DevTool;
import tn.esprit.campride.user.keycloak.KeycloakServer;
import tn.esprit.campride.user.keycloak.UserServiceApp;
import tn.esprit.campride.user.mysql.MySqlSupport;

/**
 * The development environment as a developer builds it, on disposable containers: the tool generates the realm and the
 * seed, Keycloak 25 imports the realm, the real service migrates an empty MySQL 8.4 database, the seed is run with
 * the mysql client of the container, and the service starts again with the one-time administrator initialization.
 * Everything is then checked with real tokens. Needs both profiles: {@code -Pmysql-it,keycloak-it}.
 */
@ExtendWith(OutputCaptureExtension.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class KeycloakDevEnvironmentIT {

    private record Person(String username, String subject, String firstName, String lastName, String email,
                          List<String> roles, String status) {
    }

    // what the README promises, written out independently of the tool's fixture
    private static final List<Person> PEOPLE = List.of(
            new Person("membre", "00000000-0000-4000-8000-000000000001", "Dev", "Membre", "membre@campride.test",
                    List.of("MEMBRE"), "ACTIF"),
            new Person("conducteur", "00000000-0000-4000-8000-000000000002", "Dev", "Conducteur",
                    "conducteur@campride.test", List.of("MEMBRE", "CONDUCTEUR"), "ACTIF"),
            new Person("conducteur-suspendu", "00000000-0000-4000-8000-000000000003", "Dev", "Conducteur Suspendu",
                    "conducteur.suspendu@campride.test", List.of("MEMBRE", "CONDUCTEUR"), "SUSPENDU"),
            new Person("organisateur", "00000000-0000-4000-8000-000000000004", "Dev", "Organisateur",
                    "organisateur@campride.test", List.of("MEMBRE", "ORGANISATEUR"), "ACTIF"),
            new Person("administrateur", "00000000-0000-4000-8000-000000000005", "Dev", "Administrateur",
                    "administrateur@campride.test", List.of("MEMBRE", "ADMINISTRATEUR"), "ACTIF"));
    private static final Person ADMIN = PEOPLE.get(4);
    private static final Person SUSPENDED = PEOPLE.get(2);
    private static final String DEV_DATABASE = "user_db_dev";
    private static final String OPT_IN = "SET @campride_dev_seed = 'development-database';\n";
    private static final Pattern CANONICAL_UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @TempDir
    static Path generated;

    private static KeycloakServer keycloak;
    private static String seed;
    private static String database;
    private static JdbcTemplate jdbc;
    private static ConfigurableApplicationContext app;
    private static long profilesAfterFirstStart;
    private static long journalAfterFirstStart;
    private static long journalAfterSeed;
    private static Object markerAfterSeed;
    private static Object markerAfterFirstStart;
    private static Map<String, String> afterSeed;
    private static ExecResult firstSeed;

    @BeforeAll
    static void buildTheEnvironment() throws Exception {
        DevTool.Result tool = DevTool.run(Map.of(), "init", "--out", generated.toString());
        assertThat(tool.exit()).as(tool.err()).isZero();
        seed = Files.readString(generated.resolve("dev-seed.sql"));
        keycloak = KeycloakServer.development(generated, null);

        // the dedicated development database, created by hand as the README says, then migrated by the service itself
        database = MySqlSupport.recreate(DEV_DATABASE);
        jdbc = MySqlSupport.jdbc(database);
        app = startService();
        profilesAfterFirstStart = count(jdbc, "utilisateur");
        journalAfterFirstStart = count(jdbc, "journal_administration");
        markerAfterFirstStart = jdbc.queryForObject("select initialise_le from initialisation_admin", Object.class);
        app.close();

        firstSeed = seedWithTheMysqlClient(database, true);
        afterSeed = state(jdbc);
        journalAfterSeed = count(jdbc, "journal_administration");
        markerAfterSeed = jdbc.queryForObject("select initialise_le from initialisation_admin", Object.class);

        app = startService("--USER_BOOTSTRAP_ADMIN_SUBJECT=" + ADMIN.subject());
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

    private static ConfigurableApplicationContext startService(String... extra) {
        List<String> args = new ArrayList<>(List.of("--USER_KEYCLOAK_ISSUER_URI=" + keycloak.issuer()));
        args.addAll(List.of(extra));
        return MySqlSupport.start(database, args.toArray(new String[0]));
    }

    /** Exactly the documented command, in the MySQL 8.4 container: the generated file on stdin of the mysql client. */
    private static ExecResult seedWithTheMysqlClient(String db, boolean optedIn) throws Exception {
        MySqlSupport.MYSQL.copyFileToContainer(MountableFile.forHostPath(generated.resolve("dev-seed.sql")),
                "/tmp/dev-seed.sql");
        String init = optedIn ? " --init-command=\"SET @campride_dev_seed='development-database'\"" : "";
        return MySqlSupport.MYSQL.execInContainer("sh", "-c",
                "MYSQL_PWD=campride mysql -u campride" + init + " " + db + " < /tmp/dev-seed.sql");
    }

    /** The seed, with the mysql client of the container and no database selected at all. */
    private static ExecResult seedWithoutAnyDatabase() throws Exception {
        MySqlSupport.MYSQL.copyFileToContainer(MountableFile.forHostPath(generated.resolve("dev-seed.sql")),
                "/tmp/dev-seed.sql");
        return MySqlSupport.MYSQL.execInContainer("sh", "-c", "MYSQL_PWD=campride mysql -u campride "
                + "--init-command=\"SET @campride_dev_seed='development-database'\" < /tmp/dev-seed.sql");
    }

    /** A new, migrated user_db_dev. The service started for the earlier tests is stopped first. */
    private static JdbcTemplate migratedDevelopmentDatabase() {
        if (app.isActive()) {
            app.close();
        }
        MySqlSupport.recreate(DEV_DATABASE);
        MySqlSupport.flyway(DEV_DATABASE).migrate();
        return MySqlSupport.jdbc(DEV_DATABASE);
    }

    private static List<String> databases() {
        return MySqlSupport.jdbc("user_db").queryForList("show databases", String.class);
    }

    private static long count(JdbcTemplate template, String table) {
        return template.queryForObject("select count(*) from " + table, Long.class);
    }

    /** "subject" to "STATUT [roles]". */
    private static Map<String, String> state(JdbcTemplate template) {
        Map<String, String> state = new LinkedHashMap<>();
        template.query("select u.keycloak_subject, u.statut, "
                        + "(select group_concat(r.code order by cast(r.code as char)) from attribution_role a "
                        + "join role r on r.id = a.role_id where a.utilisateur_id = u.id) "
                        + "from utilisateur u order by u.keycloak_subject",
                rs -> {
                    state.put(rs.getString(1), rs.getString(2) + " " + rs.getString(3));
                });
        return state;
    }

    private static String roles(List<String> roles) {
        return roles.stream().sorted().collect(java.util.stream.Collectors.joining(","));
    }

    private static String address() {
        return UserServiceApp.address(app);
    }

    private static HttpResponse<String> call(String method, String path, String token, String body) {
        return UserServiceApp.call(address(), method, path, token, body);
    }

    private static int status(String method, String path, String token, String body) {
        return call(method, path, token, body).statusCode();
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }

    // --- inactive by default, then seeded, then initialized ---

    @Test
    @Order(1)
    void startingTheServiceAndTheRealmCreatesNoDevelopmentData() {
        assertThat(profilesAfterFirstStart).isZero();
        assertThat(journalAfterFirstStart).isZero();
        assertThat(markerAfterFirstStart).as("the administrator initialization is still pending").isNull();
    }

    @Test
    @Order(2)
    void theSeedCreatesTheFiveProfilesWithTheirOwnInternalIdsAndNoAdministratorRole() {
        assertThat(firstSeed.getExitCode()).as(firstSeed.getStderr()).isZero();
        assertThat(firstSeed.getStdout().lines().filter(line -> line.contains("created"))).hasSize(5);
        for (Person person : PEOPLE) {
            String expected = person.status() + " " + roles(person.roles().stream()
                    .filter(role -> !role.equals("ADMINISTRATEUR")).toList());
            assertThat(afterSeed).containsEntry(person.subject(), expected);
        }
        assertThat(afterSeed).hasSize(5);
        List<String> ids = jdbc.queryForList("select id from utilisateur", String.class);
        assertThat(ids).hasSize(5).allSatisfy(id -> assertThat(CANONICAL_UUID.matcher(id).matches()).isTrue())
                .doesNotContainAnyElementsOf(PEOPLE.stream().map(Person::subject).toList());
        // the seed grants no administrator, writes no audit entry and leaves the marker pending: the service does it
        assertThat(journalAfterSeed).isZero();
        assertThat(markerAfterSeed).isNull();
    }

    @Test
    @Order(3)
    void theServiceInitializesTheAdministratorThroughItsOwnSafeguardsAndJournalsIt() {
        Map<String, String> state = state(jdbc);
        for (Person person : PEOPLE) {
            assertThat(state).containsEntry(person.subject(), person.status() + " " + roles(person.roles()));
        }
        String adminId = jdbc.queryForObject("select id from utilisateur where keycloak_subject = ?", String.class,
                ADMIN.subject());
        assertThat(jdbc.queryForList("select concat_ws(' ', action, acteur_id, cible_id, role_code) "
                + "from journal_administration", String.class))
                .containsExactly("INITIALISATION_ADMINISTRATEUR SYSTEM " + adminId + " ADMINISTRATEUR");
        assertThat(jdbc.queryForObject("select initialise_le from initialisation_admin", Object.class)).isNotNull();
    }

    @Test
    @Order(4)
    void runningTheSeedAgainChangesNothing() throws Exception {
        String before = MySqlSupport.snapshot(database);

        ExecResult again = seedWithTheMysqlClient(database, true);
        ExecResult andAgain = seedWithTheMysqlClient(database, true);

        assertThat(again.getExitCode()).as(again.getStderr()).isZero();
        assertThat(andAgain.getExitCode()).isZero();
        assertThat(again.getStdout().lines().filter(line -> line.contains("already there"))).hasSize(5);
        assertThat(again.getStdout()).doesNotContain("created");
        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
        assertThat(count(jdbc, "utilisateur")).isEqualTo(5);
    }

    // --- Keycloak and the database describe the same people ---

    @Test
    @Order(5)
    void everyAccountSignsInWithPkceAndItsTokenMatchesItsDatabaseProfile() throws IOException {
        for (Person person : PEOPLE) {
            String token = keycloak.userToken(person.username());
            JsonNode claims = UserServiceApp.claims(token);

            assertThat(claims.path("iss").asText()).isEqualTo(keycloak.issuer());
            assertThat(claims.path("sub").asText()).isEqualTo(person.subject());
            assertThat(claims.path("azp").asText()).isEqualTo(WEB);
            assertThat(texts(claims.path("aud"))).containsExactlyInAnyOrder("user-service", "carpooling-service");
            assertThat(claims.path("email").asText()).isEqualTo(person.email());
            assertThat(claims.path("email_verified").isBoolean()).isTrue();
            assertThat(claims.path("email_verified").asBoolean()).isTrue();
            assertThat(claims.path("given_name").asText()).isEqualTo(person.firstName());
            assertThat(claims.path("family_name").asText()).isEqualTo(person.lastName());
            assertThat(texts(claims.path("realm_access").path("roles"))).containsExactlyInAnyOrderElementsOf(person.roles());

            // the same person in user_db: identity and roles
            Map<String, Object> profile = jdbc.queryForMap("select email, prenom, nom, statut from utilisateur "
                    + "where keycloak_subject = ?", person.subject());
            assertThat(profile).containsEntry("email", person.email()).containsEntry("prenom", person.firstName())
                    .containsEntry("nom", person.lastName()).containsEntry("statut", person.status());
            HttpResponse<String> own = call("GET", "/api/utilisateurs/" + person.subject(), token, null);
            assertThat(own.statusCode()).isEqualTo(200);
            assertThat(texts(UserServiceApp.json(own).path("roles")))
                    .containsExactlyInAnyOrderElementsOf(texts(claims.path("realm_access").path("roles")));
        }
    }

    @Test
    @Order(6)
    void carpoolingsClientVerifiesEveryDriverWithOnlyThreeFields() {
        String machine = keycloak.machineToken(VERIFICATION_SCOPE);
        JsonNode claims = UserServiceApp.claims(machine);

        assertThat(claims.path("azp").asText()).isEqualTo(READER);
        assertThat(claims.path("aud").isTextual()).isTrue();
        assertThat(claims.path("aud").asText()).isEqualTo("user-service");
        assertThat(claims.path("scope").asText()).isEqualTo(VERIFICATION_SCOPE);
        assertThat(claims.has("realm_access")).isFalse();
        assertThat(claims.has("resource_access")).isFalse();
        assertThat(claims.has("email")).isFalse();
        assertThat(PEOPLE.stream().map(Person::subject)).doesNotContain(claims.path("sub").asText());

        for (Person person : PEOPLE) {
            HttpResponse<String> answer = call("GET", "/api/utilisateurs/" + person.subject(), machine, null);
            assertThat(answer.statusCode()).isEqualTo(200);
            JsonNode body = UserServiceApp.json(answer);
            assertThat(body.size()).isEqualTo(3);
            assertThat(body.path("keycloakSubject").asText()).isEqualTo(person.subject());
            assertThat(body.path("statut").asText()).isEqualTo(person.status());
            assertThat(texts(body.path("roles"))).containsExactlyElementsOf(person.roles());
        }
        assertThat(status("GET", "/api/utilisateurs/" + PEOPLE.get(0).subject(),
                keycloak.machineToken(null), null)).isEqualTo(403); // the scope is optional, and asked for explicitly
        assertThat(status("POST", "/api/utilisateurs", machine, "{}")).isEqualTo(403);
        assertThat(status("GET", "/api/utilisateurs/00000000-0000-4000-8000-0000000000ff", machine, null))
                .isEqualTo(404);
    }

    @Test
    @Order(7)
    void theSuspendedDriverIsReportedSuspendedButKeepsTheRoleAndCanStillSignIn() {
        String token = keycloak.userToken(SUSPENDED.username()); // Keycloak does not know about the suspension
        String path = "/api/utilisateurs/" + SUSPENDED.subject();

        JsonNode own = UserServiceApp.json(call("GET", path, token, null));
        assertThat(own.path("statut").asText()).isEqualTo("SUSPENDU");
        assertThat(texts(own.path("roles"))).containsExactly("MEMBRE", "CONDUCTEUR");
        assertThat(status("PATCH", path, token, "{\"telephone\":\"+21620000000\"}")).isEqualTo(403);
        assertThat(UserServiceApp.json(call("GET", path, keycloak.machineToken(VERIFICATION_SCOPE), null))
                .path("statut").asText()).isEqualTo("SUSPENDU");
        assertThat(jdbc.queryForObject("select telephone from utilisateur where keycloak_subject = ?", String.class,
                SUSPENDED.subject())).isNull();
    }

    @Test
    @Order(8)
    void theRealmOffersEachClientOnlyItsOwnFlow() {
        assertThat(keycloak.passwordGrant(WEB, "membre").access()).isNull();
        assertThat(keycloak.clientCredentials(WEB, "none", null).access()).isNull();
        assertThat(keycloak.errorWithoutPkce(WEB)).isEqualTo("invalid_request");
        assertThat(keycloak.passwordGrant(READER, "membre").access()).isNull();
        assertThat(keycloak.errorWithoutPkce(READER)).isEqualTo("answered_400"); // no standard flow: an error page, no redirect
        assertThat(keycloak.clientCredentials(READER, "not-the-secret", VERIFICATION_SCOPE).access()).isNull();
        assertThat(keycloak.signIn(keycloak.issuer(), WEB, "membre", VERIFICATION_SCOPE).error())
                .isEqualTo("invalid_scope");
    }

    // --- the seed and what it finds ---

    // --- an administrator, in the end ---

    @Test
    @Order(20)
    void theAdministratorAdministersAndAMemberCannot() {
        String admin = keycloak.userToken(ADMIN.username());
        String member = keycloak.userToken("membre");
        String memberPath = "/api/utilisateurs/" + PEOPLE.get(0).subject();
        String suspendedPath = "/api/utilisateurs/" + SUSPENDED.subject();

        assertThat(status("GET", memberPath, admin, null)).isEqualTo(200);
        assertThat(status("GET", memberPath + "/roles", admin, null)).isEqualTo(200);
        assertThat(status("GET", "/api/utilisateurs/" + PEOPLE.get(1).subject(), member, null)).isEqualTo(403);
        assertThat(status("POST", memberPath + "/roles", member, "{\"code\":\"ADMINISTRATEUR\"}")).isEqualTo(403);

        assertThat(status("POST", memberPath + "/roles", admin, "{\"code\":\"ORGANISATEUR\"}")).isEqualTo(201);
        assertThat(status("DELETE", memberPath + "/roles/ORGANISATEUR", admin, null)).isEqualTo(204);
        assertThat(status("PATCH", suspendedPath + "/statut", admin, "{\"statut\":\"ACTIF\"}")).isEqualTo(200);
        assertThat(UserServiceApp.json(call("GET", suspendedPath, keycloak.machineToken(VERIFICATION_SCOPE), null))
                .path("statut").asText()).isEqualTo("ACTIF");
        assertThat(status("PATCH", suspendedPath + "/statut", admin, "{\"statut\":\"SUSPENDU\"}")).isEqualTo(200);

        assertThat(jdbc.queryForList("select action from journal_administration order by date_action, action",
                String.class)).containsExactlyInAnyOrder("INITIALISATION_ADMINISTRATEUR", "ATTRIBUTION_ROLE",
                "RETRAIT_ROLE", "REACTIVATION", "SUSPENSION");
    }

    // --- the public issuer ---

    @Test
    @Order(30)
    void withKcHostnameTheIssuerIsTheSameWhateverAddressIsUsedAndTheServiceDefaultAcceptsIt() throws Exception {
        try (KeycloakServer pinned = KeycloakServer.development(generated, "http://localhost:8180")) {
            String expected = "http://localhost:8180/realms/campride";
            HttpClient http = HttpClient.newHttpClient();
            for (String host : List.of("127.0.0.1", "localhost")) {
                String discovery = http.send(HttpRequest.newBuilder(URI.create("http://" + host + ":" + pinned.port()
                        + "/realms/campride/.well-known/openid-configuration")).build(),
                        HttpResponse.BodyHandlers.ofString()).body();
                assertThat(UserServiceApp.json(discovery).path("issuer").asText()).isEqualTo(expected);
            }
            String machine = pinned.machineToken(VERIFICATION_SCOPE);
            assertThat(UserServiceApp.claims(machine).path("iss").asText()).isEqualTo(expected);

            // the service with its default issuer, which is that public address; the keys are read where they are
            try (ConfigurableApplicationContext defaults = UserServiceApp.startOnH2(null,
                    "--spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://" + pinned.host() + ":"
                            + pinned.port() + "/realms/campride/protocol/openid-connect/certs")) {
                assertThat(UserServiceApp.call(UserServiceApp.address(defaults), "GET",
                        "/api/utilisateurs/" + PEOPLE.get(0).subject(), machine, null).statusCode()).isEqualTo(404);
                // the other Keycloak, which put its dynamic address in iss, is refused by that same default
                assertThat(UserServiceApp.call(UserServiceApp.address(defaults), "GET",
                        "/api/utilisateurs/" + PEOPLE.get(0).subject(), keycloak.machineToken(VERIFICATION_SCOPE),
                        null).statusCode()).isEqualTo(401);
            }
        }
    }

    private enum Conflict {
        SUBJECT_WITH_ANOTHER_EMAIL("refused_a_profile_has_a_development_subject_but_other_data", db -> insert(db,
                "x1", PEOPLE.get(0).subject(), "Dev", "Membre", "someone.else@real.example", "ACTIF")),
        SUBJECT_WITH_ANOTHER_NAME("refused_a_profile_has_a_development_subject_but_other_data", db -> insert(db,
                "x2", PEOPLE.get(0).subject(), "Dev", "Real", "membre@campride.test", "ACTIF")),
        EMAIL_OF_ANOTHER_SUBJECT("refused_a_development_email_belongs_to_another_subject", db -> insert(db,
                "x3", "real-subject-1", "Real", "Person", "MEMBRE@Campride.test", "ACTIF")),
        INTERNAL_ID_EQUAL_TO_A_DEVELOPMENT_SUBJECT("refused_an_internal_id_equals_a_development_subject", db -> insert(db,
                PEOPLE.get(1).subject(), "real-subject-2", "Real", "Person", "real@example.org", "ACTIF")),
        A_ROLE_IS_MISSING("refused_a_business_role_is_missing_from_the_role_table",
                db -> db.update("delete from role where code = 'ORGANISATEUR'")),
        A_MIGRATION_FAILED("refused_flyway_below_v4_start_the_user_service_once",
                db -> db.update("update flyway_schema_history set success = 0 where version = '4'")),
        THE_SCHEMA_IS_OLDER("refused_flyway_below_v4_start_the_user_service_once",
                db -> db.update("delete from flyway_schema_history where version = '4'"));

        final String refusal;
        final Consumer<JdbcTemplate> existing;

        Conflict(String refusal, Consumer<JdbcTemplate> existing) {
            this.refusal = refusal;
            this.existing = existing;
        }

        private static void insert(JdbcTemplate db, String id, String subject, String first, String last, String email,
                                   String status) {
            db.update("insert into utilisateur (id, keycloak_subject, prenom, nom, email, statut) "
                    + "values (?, ?, ?, ?, ?, ?)", id, subject, first, last, email, status);
        }
    }

    @ParameterizedTest
    @EnumSource(Conflict.class)
    @Order(40)
    void aConflictingDatabaseIsRefusedAndLeftExactlyAsItWas(Conflict conflict) throws Exception {
        String db = DEV_DATABASE;
        conflict.existing.accept(migratedDevelopmentDatabase());
        String before = MySqlSupport.snapshot(db);

        assertThatThrownBy(() -> MySqlSupport.execute(db, OPT_IN + seed)).hasStackTraceContaining(conflict.refusal);
        ExecResult viaTheClient = seedWithTheMysqlClient(db, true);

        assertThat(viaTheClient.getExitCode()).isNotZero();
        assertThat(viaTheClient.getStderr()).contains(conflict.refusal);
        assertThat(MySqlSupport.snapshot(db)).isEqualTo(before);
    }

    @Test
    @Order(41)
    void withoutTheExplicitOptInNothingHappens() throws Exception {
        String db = DEV_DATABASE;
        migratedDevelopmentDatabase();
        String before = MySqlSupport.snapshot(db);

        assertThatThrownBy(() -> MySqlSupport.execute(db, seed))
                .hasStackTraceContaining("refused_the_session_did_not_opt_in_to_the_development_seed");
        ExecResult viaTheClient = seedWithTheMysqlClient(db, false);

        assertThat(viaTheClient.getExitCode()).isNotZero();
        assertThat(viaTheClient.getStderr()).contains("refused_the_session_did_not_opt_in");
        assertThat(MySqlSupport.snapshot(db)).isEqualTo(before);
        assertThat(count(MySqlSupport.jdbc(db), "utilisateur")).isZero();
    }

    @Test
    @Order(42)
    void aDatabaseThatWasNeverMigratedIsRefusedAndStaysEmpty() throws Exception {
        String db = DEV_DATABASE;
        MySqlSupport.recreate(DEV_DATABASE);
        if (app.isActive()) {
            app.close();
        }

        ExecResult result = seedWithTheMysqlClient(db, true);

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("flyway_schema_history");
        assertThat(MySqlSupport.jdbc(db).queryForList("show tables")).isEmpty();
    }

    @Test
    @Order(43)
    void existingMatchingProfilesAreNeverModifiedOnlyMissingOnesAreAdded() throws Exception {
        String db = DEV_DATABASE;
        JdbcTemplate target = migratedDevelopmentDatabase();
        Person driver = PEOPLE.get(1);
        // already registered, later suspended by a developer, with a telephone and none of the seeded roles
        target.update("insert into utilisateur (id, keycloak_subject, prenom, nom, email, telephone, statut) "
                        + "values ('own-id', ?, ?, ?, ?, '+216 99 000 000', 'SUSPENDU')", driver.subject(),
                driver.firstName(), driver.lastName(), driver.email());

        MySqlSupport.execute(db, OPT_IN + seed);

        assertThat(target.queryForMap("select id, telephone, statut from utilisateur where keycloak_subject = ?",
                driver.subject())).containsEntry("id", "own-id").containsEntry("telephone", "+216 99 000 000")
                .containsEntry("statut", "SUSPENDU");
        assertThat(target.queryForList("select 1 from attribution_role where utilisateur_id = 'own-id'")).isEmpty();
        assertThat(count(target, "utilisateur")).isEqualTo(5);
        assertThat(count(target, "journal_administration")).isZero();
        assertThat(target.queryForObject("select initialise_le from initialisation_admin", Object.class)).isNull();
    }

    // --- the database the seed is pointed at ---

    @ParameterizedTest
    @ValueSource(strings = {"user_db", "USER_DB_DEV", "user_db_dev2", "user_db_dev_old", "user_db_test", "it_dev"})
    @Order(50)
    void anyDatabaseOtherThanUserDbDevIsRefusedEvenWhenMigratedAndEmpty(String name) throws Exception {
        if (!name.equals("user_db")) { // user_db is the one the container's init.sql created; the others are migrated
            MySqlSupport.recreate(name);
            MySqlSupport.flyway(name).migrate();
        }
        String before = MySqlSupport.snapshot(name);
        List<String> serverBefore = databases();

        ExecResult viaTheClient = seedWithTheMysqlClient(name, true);

        assertThat(viaTheClient.getExitCode()).isNotZero();
        assertThat(viaTheClient.getStderr()).contains("refused_the_selected_database_is_not_user_db_dev");
        assertThat(MySqlSupport.snapshot(name)).isEqualTo(before);
        assertThat(databases()).isEqualTo(serverBefore);
        assertThatThrownBy(() -> MySqlSupport.execute(name, OPT_IN + seed))
                .hasStackTraceContaining("refused_the_selected_database_is_not_user_db_dev");
        assertThat(MySqlSupport.snapshot(name)).isEqualTo(before);
        if (!name.equals("user_db")) {
            assertThat(count(MySqlSupport.jdbc(name), "utilisateur")).isZero();
        }
    }

    @Test
    @Order(51)
    void withNoDatabaseSelectedNothingIsCreatedAnywhere() throws Exception {
        String userDb = MySqlSupport.snapshot("user_db");
        MySqlSupport.recreate(DEV_DATABASE);
        MySqlSupport.flyway(DEV_DATABASE).migrate();
        String dev = MySqlSupport.snapshot(DEV_DATABASE);
        List<String> serverBefore = databases();

        ExecResult result = seedWithoutAnyDatabase();

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).containsAnyOf("No database selected", "refused_the_selected_database");
        assertThat(MySqlSupport.snapshot("user_db")).isEqualTo(userDb);
        assertThat(MySqlSupport.snapshot(DEV_DATABASE)).isEqualTo(dev);
        assertThat(databases()).isEqualTo(serverBefore);
    }

    @Test
    @Order(52)
    void theSeedWorksInUserDbDevAndNowhereElseOnTheSameServer() throws Exception {
        migratedDevelopmentDatabase();
        MySqlSupport.recreate("user_db_other");
        MySqlSupport.flyway("user_db_other").migrate();
        String other = MySqlSupport.snapshot("user_db_other");

        ExecResult result = seedWithTheMysqlClient(DEV_DATABASE, true);

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(count(MySqlSupport.jdbc(DEV_DATABASE), "utilisateur")).isEqualTo(5);
        assertThat(MySqlSupport.snapshot("user_db_other")).isEqualTo(other);
        assertThat(count(MySqlSupport.jdbc("user_db_other"), "utilisateur")).isZero();
    }

    // --- all or nothing ---

    @Test
    @Order(60)
    void aFailureAfterTheFirstInsertRollsBackEverythingOnBothClientsAndALaterRunSucceeds() throws Exception {
        JdbcTemplate target = migratedDevelopmentDatabase();
        // a failure in the middle of the writes: the profiles are inserted, then the role of drivers is refused
        target.execute("CREATE TRIGGER dev_seed_failure BEFORE INSERT ON attribution_role FOR EACH ROW "
                + "BEGIN IF NEW.role_id = (SELECT id FROM role WHERE code = 'CONDUCTEUR') THEN "
                + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'simulated_failure_after_the_first_insert'; END IF; END");
        String before = MySqlSupport.snapshot(DEV_DATABASE);

        assertThatThrownBy(() -> MySqlSupport.execute(DEV_DATABASE, OPT_IN + seed))
                .hasStackTraceContaining("simulated_failure_after_the_first_insert");
        assertThat(count(target, "utilisateur")).isZero();
        assertThat(count(target, "attribution_role")).isZero();
        assertThat(MySqlSupport.snapshot(DEV_DATABASE)).isEqualTo(before);

        ExecResult viaTheClient = seedWithTheMysqlClient(DEV_DATABASE, true);

        assertThat(viaTheClient.getExitCode()).isNotZero();
        assertThat(viaTheClient.getStderr()).contains("simulated_failure_after_the_first_insert");
        assertThat(count(target, "utilisateur")).isZero();
        assertThat(count(target, "attribution_role")).isZero();
        assertThat(count(target, "journal_administration")).isZero();
        assertThat(MySqlSupport.snapshot(DEV_DATABASE)).isEqualTo(before);

        target.execute("DROP TRIGGER dev_seed_failure");
        ExecResult retried = seedWithTheMysqlClient(DEV_DATABASE, true);

        assertThat(retried.getExitCode()).as(retried.getStderr()).isZero();
        assertThat(retried.getStdout().lines().filter(line -> line.contains("created"))).hasSize(5);
        assertThat(count(target, "utilisateur")).isEqualTo(5);
        assertThat(count(target, "attribution_role")).isEqualTo(8);
    }

    @org.junit.jupiter.api.AfterEach
    void nothingSensitiveWasLogged(CapturedOutput output) {
        keycloak.assertNothingLeaked(output.getAll());
    }
}
