package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Etape;
import tn.esprit.campride.carpooling.entity.EvenementTraite;
import tn.esprit.campride.carpooling.entity.OutboxEvent;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.ForeignKey;
import org.hibernate.mapping.Index;
import org.hibernate.mapping.Table;
import org.hibernate.mapping.UniqueKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Audit only: compares the schema produced by the real init.sql with what the JPA entities expect (Hibernate's own
 * mapping metadata on the real MySQL dialect). Hibernate is never asked to change the schema. The findings are
 * written to target/mysql-schema-audit.txt and printed; the test fails only if the audit itself cannot run.
 */
class MySqlSchemaAuditIT extends AbstractMySqlIT {

    @Autowired JdbcTemplate jdbc;

    private final List<String> report = new ArrayList<>();
    private int discrepancies;

    private void finding(String area, String expected, String actual) {
        discrepancies++;
        report.add(String.format("DISCREPANCY | %s | expected: %s | actual: %s", area, expected, actual));
    }

    private void info(String area, String value) {
        report.add(String.format("INFO        | %s | %s", area, value));
    }

    /** Spelling-insensitive: int/integer, spaces, and enum value order (Hibernate maps enums by name). */
    private static String norm(String type) {
        if (type == null) {
            return "";
        }
        String t = type.toLowerCase().replace(" ", "");
        if (t.equals("integer")) {
            return "int";
        }
        if (t.startsWith("enum(")) {
            String[] values = t.substring(5, t.length() - 1).split(",");
            java.util.Arrays.sort(values);
            return "enum(" + String.join(",", values) + ")";
        }
        return t;
    }

    @Test
    void auditInitSqlSchemaAgainstJpaMappings() throws IOException {
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.url", carpoolingUrl())
                .applySetting("hibernate.connection.username", MYSQL.getUsername())
                .applySetting("hibernate.connection.password", MYSQL.getPassword())
                .applySetting("hibernate.connection.driver_class", "com.mysql.cj.jdbc.Driver")
                .applySetting("hibernate.physical_naming_strategy",
                        "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy")
                .applySetting("hibernate.implicit_naming_strategy",
                        "org.springframework.boot.orm.jpa.hibernate.SpringImplicitNamingStrategy")
                .build(); // no hbm2ddl setting: mapping metadata only
        try {
            Metadata metadata = new MetadataSources(registry)
                    .addAnnotatedClass(Vehicule.class).addAnnotatedClass(Trajet.class).addAnnotatedClass(Etape.class)
                    .addAnnotatedClass(BlocagePlaces.class).addAnnotatedClass(OutboxEvent.class)
                    .addAnnotatedClass(EvenementTraite.class).buildMetadata();
            Collection<Table> expectedTables = metadata.collectTableMappings();
            assertThat(expectedTables).hasSize(6);
            for (Table table : expectedTables) {
                auditTable(metadata, table);
            }
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
        auditEnvironment();
        auditMonetaryColumns();

        Path out = Path.of("target", "mysql-schema-audit.txt");
        Files.createDirectories(out.getParent());
        report.add(0, "Schema audit of init.sql (carpooling_db) vs JPA mappings: " + discrepancies + " discrepancies");
        Files.write(out, report);
        report.forEach(System.out::println);
        assertThat(report).isNotEmpty();
    }

    private void auditTable(Metadata metadata, Table table) {
        String name = table.getName();
        Integer exists = jdbc.queryForObject("select count(*) from information_schema.tables "
                + "where table_schema = 'carpooling_db' and table_name = ?", Integer.class, name);
        if (exists == null || exists == 0) {
            finding("table " + name, "present", "MISSING");
            return;
        }
        Map<String, Map<String, Object>> actual = new TreeMap<>();
        jdbc.queryForList("select column_name, column_type, is_nullable, datetime_precision from "
                + "information_schema.columns where table_schema = 'carpooling_db' and table_name = ?", name)
                .forEach(r -> actual.put(String.valueOf(r.get("COLUMN_NAME")).toLowerCase(), r));
        Set<String> expectedColumns = new LinkedHashSet<>();
        for (Column column : table.getColumns()) {
            String col = column.getName().toLowerCase();
            expectedColumns.add(col);
            String expectedType = column.getSqlType(metadata);
            Map<String, Object> row = actual.get(col);
            if (row == null) {
                finding(name + "." + col, expectedType + (column.isNullable() ? "" : " not null"), "COLUMN MISSING");
                continue;
            }
            if (!norm(expectedType).equals(norm(String.valueOf(row.get("COLUMN_TYPE"))))) {
                finding(name + "." + col + " type", expectedType, String.valueOf(row.get("COLUMN_TYPE")));
            }
            boolean actualNullable = "YES".equals(row.get("IS_NULLABLE"));
            if (column.isNullable() != actualNullable) {
                finding(name + "." + col + " nullability", column.isNullable() ? "NULL" : "NOT NULL",
                        actualNullable ? "NULL" : "NOT NULL");
            }
        }
        actual.keySet().stream().filter(c -> !expectedColumns.contains(c))
                .forEach(c -> info(name + "." + c, "present in init.sql, not mapped by the entity"));

        Map<String, List<String>> uniques = indexesOf(name, true);
        Map<String, List<String>> allIndexes = indexesOf(name, false);
        for (UniqueKey uk : table.getUniqueKeys().values()) {
            List<String> cols = uk.getColumns().stream().map(c -> c.getName().toLowerCase()).toList();
            if (uniques.values().stream().noneMatch(cols::equals)) {
                finding(name + " unique " + cols, "UNIQUE(" + String.join(",", cols) + ")", "no such unique index");
            }
        }
        for (Index ix : table.getIndexes().values()) {
            List<String> cols = ix.getColumns().stream().map(c -> c.getName().toLowerCase()).toList();
            if (allIndexes.values().stream().noneMatch(cols::equals)) {
                finding(name + " index " + ix.getName(), "INDEX(" + String.join(",", cols) + ")", "no such index");
            }
        }
        Map<String, String> actualFks = new TreeMap<>();
        jdbc.queryForList("select column_name, referenced_table_name from information_schema.key_column_usage "
                + "where table_schema = 'carpooling_db' and table_name = ? and referenced_table_name is not null", name)
                .forEach(r -> actualFks.put(String.valueOf(r.get("COLUMN_NAME")).toLowerCase(),
                        String.valueOf(r.get("REFERENCED_TABLE_NAME"))));
        for (ForeignKey fk : table.getForeignKeys().values()) {
            String col = fk.getColumns().get(0).getName().toLowerCase();
            String ref = fk.getReferencedTable().getName();
            if (!ref.equalsIgnoreCase(actualFks.get(col))) {
                finding(name + "." + col + " foreign key", "-> " + ref, String.valueOf(actualFks.get(col)));
            }
        }
        // secondary indexes that exist (besides PRIMARY) so the report shows what is really there
        info(name + " indexes", allIndexes.toString());
        Map<String, Object> t = jdbc.queryForMap("select engine, table_collation from information_schema.tables "
                + "where table_schema = 'carpooling_db' and table_name = ?", name);
        if (!"InnoDB".equalsIgnoreCase(String.valueOf(t.get("ENGINE")))) {
            finding(name + " engine", "InnoDB", String.valueOf(t.get("ENGINE")));
        }
        info(name + " collation", String.valueOf(t.get("TABLE_COLLATION")));
    }

    /** index name -> ordered columns; PRIMARY excluded. */
    private Map<String, List<String>> indexesOf(String table, boolean uniqueOnly) {
        Map<String, List<String>> result = new TreeMap<>();
        jdbc.queryForList("select index_name, column_name from information_schema.statistics "
                + "where table_schema = 'carpooling_db' and table_name = ? and index_name <> 'PRIMARY' "
                + (uniqueOnly ? "and non_unique = 0 " : "") + "order by index_name, seq_in_index", table)
                .forEach(r -> result.computeIfAbsent(String.valueOf(r.get("INDEX_NAME")), k -> new ArrayList<>())
                        .add(String.valueOf(r.get("COLUMN_NAME")).toLowerCase()));
        return result;
    }

    private void auditEnvironment() {
        info("server version", jdbc.queryForObject("select version()", String.class));
        info("time zones", "global=" + jdbc.queryForObject("select @@global.time_zone", String.class)
                + " session=" + jdbc.queryForObject("select @@session.time_zone", String.class)
                + " system=" + jdbc.queryForObject("select @@system_time_zone", String.class));
        info("database charset/collation", jdbc.queryForMap("select default_character_set_name cs, "
                + "default_collation_name co from information_schema.schemata where schema_name = 'carpooling_db'")
                .toString());
        info("datetime precision (fsp) in init.sql", jdbc.queryForList("select concat(table_name,'.',column_name,'=',"
                + "datetime_precision) v from information_schema.columns where table_schema = 'carpooling_db' "
                + "and data_type = 'datetime'", String.class).toString());
    }

    private void auditMonetaryColumns() {
        List<String> money = jdbc.queryForList("select concat(table_schema,'.',table_name,'.',column_name,' ',"
                + "column_type) from information_schema.columns where table_schema in "
                + "('carpooling_db','booking_db','payment_db') and data_type = 'decimal' "
                + "order by table_schema, table_name", String.class);
        info("monetary columns across services", money.stream().collect(Collectors.joining("; ")));
    }
}
