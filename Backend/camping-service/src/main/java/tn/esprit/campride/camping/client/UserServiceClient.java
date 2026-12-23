package tn.esprit.campride.camping.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.UUID;

@FeignClient(name = "user-service", configuration = UserServiceAuthentification.class)
public interface UserServiceClient {

    @GetMapping("/api/utilisateurs/{sub}")
    ProfilVerification consulter(@PathVariable("sub") UUID sub);
}
