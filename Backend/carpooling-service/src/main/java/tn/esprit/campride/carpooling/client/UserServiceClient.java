package tn.esprit.campride.carpooling.client;

import tn.esprit.campride.carpooling.dto.UserResponseDTO;
import java.util.UUID;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Provisional contract: {id} is the Keycloak subject UUID of the driver. Calls are authenticated as this service (see
 * {@link UserServiceAuthentication}), never with the driver's token. Resolved through Eureka by service name.
 */
@FeignClient(name = "user-service", configuration = UserServiceAuthentication.class)
public interface UserServiceClient {

    @GetMapping("/api/utilisateurs/{id}")
    UserResponseDTO getUtilisateur(@PathVariable("id") UUID id);
}
