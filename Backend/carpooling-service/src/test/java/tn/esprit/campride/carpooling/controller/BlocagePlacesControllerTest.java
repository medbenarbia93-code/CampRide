package tn.esprit.campride.carpooling.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tn.esprit.campride.carpooling.config.SecurityConfig;
import tn.esprit.campride.carpooling.dto.BlocageResponseDTO;
import tn.esprit.campride.carpooling.exception.BlocageConflitException;
import tn.esprit.campride.carpooling.exception.GlobalExceptionHandler;
import tn.esprit.campride.carpooling.exception.PlacesInsuffisantesException;
import tn.esprit.campride.carpooling.exception.TrajetInvalideException;
import tn.esprit.campride.carpooling.exception.TrajetNotFoundException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(BlocagePlacesController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
class BlocagePlacesControllerTest {

    @Autowired MockMvc mvc;
    @MockBean IBlocagePlacesService service;
    @MockBean JwtDecoder jwtDecoder;

    private final UUID trajetId = UUID.randomUUID();
    private final UUID reservationId = UUID.randomUUID();

    private RequestPostProcessor booking() {
        return fromBookingClient("SCOPE_carpooling.blocages.write");
    }

    private static RequestPostProcessor fromBookingClient(String authority) {
        return jwt().jwt(j -> j.claim("azp", "booking-service")).authorities(new SimpleGrantedAuthority(authority));
    }

    private String body(Object places) {
        return "{\"reservationId\":\"" + reservationId + "\",\"nombrePlaces\":" + places + "}";
    }

    private IBlocagePlacesService.Resultat resultat(boolean cree) {
        return new IBlocagePlacesService.Resultat(new BlocageResponseDTO(UUID.randomUUID(),
                LocalDateTime.of(2030, 1, 1, 10, 15), new BigDecimal("25.00")), cree);
    }

    @Test
    void returns201OnCreationAnd200OnIdenticalRetry() throws Exception {
        when(service.bloquerPlaces(eq(trajetId), any())).thenReturn(resultat(true));
        mvc.perform(post("/api/trajets/{id}/blocages", trajetId).with(booking())
                        .contentType(MediaType.APPLICATION_JSON).content(body(2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.blocageId").exists())
                .andExpect(jsonPath("$.expireAt").value("2030-01-01T10:15:00"))
                .andExpect(jsonPath("$.prixTotal").value(25.00));

        when(service.bloquerPlaces(eq(trajetId), any())).thenReturn(resultat(false));
        mvc.perform(post("/api/trajets/{id}/blocages", trajetId).with(booking())
                        .contentType(MediaType.APPLICATION_JSON).content(body(2)))
                .andExpect(status().isOk());
    }

    @Test
    void invalidInputReturns400() throws Exception {
        for (String bad : new String[]{body(0), body(-3), body("null"), body("\"x\""), "{}", "not json"}) {
            mvc.perform(post("/api/trajets/{id}/blocages", trajetId).with(booking())
                            .contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/trajets/{id}/blocages", "pas-un-uuid").with(booking())
                        .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void mapsBusinessAndInfrastructureErrors() throws Exception {
        Object[][] cases = {
                {new TrajetNotFoundException(trajetId), 404},
                {new PlacesInsuffisantesException("plein"), 409},
                {new TrajetStatutInvalideException("annule"), 409},
                {new BlocageConflitException("reuse"), 409},
                {new CannotAcquireLockException("timeout"), 503}};
        for (Object[] c : cases) {
            doThrow((RuntimeException) c[0]).when(service).bloquerPlaces(any(), any());
            mvc.perform(post("/api/trajets/{id}/blocages", trajetId).with(booking())
                            .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                    .andExpect(status().is((Integer) c[1]))
                    .andExpect(jsonPath("$.status").value((Integer) c[1]));
        }
    }

    @Test
    void rowLockFailuresReturn503WithRetryAfter_andNeverExposeDatabaseDetails() throws Exception {
        String leak = "could not execute statement [Lock wait timeout exceeded; try restarting transaction] "
                + "[select t1_0.id from trajet t1_0 where t1_0.id=? for update]";
        RuntimeException[] failures = {
                new CannotAcquireLockException(leak),
                new org.springframework.dao.PessimisticLockingFailureException(leak,
                        new RuntimeException("jdbc:mysql://secret-host/carpooling_db")),
                new org.springframework.dao.DeadlockLoserDataAccessException(leak, null)};
        for (RuntimeException failure : failures) {
            doThrow(failure).when(service).bloquerPlaces(any(), any());
            mvc.perform(post("/api/trajets/{id}/blocages", trajetId).with(booking())
                            .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Retry-After", "1"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                            .contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.status").value(503))
                    .andExpect(jsonPath("$.error").value("Service Unavailable"))
                    .andExpect(jsonPath("$.message").value("Ressource temporairement verrouillee, veuillez reessayer"))
                    .andExpect(jsonPath("$.path").value("/api/trajets/" + trajetId + "/blocages"))
                    .andExpect(jsonPath("$.details").isEmpty())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                            .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.anyOf(
                                    org.hamcrest.Matchers.containsString("select"),
                                    org.hamcrest.Matchers.containsString("jdbc"),
                                    org.hamcrest.Matchers.containsString("Lock wait")))));
        }
    }

    @Test
    void otherErrorsKeepTheirStatusAndCarryNoRetryAfter() throws Exception {
        for (RuntimeException e : new RuntimeException[] {new PlacesInsuffisantesException("plein"),
                new TrajetStatutInvalideException("annule"), new BlocageConflitException("reuse"),
                new org.springframework.dao.DataIntegrityViolationException("dup")}) {
            doThrow(e).when(service).bloquerPlaces(any(), any());
            mvc.perform(post("/api/trajets/{id}/blocages", trajetId).with(booking())
                            .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                    .andExpect(status().isConflict())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .doesNotExist("Retry-After"));
        }
    }

    @Test
    void totalOverflowReturns400WithTheStandardErrorBody() throws Exception {
        doThrow(new TrajetInvalideException("Prix total du blocage (10099999999.99) superieur au maximum"))
                .when(service).bloquerPlaces(any(), any());

        mvc.perform(post("/api/trajets/{id}/blocages", trajetId).with(booking())
                        .contentType(MediaType.APPLICATION_JSON).content(body(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("maximum")))
                .andExpect(jsonPath("$.path").value("/api/trajets/" + trajetId + "/blocages"));
    }

    @Test
    void accessIsRestrictedToTheBookingServiceAuthority() throws Exception {
        // anonymous
        mvc.perform(post("/api/trajets/{id}/blocages", trajetId)
                        .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                .andExpect(status().isUnauthorized());
        // end-user roles and unrelated scopes are not enough
        for (String authority : new String[]{"ROLE_CONDUCTEUR", "ROLE_MEMBRE", "ROLE_ADMINISTRATEUR",
                "SCOPE_openid", "SCOPE_carpooling.blocages.read"}) {
            mvc.perform(post("/api/trajets/{id}/blocages", trajetId)
                            .with(fromBookingClient(authority)) // right client: only the authority is wrong
                            .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.status").value(403));
        }
        // other methods on the path stay denied
        mvc.perform(get("/api/trajets/{id}/blocages", trajetId).with(booking())).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void theScopeAlone_isNotEnough_theTokenMustBeIssuedToTheBookingClient() throws Exception {
        Object[] wrong = {null, "", "other-service", "Booking-Service", "booking-service ", "booking-service-2",
                42, true, java.util.List.of("booking-service"), java.util.Map.of("id", "booking-service")};
        for (Object azp : wrong) {
            var token = jwt().jwt(j -> j.claims(claims -> claims.put("azp", azp)))
                    .authorities(new SimpleGrantedAuthority("SCOPE_carpooling.blocages.write"));
            assertForbidden(token, "azp=" + azp);
        }
        // no azp claim at all
        assertForbidden(jwt().authorities(new SimpleGrantedAuthority("SCOPE_carpooling.blocages.write")), "no azp");
        verifyNoInteractions(service);
    }

    private void assertForbidden(RequestPostProcessor token, String what) throws Exception {
        String path = "/api/trajets/" + trajetId + "/blocages";
        var response = mvc.perform(post("/api/trajets/{id}/blocages", trajetId).with(token)
                        .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                .andReturn().getResponse();
        org.assertj.core.api.Assertions.assertThat(response.getStatus()).as(what).isEqualTo(403);
        org.assertj.core.api.Assertions.assertThat(response.getContentAsString()).as(what)
                .contains("\"status\":403", "\"message\":\"Acces refuse\"", "\"path\":\"" + path + "\"");
    }

    @Test
    void realTokenScopeIsConvertedToTheRequiredAuthority() throws Exception {
        when(service.bloquerPlaces(any(), any())).thenReturn(resultat(true));
        Jwt service_token = Jwt.withTokenValue("svc").header("alg", "RS256").subject("booking-service")
                .claim("scope", "carpooling.blocages.write").claim("azp", "booking-service")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
        Jwt user_token = Jwt.withTokenValue("usr").header("alg", "RS256").subject(UUID.randomUUID().toString())
                .claim("azp", "booking-service")
                .claim("scope", "openid profile").claim("realm_access", java.util.Map.of("roles", java.util.List.of("CONDUCTEUR")))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
        when(jwtDecoder.decode("svc")).thenReturn(service_token);
        when(jwtDecoder.decode("usr")).thenReturn(user_token);

        mvc.perform(post("/api/trajets/{id}/blocages", trajetId).header("Authorization", "Bearer svc")
                        .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/trajets/{id}/blocages", trajetId).header("Authorization", "Bearer usr")
                        .contentType(MediaType.APPLICATION_JSON).content(body(1)))
                .andExpect(status().isForbidden());
    }
}
