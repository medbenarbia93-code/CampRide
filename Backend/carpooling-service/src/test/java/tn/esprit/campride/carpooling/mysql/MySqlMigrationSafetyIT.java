package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.migration.LegacySchemaBaseline;
import java.util.List;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Incompatible schemas and data are rejected before anything is changed; nothing is deleted or invented. */
class MySqlMigrationSafetyIT {

    private String database;
    private JdbcTemplate jdbc;

    @BeforeEach
    void newDatabase() {
        database = MigrationSupport.newDatabase();
        jdbc = MigrationSupport.jdbc(database);
    }

    @AfterEach
    void drop() {
        MigrationSupport.drop(database);
    }

    private void legacy() {
        MigrationSupport.runScript(database, MigrationSupport.legacyScript());
    }

    private void baseline() {
        LegacySchemaBaseline.baseline(MigrationSupport.flyway(database), MigrationSupport.dataSource(database));
    }

    /** Bypasses the verified baseline, to prove the V2 callback is an independent second line of defence. */
    private void rawBaseline() {
        MigrationSupport.flyway(database).baseline();
    }

    private void seedTrip() {
        jdbc.update("insert into vehicule values ('11111111-1111-1111-1111-111111111111', "
                + "'22222222-2222-2222-2222-222222222222', 'Renault', 'Clio', '123 TUN 4567', 4)");
        jdbc.update("insert into trajet values ('33333333-3333-3333-3333-333333333333', "
                + "'22222222-2222-2222-2222-222222222222', null, '11111111-1111-1111-1111-111111111111', "
                + "'Tunis', 'Tabarka', '2030-01-01 10:00:00', 12.50, 4, 2, 'PUBLIE')");
    }

    private void hold(String id, String reservation) {
        jdbc.update("insert into blocage_places values (?, '33333333-3333-3333-3333-333333333333', ?, 2, "
                + "'2030-01-01 09:00:00', 'ACTIF')", id, reservation);
    }

    private void assertV2NotApplied(int expectedHolds) {
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_schema = ? "
                + "and table_name = 'blocage_places' and column_name = 'prix_total'", Integer.class, database))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema = ? "
                + "and table_name in ('outbox_event', 'evenement_traite')", Integer.class, database)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where version = '2'",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from blocage_places", Integer.class))
                .isEqualTo(expectedHolds);
        assertThat(jdbc.queryForObject("select count(*) from trajet", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from vehicule", Integer.class)).isEqualTo(1);
    }

    @Test
    void legacyBinaryUuidSchema_isRejectedByTheBaseline() {
        MigrationSupport.runScript(database, MigrationSupport.legacyScript().replace("VARCHAR(36)", "BINARY(16)"));

        assertThatThrownBy(this::baseline).isInstanceOf(FlywayException.class)
                .hasMessageContaining("legacy binary UUID column vehicule.id");
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema = ? "
                + "and table_name = 'flyway_schema_history'", Integer.class, database)).isZero();
    }

    @Test
    void unexpectedSchemas_areRejected() {
        legacy();
        jdbc.execute("create table intrus (id int)");
        assertThatThrownBy(this::baseline).hasMessageContaining("unexpected tables [intrus]");

        jdbc.execute("drop table intrus");
        jdbc.execute("alter table vehicule drop column plaque");
        assertThatThrownBy(this::baseline).hasMessageContaining("missing column vehicule.plaque");

        jdbc.execute("alter table vehicule add column plaque varchar(255) not null");
        assertThatThrownBy(this::baseline).hasMessageContaining("vehicule.plaque is [varchar(255) NO]");
    }

    @Test
    void aForeignNonEmptySchema_isNeverAdopted() {
        jdbc.execute("create table autre_service (id int primary key)");

        assertThatThrownBy(this::baseline).hasMessageContaining("unexpected tables [autre_service]");
        assertThatThrownBy(() -> MigrationSupport.flyway(database).migrate())
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).containsIgnoringCase("non-empty"));
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema = ?",
                Integer.class, database)).isEqualTo(1);
    }

    @Test
    void duplicateReservationIds_blockV2_beforeAnySchemaChange() {
        legacy();
        seedTrip();
        hold("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "99999999-9999-9999-9999-999999999999");
        hold("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", "99999999-9999-9999-9999-999999999999");
        rawBaseline();

        assertThatThrownBy(() -> MigrationSupport.flyway(database).migrate())
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).contains("V2 preflight failed")
                        .contains("reservation_id").contains("nothing was changed"));

        assertV2NotApplied(2);
    }

    @Test
    void existingHolds_withoutAHistoricalPrice_blockV2_andAreNeverDeletedOrPriced() {
        legacy();
        seedTrip();
        hold("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "99999999-9999-9999-9999-999999999999");
        rawBaseline();

        assertThatThrownBy(() -> MigrationSupport.flyway(database).migrate())
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).contains("V2 preflight failed")
                        .contains("without a reliable historical price"));

        assertV2NotApplied(1);
        assertThat(jdbc.queryForObject("select statut from blocage_places", String.class)).isEqualTo("ACTIF");

        // once an operator has dealt with the holds (here: emptied the table), the very same migration proceeds
        jdbc.update("delete from blocage_places");
        assertThat(MigrationSupport.flyway(database).migrate().migrationsExecuted).isEqualTo(1);
        assertThat(MigrationSupport.discrepancies(database)).isEmpty();
    }

    @Test
    void verifiedBaseline_rejectsDuplicateReservationsAndHolds_beforeWritingAnyMetadata() {
        legacy();
        seedTrip();
        hold("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "99999999-9999-9999-9999-999999999999");
        hold("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", "99999999-9999-9999-9999-999999999999");

        assertThatThrownBy(this::baseline).isInstanceOf(FlywayException.class)
                .hasMessageContaining("V2 preflight failed").hasMessageContaining("reservation_id");

        jdbc.update("delete from blocage_places where id = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb'");
        assertThatThrownBy(this::baseline).isInstanceOf(FlywayException.class)
                .hasMessageContaining("without a reliable historical price");

        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema = ? "
                + "and table_name = 'flyway_schema_history'", Integer.class, database)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from blocage_places", Integer.class)).isEqualTo(1);
    }

    @Test
    void preExistingV2Tables_blockV2() {
        legacy();
        seedTrip();
        rawBaseline();
        jdbc.execute("create table outbox_event (id int primary key)");

        assertThatThrownBy(() -> MigrationSupport.flyway(database).migrate())
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).contains("outbox_event or evenement_traite"));

        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_schema = ? "
                + "and table_name = 'blocage_places' and column_name = 'prix_total'", Integer.class, database))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from trajet", Integer.class)).isEqualTo(1);
    }
}
