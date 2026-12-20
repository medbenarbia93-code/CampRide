package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tn.esprit.campride.user.UserServiceApplication;

/**
 * One disposable mysql:8.4 container (same image as docker-compose.yml), initialised by the image's own entrypoint
 * with the repository's infra/mysql/init.sql, on a dynamically mapped port. Each test works in its own database, and
 * nothing here can reach an existing one. If Docker is missing the tests fail loudly; they are never skipped.
 */
public final class MySqlSupport {

    private static final Path INIT_SQL = Path.of("").toAbsolutePath().resolve("../../infra/mysql/init.sql")
            .normalize();
    private static final AtomicInteger DATABASES = new AtomicInteger();

    public static final MySQLContainer<?> MYSQL;

    static {
        if (!Files.isRegularFile(INIT_SQL)) {
            throw new IllegalStateException("infra/mysql/init.sql not found at " + INIT_SQL);
        }
        // credentials as in docker-compose.yml; init.sql grants this user the right to create the test databases
        MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
                .withUsername("campride").withPassword("campride")
                .withCopyFileToContainer(MountableFile.forHostPath(INIT_SQL), "/docker-entrypoint-initdb.d/init.sql");
        MYSQL.start(); // stopped by Testcontainers' reaper when the JVM exits
    }

    private MySqlSupport() {
    }

    public static String url(String database) {
        return "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/" + database
                + "?serverTimezone=UTC";
    }

    static DriverManagerDataSource dataSource(String database) {
        return new DriverManagerDataSource(url(database), MYSQL.getUsername(), MYSQL.getPassword());
    }

    public static JdbcTemplate jdbc(String database) {
        return new JdbcTemplate(dataSource(database));
    }

    /** An empty database with the server's default collation, as createDatabaseIfNotExist would create it. */
    public static String emptyDatabase() {
        String name = "it_" + DATABASES.incrementAndGet();
        jdbc("user_db").execute("CREATE DATABASE " + name);
        return name;
    }

    /** An empty database of exactly this name, replacing any: only ever in this disposable container. */
    public static String recreate(String name) {
        JdbcTemplate server = jdbc("user_db");
        server.execute("DROP DATABASE IF EXISTS `" + name + "`");
        server.execute("CREATE DATABASE `" + name + "`");
        return name;
    }

    /** A database holding exactly what the user_db section of the shared init.sql creates. */
    static String legacyDatabase() {
        String name = "it_" + DATABASES.incrementAndGet();
        jdbc("user_db").execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        execute(name, userSectionOfInitSql());
        return name;
    }

    private static String userSectionOfInitSql() {
        try {
            String script = Files.readString(INIT_SQL);
            int start = script.indexOf("USE user_db;");
            int end = script.indexOf("-- =====", start);
            if (start < 0 || end < 0) {
                throw new IllegalStateException("user_db section not found in " + INIT_SQL);
            }
            return script.substring(start + "USE user_db;".length(), end);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void execute(String database, String script) {
        try (Connection c = dataSource(database).getConnection()) {
            ScriptUtils.executeSqlScript(c, new ByteArrayResource(script.getBytes(StandardCharsets.UTF_8)));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** DDL, triggers and every row of every table (the Flyway history included): equal means untouched. */
    public static String snapshot(String database) {
        JdbcTemplate jdbc = jdbc(database);
        StringBuilder out = new StringBuilder();
        List<String> tables = jdbc.queryForList("select table_name from information_schema.tables "
                + "where table_schema = database() order by table_name", String.class);
        for (String table : tables) {
            out.append(jdbc.queryForList("SHOW CREATE TABLE " + table)).append('\n');
            List<String> rows = new ArrayList<>(jdbc.query("select * from " + table, (rs, i) -> {
                StringBuilder row = new StringBuilder();
                for (int c = 1; c <= rs.getMetaData().getColumnCount(); c++) {
                    row.append(rs.getString(c)).append('|');
                }
                return row.toString();
            }));
            rows.sort(null);
            out.append(rows).append('\n');
        }
        out.append(jdbc.queryForList("select trigger_name from information_schema.triggers "
                + "where event_object_schema = database()", String.class));
        return out.toString();
    }

    /** "version type success" of each history row, in order. */
    public static List<String> history(String database) {
        return jdbc(database).query("select version, type, success from flyway_schema_history "
                + "order by installed_rank",
                (rs, i) -> rs.getString(1) + " " + rs.getString(2) + " " + rs.getBoolean(3));
    }

    /** Flyway configured like application.yml, for the tests that drive the migration strategy directly. */
    public static Flyway flyway(String database) {
        return Flyway.configure()
                .dataSource(url(database), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .baselineVersion("1")
                .cleanDisabled(true)
                .load();
    }

    /**
     * Starts the real application with the PRODUCTION application.yml (loaded by file location, because the test one
     * shadows it on the classpath). Only the datasource and the external services are overridden, as command-line
     * arguments (highest precedence); Flyway, ddl-auto and the migration strategy are never touched.
     */
    public static ConfigurableApplicationContext start(String database, String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--spring.config.location=" + productionConfigLocation(),
                "--spring.datasource.url=" + url(database),
                "--spring.datasource.username=" + MYSQL.getUsername(),
                "--spring.datasource.password=" + MYSQL.getPassword(),
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--spring.cloud.config.enabled=false",
                "--spring.cloud.config.import-check.enabled=false",
                "--eureka.client.enabled=false"));
        args.addAll(List.of(extra));
        // repeating an argument would join both values, so the default is added only when the test gives none
        if (args.stream().noneMatch(a -> a.startsWith("--spring.datasource.hikari.maximum-pool-size="))) {
            args.add("--spring.datasource.hikari.maximum-pool-size=3");
        }
        return new SpringApplicationBuilder(UserServiceApplication.class).run(args.toArray(new String[0]));
    }

    /**
     * Returns once MySQL itself reports {@code expected} transactions of {@code database} blocked on the marker row.
     * MySQL does not signal it, so it is polled; a test's outcome never depends on how long that takes.
     */
    static void awaitMarkerWaiters(String database, int expected, List<? extends Future<?>> pending)
            throws InterruptedException {
        JdbcTemplate jdbc = jdbc(database);
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        while (jdbc.queryForObject("select count(*) from information_schema.innodb_trx t "
                + "join information_schema.processlist p on p.id = t.trx_mysql_thread_id "
                + "where t.trx_state = 'LOCK WAIT' and p.db = ? "
                + "and t.trx_query like '%initialisation_admin%for update'", Long.class, database) < expected) {
            pending.forEach(task -> assertThat(task.isDone()).as("must wait for the marker lock").isFalse());
            assertThat(System.nanoTime()).as("lock waiters not seen in time").isLessThan(limit);
            TimeUnit.MILLISECONDS.sleep(150); // innodb_trx is only refreshed when left alone for 100 ms
        }
    }

    private static String productionConfigLocation() {
        try {
            Enumeration<URL> all = MySqlSupport.class.getClassLoader().getResources("application.yml");
            while (all.hasMoreElements()) {
                URL url = all.nextElement();
                if (url.getPath().contains("/classes/") && !url.getPath().contains("/test-classes/")) {
                    return url.toExternalForm();
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("production application.yml not found on the classpath");
    }
}
