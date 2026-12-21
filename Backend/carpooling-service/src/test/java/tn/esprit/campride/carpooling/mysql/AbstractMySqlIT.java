package tn.esprit.campride.carpooling.mysql;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * Base of the opt-in MySQL integration tests (mvn -Pmysql-it verify). A disposable mysql:8.4 container (same image
 * as docker-compose.yml) is initialised by the image's own entrypoint with the repository's infra/mysql/init.sql, on
 * a dynamically mapped port. Only the JPA slice starts: no Eureka, config server, RabbitMQ, Keycloak or Feign.
 * Hibernate never touches the schema (ddl-auto=none) and H2 never replaces the datasource. If Docker is missing
 * the tests fail loudly; they are never skipped.
 */
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.sql.init.mode=never"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
abstract class AbstractMySqlIT {

    static final Path INIT_SQL = Path.of("").toAbsolutePath().resolve("../../infra/mysql/init.sql").normalize();

    static final MySQLContainer<?> MYSQL;

    static {
        if (!Files.isRegularFile(INIT_SQL)) {
            throw new IllegalStateException("infra/mysql/init.sql not found at " + INIT_SQL);
        }
        // credentials as in docker-compose.yml; init.sql creates carpooling_db itself (no MYSQL_DATABASE preset)
        MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
                .withUsername("campride").withPassword("campride")
                .withCopyFileToContainer(MountableFile.forHostPath(INIT_SQL), "/docker-entrypoint-initdb.d/init.sql");
        MYSQL.start(); // stopped by Testcontainers' reaper when the JVM exits
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", AbstractMySqlIT::carpoolingUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    }

    /** Same URL shape as application.yml, minus createDatabaseIfNotExist: carpooling_db must come from init.sql. */
    static String carpoolingUrl() {
        return "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/carpooling_db?serverTimezone=UTC";
    }
}
