package tn.esprit.campride.carpooling.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;

/**
 * Explicit, verified baseline for a database created by the shared infra/mysql/init.sql (carpooling_db tables
 * only). The schema must match V1 exactly (tables, columns, types, nullability, foreign keys, InnoDB); anything
 * else, including legacy binary UUID columns or extra tables, is rejected and nothing is written. Only then is
 * the history baselined at version 1, after which a normal migrate applies V2.
 * baselineOnMigrate is deliberately never used: an unknown non-empty schema must not be adopted silently.
 */
public final class LegacySchemaBaseline {

    private static final Map<String, Map<String, String>> EXPECTED = new TreeMap<>();
    /** column of the child table -> referenced table. */
    private static final Map<String, String> EXPECTED_FKS = new TreeMap<>();

    static {
        table("vehicule", "id varchar(36) NO", "proprietaire_id varchar(36) NO", "marque varchar(100) NO",
                "modele varchar(100) NO", "plaque varchar(50) NO", "places int NO");
        table("trajet", "id varchar(36) NO", "conducteur_id varchar(36) NO", "sortie_id varchar(36) YES",
                "vehicule_id varchar(36) NO", "depart varchar(255) NO", "destination varchar(255) NO",
                "date_depart datetime NO", "prix_par_place decimal(10,2) NO", "places_totales int NO",
                "places_disponibles int NO", "statut enum('PUBLIE','COMPLET','TERMINE','ANNULE') NO");
        table("etape", "id varchar(36) NO", "trajet_id varchar(36) NO", "ordre int NO", "ville varchar(255) NO",
                "heure_passage datetime NO");
        table("blocage_places", "id varchar(36) NO", "trajet_id varchar(36) NO", "reservation_id varchar(36) NO",
                "nombre_places int NO", "expire_at datetime NO",
                "statut enum('ACTIF','CONFIRME','LIBERE','EXPIRE') NO");
        EXPECTED_FKS.put("trajet.vehicule_id", "vehicule");
        EXPECTED_FKS.put("etape.trajet_id", "trajet");
        EXPECTED_FKS.put("blocage_places.trajet_id", "trajet");
    }

    private static void table(String name, String... columns) {
        Map<String, String> cols = new TreeMap<>();
        for (String c : columns) {
            int first = c.indexOf(' ');
            cols.put(c.substring(0, first), c.substring(first + 1));
        }
        EXPECTED.put(name, cols);
    }

    private LegacySchemaBaseline() {
    }

    /** Verifies the schema and the data V2 depends on, then baselines the (not yet versioned) database at version 1. */
    public static void baseline(Flyway flyway, DataSource dataSource) {
        String baselineVersion = flyway.getConfiguration().getBaselineVersion().getVersion();
        if (!"1".equals(baselineVersion)) {
            throw new IllegalArgumentException("The init.sql schema is version 1, not " + baselineVersion);
        }
        verify(dataSource);
        // unsafe data (duplicate reservations, holds without a price) is rejected BEFORE any metadata is written
        try (Connection c = dataSource.getConnection()) {
            MigrationPreflightCallback.check(c);
        } catch (SQLException e) {
            throw new FlywayException("Could not inspect the data to baseline: " + e.getMessage(), e);
        }
        flyway.baseline();
    }

    /** @throws FlywayException listing every difference from the exact init.sql schema; read-only */
    public static void verify(DataSource dataSource) {
        List<String> problems = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            Map<String, Map<String, String>> actual = new TreeMap<>();
            Map<String, String> engines = new TreeMap<>();
            try (PreparedStatement ps = c.prepareStatement("select table_name, engine from information_schema.tables "
                    + "where table_schema = database() and table_type = 'BASE TABLE'");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    actual.put(rs.getString(1).toLowerCase(), new TreeMap<>());
                    engines.put(rs.getString(1).toLowerCase(), String.valueOf(rs.getString(2)));
                }
            }
            if (actual.isEmpty()) {
                problems.add("the schema is empty: run a normal migrate instead of a baseline");
            }
            try (PreparedStatement ps = c.prepareStatement("select table_name, column_name, column_type, is_nullable "
                    + "from information_schema.columns where table_schema = database()");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, String> cols = actual.get(rs.getString(1).toLowerCase());
                    if (cols != null) {
                        cols.put(rs.getString(2).toLowerCase(),
                                rs.getString(3).toLowerCase().replace(" ", "") + " " + rs.getString(4));
                    }
                }
            }
            Set<String> unexpected = new TreeSet<>(actual.keySet());
            unexpected.removeAll(EXPECTED.keySet());
            if (!unexpected.isEmpty()) {
                problems.add("unexpected tables " + unexpected);
            }
            EXPECTED.forEach((table, columns) -> compareTable(table, columns, actual.get(table),
                    engines.get(table), problems));
            Map<String, String> actualFks = new TreeMap<>();
            try (PreparedStatement ps = c.prepareStatement("select table_name, column_name, referenced_table_name "
                    + "from information_schema.key_column_usage where table_schema = database() "
                    + "and referenced_table_name is not null");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    actualFks.put(rs.getString(1).toLowerCase() + "." + rs.getString(2).toLowerCase(),
                            rs.getString(3).toLowerCase());
                }
            }
            if (!EXPECTED_FKS.equals(actualFks)) {
                problems.add("foreign keys differ: expected " + EXPECTED_FKS + " but found " + actualFks);
            }
        } catch (SQLException e) {
            throw new FlywayException("Could not inspect the schema to baseline: " + e.getMessage(), e);
        }
        if (!problems.isEmpty()) {
            throw new FlywayException("Refusing to baseline: the schema is not the shared init.sql carpooling "
                    + "schema. " + String.join("; ", problems));
        }
    }

    private static void compareTable(String table, Map<String, String> expected, Map<String, String> actual,
                                     String engine, List<String> problems) {
        if (actual == null) {
            problems.add("missing table " + table);
            return;
        }
        if (!"InnoDB".equalsIgnoreCase(engine)) {
            problems.add(table + " is not InnoDB (" + engine + ")");
        }
        expected.forEach((column, spec) -> {
            String found = actual.get(column);
            if (found == null) {
                problems.add("missing column " + table + "." + column);
            } else if (!spec.replace(" ", "").equalsIgnoreCase(found.replace(" ", ""))) {
                boolean binary = found.startsWith("binary") || found.startsWith("varbinary");
                problems.add((binary ? "legacy binary UUID column " : "column ") + table + "." + column
                        + " is [" + found + "], expected [" + spec + "]");
            }
        });
        Set<String> extra = new TreeSet<>(actual.keySet());
        extra.removeAll(expected.keySet());
        if (!extra.isEmpty()) {
            problems.add("unexpected columns in " + table + " " + extra);
        }
    }
}
