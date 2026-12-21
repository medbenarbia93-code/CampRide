package tn.esprit.campride.carpooling.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.stereotype.Component;

/**
 * Startup migration policy, plugged into Spring Boot's own Flyway integration (which also registers every Callback
 * bean, e.g. {@link MigrationPreflightCallback}, and makes the JPA EntityManagerFactory depend on Flyway).
 * <ul>
 *   <li>empty schema: migrate (V1, V2);</li>
 *   <li>schema already managed by Flyway: migrate (applies what is pending, validates what is applied, never
 *       repairs a failed migration);</li>
 *   <li>non-empty schema without Flyway history (the shared init.sql): refused, unless the one-time opt-in
 *       {@code carpooling.migration.legacy-baseline=true} is set; then {@link LegacySchemaBaseline} verifies the
 *       schema and the data and, only if both are safe, baselines at version 1 before V2 is applied.</li>
 * </ul>
 * Nothing is modified before a refusal, and nothing is ever deleted, repaired or cleaned.
 */
@Component
public class CarpoolingMigrationStrategy implements FlywayMigrationStrategy {

    private static final Logger log = LoggerFactory.getLogger(CarpoolingMigrationStrategy.class);

    private final boolean legacyBaselineAllowed;

    public CarpoolingMigrationStrategy(
            @Value("${carpooling.migration.legacy-baseline:false}") boolean legacyBaselineAllowed) {
        this.legacyBaselineAllowed = legacyBaselineAllowed;
    }

    @Override
    public void migrate(Flyway flyway) {
        DataSource dataSource = flyway.getConfiguration().getDataSource();
        String historyTable = flyway.getConfiguration().getTable();
        switch (inspect(dataSource, historyTable)) {
            case EMPTY -> log.info("Empty carpooling schema: applying all migrations");
            case MANAGED -> log.info("Carpooling schema managed by Flyway: applying pending migrations, if any");
            case UNVERSIONED -> baselineLegacySchema(flyway, dataSource);
        }
        flyway.migrate();
    }

    private void baselineLegacySchema(Flyway flyway, DataSource dataSource) {
        if (!legacyBaselineAllowed) {
            throw new FlywayException("The database is not empty but has no Flyway history. If it was created by "
                    + "the shared infra/mysql/init.sql, back it up and start once with "
                    + "carpooling.migration.legacy-baseline=true (CARPOOLING_MIGRATION_LEGACY_BASELINE=true) so the "
                    + "schema can be verified and baselined. Any other schema is never adopted. Nothing was changed.");
        }
        log.warn("Legacy baseline opt-in is set: verifying the init.sql schema before baselining at version 1");
        LegacySchemaBaseline.baseline(flyway, dataSource);
        log.warn("Legacy schema verified and baselined at version 1; turn carpooling.migration.legacy-baseline off");
    }

    enum State { EMPTY, MANAGED, UNVERSIONED }

    static State inspect(DataSource dataSource, String historyTable) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("select count(*), coalesce(sum(table_name = ?), 0) from "
                     + "information_schema.tables where table_schema = database()")) {
            ps.setString(1, historyTable);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getLong(2) > 0) {
                    return State.MANAGED;
                }
                return rs.getLong(1) == 0 ? State.EMPTY : State.UNVERSIONED;
            }
        } catch (SQLException e) {
            throw new FlywayException("Could not inspect the database before migrating: " + e.getMessage(), e);
        }
    }
}
