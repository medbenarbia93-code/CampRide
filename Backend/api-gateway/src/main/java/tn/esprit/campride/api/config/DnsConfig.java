package tn.esprit.campride.api.config;

import java.time.Duration;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Docker answers name lookups with a 10-minute lifetime, which Netty honours: a service recreated on another address
 * would be unreachable for that long. A few seconds are enough here.
 */
@Configuration
public class DnsConfig {

    @Bean
    HttpClientCustomizer adressesDeCourteDuree() {
        return client -> client.resolver(spec -> spec.cacheMaxTimeToLive(Duration.ofSeconds(5))
                .cacheNegativeTimeToLive(Duration.ofSeconds(1)));
    }
}
