package tn.esprit.campride.communication;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** Contexte Spring complet avec H2 ; sans Eureka, Config Server ni RabbitMQ. */
@SpringBootTest(properties = {
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false"
})
@ActiveProfiles("test")
public abstract class AbstractSpringTest {
}
