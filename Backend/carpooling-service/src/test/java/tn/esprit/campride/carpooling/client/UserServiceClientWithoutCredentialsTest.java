package tn.esprit.campride.carpooling.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tn.esprit.campride.carpooling.exception.ServiceUtilisateurIndisponibleException;
import tn.esprit.campride.carpooling.service.DriverVerificationService;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** No client secret configured: the service starts and serves trips, but sends nothing to User Service. */
@SpringBootTest(properties = {
        "spring.security.oauth2.client.registration.user-service.authorization-grant-type=client_credentials",
        "spring.security.oauth2.client.registration.user-service.client-id=carpooling-user-reader",
        "spring.security.oauth2.client.registration.user-service.client-secret="})
@AutoConfigureMockMvc
class UserServiceClientWithoutCredentialsTest {

    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();
    private static final HttpServer SERVER = start();

    @MockBean JwtDecoder jwtDecoder;
    @Autowired DriverVerificationService verification;
    @Autowired MockMvc mvc;

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                REQUESTS.add(exchange.getRequestURI().getPath());
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String stub = "http://127.0.0.1:" + SERVER.getAddress().getPort();
        registry.add("spring.cloud.discovery.client.simple.instances.user-service[0].uri", () -> stub);
        registry.add("spring.security.oauth2.client.provider.user-service.token-uri", () -> stub + "/token");
    }

    @AfterAll
    static void stop() {
        SERVER.stop(0);
    }

    @Test
    void driverVerificationIsUnavailable_withoutAnyRequest_andSearchStillWorks() throws Exception {
        assertThatThrownBy(() -> verification.verifierConducteurActif(UUID.randomUUID()))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);
        assertThat(REQUESTS).as("neither a token request nor an unauthenticated lookup").isEmpty();
        mvc.perform(get("/api/trajets")).andExpect(status().isOk());
    }
}
