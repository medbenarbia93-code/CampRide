package tn.esprit.campride.carpooling.client;

import tn.esprit.campride.carpooling.dto.UserResponseDTO;
import java.util.UUID;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Provisional contract: {id} is the Keycloak subject UUID. No credentials are forwarded until the
 * User Service authentication contract is confirmed. Resolved through Eureka by service name.
 */
@FeignClient(name = "user-service")
public interface UserServiceClient {

    @GetMapping("/api/utilisateurs/{id}")
    UserResponseDTO getUtilisateur(@PathVariable("id") UUID id);
}
