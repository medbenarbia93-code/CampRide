package tn.esprit.campride.carpooling.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tn.esprit.campride.carpooling.config.SecurityConfig;
import tn.esprit.campride.carpooling.dto.VehiculeResponseDTO;
import tn.esprit.campride.carpooling.exception.GlobalExceptionHandler;
import tn.esprit.campride.carpooling.service.IVehiculeService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(VehiculeController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
class VehiculeControllerTest {

    @Autowired MockMvc mvc;
    @MockBean IVehiculeService service;
    @MockBean JwtDecoder jwtDecoder;

    private final UUID userId = UUID.randomUUID();

    private org.springframework.test.web.servlet.request.RequestPostProcessor driver() {
        return jwt().jwt(j -> j.subject(userId.toString()))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_CONDUCTEUR"));
    }

    private VehiculeResponseDTO response() {
        VehiculeResponseDTO r = new VehiculeResponseDTO();
        r.setId(UUID.randomUUID());
        r.setProprietaireId(userId);
        r.setMarque("Renault");
        r.setModele("Clio");
        r.setPlaque("123 TUN 4567");
        r.setPlaces(4);
        return r;
    }

    @Test
    void ajouterReturns201UsingJwtSubjectAndIgnoringBodyOwner() throws Exception {
        when(service.ajouterVehicule(eq(userId), any())).thenReturn(response());

        mvc.perform(post("/api/vehicules").with(driver())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"marque\":\"Renault\",\"modele\":\"Clio\",\"plaque\":\"123 TUN 4567\","
                                + "\"places\":4,\"proprietaireId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.proprietaireId").value(userId.toString()));
        verify(service).ajouterVehicule(eq(userId), any());
    }

    @Test
    void ajouterRejectsInvalidBodyWith400() throws Exception {
        mvc.perform(post("/api/vehicules").with(driver())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"marque\":\" \",\"places\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details").isNotEmpty());
        verifyNoInteractions(service);
    }

    @Test
    void ajouterRejectsOversizedTextWith400AndAcceptsTheLimit() throws Exception {
        String body = "{\"marque\":\"Renault\",\"modele\":\"Clio\",\"plaque\":\"%s\",\"places\":4}";
        mvc.perform(post("/api/vehicules").with(driver()).contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("a".repeat(256))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.details").isNotEmpty());
        verifyNoInteractions(service);

        when(service.ajouterVehicule(eq(userId), any())).thenReturn(response());
        mvc.perform(post("/api/vehicules").with(driver()).contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("a".repeat(255))))
                .andExpect(status().isCreated());
    }

    @Test
    void listerReturns200() throws Exception {
        when(service.listerVehicules(userId)).thenReturn(List.of(response()));

        mvc.perform(get("/api/utilisateurs/{id}/vehicules", userId).with(jwt().jwt(j -> j.subject(userId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].marque").value("Renault"));
    }

    @Test
    void unauthenticatedCallsReturn401() throws Exception {
        mvc.perform(get("/api/utilisateurs/{id}/vehicules", userId)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/vehicules").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
}
