package tn.esprit.campride.carpooling.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The single scheduling switch. Each scheduler enables itself with its own property (hold expiration:
 * carpooling.blocages.expiration.enabled, outbox: carpooling.outbox.publisher.enabled); both are off in tests.
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
