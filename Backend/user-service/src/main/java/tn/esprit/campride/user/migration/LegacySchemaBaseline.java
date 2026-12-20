package tn.esprit.campride.user.migration;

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
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;

/**
 * Explicit, verified baseline for a user_db created by the shared infra/mysql/init.sql. The schema must be exactly
 * the V1 one and the data must be readable by the application; anything else is refused and nothing is written.
 * Everything here only reads, except the final {@link Flyway#baseline()}. Messages carry counts and schema names,
 * never row values, which are personal data.
 */
final class LegacySchemaBaseline {

    private static final String COLLATION = "utf8mb4_unicode_ci";

    /** Ids inserted by V2__seed_missing_roles.sql, by role code. */
    static final Map<String, String> SEEDED_ROLE_IDS = Map.of(
            "MEMBRE", "a1000000-0000-4000-8000-000000000001",
            "CONDUCTEUR", "a1000000-0000-4000-8000-000000000002",
            "ORGANISATEUR", "a1000000-0000-4000-8000-000000000003",
            "ADMINISTRATEUR", "a1000000-0000-4000-8000-000000000004");

    private static final Pattern CANONICAL_UUID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private static final Set<String> TABLES = Set.of("utilisateur", "role", "attribution_role");

    /** table.column -> type | nullable | default | extra | collation */
    private static final Map<String, String> COLUMNS = new TreeMap<>();
    private static final Set<String> INDEXES = new TreeSet<>(Set.of(
            "utilisateur PRIMARY unique BTREE (id)",
            "utilisateur keycloak_subject unique BTREE (keycloak_subject)",
            "utilisateur email unique BTREE (email)",
            "role PRIMARY unique BTREE (id)",
            "role code unique BTREE (code)",
            "attribution_role PRIMARY unique BTREE (utilisateur_id,role_id)",
            "attribution_role fk_attr_role_role plain BTREE (role_id)"));
    private static final Set<String> FOREIGN_KEYS = new TreeSet<>(Set.of(
            "fk_attr_role_user attribution_role(utilisateur_id) -> utilisateur(id) delete CASCADE update NO ACTION",
            "fk_attr_role_role attribution_role(role_id) -> role(id) delete CASCADE update NO ACTION"));

    static {
        text("utilisateur.id", "varchar(36)", "NO", null);
        text("utilisateur.keycloak_subject", "varchar(255)", "NO", null);
        text("utilisateur.prenom", "varchar(100)", "NO", null);
        text("utilisateur.nom", "varchar(100)", "NO", null);
        text("utilisateur.email", "varchar(255)", "NO", null);
        text("utilisateur.telephone", "varchar(50)", "YES", null);
        text("utilisateur.statut", "enum('ACTIF','SUSPENDU')", "NO", "ACTIF");
        timestamp("utilisateur.created_at");
        text("role.id", "varchar(36)", "NO", null);
        text("role.code", "enum('MEMBRE','CONDUCTEUR','ORGANISATEUR','ADMINISTRATEUR')", "NO", null);
        text("role.libelle", "varchar(100)", "NO", null);
        text("attribution_role.utilisateur_id", "varchar(36)", "NO", null);
        text("attribution_role.role_id", "varchar(36)", "NO", null);
        timestamp("attribution_role.date_attribution");
    }

    private static void text(String column, String type, String nullable, String defaultValue) {
        COLUMNS.put(column, spec(type, nullable, defaultValue, "", COLLATION));
    }

    private static void timestamp(String column) {
        COLUMNS.put(column, spec("datetime", "NO", "CURRENT_TIMESTAMP", "DEFAULT_GENERATED", null));
    }

    private static String spec(String type, String nullable, String defaultValue, String extra, String collation) {
        return String.join(" | ", type, "nullable=" + nullable, "default=" + defaultValue, "extra=" + extra,
                "collation=" + collation);
    }

    private LegacySchemaBaseline() {
    }

    /** Verifies the schema, then the data, then baselines the (not yet versioned) database at version 1. */
    static void baseline(Flyway flyway, DataSource dataSource) {
        String baselineVersion = flyway.getConfiguration().getBaselineVersion().getVersion();
        if (!"1".equals(baselineVersion)) {
            throw new FlywayException("The init.sql schema is version 1: spring.flyway.baseline-version must be 1, "
                    + "not " + baselineVersion + " (nothing was changed)");
        }
        try (Connection c = dataSource.getConnection()) {
            refuseIfAny("the schema is not the shared init.sql user schema", schemaProblems(c));
            // only meaningful, and only safe to query, once the schema is known to be the expected one
            refuseIfAny("existing data cannot be adopted as it is", dataProblems(c));
        } catch (SQLException e) {
            throw new FlywayException("Could not inspect the database to baseline: " + e.getMessage(), e);
        }
        flyway.baseline();
    }

    private static void refuseIfAny(String reason, List<String> problems) {
        if (!problems.isEmpty()) {
            throw new FlywayException("Refusing to baseline: " + reason + " (nothing was changed). "
                    + String.join("; ", problems));
        }
    }

    private static List<String> schemaProblems(Connection c) throws SQLException {
        List<String> problems = new ArrayList<>();

        Set<String> tables = new TreeSet<>();
        for (String[] row : rows(c, "select table_name, table_type, engine, table_collation "
                + "from information_schema.tables where table_schema = database()")) {
            tables.add(row[0]);
            if (TABLES.contains(row[0]) && !("BASE TABLE".equals(row[1]) && "InnoDB".equalsIgnoreCase(row[2])
                    && COLLATION.equals(row[3]))) {
                problems.add("table " + row[0] + " is [" + row[1] + ", engine " + row[2] + ", collation " + row[3]
                        + "], expected [BASE TABLE, engine InnoDB, collation " + COLLATION + "]");
            }
        }
        difference("tables", TABLES, tables, problems);

        Map<String, String> columns = new TreeMap<>();
        for (String[] row : rows(c, "select table_name, column_name, column_type, is_nullable, column_default, "
                + "extra, collation_name from information_schema.columns where table_schema = database()")) {
            if (TABLES.contains(row[0])) {
                columns.put(row[0] + "." + row[1], spec(row[2], row[3], row[4], row[5], row[6]));
            }
        }
        difference("columns", COLUMNS.keySet(), columns.keySet(), problems);
        COLUMNS.forEach((column, expected) -> {
            String found = columns.get(column);
            if (found != null && !found.equals(expected)) {
                problems.add("column " + column + " is [" + found + "], expected [" + expected + "]");
            }
        });

        Set<String> indexes = new TreeSet<>();
        for (String[] row : rows(c, "select table_name, index_name, if(max(non_unique) = 0, 'unique', 'plain'), "
                + "max(index_type), group_concat(concat(coalesce(column_name, '<expression>'), "
                + "coalesce(concat('[prefix ', sub_part, ']'), '')) order by seq_in_index), max(is_visible) "
                + "from information_schema.statistics where table_schema = database() "
                + "group by table_name, index_name")) {
            if (TABLES.contains(row[0])) {
                indexes.add(row[0] + " " + row[1] + " " + row[2] + " " + row[3] + " (" + row[4] + ")"
                        + ("YES".equals(row[5]) ? "" : " invisible"));
            }
        }
        difference("indexes", INDEXES, indexes, problems);

        Set<String> foreignKeys = new TreeSet<>();
        for (String[] row : rows(c, "select k.constraint_name, k.table_name, k.column_name, "
                + "if(k.referenced_table_schema = database(), '', concat(k.referenced_table_schema, '.')), "
                + "k.referenced_table_name, k.referenced_column_name, r.delete_rule, r.update_rule "
                + "from information_schema.key_column_usage k join information_schema.referential_constraints r "
                + "on r.constraint_schema = k.constraint_schema and r.constraint_name = k.constraint_name "
                + "and r.table_name = k.table_name "
                + "where k.table_schema = database() and k.referenced_table_name is not null")) {
            foreignKeys.add(row[0] + " " + row[1] + "(" + row[2] + ") -> " + row[3] + row[4] + "(" + row[5]
                    + ") delete " + row[6] + " update " + row[7]);
        }
        difference("foreign keys", FOREIGN_KEYS, foreignKeys, problems);

        for (String[] row : rows(c, "select constraint_name from information_schema.table_constraints "
                + "where table_schema = database() and constraint_type = 'CHECK'")) {
            problems.add("unexpected check constraint " + row[0]);
        }
        for (String[] row : rows(c, "select trigger_name from information_schema.triggers "
                + "where event_object_schema = database()")) {
            problems.add("unexpected trigger " + row[0]);
        }
        return problems;
    }

    private static List<String> dataProblems(Connection c) throws SQLException {
        List<String> problems = new ArrayList<>();
        requireCanonicalUuids(c, "utilisateur", "keycloak_subject", problems);
        requireCanonicalUuids(c, "utilisateur", "id", problems);
        requireCanonicalUuids(c, "role", "id", problems);
        // an enum column holds '' (index 0) when a bad value was written outside strict mode
        requireNone(c, "select count(*) from utilisateur where statut + 0 = 0",
                "utilisateur row(s) with an invalid statut", problems);
        requireNone(c, "select count(*) from role where code + 0 = 0", "role row(s) with an invalid code", problems);
        // the foreign keys do not prove this: rows written with foreign_key_checks=0 are never checked again, and V2
        // would turn an orphan pointing at a reserved id into a real assignment
        requireNone(c, "select count(*) from attribution_role a left join utilisateur u on u.id = a.utilisateur_id "
                + "where u.id is null", "attribution_role row(s) referencing a missing utilisateur", problems);
        requireNone(c, "select count(*) from attribution_role a left join role r on r.id = a.role_id "
                + "where r.id is null", "attribution_role row(s) referencing a missing role", problems);
        for (Map.Entry<String, String> seed : SEEDED_ROLE_IDS.entrySet()) {
            try (PreparedStatement ps = c.prepareStatement("select count(*) from role where id = ? and code <> ?")) {
                ps.setString(1, seed.getValue());
                ps.setString(2, seed.getKey());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getLong(1) > 0) {
                        problems.add("the role id " + seed.getValue() + ", reserved for " + seed.getKey()
                                + ", is used by another role");
                    }
                }
            }
        }
        return problems;
    }

    static boolean isCanonicalUuid(String value) {
        return value != null && CANONICAL_UUID.matcher(value).matches();
    }

    private static void requireCanonicalUuids(Connection c, String table, String column, List<String> problems)
            throws SQLException {
        long invalid = rows(c, "select " + column + " from " + table).stream()
                .filter(row -> !isCanonicalUuid(row[0]))
                .count();
        if (invalid > 0) {
            problems.add(invalid + " value(s) of " + table + "." + column + " are not canonical lowercase UUIDs");
        }
    }

    private static void requireNone(Connection c, String countSql, String what, List<String> problems)
            throws SQLException {
        long count = Long.parseLong(rows(c, countSql).get(0)[0]);
        if (count > 0) {
            problems.add(count + " " + what);
        }
    }

    private static void difference(String what, Set<String> expected, Set<String> actual, List<String> problems) {
        Set<String> missing = new TreeSet<>(expected);
        missing.removeAll(actual);
        Set<String> unexpected = new TreeSet<>(actual);
        unexpected.removeAll(expected);
        if (!missing.isEmpty()) {
            problems.add("missing " + what + " " + missing);
        }
        if (!unexpected.isEmpty()) {
            problems.add("unexpected " + what + " " + unexpected);
        }
    }

    private static List<String[]> rows(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            List<String[]> rows = new ArrayList<>();
            int columns = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                String[] row = new String[columns];
                for (int i = 0; i < columns; i++) {
                    row[i] = rs.getString(i + 1);
                }
                rows.add(row);
            }
            return rows;
        }
    }
}
