package tn.esprit.campride.equipment;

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
import tn.esprit.campride.equipment.client.CampingClient;
import tn.esprit.campride.equipment.client.Membre;
import tn.esprit.campride.equipment.dto.Dtos.ContributionRequest;
import tn.esprit.campride.equipment.messaging.EvenementCamping;
import tn.esprit.campride.equipment.messaging.EvenementSortant;
import tn.esprit.campride.equipment.messaging.EvenementSortantRepository;
import tn.esprit.campride.equipment.messaging.TraitementEvenements;
import tn.esprit.campride.equipment.repository.BesoinRepository;
import tn.esprit.campride.equipment.repository.ContributionRepository;
import tn.esprit.campride.equipment.service.ContributionService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MaterielApiTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TraitementEvenements traitement;
    @Autowired ContributionService service;
    @Autowired BesoinRepository besoins;
    @Autowired ContributionRepository contributions;
    @Autowired EvenementSortantRepository outbox;
    @MockBean CampingClient camping; // the real call: AccesSortieTest

    private final UUID sortie = UUID.randomUUID();
    private final UUID organisateur = UUID.randomUUID();
    private final UUID membre = UUID.randomUUID();
    private final UUID autreMembre = UUID.randomUUID();
    private final Set<UUID> participants = ConcurrentHashMap.newKeySet();

    @BeforeEach
    void preparer() {
        contributions.deleteAll();
        besoins.deleteAll();
        outbox.deleteAll();
        participants.addAll(List.of(organisateur, membre, autreMembre));
        doAnswer(appel -> {
            UUID user = appel.getArgument(1);
            return new Membre(appel.getArgument(0), user, organisateur, participants.contains(user), true);
        }).when(camping).membre(any(), any());
    }

    private static JwtRequestPostProcessor comme(UUID sujet) {
        return jwt().jwt(t -> t.subject(sujet.toString())).authorities(new SimpleGrantedAuthority("CALLER_HUMAN"));
    }

    private UUID identifiant(String reponse) throws Exception {
        return UUID.fromString(json.readTree(reponse).get("id").asText());
    }

    private UUID besoin(int quantite) throws Exception {
        return identifiant(mvc.perform(post("/api/sorties/{s}/besoins-materiel", sortie).with(comme(organisateur))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nom\":\"Tente\",\"quantiteRequise\":" + quantite + ",\"unite\":\"tente\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    private static String quantite(int n) {
        return "{\"quantiteProposee\":" + n + "}";
    }

    private UUID contribuer(UUID besoin, UUID qui, int n) throws Exception {
        return identifiant(mvc.perform(post("/api/besoins-materiel/{id}/contributions", besoin).with(comme(qui))
                        .contentType(MediaType.APPLICATION_JSON).content(quantite(n)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.statut").value("ACCEPTEE"))
                .andReturn().getResponse().getContentAsString());
    }

    @Test
    void seulLOrganisateurGereLesBesoins() throws Exception {
        mvc.perform(post("/api/sorties/{s}/besoins-materiel", sortie).with(comme(membre))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nom\":\"Tente\",\"quantiteRequise\":1,\"unite\":\"tente\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        UUID id = besoin(3);
        UUID contribution = contribuer(id, membre, 1);
        mvc.perform(delete("/api/besoins-materiel/{id}", id).with(comme(organisateur)))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/contributions/{id}", contribution).with(comme(membre)))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/besoins-materiel/{id}", id).with(comme(membre))).andExpect(status().isForbidden());
        mvc.perform(delete("/api/besoins-materiel/{id}", id).with(comme(organisateur)))
                .andExpect(status().isNoContent());
    }

    @Test
    void contributionsDansLaLimiteDuRestant() throws Exception {
        UUID id = besoin(3);
        mvc.perform(post("/api/besoins-materiel/{id}/contributions", id).with(comme(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON).content(quantite(1)))
                .andExpect(status().isForbidden());
        UUID contribution = contribuer(id, membre, 2);
        mvc.perform(post("/api/besoins-materiel/{id}/contributions", id).with(comme(autreMembre))
                        .contentType(MediaType.APPLICATION_JSON).content(quantite(2)))
                .andExpect(status().isConflict());
        mvc.perform(patch("/api/contributions/{id}", contribution).with(comme(autreMembre))
                        .contentType(MediaType.APPLICATION_JSON).content(quantite(1)))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/contributions/{id}", contribution).with(comme(membre))
                        .contentType(MediaType.APPLICATION_JSON).content(quantite(3)))
                .andExpect(status().isOk());

        mvc.perform(get("/api/sorties/{s}/besoins-materiel", sortie).with(comme(autreMembre)))
                .andExpect(jsonPath("$[0].statut").value("COUVERT"))
                .andExpect(jsonPath("$[0].quantiteRestante").value(0))
                .andExpect(jsonPath("$[0].contributions").isEmpty()); // other people's are not shown
        mvc.perform(get("/api/sorties/{s}/besoins-materiel", sortie).with(comme(organisateur)))
                .andExpect(jsonPath("$[0].contributions.length()").value(1));
        mvc.perform(get("/api/sorties/{s}/besoins-materiel/restants", sortie).with(comme(membre)))
                .andExpect(jsonPath("$").isEmpty());

        EvenementSortant dernier = outbox.findTop100ByPublishedAtIsNullOrderById().get(1);
        assertThat(dernier.getRoutingKey()).isEqualTo("contribution.updated");
        assertThat(json.readTree(dernier.getPayload()).get("recipients").toString())
                .contains(organisateur.toString(), membre.toString());
    }

    @Test
    void lesContributionsSimultaneesNeDepassentPasLeBesoin() throws Exception {
        UUID id = besoin(3);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch depart = new CountDownLatch(1);
            List<Future<Boolean>> essais = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                essais.add(pool.submit(() -> {
                    depart.await();
                    try {
                        service.declarer(id, membre, new ContributionRequest(1, null));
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
            assertThat(reussites).isEqualTo(3);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void lesEvenementsCampingSontAppliquesUneSeuleFois() throws Exception {
        EvenementCamping creee = new EvenementCamping(UUID.randomUUID(), organisateur, sortie, organisateur,
                Map.of("titre", "Sortie"));
        traitement.traiter("outing.created", creee);
        traitement.traiter("outing.created", creee);
        assertThat(besoins.findBySortieIdOrderByNom(sortie)).hasSize(5);

        UUID tente = besoins.findBySortieIdOrderByNom(sortie).stream()
                .filter(b -> b.getNom().equals("Tente")).findFirst().orElseThrow().getId();
        contribuer(tente, membre, 2);
        traitement.traiter("participant.left",
                new EvenementCamping(UUID.randomUUID(), membre, sortie, organisateur, Map.of()));
        mvc.perform(get("/api/sorties/{s}/besoins-materiel", sortie).with(comme(organisateur)))
                .andExpect(jsonPath("$[?(@.nom=='Tente')].quantiteRestante").value(2))
                .andExpect(jsonPath("$[?(@.nom=='Tente')].statut").value("OUVERT"));

        traitement.traiter("outing.changed",
                new EvenementCamping(UUID.randomUUID(), organisateur, sortie, organisateur,
                        Map.of("statut", "ANNULEE")));
        assertThat(besoins.findBySortieIdOrderByNom(sortie))
                .allSatisfy(b -> assertThat(b.getStatut().name()).isEqualTo("ANNULE"));
        assertThatThrownBy(() -> traitement.traiter("outing.created",
                new EvenementCamping(UUID.randomUUID(), null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
