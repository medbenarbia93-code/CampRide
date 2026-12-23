package tn.esprit.campride.communication.mysql;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import tn.esprit.campride.communication.service.ConversationService;
import tn.esprit.campride.communication.service.MessageService;
import tn.esprit.campride.communication.service.NotificationService;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the service on a disposable MySQL filled by the shared infra/mysql/init.sql: the baseline adopts it, V2
 * alters it, Hibernate validates the mappings, then one row of each kind is written and read back.
 */
@Testcontainers
@SpringBootTest(properties = {"spring.flyway.baseline-on-migrate=true", "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false", "spring.rabbitmq.listener.simple.auto-startup=false"})
class MySqlSchemaIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withUsername("campride")
            .withPassword("campride")
            .withCopyFileToContainer(MountableFile.forHostPath("../../infra/mysql/init.sql"),
                    "/docker-entrypoint-initdb.d/00-init.sql");

    @DynamicPropertySource
    static void base(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> MYSQL.getJdbcUrl().replace("/test", "/communication_db"));
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired ConversationService conversations;
    @Autowired MessageService messages;
    @Autowired NotificationService notifications;

    @Test
    void leSchemaPartageAccepteLesEcritures() {
        UUID user = UUID.randomUUID();
        var conversation = conversations.ensureForOuting(UUID.randomUUID(), "Sortie");
        conversations.addMember(conversation.getId(), user);
        messages.post(conversation.getId(), user, "Bonjour");
        notifications.notifyUsers(List.of(user), "PaymentSucceeded", "Paiement", "ok", null, UUID.randomUUID());

        assertThat(messages.list(conversation.getId(), user, 0, 10).total()).isEqualTo(1);
        assertThat(notifications.list(user, true, 0, 10).total()).isEqualTo(1);
    }
}
