package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** The first administrator's initialization, by starting the real application on Flyway-built MySQL schemas. */
@ExtendWith(OutputCaptureExtension.class)
class MySqlAdminBootstrapIT {

    private static final String ALICE = "00000000-0000-4000-8000-00000000a11c";
    private static final String BOB = "00000000-0000-4000-8000-000000000b0b";
    private static final String OPTION = "--user.bootstrap.admin-subject=";

    /** A fully migrated database with no profile. */
    private static String database() {
        String database = MySqlSupport.emptyDatabase();
        MySqlSupport.flyway(database).migrate();
        return database;
    }

    private static void profile(String database, String subject, String statut, String... codes) {
        JdbcTemplate jdbc = MySqlSupport.jdbc(database);
        String id = UUID.randomUUID().toString();
        jdbc.update("insert into utilisateur (id, keycloak_subject, prenom, nom, email, statut) "
                + "values (?, ?, 'Amal', 'Test', ?, ?)", id, subject, subject + "@campride.test", statut);
        for (String code : codes) {
            assertThat(jdbc.update("insert into attribution_role (utilisateur_id, role_id) "
                    + "select ?, id from role where code = ?", id, code)).isOne();
        }
    }

    /** One start of the application, with the bootstrap configured for {@code subject}. */
    private static void start(String database, String subject) {
        MySqlSupport.start(database, OPTION + subject).close();
    }

    private static List<String> roles(String database, String subject) {
        return MySqlSupport.jdbc(database).queryForList("select r.code from attribution_role a "
                + "join role r on r.id = a.role_id join utilisateur u on u.id = a.utilisateur_id "
                + "where u.keycloak_subject = ? order by r.code", String.class, subject);
    }

    private static long administrators(String database) {
        return MySqlSupport.jdbc(database).queryForObject("select count(*) from attribution_role a "
                + "join role r on r.id = a.role_id where r.code = 'ADMINISTRATEUR'", Long.class);
    }

    private static boolean consumed(String database) {
        return MySqlSupport.jdbc(database).queryForObject(
                "select initialise_le is not null from initialisation_admin where id = 1", Boolean.class);
    }

    private static List<String> rows(String database, String sql) {
        return MySqlSupport.jdbc(database).query(sql, (rs, i) -> {
            StringBuilder row = new StringBuilder();
            for (int c = 1; c <= rs.getMetaData().getColumnCount(); c++) {
                row.append(rs.getString(c)).append('|');
            }
            return row.toString();
        });
    }

    @Test
    void doesNothingUnlessConfigured() {
        String database = database();
        profile(database, ALICE, "ACTIF", "MEMBRE");
        String before = MySqlSupport.snapshot(database);

        MySqlSupport.start(database).close();

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
        assertThat(consumed(database)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIF", "SUSPENDU"})
    void anExistingAdministratorClosesTheMarkerEvenWhenNotConfigured(String statut, CapturedOutput output) {
        String database = database();
        profile(database, BOB, statut, "ADMINISTRATEUR");
        profile(database, ALICE, "ACTIF", "MEMBRE");
        List<String> assignments = rows(database, "select * from attribution_role order by 1, 2");

        MySqlSupport.start(database).close();

        assertThat(consumed(database)).isTrue();
        assertThat(rows(database, "select * from attribution_role order by 1, 2")).isEqualTo(assignments);
        assertThat(output.getAll()).contains("the pending initialization is consumed").doesNotContain(ALICE, BOB);

        MySqlSupport.jdbc(database).update("delete a from attribution_role a join role r on r.id = a.role_id "
                + "where r.code = 'ADMINISTRATEUR'");
        start(database, ALICE);
        assertThat(administrators(database)).isZero();
    }

    @Test
    void grantsTheFirstAdministratorAndKeepsEveryOtherRole(CapturedOutput output) {
        String database = database();
        profile(database, ALICE, "ACTIF", "MEMBRE", "CONDUCTEUR");
        profile(database, BOB, "ACTIF", "MEMBRE");
        List<String> users = rows(database, "select * from utilisateur order by id");

        // the environment variable's name, resolved by the placeholder of application.yml
        MySqlSupport.start(database, "--USER_BOOTSTRAP_ADMIN_SUBJECT=" + ALICE).close();

        assertThat(roles(database, ALICE)).containsExactlyInAnyOrder("MEMBRE", "CONDUCTEUR", "ADMINISTRATEUR");
        assertThat(roles(database, BOB)).containsExactly("MEMBRE");
        assertThat(rows(database, "select * from utilisateur order by id")).isEqualTo(users);
        assertThat(consumed(database)).isTrue();
        assertThat(output.getAll()).contains("ADMINISTRATEUR granted to the configured profile")
                .doesNotContain(ALICE, "@campride.test", "Amal");
    }

    @Test
    void anInvalidSubjectStopsStartupAndChangesNothing() {
        String database = database();
        profile(database, ALICE, "ACTIF", "MEMBRE");
        String before = MySqlSupport.snapshot(database);

        assertThatThrownBy(() -> start(database, ALICE.toUpperCase()))
                .hasStackTraceContaining("must be a canonical lowercase UUID");

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "suspended"})
    void aMissingOrSuspendedProfileGrantsNothingAndCanBeRetried(String situation, CapturedOutput output) {
        String database = database();
        if (situation.equals("suspended")) {
            profile(database, ALICE, "SUSPENDU", "MEMBRE");
        }
        String before = MySqlSupport.snapshot(database);

        start(database, ALICE); // the service still starts: the person may need it to register

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before); // no user created, marker pending
        assertThat(output.getAll()).contains("has no ACTIF profile").doesNotContain(ALICE);

        if (situation.equals("suspended")) {
            MySqlSupport.jdbc(database).update("update utilisateur set statut = 'ACTIF'");
        } else {
            profile(database, ALICE, "ACTIF", "MEMBRE");
        }
        start(database, ALICE);

        assertThat(roles(database, ALICE)).containsExactlyInAnyOrder("MEMBRE", "ADMINISTRATEUR");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIF", "SUSPENDU"})
    void anExistingAdministratorConsumesTheInitialization(String statut) {
        String database = database();
        profile(database, BOB, statut, "ADMINISTRATEUR");
        profile(database, ALICE, "ACTIF", "MEMBRE");
        List<String> assignments = rows(database, "select * from attribution_role order by 1, 2");

        start(database, ALICE);

        assertThat(rows(database, "select * from attribution_role order by 1, 2")).isEqualTo(assignments);
        assertThat(consumed(database)).isTrue();

        MySqlSupport.jdbc(database).update("delete a from attribution_role a join role r on r.id = a.role_id "
                + "where r.code = 'ADMINISTRATEUR'");
        start(database, ALICE);

        assertThat(administrators(database)).isZero();
    }

    @Test
    void neverGrantsAgainAfterInitialization() {
        String database = database();
        profile(database, ALICE, "ACTIF", "MEMBRE");
        profile(database, BOB, "ACTIF", "MEMBRE");
        start(database, ALICE);
        String initialized = MySqlSupport.snapshot(database);

        start(database, ALICE);
        start(database, BOB);
        assertThat(MySqlSupport.snapshot(database)).isEqualTo(initialized);

        MySqlSupport.jdbc(database).update("delete a from attribution_role a join role r on r.id = a.role_id "
                + "where r.code = 'ADMINISTRATEUR'");
        start(database, ALICE);
        start(database, BOB);
        assertThat(administrators(database)).isZero();

        // even deleting every user leaves the marker consumed: nothing cascades to it
        MySqlSupport.jdbc(database).update("delete from utilisateur");
        profile(database, ALICE, "ACTIF", "MEMBRE");
        start(database, ALICE);
        assertThat(administrators(database)).isZero();
    }

    @Test
    void aMissingMarkerRowGrantsNothing() {
        String database = database();
        profile(database, ALICE, "ACTIF", "MEMBRE");
        MySqlSupport.jdbc(database).update("delete from initialisation_admin");

        start(database, ALICE);

        assertThat(administrators(database)).isZero();
        assertThat(rows(database, "select * from initialisation_admin")).isEmpty();
    }

    /** The marker update fails after the role was inserted: both must be undone. */
    @Test
    void aFailureRollsTheWholeInitializationBack(CapturedOutput output) {
        String database = database();
        profile(database, ALICE, "ACTIF", "MEMBRE");
        JdbcTemplate jdbc = MySqlSupport.jdbc(database);
        jdbc.execute("CREATE TRIGGER refuse_marker BEFORE UPDATE ON initialisation_admin "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'panne simulee'");

        assertThatThrownBy(() -> start(database, ALICE))
                .hasStackTraceContaining("Administrator bootstrap failed, nothing was committed");

        assertThat(roles(database, ALICE)).containsExactly("MEMBRE");
        assertThat(consumed(database)).isFalse();
        assertThat(output.getAll()).doesNotContain("panne simulee", ALICE);

        jdbc.execute("DROP TRIGGER refuse_marker");
        start(database, ALICE);
        assertThat(roles(database, ALICE)).containsExactlyInAnyOrder("MEMBRE", "ADMINISTRATEUR");
    }

    private static void awaitLockWaits(JdbcTemplate jdbc, int expected, CompletableFuture<?>... starting)
            throws InterruptedException {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        while (jdbc.queryForObject("select count(*) from information_schema.innodb_trx "
                + "where trx_state = 'LOCK WAIT'", Long.class) < expected) {
            for (CompletableFuture<?> instance : starting) {
                assertThat(instance).as("an instance must wait for the marker lock").isNotDone();
            }
            assertThat(System.nanoTime()).isLessThan(limit);
            Thread.sleep(200);
        }
    }

    /**
     * Both instances are held at the marker lock by a third connection, then released together. They are started one
     * after the other only so that the framework does not initialize twice at the same instant.
     */
    @ParameterizedTest
    @ValueSource(strings = {ALICE, BOB})
    void twoInstancesStartingTogetherGrantOnlyOnce(String secondSubject) throws Exception {
        String database = database();
        profile(database, ALICE, "ACTIF", "MEMBRE");
        profile(database, BOB, "ACTIF", "MEMBRE");
        JdbcTemplate jdbc = MySqlSupport.jdbc(database);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<CompletableFuture<ConfigurableApplicationContext>> instances = new ArrayList<>();
        try (Connection holder = MySqlSupport.dataSource(database).getConnection();
             Statement statement = holder.createStatement()) {
            holder.setAutoCommit(false);
            statement.executeQuery("select * from initialisation_admin where id = 1 for update").close();

            instances.add(CompletableFuture.supplyAsync(() -> MySqlSupport.start(database, OPTION + ALICE), pool));
            awaitLockWaits(jdbc, 1, instances.get(0));
            instances.add(CompletableFuture.supplyAsync(
                    () -> MySqlSupport.start(database, OPTION + secondSubject), pool));
            awaitLockWaits(jdbc, 2, instances.get(0), instances.get(1));
            assertThat(administrators(database)).isZero();
            holder.commit();

            for (CompletableFuture<ConfigurableApplicationContext> instance : instances) {
                assertThat(instance.get(60, TimeUnit.SECONDS).isRunning()).isTrue();
            }
        } finally {
            instances.forEach(instance -> instance.thenAccept(ConfigurableApplicationContext::close));
            pool.shutdown();
        }

        assertThat(administrators(database)).isOne();
        assertThat(consumed(database)).isTrue();
        if (secondSubject.equals(ALICE)) {
            assertThat(roles(database, ALICE)).containsExactlyInAnyOrder("MEMBRE", "ADMINISTRATEUR");
        }
    }

    @Test
    void migratesAnExistingV2DatabaseWithoutTouchingItsData() {
        String database = MySqlSupport.emptyDatabase();
        Flyway.configure().configuration(MySqlSupport.flyway(database).getConfiguration()).target("2").load()
                .migrate();
        profile(database, ALICE, "ACTIF", "MEMBRE", "CONDUCTEUR");
        profile(database, BOB, "SUSPENDU", "ADMINISTRATEUR");
        List<String> users = rows(database, "select * from utilisateur order by id");
        List<String> roles = rows(database, "select * from role order by id");
        List<String> assignments = rows(database, "select * from attribution_role order by 1, 2");

        MySqlSupport.start(database).close();

        assertThat(MySqlSupport.history(database)).containsExactly("1 SQL true", "2 SQL true", "3 SQL true");
        assertThat(rows(database, "select * from utilisateur order by id")).isEqualTo(users);
        assertThat(rows(database, "select * from role order by id")).isEqualTo(roles);
        assertThat(rows(database, "select * from attribution_role order by 1, 2")).isEqualTo(assignments);
        // the V2 database already had an administrator (suspended): the pending marker is closed at once
        assertThat(rows(database, "select * from initialisation_admin")).hasSize(1);
        assertThat(consumed(database)).isTrue();
        assertThatThrownBy(() -> MySqlSupport.jdbc(database)
                .update("insert into initialisation_admin (id) values (2)"))
                .hasStackTraceContaining("ck_initialisation_admin_ligne_unique");
        assertThat(rows(database, "select constraint_name from information_schema.referential_constraints "
                + "where constraint_schema = database() and table_name = 'initialisation_admin'")).isEmpty();
    }
}
