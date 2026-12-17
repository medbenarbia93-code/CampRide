package tn.esprit.campride.carpooling.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tn.esprit.campride.carpooling.controller.TrajetController;
import tn.esprit.campride.carpooling.controller.VehiculeController;
import tn.esprit.campride.carpooling.dto.TrajetResponseDTO;
import tn.esprit.campride.carpooling.dto.VehiculeResponseDTO;
import tn.esprit.campride.carpooling.exception.GlobalExceptionHandler;
import tn.esprit.campride.carpooling.service.ITrajetService;
import tn.esprit.campride.carpooling.service.IVehiculeService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Exercises the real filter chain and the real JwtAuthenticationConverter; only the JwtDecoder is mocked. */
@WebMvcTest({TrajetController.class, VehiculeController.class})
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
class SecurityAuthorizationTest {

    @Autowired MockMvc mvc;
    @MockBean ITrajetService trajetService;
    @MockBean IVehiculeService vehiculeService;
    @MockBean JwtDecoder jwtDecoder;

    private final UUID userId = UUID.randomUUID();
    private final UUID otherId = UUID.randomUUID();

    private Jwt token(String name, UUID subject, Object realmAccess, String scope) {
        Jwt.Builder b = Jwt.withTokenValue(name).header("alg", "RS256")
                .issuer("http://localhost:8180/realms/campride")
                .subject(subject.toString())
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300));
        if (realmAccess != null) {
            b.claim("realm_access", realmAccess);
        }
        if (scope != null) {
            b.claim("scope", scope);
        }
        return b.build();
    }

    private String bearer(String name, UUID subject, Object realmAccess) {
        when(jwtDecoder.decode(name)).thenReturn(token(name, subject, realmAccess, "openid profile"));
        return "Bearer " + name;
    }

    private static Map<String, Object> realm(String... roles) {
        return Map.of("roles", List.of(roles), "unrelated", "x");
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String body) {
        return b.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String trajetBody() {
        return """
                {"vehiculeId":"%s","depart":"Tunis","destination":"Tabarka",
                 "dateDepart":"%s","prixParPlace":10,"placesTotales":2}
                """.formatted(UUID.randomUUID(), LocalDateTime.now().plusDays(2));
    }

    // ---- public access ----

    @Test
    void anonymousCanReadPublicTripEndpoints() throws Exception {
        UUID id = UUID.randomUUID();
        TrajetResponseDTO dto = new TrajetResponseDTO();
        dto.setId(id);
        when(trajetService.rechercherTrajets(any())).thenReturn(List.of(dto));
        when(trajetService.consulterTrajet(id)).thenReturn(dto);

        mvc.perform(get("/api/trajets")).andExpect(status().isOk());
        mvc.perform(get("/api/trajets/{id}", id)).andExpect(status().isOk());
    }

    @Test
    void unmatchedEndpointsAreDenied() throws Exception {
        mvc.perform(get("/api/inconnu")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/inconnu").header("Authorization", bearer("t1", userId, realm("ADMINISTRATEUR"))))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/vehicules").header("Authorization", bearer("t1", userId, realm("CONDUCTEUR"))))
                .andExpect(status().isForbidden());
    }

    // ---- authentication failures ----

    @Test
    void missingOrInvalidTokenReturnsJson401() throws Exception {
        mvc.perform(post("/api/vehicules")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        when(jwtDecoder.decode("bad")).thenThrow(new BadJwtException("expired"));
        mvc.perform(json(post("/api/trajets"), trajetBody()).header("Authorization", "Bearer bad"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
        // an invalid token is rejected even on a public path
        mvc.perform(get("/api/trajets").header("Authorization", "Bearer bad"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(trajetService, vehiculeService);
    }

    // ---- roles ----

    @Test
    void rolesOtherThanConducteurAreForbiddenOnDriverEndpoints() throws Exception {
        for (Object access : new Object[]{realm("MEMBRE"), realm("ORGANISATEUR"), realm("ADMINISTRATEUR"),
                realm("CONDUCTEUR_X", "conducteur"), "garbage", Map.of("roles", "CONDUCTEUR"),
                Map.of("roles", List.of(42, 7)), Map.of(), null}) {
            String auth = bearer("t2", userId, access);
            mvc.perform(json(post("/api/trajets"), trajetBody()).header("Authorization", auth))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.status").value(403));
            mvc.perform(json(post("/api/vehicules"), "{}").header("Authorization", auth))
                    .andExpect(status().isForbidden());
            mvc.perform(json(patch("/api/trajets/{id}", UUID.randomUUID()), "{}").header("Authorization", auth))
                    .andExpect(status().isForbidden());
            mvc.perform(delete("/api/trajets/{id}", UUID.randomUUID()).header("Authorization", auth))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(trajetService, vehiculeService);
    }

    @Test
    void conducteurRealmRoleReachesDriverEndpoints() throws Exception {
        TrajetResponseDTO dto = new TrajetResponseDTO();
        dto.setId(UUID.randomUUID());
        when(trajetService.publierTrajet(any(), any())).thenReturn(dto);
        VehiculeResponseDTO v = new VehiculeResponseDTO();
        v.setId(UUID.randomUUID());
        when(vehiculeService.ajouterVehicule(any(), any())).thenReturn(v);
        String auth = bearer("t3", userId, realm("MEMBRE", "CONDUCTEUR"));

        mvc.perform(json(post("/api/trajets"), trajetBody()).header("Authorization", auth))
                .andExpect(status().isCreated());
        mvc.perform(json(post("/api/vehicules"),
                        "{\"marque\":\"R\",\"modele\":\"C\",\"plaque\":\"1\",\"places\":4}")
                        .header("Authorization", auth))
                .andExpect(status().isCreated());
        mvc.perform(delete("/api/trajets/{id}", UUID.randomUUID()).header("Authorization", auth))
                .andExpect(status().isNoContent());
    }

    // ---- vehicle ownership ----

    @Test
    void vehicleListIsRestrictedToItsOwner() throws Exception {
        when(vehiculeService.listerVehicules(userId)).thenReturn(List.of(new VehiculeResponseDTO()));
        // any authenticated role (here MEMBRE) may list its own vehicles
        String auth = bearer("t4", userId, realm("MEMBRE"));

        mvc.perform(get("/api/utilisateurs/{id}/vehicules", userId).header("Authorization", auth))
                .andExpect(status().isOk());
        mvc.perform(get("/api/utilisateurs/{id}/vehicules", otherId).header("Authorization", auth))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.status").value(403));
        mvc.perform(get("/api/utilisateurs/{id}/vehicules", userId)).andExpect(status().isUnauthorized());
    }

    // ---- converter ----

    @Test
    void converterMapsRecognizedRolesAndKeepsScopes() {
        var converter = SecurityConfig.jwtAuthenticationConverter();
        var auth = converter.convert(token("c1", userId,
                Map.of("roles", List.of("CONDUCTEUR", "MEMBRE", "uma_authorization", "CONDUCTEUR", 3)),
                "openid profile"));

        assertThat(auth.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("SCOPE_openid", "SCOPE_profile", "ROLE_CONDUCTEUR", "ROLE_MEMBRE");
        assertThat(auth.getName()).isEqualTo(userId.toString());
    }

    @Test
    void converterGrantsNothingForMissingOrMalformedRoles() {
        var converter = SecurityConfig.jwtAuthenticationConverter();
        for (Object access : new Object[]{null, "x", Map.of(), Map.of("roles", "CONDUCTEUR"),
                Map.of("roles", List.of(1, true))}) {
            var auth = converter.convert(token("c2", userId, access, null));
            assertThat(auth.getAuthorities()).isEmpty();
        }
    }
}
