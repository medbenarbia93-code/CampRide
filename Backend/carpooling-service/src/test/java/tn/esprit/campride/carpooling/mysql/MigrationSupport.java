package tn.esprit.campride.carpooling.mysql;

import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Etape;
import tn.esprit.campride.carpooling.entity.EvenementTraite;
import tn.esprit.campride.carpooling.entity.OutboxEvent;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.migration.MigrationPreflightCallback;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.hibernate.SessionFactory;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.ForeignKey;
import org.hibernate.mapping.Index;
import org.hibernate.mapping.Table;
import org.hibernate.mapping.UniqueKey;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Helpers of the migration ITs. Every scenario gets its own throw-away database inside the disposable Testcontainers
 * MySQL, so scenarios never see each other and the shared carpooling_db (init.sql, pre-migration audit) is untouched.
 */
final class MigrationSupport {

    private MigrationSupport() {
    }

    /** A new empty database with the same charset/collation as the shared init.sql databases. */
    static String newDatabase() {
        String name = "mig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        new JdbcTemplate(dataSource(null)).execute(
                "create database " + name + " character set utf8mb4 collate utf8mb4_unicode_ci");
        return name;
    }

    static void drop(String database) {
        new JdbcTemplate(dataSource(null)).execute("drop database if exists " + database);
    }

    static String url(String database) {
        return "jdbc:mysql://" + AbstractMySqlIT.MYSQL.getHost() + ":" + AbstractMySqlIT.MYSQL.getMappedPort(3306)
                + "/" + (database == null ? "" : database) + "?serverTimezone=UTC";
    }

    static DataSource dataSource(String database) {
        return new DriverManagerDataSource(url(database), AbstractMySqlIT.MYSQL.getUsername(),
                AbstractMySqlIT.MYSQL.getPassword());
    }

    static Flyway flyway(String database) {
        return flyway(database, null);
    }

    static Flyway flyway(String database, String target) {
        var config = Flyway.configure().dataSource(dataSource(database)).locations("classpath:db/migration")
                .callbacks(new MigrationPreflightCallback());
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    /** The carpooling_db section of the repository's real init.sql, minus its CREATE DATABASE / USE statements. */
    static String legacyScript() {
        try {
            String all = Files.readString(AbstractMySqlIT.INIT_SQL, StandardCharsets.UTF_8);
            int start = all.indexOf("USE carpooling_db;") + "USE carpooling_db;".length();
            int end = all.indexOf("-- 3. BOOKING SERVICE DATABASE");
            if (start < "USE carpooling_db;".length() || end < start) {
                throw new IllegalStateException("carpooling section not found in init.sql");
            }
            return all.substring(start, end);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void runScript(String database, String script) {
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                new ByteArrayResource(script.getBytes(StandardCharsets.UTF_8)));
        populator.execute(dataSource(database));
    }

    static JdbcTemplate jdbc(String database) {
        return new JdbcTemplate(dataSource(database));
    }

    /** Whole exception chain as one text (Flyway wraps callback and SQL failures). */
    static String chain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    /** Everything structural about the schema, so two schemas (or one schema twice) can be compared. */
    static List<String> signature(String database) {
        JdbcTemplate jdbc = jdbc(database);
        List<String> sig = new ArrayList<>();
        String schema = "table_schema = '" + database + "' and table_name <> 'flyway_schema_history'";
        jdbc.queryForList("select concat('table ', table_name, ' ', engine, ' ', table_collation) from "
                + "information_schema.tables where " + schema, String.class).forEach(sig::add);
        jdbc.queryForList("select concat('column ', table_name, '.', column_name, ' ', column_type, ' ', is_nullable, "
                + "' default=', ifnull(column_default, 'NULL'), ' ', ifnull(collation_name, '-')) from "
                + "information_schema.columns where " + schema, String.class).forEach(sig::add);
        jdbc.queryForList("select concat('index ', table_name, '.', index_name, ' unique=', 1 - non_unique, ' #', "
                + "seq_in_index, ' ', column_name) from information_schema.statistics where " + schema,
                String.class).forEach(sig::add);
        jdbc.queryForList("select concat('fk ', k.table_name, '.', k.constraint_name, ' ', k.column_name, ' -> ', "
                + "k.referenced_table_name, ' ', r.delete_rule) from information_schema.key_column_usage k join "
                + "information_schema.referential_constraints r on r.constraint_schema = k.constraint_schema and "
                + "r.constraint_name = k.constraint_name and r.table_name = k.table_name where k.table_schema = '"
                + database + "' and k.referenced_table_name is not null", String.class).forEach(sig::add);
        sig.sort(null);
        return sig;
    }

    /** Hibernate's own validation of the entity mappings against the real tables (never modifies anything). */
    static void validateWithHibernate(String database) {
        StandardServiceRegistry registry = registry(database).applySetting("hibernate.hbm2ddl.auto", "validate")
                .build();
        try {
            SessionFactory sf = metadata(registry).buildSessionFactory();
            sf.close();
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    private static StandardServiceRegistryBuilder registry(String database) {
        return new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.url", url(database))
                .applySetting("hibernate.connection.username", AbstractMySqlIT.MYSQL.getUsername())
                .applySetting("hibernate.connection.password", AbstractMySqlIT.MYSQL.getPassword())
                .applySetting("hibernate.connection.driver_class", "com.mysql.cj.jdbc.Driver")
                .applySetting("hibernate.physical_naming_strategy",
                        "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy")
                .applySetting("hibernate.implicit_naming_strategy",
                        "org.springframework.boot.orm.jpa.hibernate.SpringImplicitNamingStrategy");
    }

    private static org.hibernate.boot.spi.MetadataImplementor metadata(StandardServiceRegistry registry) {
        return (org.hibernate.boot.spi.MetadataImplementor) new MetadataSources(registry)
                .addAnnotatedClass(Vehicule.class).addAnnotatedClass(Trajet.class).addAnnotatedClass(Etape.class)
                .addAnnotatedClass(BlocagePlaces.class).addAnnotatedClass(OutboxEvent.class)
                .addAnnotatedClass(EvenementTraite.class).buildMetadata();
    }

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

    /** Same comparison as MySqlSchemaAuditIT (JPA mappings vs. real tables), for any database. */
    static List<String> discrepancies(String database) {
        List<String> found = new ArrayList<>();
        StandardServiceRegistry registry = registry(database).build();
        try {
            Metadata metadata = metadata(registry);
            JdbcTemplate jdbc = jdbc(database);
            for (Table table : metadata.collectTableMappings()) {
                audit(jdbc, database, metadata, table, found);
            }
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
        return found;
    }

    private static void audit(JdbcTemplate jdbc, String schema, Metadata metadata, Table table, List<String> found) {
        String name = table.getName();
        Integer exists = jdbc.queryForObject("select count(*) from information_schema.tables where table_schema = ? "
                + "and table_name = ?", Integer.class, schema, name);
        if (exists == null || exists == 0) {
            found.add("table " + name + " MISSING");
            return;
        }
        Map<String, Map<String, Object>> actual = new TreeMap<>();
        jdbc.queryForList("select column_name, column_type, is_nullable from information_schema.columns "
                + "where table_schema = ? and table_name = ?", schema, name)
                .forEach(r -> actual.put(String.valueOf(r.get("COLUMN_NAME")).toLowerCase(), r));
        for (Column column : table.getColumns()) {
            String col = column.getName().toLowerCase();
            Map<String, Object> row = actual.get(col);
            if (row == null) {
                found.add(name + "." + col + " COLUMN MISSING");
                continue;
            }
            if (!norm(column.getSqlType(metadata)).equals(norm(String.valueOf(row.get("COLUMN_TYPE"))))) {
                found.add(name + "." + col + " type expected " + column.getSqlType(metadata) + " actual "
                        + row.get("COLUMN_TYPE"));
            }
            if (column.isNullable() != "YES".equals(row.get("IS_NULLABLE"))) {
                found.add(name + "." + col + " nullability");
            }
        }
        Map<String, List<String>> uniques = indexes(jdbc, schema, name, true);
        Map<String, List<String>> all = indexes(jdbc, schema, name, false);
        for (UniqueKey uk : table.getUniqueKeys().values()) {
            List<String> cols = uk.getColumns().stream().map(c -> c.getName().toLowerCase()).toList();
            if (uniques.values().stream().noneMatch(cols::equals)) {
                found.add(name + " unique " + cols + " missing");
            }
        }
        for (Index ix : table.getIndexes().values()) {
            List<String> cols = ix.getColumns().stream().map(c -> c.getName().toLowerCase()).toList();
            if (all.values().stream().noneMatch(cols::equals)) {
                found.add(name + " index " + ix.getName() + " missing");
            }
        }
        Map<String, String> fks = new TreeMap<>();
        jdbc.queryForList("select column_name, referenced_table_name from information_schema.key_column_usage "
                + "where table_schema = ? and table_name = ? and referenced_table_name is not null", schema, name)
                .forEach(r -> fks.put(String.valueOf(r.get("COLUMN_NAME")).toLowerCase(),
                        String.valueOf(r.get("REFERENCED_TABLE_NAME"))));
        for (ForeignKey fk : table.getForeignKeys().values()) {
            String col = fk.getColumns().get(0).getName().toLowerCase();
            if (!fk.getReferencedTable().getName().equalsIgnoreCase(fks.get(col))) {
                found.add(name + "." + col + " foreign key");
            }
        }
        String engine = jdbc.queryForObject("select engine from information_schema.tables where table_schema = ? "
                + "and table_name = ?", String.class, schema, name);
        if (!"InnoDB".equalsIgnoreCase(engine)) {
            found.add(name + " engine " + engine);
        }
    }

    private static Map<String, List<String>> indexes(JdbcTemplate jdbc, String schema, String table, boolean unique) {
        Map<String, List<String>> result = new TreeMap<>();
        jdbc.queryForList("select index_name, column_name from information_schema.statistics where table_schema = ? "
                + "and table_name = ? and index_name <> 'PRIMARY' " + (unique ? "and non_unique = 0 " : "")
                + "order by index_name, seq_in_index", schema, table)
                .forEach(r -> result.computeIfAbsent(String.valueOf(r.get("INDEX_NAME")), k -> new ArrayList<>())
                        .add(String.valueOf(r.get("COLUMN_NAME")).toLowerCase()));
        return result;
    }
}
