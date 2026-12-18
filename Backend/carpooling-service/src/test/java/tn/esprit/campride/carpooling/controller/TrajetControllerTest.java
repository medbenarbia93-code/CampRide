package tn.esprit.campride.carpooling.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tn.esprit.campride.carpooling.config.SecurityConfig;
import tn.esprit.campride.carpooling.dto.TrajetResponseDTO;
import tn.esprit.campride.carpooling.dto.TrajetSearchDTO;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.GlobalExceptionHandler;
import tn.esprit.campride.carpooling.exception.OperationNonAutoriseeException;
import tn.esprit.campride.carpooling.exception.TrajetInvalideException;
import tn.esprit.campride.carpooling.exception.TrajetModificationBloqueeException;
import tn.esprit.campride.carpooling.exception.TrajetNotFoundException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.service.ITrajetService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(TrajetController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
class TrajetControllerTest {

    @Autowired MockMvc mvc;
    @MockBean ITrajetService service;
    @MockBean JwtDecoder jwtDecoder;

    private final UUID userId = UUID.randomUUID();
    private final UUID trajetId = UUID.randomUUID();

    private org.springframework.test.web.servlet.request.RequestPostProcessor auth() {
        return jwt().jwt(j -> j.subject(userId.toString()))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_CONDUCTEUR"));
    }

    private TrajetResponseDTO response() {
        TrajetResponseDTO r = new TrajetResponseDTO();
        r.setId(trajetId);
        r.setConducteurId(userId);
        r.setDepart("Tunis");
        r.setDestination("Tabarka");
        r.setStatut(StatutTrajet.PUBLIE);
        return r;
    }

    private static String validBody() {
        return """
                {"vehiculeId":"%s","depart":"Tunis","destination":"Tabarka",
                 "dateDepart":"%s","prixParPlace":10.5,"placesTotales":3,
                 "conducteurId":"%s","statut":"ANNULE","placesDisponibles":99}
                """.formatted(UUID.randomUUID(), java.time.LocalDateTime.now().plusDays(2), UUID.randomUUID());
    }

    private static String bodyWith(String field, String value) {
        return validBody().replaceFirst(
                "\"" + field + "\":(\"[^\"]*\"|[0-9.]+)", "\"" + field + "\":" + value);
    }

    @Test
    void publierRejectsExcessivePriceAndTextWith400BeforeTheService() throws Exception {
        for (String body : List.of(
                bodyWith("prixParPlace", "12.501"),
                bodyWith("prixParPlace", "100000000.00"),
                bodyWith("depart", "\"" + "a".repeat(256) + "\""),
                bodyWith("destination", "\"" + "a".repeat(256) + "\""))) {
            mvc.perform(post("/api/trajets").with(auth()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Bad Request"))
                    .andExpect(jsonPath("$.details").isNotEmpty());
        }
        verifyNoInteractions(service);
    }

    @Test
    void publierAcceptsBoundaryAndTrailingZeroPrices() throws Exception {
        when(service.publierTrajet(eq(userId), any())).thenReturn(response());
        for (String price : List.of("12.5000", "99999999.99", "0")) {
            mvc.perform(post("/api/trajets").with(auth()).contentType(MediaType.APPLICATION_JSON)
                            .content(bodyWith("prixParPlace", price)))
                    .andExpect(status().isCreated());
        }
        mvc.perform(post("/api/trajets").with(auth()).contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWith("depart", "\"" + "a".repeat(255) + "\"")))
                .andExpect(status().isCreated());
    }

    @Test
    void modifierValidatesPartialBodiesWith400() throws Exception {
        when(service.modifierTrajet(eq(trajetId), eq(userId), any(TrajetUpdateDTO.class))).thenReturn(response());
        for (String ok : List.of("{}", "{\"prixParPlace\":12.5000}", "{\"depart\":\"Sfax\"}")) {
            mvc.perform(patch("/api/trajets/{id}", trajetId).with(auth())
                            .contentType(MediaType.APPLICATION_JSON).content(ok))
                    .andExpect(status().isOk());
        }
        for (String bad : List.of("{\"prixParPlace\":12.501}", "{\"prixParPlace\":100000000.00}",
                "{\"destination\":\"" + "a".repeat(256) + "\"}")) {
            mvc.perform(patch("/api/trajets/{id}", trajetId).with(auth())
                            .contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.details").isNotEmpty());
        }
    }

    @Test
    void publierReturns201WithLocationAndUsesJwtSubjectOnly() throws Exception {
        when(service.publierTrajet(eq(userId), any())).thenReturn(response());

        mvc.perform(post("/api/trajets").with(auth()).contentType(MediaType.APPLICATION_JSON).content(validBody()))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", org.hamcrest.Matchers.endsWith("/api/trajets/" + trajetId)))
                .andExpect(jsonPath("$.id").value(trajetId.toString()));

        verify(service).publierTrajet(eq(userId), any()); // body's conducteurId ignored
    }

    @Test
    void publierMapsDriverVerificationFailuresTo403And503() throws Exception {
        doThrow(new tn.esprit.campride.carpooling.exception.ConducteurNonEligibleException("suspendu"))
                .when(service).publierTrajet(any(), any());
        mvc.perform(post("/api/trajets").with(auth()).contentType(MediaType.APPLICATION_JSON).content(validBody()))
                .andExpect(status().isForbidden());

        doThrow(new tn.esprit.campride.carpooling.exception.ServiceUtilisateurIndisponibleException("x", null))
                .when(service).publierTrajet(any(), any());
        mvc.perform(post("/api/trajets").with(auth()).contentType(MediaType.APPLICATION_JSON).content(validBody()))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.status").value(503));
    }

    @Test
    void publierRejectsInvalidBodyWith400() throws Exception {
        mvc.perform(post("/api/trajets").with(auth()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.details").isNotEmpty())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Exception"))));
        verifyNoInteractions(service);
    }

    @Test
    void rechercherPassesFiltersAndReturns200() throws Exception {
        UUID sortie = UUID.randomUUID();
        when(service.rechercherTrajets(any())).thenReturn(List.of(response()));

        mvc.perform(get("/api/trajets").with(auth())
                        .param("depart", "Tunis").param("destination", "Tabarka")
                        .param("date", "2030-05-01").param("places", "2").param("sortieId", sortie.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].depart").value("Tunis"));

        ArgumentCaptor<TrajetSearchDTO> c = ArgumentCaptor.forClass(TrajetSearchDTO.class);
        verify(service).rechercherTrajets(c.capture());
        org.assertj.core.api.Assertions.assertThat(c.getValue().getDate()).isEqualTo(java.time.LocalDate.of(2030, 5, 1));
        org.assertj.core.api.Assertions.assertThat(c.getValue().getPlaces()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(c.getValue().getSortieId()).isEqualTo(sortie);
    }

    @Test
    void rechercherWithMalformedDateReturns400() throws Exception {
        mvc.perform(get("/api/trajets").with(auth()).param("date", "not-a-date"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void consulterReturns200Or404() throws Exception {
        when(service.consulterTrajet(trajetId)).thenReturn(response());
        mvc.perform(get("/api/trajets/{id}", trajetId).with(auth()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.destination").value("Tabarka"));

        UUID missing = UUID.randomUUID();
        when(service.consulterTrajet(missing)).thenThrow(new TrajetNotFoundException(missing));
        mvc.perform(get("/api/trajets/{id}", missing).with(auth()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void modifierReturns200AndMapsBusinessErrors() throws Exception {
        when(service.modifierTrajet(eq(trajetId), eq(userId), any(TrajetUpdateDTO.class))).thenReturn(response());
        mvc.perform(patch("/api/trajets/{id}", trajetId).with(auth())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"prixParPlace\":20}"))
                .andExpect(status().isOk());

        doThrow(new OperationNonAutoriseeException("non")).when(service).modifierTrajet(any(), any(), any());
        mvc.perform(patch("/api/trajets/{id}", trajetId).with(auth())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());

        doThrow(new TrajetInvalideException("capacite")).when(service).modifierTrajet(any(), any(), any());
        mvc.perform(patch("/api/trajets/{id}", trajetId).with(auth())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void tripLockTimeoutOnUpdateOrCancellationReturns503WithRetryAfter() throws Exception {
        doThrow(new org.springframework.dao.CannotAcquireLockException("Lock wait timeout exceeded"))
                .when(service).modifierTrajet(any(), any(), any());
        mvc.perform(patch("/api/trajets/{id}", trajetId).with(auth())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"prixParPlace\":20}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Retry-After", "1"))
                .andExpect(jsonPath("$.status").value(503));

        doThrow(new org.springframework.dao.CannotAcquireLockException("Lock wait timeout exceeded"))
                .when(service).annulerTrajet(any(), any());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/trajets/{id}", trajetId).with(auth()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Retry-After", "1"))
                .andExpect(jsonPath("$.error").value("Service Unavailable"));
    }

    @Test
    void modifierReturns409WhenSeatsAreHeld() throws Exception {
        doThrow(new TrajetModificationBloqueeException("places reservees")).when(service)
                .modifierTrajet(any(), any(), any());
        mvc.perform(patch("/api/trajets/{id}", trajetId).with(auth())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"prixParPlace\":20}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value("places reservees"));
    }

    @Test
    void annulerReturns204WithoutBodyAndConflictOnInvalidState() throws Exception {
        mvc.perform(delete("/api/trajets/{id}", trajetId).with(auth()))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(service).annulerTrajet(trajetId, userId);

        doThrow(new TrajetStatutInvalideException("deja annule")).when(service).annulerTrajet(any(), any());
        mvc.perform(delete("/api/trajets/{id}", UUID.randomUUID()).with(auth()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void missingTokenReturns401AndInvalidSubjectReturns401() throws Exception {
        mvc.perform(post("/api/trajets").contentType(MediaType.APPLICATION_JSON).content(validBody()))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/trajets/{id}", trajetId).with(jwt().jwt(j -> j.subject("not-a-uuid"))
                        .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_CONDUCTEUR"))))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
}
