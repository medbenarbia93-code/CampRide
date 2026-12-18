package tn.esprit.campride.carpooling.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.springframework.stereotype.Component;

/**
 * Read-only data checks run by Flyway right before V2, i.e. before any of its (non-transactional) DDL statements.
 * They reject, without changing anything, the data that V2 cannot absorb without losing or inventing information:
 * <ul>
 *   <li>duplicate reservation ids (the new unique constraint would fail half way through V2);</li>
 *   <li>existing holds: blocage_places.prix_total is NOT NULL and no reliable historical price exists, so a
 *       price must never be made up and rows must never be deleted: an operator has to resolve them first;</li>
 *   <li>outbox_event / evenement_traite already present (an unexpected schema).</li>
 * </ul>
 */
@Component
public class MigrationPreflightCallback implements Callback {

    static final String V2 = "2";

    @Override
    public boolean supports(Event event, Context context) {
        return event == Event.BEFORE_EACH_MIGRATE && context.getMigrationInfo() != null
                && context.getMigrationInfo().getVersion() != null
                && V2.equals(context.getMigrationInfo().getVersion().getVersion());
    }

    @Override
    public boolean canHandleInTransaction(Event event, Context context) {
        return true;
    }

    @Override
    public void handle(Event event, Context context) {
        check(context.getConnection());
    }

    @Override
    public String getCallbackName() {
        return "carpooling-v2-preflight";
    }

    /**
     * The read-only data checks themselves. Also used by {@link LegacySchemaBaseline} before it writes the baseline
     * metadata, so that an unsafe legacy database is rejected while it is still completely unmodified.
     *
     * @throws FlywayException if V2 cannot be applied safely
     */
    public static void check(Connection c) {
        try {
            long duplicates = scalar(c, "select count(*) from (select reservation_id from blocage_places "
                    + "group by reservation_id having count(*) > 1) d");
            if (duplicates > 0) {
                throw new FlywayException("V2 preflight failed: " + duplicates + " reservation_id value(s) appear "
                        + "in several blocage_places rows; resolve the duplicates manually (nothing was changed)");
            }
            long holds = scalar(c, "select count(*) from blocage_places");
            if (holds > 0) {
                throw new FlywayException("V2 preflight failed: blocage_places holds " + holds + " row(s) without "
                        + "a reliable historical price (prix_total is NOT NULL and no price is invented); "
                        + "do not delete them: they must be reconciled with Booking Service and migrated by a "
                        + "dedicated, reviewed data migration (nothing was changed)");
            }
            long existing = scalar(c, "select count(*) from information_schema.tables where table_schema = "
                    + "database() and table_name in ('outbox_event', 'evenement_traite')");
            if (existing > 0) {
                throw new FlywayException("V2 preflight failed: outbox_event or evenement_traite already exists "
                        + "(unexpected schema; nothing was changed)");
            }
        } catch (SQLException e) {
            throw new FlywayException("V2 preflight could not inspect the data: " + e.getMessage(), e);
        }
    }

    private static long scalar(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
