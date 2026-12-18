package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** Restarting an already migrated database: validate and start, never migrate, baseline or repair again. */
class MySqlStartupRestartIT {

    private String database;
    private JdbcTemplate jdbc;

    @BeforeEach
    void migratedDatabase() {
        database = MigrationSupport.newDatabase();
        jdbc = MigrationSupport.jdbc(database);
        try (ConfigurableApplicationContext ctx = StartupSupport.start(database)) {
            assertThat(ctx.isRunning()).isTrue();
        }
    }

    @AfterEach
    void drop() {
        MigrationSupport.drop(database);
    }

    private List<String> history() {
        return jdbc.queryForList("select concat(installed_rank, ':', version, ':', type, ':', checksum, ':', "
                + "installed_on) from flyway_schema_history order by installed_rank", String.class);
    }

    @Test
    void restart_changesNothing() {
        List<String> historyBefore = history();
        List<String> schemaBefore = MigrationSupport.signature(database);

        try (ConfigurableApplicationContext ctx = StartupSupport.start(database)) {
            assertThat(ctx.isRunning()).isTrue();
        }

        assertThat(history()).isEqualTo(historyBefore).hasSize(2);
        assertThat(MigrationSupport.signature(database)).isEqualTo(schemaBefore);
        assertThat(MigrationSupport.discrepancies(database)).isEmpty();
    }

    @Test
    void restart_withExistingValidHolds_isNeverBlockedByTheV2Preflight() {
        jdbc.update("insert into vehicule values ('11111111-1111-1111-1111-111111111111', "
                + "'22222222-2222-2222-2222-222222222222', 'Renault', 'Clio', '123 TUN 4567', 4)");
        jdbc.update("insert into trajet values ('33333333-3333-3333-3333-333333333333', "
                + "'22222222-2222-2222-2222-222222222222', null, '11111111-1111-1111-1111-111111111111', "
                + "'Tunis', 'Tabarka', '2030-01-01 10:00:00.000000', 12.50, 4, 2, 'PUBLIE')");
        jdbc.update("insert into blocage_places (id, trajet_id, reservation_id, nombre_places, prix_total, "
                + "expire_at, statut) values ('aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', "
                + "'33333333-3333-3333-3333-333333333333', '99999999-9999-9999-9999-999999999999', 2, 25.00, "
                + "'2030-01-01 09:00:00.123456', 'ACTIF')");
        List<String> historyBefore = history();

        try (ConfigurableApplicationContext ctx = StartupSupport.start(database)) {
            assertThat(ctx.isRunning()).isTrue();
        }
        // the opt-in is irrelevant (and harmless) once the schema is managed by Flyway
        try (ConfigurableApplicationContext ctx = StartupSupport.start(database,
                "--carpooling.migration.legacy-baseline=true")) {
            assertThat(ctx.isRunning()).isTrue();
        }

        assertThat(history()).isEqualTo(historyBefore);
        assertThat(jdbc.queryForMap("select nombre_places, prix_total, statut from blocage_places"))
                .containsEntry("nombre_places", 2).containsEntry("statut", "ACTIF");
        assertThat(jdbc.queryForObject("select prix_total from blocage_places", java.math.BigDecimal.class))
                .isEqualByComparingTo("25.00");
    }

    @Test
    void aModifiedAppliedMigration_stopsTheStartup_andIsNeverRepairedAutomatically() {
        jdbc.update("update flyway_schema_history set checksum = checksum + 1 where version = '1'");
        List<String> tampered = history();

        assertThatThrownBy(() -> StartupSupport.start(database))
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).containsIgnoringCase("checksum"));

        assertThat(history()).isEqualTo(tampered);
    }
}
