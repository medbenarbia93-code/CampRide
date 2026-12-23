package tn.esprit.campride.equipment.mysql;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import tn.esprit.campride.equipment.repository.BesoinRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the service on a disposable MySQL filled by the shared infra/mysql/init.sql, as docker-compose.yml does:
 * the baseline adopts it and Hibernate validates the mappings.
 */
@Testcontainers
@SpringBootTest(properties = {"spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=0"})
class MySqlSchemaIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withUsername("campride")
            .withPassword("campride")
            .withCopyFileToContainer(MountableFile.forHostPath("../../infra/mysql/init.sql"),
                    "/docker-entrypoint-initdb.d/00-init.sql");

    @DynamicPropertySource
    static void base(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl().replace("/test", "/equipment_db"));
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired BesoinRepository besoins;

    @Test
    void leSchemaPartageEstAccepte() {
        assertThat(besoins.count()).isZero();
    }
}
