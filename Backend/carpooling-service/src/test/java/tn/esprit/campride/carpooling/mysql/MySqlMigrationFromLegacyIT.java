package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.migration.LegacySchemaBaseline;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** The real shared init.sql schema (with valid data) taken to V2 through an explicit, verified baseline. */
class MySqlMigrationFromLegacyIT {

    private String database;
    private JdbcTemplate jdbc;

    @BeforeEach
    void legacyDatabaseWithData() {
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

    @Test
    void beforeMigration_theSevenKnownDiscrepanciesExist() {
        assertThat(MigrationSupport.discrepancies(database)).hasSize(7).anySatisfy(d -> assertThat(d)
                .contains("prix_total")).anySatisfy(d -> assertThat(d).contains("outbox_event"))
                .anySatisfy(d -> assertThat(d).contains("evenement_traite"))
                .anySatisfy(d -> assertThat(d).contains("unique [reservation_id]"))
                .anySatisfy(d -> assertThat(d).contains("trajet.date_depart"))
                .anySatisfy(d -> assertThat(d).contains("etape.heure_passage"))
                .anySatisfy(d -> assertThat(d).contains("blocage_places.expire_at"));
    }

    @Test
    void migrateWithoutBaseline_isRefused_andNothingChanges() {
        List<String> before = MigrationSupport.signature(database);

        assertThatThrownBy(() -> MigrationSupport.flyway(database).migrate()).isInstanceOf(FlywayException.class)
                .satisfies(e -> assertThat(MigrationSupport.chain(e)).containsIgnoringCase("non-empty"));

        assertThat(MigrationSupport.signature(database)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema = ? "
                + "and table_name = 'flyway_schema_history'", Integer.class, database)).isZero();
    }

    @Test
    void verifiedBaseline_thenMigrate_preservesRecords_andResolvesEveryDiscrepancy() {
        LegacySchemaBaseline.baseline(MigrationSupport.flyway(database), MigrationSupport.dataSource(database));
        assertThat(jdbc.queryForList("select concat(version, ':', type) from flyway_schema_history", String.class))
                .containsExactly("1:BASELINE");

        MigrateResult result = MigrationSupport.flyway(database).migrate();

        assertThat(result.migrationsExecuted).isEqualTo(1); // only V2
        assertThat(jdbc.queryForList("select concat(version, ':', type, ':', success) from flyway_schema_history "
                + "order by installed_rank", String.class)).containsExactly("1:BASELINE:1", "2:SQL:1");
        // data untouched
        assertThat(jdbc.queryForMap("select marque, modele, plaque, places from vehicule"))
                .containsEntry("marque", "Renault").containsEntry("plaque", "123 TUN 4567").containsEntry("places", 4);
        Map<String, Object> trip = jdbc.queryForMap("select depart, destination, prix_par_place, places_disponibles, "
                + "statut, date_format(date_depart, '%Y-%m-%d %H:%i:%s.%f') d from trajet");
        assertThat(trip).containsEntry("depart", "Tunis").containsEntry("statut", "PUBLIE")
                .containsEntry("d", "2030-01-01 10:15:30.000000");
        assertThat(jdbc.queryForObject("select date_format(heure_passage, '%H:%i:%s.%f') from etape", String.class))
                .isEqualTo("11:45:10.000000");
        assertThat(jdbc.queryForObject("select vehicule_id from trajet", String.class))
                .isEqualTo("11111111-1111-1111-1111-111111111111");
        // schema fixed
        assertThat(MigrationSupport.discrepancies(database)).isEmpty();
        MigrationSupport.validateWithHibernate(database);
        // and the new constraints work
        jdbc.update("insert into blocage_places (id, trajet_id, reservation_id, nombre_places, prix_total, "
                + "expire_at, statut) values ('55555555-5555-5555-5555-555555555555', "
                + "'33333333-3333-3333-3333-333333333333', '66666666-6666-6666-6666-666666666666', 1, 12.50, "
                + "'2030-01-01 10:00:00.123456', 'ACTIF')");
        assertThatThrownBy(() -> jdbc.update("insert into blocage_places (id, trajet_id, reservation_id, "
                + "nombre_places, prix_total, expire_at, statut) values ('77777777-7777-7777-7777-777777777777', "
                + "'33333333-3333-3333-3333-333333333333', '66666666-6666-6666-6666-666666666666', 1, 12.50, "
                + "'2030-01-01 10:00:00', 'ACTIF')")).hasMessageContaining("uk_blocage_reservation");
    }

    @Test
    void migrationIsRepeatable_afterTheBaseline() {
        LegacySchemaBaseline.baseline(MigrationSupport.flyway(database), MigrationSupport.dataSource(database));
        MigrationSupport.flyway(database).migrate();
        List<String> before = MigrationSupport.signature(database);

        assertThat(MigrationSupport.flyway(database).migrate().migrationsExecuted).isZero();

        assertThat(MigrationSupport.signature(database)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history", Integer.class)).isEqualTo(2);
    }
}
