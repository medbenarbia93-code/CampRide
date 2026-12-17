package tn.esprit.campride.carpooling.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Disabled in tests with carpooling.blocages.expiration.enabled=false. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "carpooling.blocages.expiration", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class SchedulingConfig {
}
