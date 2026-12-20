package tn.esprit.campride.carpooling;

import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tn.esprit.campride.carpooling.client.UserServiceClient;
import tn.esprit.campride.carpooling.client.UserServiceException;
import tn.esprit.campride.carpooling.client.UserServiceRejectionException;
import tn.esprit.campride.carpooling.dto.UserResponseDTO;
import tn.esprit.campride.carpooling.repository.TrajetRepository;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A driver must be eligible to modify a trip, not to cancel it. Real web layer, services and database; only User
 * Service is replaced. A pool of 2 and the production {@code open-in-view} setting: nothing may stay held while the
 * verification is in flight.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:modification_eligibility;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.connection-timeout=1000"})
@AutoConfigureMockMvc
class TrajetModificationEligibilityTest {

    @MockBean JwtDecoder jwtDecoder;
    @MockBean UserServiceClient userService;
    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired TrajetRepository trajets;

    private final UUID driver = UUID.randomUUID();
    private String vehicle;
    private String trip;

    @DynamicPropertySource
    static void productionSetting(DynamicPropertyRegistry registry) {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource("src/main/resources/application.yml"));
        Object value = yaml.getObject().get("spring.jpa.open-in-view");
        registry.add("spring.jpa.open-in-view", () -> String.valueOf(value == null ? Boolean.TRUE : value));
    }

    /** A published 3-seat trip of an eligible driver. */
    @BeforeEach
    void publishedTrip() throws Exception {
        userAnswers(() -> user("ACTIF", List.of("CONDUCTEUR")));
        vehicle = JsonPath.read(call(post("/api/vehicules").with(asDriver()).content("""
                {"marque":"M","modele":"N","plaque":"%s","places":4}""".formatted(UUID.randomUUID())), 201), "$.id");
        LocalDateTime departure = LocalDateTime.now().plusDays(2).truncatedTo(ChronoUnit.SECONDS);
        trip = JsonPath.read(call(post("/api/trajets").with(asDriver()).content("""
                {"vehiculeId":"%s","depart":"Tunis","destination":"Tabarka","dateDepart":"%s","prixParPlace":10,
                 "placesTotales":3}""".formatted(vehicle, departure)), 201), "$.id");
        clearInvocations(userService);
    }

    // ------------------------------------------------------------------ helpers

    private void userAnswers(Supplier<UserResponseDTO> answer) {
        doAnswer(invocation -> answer.get()).when(userService).getUtilisateur(any());
    }

    private UserResponseDTO user(String statut, List<String> roles) {
        UserResponseDTO user = new UserResponseDTO();
        user.setKeycloakSubject(driver.toString());
        user.setStatut(statut);
        user.setRoles(roles);
        return user;
    }

    private void userServiceFails(RuntimeException failure) {
        userAnswers(() -> {
            throw failure;
        });
    }

    private RequestPostProcessor asDriver() {
        return as(driver);
    }

    private static RequestPostProcessor as(UUID subject) {
        return jwt().jwt(token -> token.subject(subject.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_CONDUCTEUR"));
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) {
        try {
            return mvc.perform(request.contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String call(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
        MockHttpServletResponse response = send(request);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
        return response.getContentAsString();
    }

    private MockHttpServletRequestBuilder modification(String json) {
        return patch("/api/trajets/{id}", trip).with(asDriver()).content(json);
    }

    private void blockSeats(int seats) throws Exception {
        call(post("/api/trajets/{id}/blocages", trip)
                .with(jwt().jwt(token -> token.claim("azp", "booking-service"))
                        .authorities(new SimpleGrantedAuthority("SCOPE_carpooling.blocages.write")))
                .content("{\"reservationId\":\"%s\",\"nombrePlaces\":%d}".formatted(UUID.randomUUID(), seats)), 201);
    }

    private List<Object> databaseState() {
        List<Object> state = new ArrayList<>();
        for (String table : List.of("vehicule", "trajet", "etape", "blocage_places", "outbox_event",
                "evenement_traite")) {
            state.add(jdbc.queryForList("select * from " + table + " order by id"));
        }
        return state;
    }

    private Object read(String field) throws Exception {
        return JsonPath.read(call(get("/api/trajets/{id}", trip), 200), "$." + field);
    }

    private void assertModificationRefused(int status, String json) throws Exception {
        List<Object> before = databaseState();
        String body = call(modification(json), status);
        assertThat(JsonPath.<Integer>read(body, "$.status")).isEqualTo(status);
        assertThat(databaseState()).as("database after a refused modification").isEqualTo(before);
    }

    /**
     * Parks the next verification, runs {@code meanwhile} while the PATCH waits, then lets it finish. Checks that the
     * waiting request holds no transaction and no connection; {@code meanwhile} itself needs the trip's row lock.
     */
    private MockHttpServletResponse modifyWhile(String json, Meanwhile meanwhile) throws Exception {
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        AtomicBoolean inTransaction = new AtomicBoolean();
        userAnswers(() -> {
            if (first.getAndSet(false)) {
                inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
                waiting.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return user("ACTIF", List.of("CONDUCTEUR"));
        });
        CompletableFuture<MockHttpServletResponse> modification =
                CompletableFuture.supplyAsync(() -> send(modification(json)));
        try {
            assertThat(waiting.await(10, TimeUnit.SECONDS)).as("verification reached").isTrue();
            assertThat(inTransaction.get()).as("transaction open during verification").isFalse();
            assertThat(((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections())
                    .as("connections held during verification").isZero();
            meanwhile.run();
            assertThat(modification).as("still waiting for User Service").isNotDone();
        } finally {
            release.countDown();
        }
        return modification.get(10, TimeUnit.SECONDS);
    }

    private interface Meanwhile {
        void run() throws Exception;
    }

    // ------------------------------------------------------------------ eligibility

    @Test
    void activeDriver_modifiesOwnTrip_afterBeingVerifiedUnderItsOwnSubject() throws Exception {
        call(modification("{\"prixParPlace\":12}"), 200);

        verify(userService).getUtilisateur(driver);
        assertThat(read("prixParPlace")).isEqualTo(12.0);
    }

    @Test
    void suspendedDriver_is403_andChangesNothing_evenWithAnEmptyPatch() throws Exception {
        userAnswers(() -> user("SUSPENDU", List.of("CONDUCTEUR")));
        assertModificationRefused(403, "{\"prixParPlace\":12}");
        assertModificationRefused(403, "{}");
    }

    @Test
    void unknownOrIneligibleDriver_is403_andChangesNothing() throws Exception {
        userServiceFails(new UserServiceRejectionException(UserServiceException.Reason.USER_NOT_FOUND));
        assertModificationRefused(403, "{\"placesTotales\":4}");

        userAnswers(() -> user("ACTIF", List.of("MEMBRE")));
        assertModificationRefused(403, "{\"placesTotales\":4}");

        userAnswers(() -> {
            UserResponseDTO other = user("ACTIF", List.of("CONDUCTEUR"));
            other.setKeycloakSubject(UUID.randomUUID().toString());
            return other;
        });
        assertModificationRefused(403, "{\"placesTotales\":4}");
    }

    @Test
    void userServiceUnavailableOrIncomplete_is503_andChangesNothing() throws Exception {
        userServiceFails(new IllegalStateException("down"));
        assertModificationRefused(503, "{\"prixParPlace\":12}");

        userAnswers(() -> user(null, List.of("CONDUCTEUR")));
        assertModificationRefused(503, "{\"prixParPlace\":12}");
    }

    @Test
    void localRefusals_happenWithoutAnyRemoteLookup() throws Exception {
        List<Object> before = databaseState();
        call(patch("/api/trajets/{id}", trip).with(as(UUID.randomUUID())).content("{\"prixParPlace\":1}"), 403);
        call(patch("/api/trajets/{id}", UUID.randomUUID()).with(asDriver()).content("{}"), 404);
        call(modification("{\"destination\":\"Tunis\"}"), 400);
        call(modification("{\"placesTotales\":9}"), 400);
        assertThat(databaseState()).isEqualTo(before);

        call(delete("/api/trajets/{id}", trip).with(asDriver()), 204);
        call(modification("{\"prixParPlace\":12}"), 409);

        verify(userService, never()).getUtilisateur(any());
    }

    @Test
    void cancellationAndConsultation_doNotDependOnUserService() throws Exception {
        userServiceFails(new IllegalStateException("down"));
        call(get("/api/trajets"), 200);
        call(get("/api/trajets/{id}", trip), 200);
        call(delete("/api/trajets/{id}", trip).with(asDriver()), 204);

        assertThat(read("statut")).isEqualTo("ANNULE");
        verify(userService, never()).getUtilisateur(any());
    }

    // ------------------------------------------------------------------ changes during the verification

    @Test
    void cancellationDuringVerification_winsAndTheModificationIs409() throws Exception {
        var response = modifyWhile("{\"prixParPlace\":12}",
                () -> call(delete("/api/trajets/{id}", trip).with(asDriver()), 204));

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(read("statut")).isEqualTo("ANNULE");
        assertThat(read("prixParPlace")).isEqualTo(10.0);
    }

    @Test
    void seatBlockingDuringVerification_protectsThePrice() throws Exception {
        var response = modifyWhile("{\"prixParPlace\":12}", () -> blockSeats(2));

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(read("prixParPlace")).isEqualTo(10.0);
        assertThat(read("placesDisponibles")).isEqualTo(1);
    }

    @Test
    void seatBlockingDuringVerification_protectsTheCapacity() throws Exception {
        var response = modifyWhile("{\"placesTotales\":1}", () -> blockSeats(2));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(read("placesTotales")).isEqualTo(3);
        assertThat(read("placesDisponibles")).isEqualTo(1);
    }

    @Test
    void anAllowedChange_isComputedFromTheSeatsHeldDuringVerification() throws Exception {
        var response = modifyWhile("{\"placesTotales\":4}", () -> blockSeats(2));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(read("placesTotales")).isEqualTo(4);
        assertThat(read("placesDisponibles")).as("not overwritten with the seats seen before").isEqualTo(2);
    }

    @Test
    void anotherModificationDuringVerification_isNotLost() throws Exception {
        var response = modifyWhile("{\"prixParPlace\":12}",
                () -> call(modification("{\"placesTotales\":4}"), 200));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(read("prixParPlace")).isEqualTo(12.0);
        assertThat(read("placesTotales")).isEqualTo(4);
    }

    @Test
    void departurePassingDuringVerification_is409() throws Exception {
        var response = modifyWhile("{\"prixParPlace\":12}", () -> {
            var stored = trajets.findById(UUID.fromString(trip)).orElseThrow();
            stored.setDateDepart(LocalDateTime.now().minusMinutes(1));
            trajets.save(stored);
        });

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(read("prixParPlace")).isEqualTo(10.0);
    }
}
