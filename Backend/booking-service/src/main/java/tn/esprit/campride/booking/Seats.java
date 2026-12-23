package tn.esprit.campride.booking;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name="carpooling-service", configuration=Seats.Auth.class)
interface Seats {
    record Request(UUID reservationId, int nombrePlaces) {}
    record Hold(UUID blocageId, LocalDateTime expireAt, BigDecimal prixTotal) {}

    @PostMapping("/api/trajets/{id}/blocages")
    Hold block(@PathVariable("id") UUID id, @RequestBody Request request);

    class Auth {
        @org.springframework.context.annotation.Bean
        feign.RequestInterceptor token(org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager manager) {
            return request -> {
                var grant = org.springframework.security.oauth2.client.OAuth2AuthorizeRequest
                        .withClientRegistrationId("seats").principal("booking-service").build();
                var client = manager.authorize(grant);
                if (client == null) throw new IllegalStateException("Seat authorization unavailable");
                request.header("Authorization", "Bearer " + client.getAccessToken().getTokenValue());
            };
        }
    }
}
