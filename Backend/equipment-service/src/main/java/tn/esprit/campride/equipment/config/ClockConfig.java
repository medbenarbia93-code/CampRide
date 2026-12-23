package tn.esprit.campride.equipment.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class ClockConfig {

    /** Dates are stored and compared in UTC. */
    @Bean
    Clock horloge() {
        return Clock.systemUTC();
    }
}
