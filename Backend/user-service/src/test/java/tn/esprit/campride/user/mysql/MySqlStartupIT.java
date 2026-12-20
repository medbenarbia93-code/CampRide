package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

/**
 * Real application startup: Spring Boot's Flyway wiring, the migration strategy, then Hibernate validation. A start
 * on an empty database can only succeed if Flyway ran before JPA validated the schema.
 */
class MySqlStartupIT {

    private static final String ADOPT = "--user.migration.legacy-baseline=true";
    private static final List<String> FRESH = List.of("1 SQL true", "2 SQL true", "3 SQL true",
            "4 SQL true");
    private static final List<String> ADOPTED = List.of("1 BASELINE true", "2 SQL true", "3 SQL true",
            "4 SQL true");

    private static final UUID USER_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SUBJECT = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID OWN_MEMBRE_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");

    /** A legacy user with a hand-made role row (own id and label) and an assignment to it. */
    private static void insertLegacyData(String database) {
        JdbcTemplate jdbc = MySqlSupport.jdbc(database);
        jdbc.update("insert into role (id, code, libelle) values (?, 'MEMBRE', 'Libellé existant')",
                OWN_MEMBRE_ID.toString());
        jdbc.update("insert into utilisateur (id, keycloak_subject, prenom, nom, email, telephone, statut, "
                        + "created_at) values (?, ?, 'Amal', 'Test', 'amal@campride.test', '123', 'SUSPENDU', "
                        + "'2025-01-02 03:04:05')", USER_ID.toString(), SUBJECT.toString());
        jdbc.update("insert into attribution_role (utilisateur_id, role_id, date_attribution) "
                + "values (?, ?, '2025-02-03 04:05:06')", USER_ID.toString(), OWN_MEMBRE_ID.toString());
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

    private static List<String> roleCodes(String database) {
        return MySqlSupport.jdbc(database).queryForList("select code from role order by code", String.class);
    }

    @Test
    void emptyDatabaseIsMigratedAndSeeded() {
        String database = MySqlSupport.emptyDatabase();

        try (var app = MySqlSupport.start(database)) {
            assertThat(app.getBean(RoleRepository.class).findAll()).extracting(r -> r.getCode())
                    .containsExactlyInAnyOrder(CodeRole.values());
            assertThat(app.getBean(Flyway.class).getConfiguration().isBaselineOnMigrate()).isFalse();
            assertThat(app.getBean(Flyway.class).getConfiguration().isCleanDisabled()).isTrue();
            assertThat(app.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        }

        assertThat(MySqlSupport.history(database)).isEqualTo(FRESH);
    }

    @Test
    void v1CreatesExactlyTheTablesOfInitSql() {
        String created = MySqlSupport.emptyDatabase();
        Flyway.configure().configuration(MySqlSupport.flyway(created).getConfiguration()).target("1").load()
                .migrate();
        String legacy = MySqlSupport.legacyDatabase();

        for (String table : List.of("utilisateur", "role", "attribution_role")) {
            String sql = "SHOW CREATE TABLE " + table;
            assertThat(MySqlSupport.jdbc(created).queryForList(sql))
                    .isEqualTo(MySqlSupport.jdbc(legacy).queryForList(sql));
        }
    }

    @Test
    void legacyDatabaseIsRefusedWithoutTheOptIn() {
        String database = MySqlSupport.legacyDatabase();
        insertLegacyData(database);
        String before = MySqlSupport.snapshot(database);

        assertThatThrownBy(() -> MySqlSupport.start(database)).hasStackTraceContaining("no Flyway history");

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
    }

    @Test
    void legacyDatabaseIsAdoptedWithItsDataPreserved() {
        String database = MySqlSupport.legacyDatabase();
        insertLegacyData(database);
        List<String> users = rows(database, "select * from utilisateur");
        List<String> assignments = rows(database, "select * from attribution_role");
        List<String> membre = rows(database, "select * from role where code = 'MEMBRE'");

        try (ConfigurableApplicationContext app = MySqlSupport.start(database, ADOPT)) {
            var user = app.getBean(UtilisateurRepository.class).findByKeycloakSubject(SUBJECT).orElseThrow();
            assertThat(user.getId()).isEqualTo(USER_ID);
            assertThat(user.getStatut()).isEqualTo(StatutUtilisateur.SUSPENDU);
            assertThat(app.getBean(AttributionRoleRepository.class).findByIdUtilisateurId(USER_ID))
                    .singleElement()
                    .satisfies(a -> assertThat(a.getRole().getId()).isEqualTo(OWN_MEMBRE_ID));
        }

        assertThat(MySqlSupport.history(database)).isEqualTo(ADOPTED);
        assertThat(rows(database, "select * from utilisateur")).isEqualTo(users);
        assertThat(rows(database, "select * from attribution_role")).isEqualTo(assignments);
        assertThat(rows(database, "select * from role where code = 'MEMBRE'")).isEqualTo(membre);
        assertThat(roleCodes(database)).containsExactly("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR");
    }

    /** The database the image's entrypoint created from the whole, unmodified init.sql. */
    @Test
    void userDbCreatedByInitSqlCanBeAdopted() {
        // the environment variable name, resolved by the placeholder of application.yml
        try (var app = MySqlSupport.start("user_db", "--USER_MIGRATION_LEGACY_BASELINE=true")) {
            assertThat(app.getBean(RoleRepository.class).count()).isEqualTo(4);
        }

        assertThat(MySqlSupport.history("user_db")).isEqualTo(ADOPTED);
    }

    @Test
    void restartsDoNotAlterAnything() {
        String database = MySqlSupport.legacyDatabase();
        insertLegacyData(database);
        MySqlSupport.start(database, ADOPT).close();
        String afterFirstStart = MySqlSupport.snapshot(database);

        MySqlSupport.start(database).close();
        MySqlSupport.start(database, ADOPT).close(); // an opt-in left on is ignored

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(afterFirstStart);
    }

    @Test
    void migratingAgainOrReplayingTheSeedChangesNothing() throws Exception {
        String database = MySqlSupport.emptyDatabase();
        MySqlSupport.start(database).close();
        String before = MySqlSupport.snapshot(database);

        assertThat(MySqlSupport.flyway(database).migrate().migrationsExecuted).isZero();
        MySqlSupport.execute(database, new ClassPathResource("db/migration/V2__seed_missing_roles.sql")
                .getContentAsString(StandardCharsets.UTF_8));

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
    }

    @Test
    void incompatibleLegacySchemaStopsStartupBeforeAnyWrite() {
        String database = MySqlSupport.legacyDatabase();
        insertLegacyData(database);
        MySqlSupport.jdbc(database).execute("ALTER TABLE utilisateur ADD surnom VARCHAR(20)");
        String before = MySqlSupport.snapshot(database);

        assertThatThrownBy(() -> MySqlSupport.start(database, ADOPT))
                .hasStackTraceContaining("Refusing to baseline")
                .hasStackTraceContaining("utilisateur.surnom");

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
    }

    @Test
    void hibernateRejectsADriftedManagedSchema() {
        String database = MySqlSupport.emptyDatabase();
        MySqlSupport.start(database).close();
        MySqlSupport.jdbc(database).execute("ALTER TABLE utilisateur DROP COLUMN telephone");

        assertThatThrownBy(() -> MySqlSupport.start(database))
                .hasStackTraceContaining("Schema-validation")
                .hasStackTraceContaining("telephone");
    }
}
