package tn.esprit.campride.equipment.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.UUID;

@FeignClient(name = "camping-service", configuration = CampingAuthentification.class)
public interface CampingClient {

    @GetMapping("/internal/sorties/{outingId}/membres/{userId}")
    Membre membre(@PathVariable("outingId") UUID outingId, @PathVariable("userId") UUID userId);
}
