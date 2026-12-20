package tn.esprit.campride.carpooling;

import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tn.esprit.campride.carpooling.client.UserServiceClient;
import tn.esprit.campride.carpooling.dto.UserResponseDTO;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * No request may keep a pooled connection while waiting on User Service. {@code spring.jpa.open-in-view} is read from
 * the production application.yml, so restoring the default there fails here. Real web layer, services and database;
 * only User Service is replaced.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:connection_release;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.connection-timeout=1000"})
@AutoConfigureMockMvc
class DatabaseConnectionReleaseTest {

    @MockBean JwtDecoder jwtDecoder;
    @MockBean UserServiceClient userService;
    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;

    private final UUID driver = UUID.randomUUID();

    @DynamicPropertySource
    static void productionSetting(DynamicPropertyRegistry registry) {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource("src/main/resources/application.yml"));
        Object value = yaml.getObject().get("spring.jpa.open-in-view"); // absent: Spring Boot's default, true
        registry.add("spring.jpa.open-in-view", () -> String.valueOf(value == null ? Boolean.TRUE : value));
    }

    private static UserResponseDTO eligible(UUID id) {
        UserResponseDTO user = new UserResponseDTO();
        user.setKeycloakSubject(id.toString());
        user.setStatut("ACTIF");
        user.setRoles(List.of("CONDUCTEUR"));
        return user;
    }

    private RequestPostProcessor asDriver() {
        return jwt().jwt(token -> token.subject(driver.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_CONDUCTEUR"));
    }

    private static RequestPostProcessor asBooking() {
        return jwt().jwt(token -> token.claim("azp", "booking-service"))
                .authorities(new SimpleGrantedAuthority("SCOPE_carpooling.blocages.write"));
    }

    /** Performs the request, checks its status and returns the body. */
    private String call(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
        var response = mvc.perform(request.contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(expectedStatus);
        return response.getContentAsString();
    }

    private String vehicle() throws Exception {
        return JsonPath.read(call(post("/api/vehicules").with(asDriver()).content("""
                {"marque":"Marque","modele":"Modele","plaque":"%s","places":4}""".formatted(UUID.randomUUID())), 201),
                "$.id");
    }

    private MockHttpServletRequestBuilder publication(String vehicle) {
        LocalDateTime departure = LocalDateTime.now().plusDays(2).truncatedTo(ChronoUnit.SECONDS);
        return post("/api/trajets").with(asDriver()).content("""
                {"vehiculeId":"%s","depart":"Tunis","destination":"Tabarka","dateDepart":"%s","prixParPlace":10,
                 "placesTotales":3,"etapes":[{"ordre":1,"ville":"Beja","heurePassage":"%s"}]}"""
                .formatted(vehicle, departure, departure.plusHours(1)));
    }

    @Test
    void publicationsWaitingOnUserService_holdNoConnection_andSearchStaysAvailable() throws Exception {
        String vehicle = vehicle();
        CountDownLatch bothWaiting = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        when(userService.getUtilisateur(any())).thenAnswer(invocation -> {
            bothWaiting.countDown();
            release.await(10, TimeUnit.SECONDS);
            return eligible(invocation.getArgument(0));
        });
        Callable<Integer> publish = () -> mvc.perform(publication(vehicle).contentType(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getStatus();
        ExecutorService requests = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> publications = List.of(requests.submit(publish), requests.submit(publish));
            assertThat(bothWaiting.await(10, TimeUnit.SECONDS)).as("both publications reached User Service").isTrue();

            int held = ((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections();
            int search = mvc.perform(get("/api/trajets")).andReturn().getResponse().getStatus();

            assertSoftly(softly -> {
                softly.assertThat(held).as("connections held by the waiting publications").isZero();
                softly.assertThat(search).as("public search, pool of 2").isEqualTo(200);
            });
            release.countDown();
            for (Future<Integer> publication : publications) {
                assertThat(publication.get(10, TimeUnit.SECONDS)).isEqualTo(201);
            }
        } finally {
            release.countDown();
            requests.shutdownNow();
        }
    }

    /** Every endpoint, with lazy associations and no session left open by the web layer. */
    @Test
    void everyEndpoint_answersWithoutASessionOutsideItsTransaction() throws Exception {
        when(userService.getUtilisateur(any())).thenAnswer(invocation -> eligible(invocation.getArgument(0)));
        String vehicle = vehicle();
        String otherVehicle = vehicle();
        List<String> plates = JsonPath.read(
                call(get("/api/utilisateurs/{id}/vehicules", driver).with(asDriver()), 200), "$[*].plaque");
        assertThat(plates).hasSize(2);

        String published = call(publication(vehicle), 201);
        String trip = JsonPath.read(published, "$.id");
        assertThat(JsonPath.<String>read(published, "$.etapes[0].ville")).isEqualTo("Beja");

        List<String> brands = JsonPath.read(call(get("/api/trajets").param("depart", "Tunis"), 200),
                "$[*].vehiculeMarque");
        assertThat(brands).contains("Marque");
        String detail = call(get("/api/trajets/{id}", trip), 200);
        assertThat(JsonPath.<String>read(detail, "$.vehiculeModele")).isEqualTo("Modele");
        assertThat(JsonPath.<String>read(detail, "$.etapes[0].ville")).isEqualTo("Beja");

        // once without and once with a change of vehicle: the current one is a lazy reference
        call(patch("/api/trajets/{id}", trip).with(asDriver()).content("{\"placesTotales\":4}"), 200);
        String moved = call(patch("/api/trajets/{id}", trip).with(asDriver())
                .content("{\"vehiculeId\":\"" + otherVehicle + "\"}"), 200);
        assertThat(JsonPath.<String>read(moved, "$.vehiculeId")).isEqualTo(otherVehicle);

        String hold = "{\"reservationId\":\"" + UUID.randomUUID() + "\",\"nombrePlaces\":1}";
        call(post("/api/trajets/{id}/blocages", trip).with(asBooking()).content(hold), 201);
        call(post("/api/trajets/{id}/blocages", trip).with(asBooking()).content(hold), 200); // reads the existing hold

        call(delete("/api/trajets/{id}", trip).with(asDriver()), 204);
    }
}
