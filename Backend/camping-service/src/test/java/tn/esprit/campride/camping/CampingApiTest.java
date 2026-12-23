package tn.esprit.campride.camping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import tn.esprit.campride.camping.messaging.EvenementSortant;
import tn.esprit.campride.camping.messaging.EvenementSortantRepository;
import tn.esprit.campride.camping.repository.LieuRepository;
import tn.esprit.campride.camping.repository.ParticipationRepository;
import tn.esprit.campride.camping.repository.SortieRepository;
import tn.esprit.campride.camping.service.ParticipationService;
import tn.esprit.campride.camping.service.VerificationOrganisateur;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class CampingApiTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ParticipationService service;
    @Autowired ParticipationRepository participations;
    @Autowired SortieRepository sorties;
    @Autowired LieuRepository lieux;
    @Autowired EvenementSortantRepository outbox;
    @MockBean VerificationOrganisateur verification; // its own test: VerificationOrganisateurTest

    private final UUID organisateur = UUID.randomUUID();
    private final LocalDate demain = LocalDate.now(ZoneOffset.UTC).plusDays(1);

    @BeforeEach
    void vider() {
        outbox.deleteAll();
        participations.deleteAll();
        sorties.deleteAll();
        lieux.deleteAll();
    }

    private static JwtRequestPostProcessor comme(UUID sujet, String... roles) {
        return jwt().jwt(t -> t.subject(sujet.toString())).authorities(Stream.concat(Stream.of("CALLER_HUMAN"),
                        Arrays.stream(roles).map(r -> "ROLE_" + r))
                .map(SimpleGrantedAuthority::new).toArray(SimpleGrantedAuthority[]::new));
    }

    private String corps(Object valeur) throws Exception {
        return json.writeValueAsString(valeur);
    }

    private UUID creer(String chemin, Object valeur) throws Exception {
        String reponse = mvc.perform(post(chemin).with(comme(organisateur, "ORGANISATEUR"))
                        .contentType(MediaType.APPLICATION_JSON).content(corps(valeur)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(reponse).get("id").asText());
    }

    private UUID lieu() throws Exception {
        return creer("/api/lieux", Map.of("nom", "Aïn Draham", "region", "Jendouba",
                "latitude", 36.77, "longitude", 8.68));
    }

    private Map<String, Object> demande(UUID lieu, int capacite) {
        return Map.of("lieuId", lieu, "titre", "Week-end en forêt", "dateDebut", demain.toString(),
                "dateFin", demain.plusDays(2).toString(), "capaciteMax", capacite);
    }

    private UUID sortie(int capacite) throws Exception {
        return creer("/api/sorties", demande(lieu(), capacite));
    }

    @Test
    void consultationPubliqueEtOrganisateurInscrit() throws Exception {
        UUID id = sortie(3);
        mvc.perform(get("/api/sorties/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.placesRestantes").value(2))
                .andExpect(jsonPath("$.statut").value("PLANIFIEE"));
        mvc.perform(get("/api/sorties").param("lieu", "jendou")).andExpect(jsonPath("$[0].id").value(id.toString()));
        mvc.perform(get("/api/sorties").param("lieu", "%")).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/sorties").param("dateDebut", demain.plusDays(1).toString()))
                .andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/sorties/{id}/participations", id)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/lieux")).andExpect(status().isOk());
    }

    @Test
    void creationReserveeAuxOrganisateursEtValidee() throws Exception {
        UUID lieu = lieu();
        mvc.perform(post("/api/sorties").with(comme(UUID.randomUUID(), "MEMBRE"))
                        .contentType(MediaType.APPLICATION_JSON).content(corps(demande(lieu, 3))))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/sorties").with(comme(organisateur, "ORGANISATEUR"))
                        .contentType(MediaType.APPLICATION_JSON).content(corps(demande(lieu, 0))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/sorties").with(comme(organisateur, "ORGANISATEUR"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(corps(demande(UUID.randomUUID(), 3))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejoindreQuitterEtCapacite() throws Exception {
        UUID id = sortie(2);
        UUID membre = UUID.randomUUID();
        UUID autre = UUID.randomUUID();
        mvc.perform(post("/api/sorties/{id}/participations", id).with(comme(membre)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.statut").value("CONFIRMEE"));
        mvc.perform(post("/api/sorties/{id}/participations", id).with(comme(membre)))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/sorties/{id}/participations", id).with(comme(autre)))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/sorties/{id}/participations", id).with(comme(autre)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/sorties/{id}/participations", id).with(comme(membre)))
                .andExpect(jsonPath("$.length()").value(2));
        mvc.perform(delete("/api/sorties/{id}/participations/{u}", id, membre).with(comme(autre)))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/sorties/{id}/participations/{u}", id, organisateur)
                        .with(comme(organisateur, "ORGANISATEUR")))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/sorties/{id}/participations/{u}", id, membre).with(comme(membre)))
                .andExpect(status().isNoContent());
        // the freed place can be taken, and the same person can come back once one is free again
        mvc.perform(post("/api/sorties/{id}/participations", id).with(comme(autre))).andExpect(status().isCreated());
        mvc.perform(delete("/api/sorties/{id}/participations/{u}", id, autre)
                .with(comme(organisateur, "ORGANISATEUR"))).andExpect(status().isNoContent());
        mvc.perform(post("/api/sorties/{id}/participations", id).with(comme(membre))).andExpect(status().isCreated());
    }

    @Test
    void seulLOrganisateurModifieEtAnnule() throws Exception {
        UUID id = sortie(3);
        mvc.perform(patch("/api/sorties/{id}", id).with(comme(UUID.randomUUID(), "ORGANISATEUR"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"titre\":\"Autre\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/sorties/{id}/participations", id).with(comme(UUID.randomUUID())))
                .andExpect(status().isCreated());
        mvc.perform(patch("/api/sorties/{id}", id).with(comme(organisateur, "ORGANISATEUR"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"capaciteMax\":1}"))
                .andExpect(status().isConflict());
        mvc.perform(patch("/api/sorties/{id}", id).with(comme(organisateur, "ORGANISATEUR"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"titre\":\"Nouveau titre\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.titre").value("Nouveau titre"))
                .andExpect(jsonPath("$.capaciteMax").value(3));
        mvc.perform(delete("/api/sorties/{id}", id).with(comme(organisateur, "ORGANISATEUR")))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/sorties/{id}", id).with(comme(organisateur, "ORGANISATEUR")))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/sorties/{id}/participations", id).with(comme(UUID.randomUUID())))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/sorties")).andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void chaqueChangementEcritSonEvenement() throws Exception {
        UUID id = sortie(3);
        UUID membre = UUID.randomUUID();
        mvc.perform(post("/api/sorties/{id}/participations", id).with(comme(membre))).andExpect(status().isCreated());
        mvc.perform(delete("/api/sorties/{id}/participations/{u}", id, membre).with(comme(membre)))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/sorties/{id}", id).with(comme(organisateur, "ORGANISATEUR")))
                .andExpect(status().isNoContent());

        List<EvenementSortant> evenements = outbox.findTop100ByPublishedAtIsNullOrderById();
        assertThat(evenements).extracting(EvenementSortant::getRoutingKey)
                .containsExactly("outing.created", "participant.joined", "participant.left", "outing.changed");
        JsonNode rejoint = json.readTree(evenements.get(1).getPayload());
        assertThat(rejoint.get("eventType").asText()).isEqualTo("ParticipantJoined");
        assertThat(rejoint.get("outingId").asText()).isEqualTo(id.toString());
        assertThat(rejoint.get("organizerId").asText()).isEqualTo(organisateur.toString());
        assertThat(rejoint.get("userId").asText()).isEqualTo(membre.toString());
        assertThat(rejoint.get("data").get("titre").asText()).isEqualTo("Week-end en forêt");
        assertThat(Instant.parse(rejoint.get("occurredAt").asText())).isNotNull();
        assertThat(json.readTree(evenements.get(3).getPayload()).get("data").get("statut").asText())
                .isEqualTo("ANNULEE");
    }

    @Test
    void uneErreurSuitLeFormatCommun() throws Exception {
        mvc.perform(get("/api/sorties/{id}", UUID.randomUUID())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND")).andExpect(jsonPath("$.message").exists());
    }

    @Test
    void lesInscriptionsSimultaneesNeDepassentPasLaCapacite() throws Exception {
        UUID id = sortie(3); // the organiser holds one: two places left
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch depart = new CountDownLatch(1);
            List<Future<Boolean>> essais = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                essais.add(pool.submit(() -> {
                    depart.await();
                    try {
                        service.rejoindre(id, UUID.randomUUID());
                        return true;
                    } catch (RuntimeException refus) {
                        return false;
                    }
                }));
            }
            depart.countDown();
            int reussites = 0;
            for (Future<Boolean> essai : essais) {
                reussites += essai.get() ? 1 : 0;
            }
            assertThat(reussites).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }
}
