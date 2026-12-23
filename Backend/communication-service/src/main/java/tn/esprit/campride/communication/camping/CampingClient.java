package tn.esprit.campride.communication.camping;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.UUID;

@FeignClient(name = "camping-service", configuration = CampingAuthentification.class)
public interface CampingClient {

    @GetMapping("/internal/sorties/{outingId}/organisateur")
    OrganisateurSortie organisateur(@PathVariable("outingId") UUID outingId);
}
