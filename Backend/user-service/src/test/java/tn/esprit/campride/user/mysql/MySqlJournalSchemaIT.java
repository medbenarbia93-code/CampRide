package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** What V4 creates, and what it leaves alone in the databases it is applied to. */
class MySqlJournalSchemaIT {

    private static final String PROFILE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String SUBJECT = "00000000-0000-4000-8000-00000000000a";

    private static String migrated() {
        String database = MySqlSupport.emptyDatabase();
        MySqlSupport.flyway(database).migrate();
        return database;
    }

    private static void profile(JdbcTemplate jdbc) {
        jdbc.update("insert into utilisateur (id, keycloak_subject, prenom, nom, email, telephone, statut) "
                + "values (?, ?, 'a', 'b', 'a@campride.test', '20', 'SUSPENDU')", PROFILE_ID, SUBJECT);
    }

    private static Map<String, List<Map<String, Object>>> data(JdbcTemplate jdbc) {
        return Map.of(
                "utilisateur", jdbc.queryForList("select * from utilisateur order by id"),
                "role", jdbc.queryForList("select * from role order by id"),
                "attribution_role", jdbc.queryForList("select * from attribution_role order by 1, 2"));
    }

    private static long entries(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select count(*) from journal_administration", Long.class);
    }

    @Test
    void anExistingV3DatabaseKeepsItsUsersRolesAndMarker() {
        String database = MySqlSupport.emptyDatabase();
        Flyway.configure().configuration(MySqlSupport.flyway(database).getConfiguration()).target("3").load()
                .migrate();
        JdbcTemplate jdbc = MySqlSupport.jdbc(database);
        profile(jdbc);
        jdbc.update("insert into attribution_role (utilisateur_id, role_id) select ?, id from role "
                + "where code in ('MEMBRE', 'ADMINISTRATEUR')", PROFILE_ID);
        jdbc.update("update initialisation_admin set initialise_le = '2026-01-02 03:04:05'");
        var before = data(jdbc);
        var marker = jdbc.queryForList("select * from initialisation_admin");

        MySqlSupport.start(database).close();

        assertThat(MySqlSupport.history(database))
                .containsExactly("1 SQL true", "2 SQL true", "3 SQL true", "4 SQL true");
        assertThat(data(jdbc)).isEqualTo(before);
        assertThat(jdbc.queryForList("select * from initialisation_admin")).isEqualTo(marker);
        assertThat(entries(jdbc)).as("the past is not made up").isZero();
    }

    @Test
    void aLegacyDatabaseIsAdoptedWithItsUsersAndRoles() {
        String database = MySqlSupport.legacyDatabase();
        JdbcTemplate jdbc = MySqlSupport.jdbc(database);
        jdbc.update("insert into role values ('22222222-2222-4222-8222-222222222222', 'ADMINISTRATEUR', 'Chef')");
        profile(jdbc);
        jdbc.update("insert into attribution_role (utilisateur_id, role_id) select ?, id from role", PROFILE_ID);
        var before = data(jdbc);

        MySqlSupport.start(database, "--user.migration.legacy-baseline=true").close();

        assertThat(MySqlSupport.history(database))
                .containsExactly("1 BASELINE true", "2 SQL true", "3 SQL true", "4 SQL true");
        var after = data(jdbc);
        assertThat(after.get("utilisateur")).isEqualTo(before.get("utilisateur"));
        assertThat(after.get("attribution_role")).isEqualTo(before.get("attribution_role"));
        assertThat(after.get("role")).containsAll(before.get("role")).hasSize(4);
        assertThat(entries(jdbc)).isZero();
    }

    @Test
    void theJournalHasNoPlaceForPersonalDataAndNothingCascadesToIt() {
        String database = migrated();
        JdbcTemplate jdbc = MySqlSupport.jdbc(database);

        assertThat(jdbc.queryForList("select column_name from information_schema.columns where table_schema = "
                + "database() and table_name = 'journal_administration' order by ordinal_position", String.class))
                .containsExactly("id", "date_action", "acteur_id", "cible_id", "action", "role_code",
                        "ancien_statut", "nouveau_statut");
        assertThat(jdbc.queryForList("select constraint_name from information_schema.referential_constraints "
                + "where constraint_schema = database() and (table_name = 'journal_administration' "
                + "or referenced_table_name = 'journal_administration')", String.class)).isEmpty();

        profile(jdbc);
        jdbc.update("insert into journal_administration (id, acteur_id, cible_id, action, ancien_statut, "
                + "nouveau_statut) values (uuid(), ?, ?, 'SUSPENSION', 'ACTIF', 'SUSPENDU')", PROFILE_ID, PROFILE_ID);
        jdbc.update("delete from utilisateur");

        assertThat(entries(jdbc)).isOne();
    }

    @Test
    void theDatabaseDatesEntriesInUtcWhateverTheSessionZone() {
        String database = migrated();

        MySqlSupport.execute(database, "SET time_zone = '+09:00';\n"
                + "insert into journal_administration (id, acteur_id, cible_id, action, role_code) "
                + "values (uuid(), 'SYSTEM', uuid(), 'INITIALISATION_ADMINISTRATEUR', 'ADMINISTRATEUR');");

        assertThat(MySqlSupport.jdbc(database).queryForObject("select abs(timestampdiff(second, date_action, "
                + "utc_timestamp())) from journal_administration", Long.class)).isLessThan(120);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "'SYSTEM', 'ATTRIBUTION_ROLE', 'MEMBRE', null, null",          // only the bootstrap is SYSTEM
            "'x', 'INITIALISATION_ADMINISTRATEUR', 'ADMINISTRATEUR', null, null",
            "'x', 'ATTRIBUTION_ROLE', null, null, null",
            "'x', 'SUSPENSION', null, 'ACTIF', null",
            "'x', 'REACTIVATION', 'MEMBRE', 'SUSPENDU', 'ACTIF'"})
    void refusesInconsistentEntries(String values) {
        JdbcTemplate jdbc = MySqlSupport.jdbc(migrated());

        assertThatThrownBy(() -> jdbc.update("insert into journal_administration (id, cible_id, acteur_id, action, "
                + "role_code, ancien_statut, nouveau_statut) values (uuid(), uuid(), " + values + ")"))
                .hasStackTraceContaining("ck_journal_administration");
    }
}
