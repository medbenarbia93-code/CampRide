package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** The real application started on the schema of the shared init.sql, with and without the one-time opt-in. */
class MySqlStartupFromLegacyIT {

    private static final String OPT_IN = "--carpooling.migration.legacy-baseline=true";

    private String database;
    private JdbcTemplate jdbc;

    @BeforeEach
    void legacyDatabase() {
        database = MigrationSupport.newDatabase();
        MigrationSupport.runScript(database, MigrationSupport.legacyScript());
        jdbc = MigrationSupport.jdbc(database);
        jdbc.update("insert into vehicule values ('11111111-1111-1111-1111-111111111111', "
                + "'22222222-2222-2222-2222-222222222222', 'Renault', 'Clio', '123 TUN 4567', 4)");
        jdbc.update("insert into trajet values ('33333333-3333-3333-3333-333333333333', "
                + "'22222222-2222-2222-2222-222222222222', null, '11111111-1111-1111-1111-111111111111', "
                + "'Tunis', 'Tabarka', '2030-01-01 10:15:30', 12.50, 4, 3, 'PUBLIE')");
        jdbc.update("insert into etape values ('44444444-4444-4444-4444-444444444444', "
                + "'33333333-3333-3333-3333-333333333333', 1, 'Beja', '2030-01-01 11:45:10')");
    }

    @AfterEach
    void drop() {
        MigrationSupport.drop(database);
    }

    private int historyTables() {
        return jdbc.queryForObject("select count(*) from information_schema.tables where table_schema = ? "
                + "and table_name = 'flyway_schema_history'", Integer.class, database);
    }

    private void assertUntouched(List<String> signatureBefore, int holds) {
        assertThat(historyTables()).isZero();
        assertThat(MigrationSupport.signature(database)).isEqualTo(signatureBefore);
        assertThat(jdbc.queryForObject("select count(*) from vehicule", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from trajet", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from etape", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from blocage_places", Integer.class)).isEqualTo(holds);
    }

    @Test
    void withOptIn_theVerifiedLegacySchemaIsBaselinedAndMigrated_andDataIsPreserved() {
        try (ConfigurableApplicationContext ctx = StartupSupport.start(database, OPT_IN)) {
            assertThat(ctx.isRunning()).isTrue();
        }

        assertThat(jdbc.queryForList("select concat(version, ':', type, ':', success) from flyway_schema_history "
                + "order by installed_rank", String.class)).containsExactly("1:BASELINE:1", "2:SQL:1");
        assertThat(MigrationSupport.discrepancies(database)).isEmpty();
        MigrationSupport.validateWithHibernate(database);
        assertThat(jdbc.queryForObject("select concat(marque, '/', plaque) from vehicule", String.class))
                .isEqualTo("Renault/123 TUN 4567");
        assertThat(jdbc.queryForObject("select date_format(date_depart, '%Y-%m-%d %H:%i:%s') from trajet",
                String.class)).isEqualTo("2030-01-01 10:15:30");
        assertThat(jdbc.queryForObject("select ville from etape", String.class)).isEqualTo("Beja");
    }

    @Test
    void withoutOptIn_theLegacySchemaIsRefused_andNothingChanges() {
        List<String> before = MigrationSupport.signature(database);

        assertThatThrownBy(() -> StartupSupport.start(database)).satisfies(e -> assertThat(MigrationSupport.chain(e))
                .contains("no Flyway history").contains("carpooling.migration.legacy-baseline=true")
                .contains("Nothing was changed"));

        assertUntouched(before, 0);
    }

    @Test
    void withOptIn_existingHoldsWithoutPrice_areRejectedBeforeAnyBaselineMetadataIsWritten() {
        jdbc.update("insert into blocage_places values ('aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', "
                + "'33333333-3333-3333-3333-333333333333', '99999999-9999-9999-9999-999999999999', 2, "
                + "'2030-01-01 09:00:00', 'ACTIF')");
        List<String> before = MigrationSupport.signature(database);

        assertThatThrownBy(() -> StartupSupport.start(database, OPT_IN))
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).contains("V2 preflight failed")
                        .contains("without a reliable historical price"));

        assertUntouched(before, 1);
        assertThat(jdbc.queryForObject("select statut from blocage_places", String.class)).isEqualTo("ACTIF");
    }

    @Test
    void withOptIn_duplicateReservationIds_areRejected() {
        for (String id : List.of("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")) {
            jdbc.update("insert into blocage_places values (?, '33333333-3333-3333-3333-333333333333', "
                    + "'99999999-9999-9999-9999-999999999999', 1, '2030-01-01 09:00:00', 'ACTIF')", id);
        }
        List<String> before = MigrationSupport.signature(database);

        assertThatThrownBy(() -> StartupSupport.start(database, OPT_IN))
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).contains("reservation_id"));

        assertUntouched(before, 2);
    }

    @Test
    void withOptIn_legacyBinaryUuidSchema_isRejectedWithoutChanges() {
        String binary = MigrationSupport.newDatabase();
        try {
            MigrationSupport.runScript(binary, MigrationSupport.legacyScript().replace("VARCHAR(36)", "BINARY(16)"));
            List<String> before = MigrationSupport.signature(binary);

            assertThatThrownBy(() -> StartupSupport.start(binary, OPT_IN))
                    .satisfies(e -> assertThat(MigrationSupport.chain(e)).contains("legacy binary UUID column"));

            assertThat(MigrationSupport.signature(binary)).isEqualTo(before);
            assertThat(MigrationSupport.jdbc(binary).queryForObject("select count(*) from information_schema.tables "
                    + "where table_schema = ? and table_name = 'flyway_schema_history'", Integer.class, binary))
                    .isZero();
        } finally {
            MigrationSupport.drop(binary);
        }
    }

    @Test
    void withOptIn_aForeignSchemaIsNeverAdopted() {
        String foreign = MigrationSupport.newDatabase();
        try {
            MigrationSupport.jdbc(foreign).execute("create table autre_service (id int primary key)");

            assertThatThrownBy(() -> StartupSupport.start(foreign, OPT_IN))
                    .satisfies(e -> assertThat(MigrationSupport.chain(e)).contains("unexpected tables [autre_service]"));

            assertThat(MigrationSupport.jdbc(foreign).queryForObject("select count(*) from information_schema.tables "
                    + "where table_schema = ?", Integer.class, foreign)).isEqualTo(1);
        } finally {
            MigrationSupport.drop(foreign);
        }
    }

    @Test
    void aDatabaseBaselinedByHand_stillGetsTheV2PreflightThroughTheRegisteredCallback() {
        jdbc.update("insert into blocage_places values ('aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', "
                + "'33333333-3333-3333-3333-333333333333', '99999999-9999-9999-9999-999999999999', 2, "
                + "'2030-01-01 09:00:00', 'ACTIF')");
        MigrationSupport.flyway(database).baseline(); // bypasses the verified baseline on purpose

        assertThatThrownBy(() -> StartupSupport.start(database))
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).contains("V2 preflight failed"));

        assertThat(jdbc.queryForObject("select count(*) from blocage_places", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_schema = ? "
                + "and table_name = 'blocage_places' and column_name = 'prix_total'", Integer.class, database)).isZero();
    }
}
