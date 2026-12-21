package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** V1 then V2 on a brand-new empty database. Runs on its own throw-away database inside the test container. */
class MySqlMigrationFromEmptyIT {

    private final String database = AbstractMySqlIT.MYSQL != null ? MigrationSupport.newDatabase() : null;

    @AfterEach
    void drop() {
        MigrationSupport.drop(database);
    }

    @Test
    void emptyDatabase_migratesV1ThenV2_withNoRemainingDiscrepancy() {
        MigrateResult result = MigrationSupport.flyway(database).migrate();

        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(2);
        assertThat(MigrationSupport.jdbc(database).queryForList(
                "select concat(version, ':', success) from flyway_schema_history order by installed_rank",
                String.class)).containsExactly("1:1", "2:1");
        assertThat(MigrationSupport.discrepancies(database)).isEmpty();
        MigrationSupport.validateWithHibernate(database); // throws on any mismatch
    }

    @Test
    void repeatedMigration_changesNothing() {
        MigrationSupport.flyway(database).migrate();
        List<String> before = MigrationSupport.signature(database);
        long history = MigrationSupport.jdbc(database).queryForObject(
                "select count(*) from flyway_schema_history", Long.class);

        MigrateResult again = MigrationSupport.flyway(database).migrate();

        assertThat(again.migrationsExecuted).isZero();
        assertThat(MigrationSupport.signature(database)).isEqualTo(before);
        assertThat(MigrationSupport.jdbc(database).queryForObject("select count(*) from flyway_schema_history",
                Long.class)).isEqualTo(history);
    }

    @Test
    void v1Alone_reproducesTheSharedInitSqlSchemaExactly() {
        String legacy = MigrationSupport.newDatabase();
        try {
            MigrationSupport.runScript(legacy, MigrationSupport.legacyScript());

            MigrationSupport.flyway(database, "1").migrate();

            assertThat(MigrationSupport.signature(database)).isEqualTo(MigrationSupport.signature(legacy));
        } finally {
            MigrationSupport.drop(legacy);
        }
    }
}
