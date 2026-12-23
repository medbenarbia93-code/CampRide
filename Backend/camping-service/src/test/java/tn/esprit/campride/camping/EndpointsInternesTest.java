package tn.esprit.campride.camping;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import tn.esprit.campride.camping.entity.LieuCamping;
import tn.esprit.campride.camping.entity.SortieCamping;
import tn.esprit.campride.camping.repository.LieuRepository;
import tn.esprit.campride.camping.repository.SortieRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The real filter chain and token converter; only the signature check is replaced. */
@SpringBootTest
@AutoConfigureMockMvc
class EndpointsInternesTest {

    private static final String MEMBRES = "/internal/sorties/{id}/membres/{sub}";
    private static final String ORGANISATEUR = "/internal/sorties/{id}/organisateur";

    @Autowired MockMvc mvc;
    @Autowired SortieRepository sorties;
    @Autowired LieuRepository lieux;
    @MockBean JwtDecoder decodeur;

    private final UUID organisateur = UUID.randomUUID();
    private UUID sortie;

    @BeforeEach
    void preparer() {
        LieuCamping lieu = lieux.save(new LieuCamping("Aïn Draham", "Jendouba", 36.77, 8.68, null));
        LocalDate demain = LocalDate.now(ZoneOffset.UTC).plusDays(1);
        sortie = sorties.save(new SortieCamping(organisateur, lieu, "Sortie", null, demain, demain, 4)).getId();
        jeton("equipment", "equipment-camping-reader", "camping.participations.read");
        jeton("communication", "communication-camping-reader", "camping.ownership.read");
        jeton("imposteur", "campride-web", "camping.participations.read camping.ownership.read");
        jeton("sans-scope", "equipment-camping-reader", "openid");
    }

    private void jeton(String valeur, String client, String scope) {
        when(decodeur.decode(valeur)).thenReturn(Jwt.withTokenValue(valeur).header("alg", "none")
                .subject(UUID.randomUUID().toString()).claim("azp", client).claim("scope", scope)
                .expiresAt(Instant.now().plusSeconds(60)).build());
    }

    private static String bearer(String jeton) {
        return "Bearer " + jeton;
    }

    @Test
    void chaqueClientNAccedeQuASonPointDEntree() throws Exception {
        UUID inconnu = UUID.randomUUID();
        mvc.perform(get(MEMBRES, sortie, inconnu).header(HttpHeaders.AUTHORIZATION, bearer("equipment")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.organizerId").value(organisateur.toString()))
                .andExpect(jsonPath("$.confirmed").value(false))
                .andExpect(jsonPath("$.active").value(true));
        mvc.perform(get(ORGANISATEUR, sortie).header(HttpHeaders.AUTHORIZATION, bearer("communication")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outingId").value(sortie.toString()));
        mvc.perform(get(ORGANISATEUR, sortie).header(HttpHeaders.AUTHORIZATION, bearer("equipment")))
                .andExpect(status().isForbidden());
        for (String refuse : new String[] {"imposteur", "sans-scope", "communication"}) {
            mvc.perform(get(MEMBRES, sortie, inconnu).header(HttpHeaders.AUTHORIZATION, bearer(refuse)))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get(MEMBRES, sortie, inconnu)).andExpect(status().isUnauthorized());
        mvc.perform(get(MEMBRES, UUID.randomUUID(), inconnu)
                .header(HttpHeaders.AUTHORIZATION, bearer("equipment"))).andExpect(status().isNotFound());
    }
}
