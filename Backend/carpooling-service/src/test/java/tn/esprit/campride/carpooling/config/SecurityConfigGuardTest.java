package tn.esprit.campride.carpooling.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** An empty value must stop the service instead of switching a check off. */
class SecurityConfigGuardTest {

    @Test
    void startupNeedsAnAudienceAndABookingClient() {
        assertThatCode(() -> SecurityConfig.requireConfigured(List.of("carpooling-service"), "booking-service"))
                .doesNotThrowAnyException();
        for (List<String> audiences : List.of(List.<String>of(), List.of(""), List.of("carpooling-service", " "))) {
            assertThatThrownBy(() -> SecurityConfig.requireConfigured(audiences, "booking-service"))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("audiences");
        }
        assertThatThrownBy(() -> SecurityConfig.requireConfigured(List.of("carpooling-service"), " "))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("booking-client-id");
    }
}
