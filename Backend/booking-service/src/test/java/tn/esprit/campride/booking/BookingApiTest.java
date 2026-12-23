package tn.esprit.campride.booking;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

@SpringBootTest(properties={
    "spring.cloud.config.enabled=false","eureka.client.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:booking;MODE=MySQL",
    "spring.rabbitmq.listener.simple.auto-startup=false",
    "spring.security.oauth2.client.registration.seats.client-secret=test-only"
})
@AutoConfigureMockMvc
class BookingApiTest {
    @MockBean JwtDecoder decoder;
    @Autowired MockMvc http;

    @Test void requiresOwnMemberToken() throws Exception {
        String sub=UUID.randomUUID().toString();
        String path="/api/utilisateurs/"+sub+"/reservations";
        http.perform(get(path)).andExpect(status().isUnauthorized());
        http.perform(get(path).with(jwt())).andExpect(status().isForbidden());
        var member=jwt().jwt(j -> j.subject(sub).claim("azp","campride-web")
                .claim("realm_access",Map.of("roles",List.of("MEMBRE"))));
        http.perform(get(path).with(member)).andExpect(status().isOk());
        http.perform(get(path.replace(sub,UUID.randomUUID().toString())).with(member))
                .andExpect(status().isForbidden());
    }
}
