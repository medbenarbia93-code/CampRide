package tn.esprit.campride.equipment;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.boot.test.context.SpringBootTest;
import tn.esprit.campride.equipment.client.Membre;
import tn.esprit.campride.equipment.exception.ErreurMetier;
import tn.esprit.campride.equipment.service.AccesSortie;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real token request and Feign call, against a local stand-in for Keycloak and Camping Service. */
@SpringBootTest
class AccesSortieTest {

    private record Reponse(int statut, String corps) {
    }

    private static final Map<String, Reponse> SORTIES = new ConcurrentHashMap<>();
    private static final Map<String, String> RECU = new ConcurrentHashMap<>();
    private static final HttpServer SERVEUR = demarrer();

    private static HttpServer demarrer() {
        try {
            HttpServer serveur = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            serveur.createContext("/", e -> {
                String chemin = e.getRequestURI().getPath();
                Reponse r;
                if (chemin.equals("/token")) {
                    r = new Reponse(200,
                            "{\"access_token\":\"jeton-de-service\",\"token_type\":\"Bearer\",\"expires_in\":300}");
                } else {
                    RECU.put("autorisation", String.valueOf(e.getRequestHeaders().getFirst("Authorization")));
                    r = SORTIES.getOrDefault(chemin.split("/")[3],
                            new Reponse(404, "{\"code\":\"NOT_FOUND\",\"message\":\"Sortie introuvable\"}"));
                }
                byte[] corps = r.corps().getBytes(StandardCharsets.UTF_8);
                e.getResponseHeaders().set("Content-Type", "application/json");
                e.sendResponseHeaders(r.statut(), corps.length);
                e.getResponseBody().write(corps);
                e.close();
            });
            serveur.start();
            return serveur;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void adresses(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + SERVEUR.getAddress().getPort();
        registry.add("spring.security.oauth2.client.provider.keycloak.token-uri", () -> base + "/token");
        registry.add("spring.cloud.discovery.client.simple.instances.camping-service[0].uri", () -> base);
    }

    @AfterAll
    static void arreter() {
        SERVEUR.stop(0);
    }

    @Autowired AccesSortie acces;

    private static UUID sortie(UUID organisateur, UUID utilisateur, boolean confirme, boolean active) {
        UUID id = UUID.randomUUID();
        SORTIES.put(id.toString(), new Reponse(200,
                "{\"outingId\":\"%s\",\"userId\":\"%s\",\"organizerId\":\"%s\",\"confirmed\":%s,\"active\":%s}"
                        .formatted(id, utilisateur, organisateur, confirme, active)));
        return id;
    }

    private static void attendre(Runnable appel, int statut) {
        assertThatThrownBy(appel::run).isInstanceOf(ErreurMetier.class).extracting("statut.value").isEqualTo(statut);
    }

    @Test
    void lesReponsesDeCampingDecident() {
        UUID moi = UUID.randomUUID();
        Membre membre = acces.exigerOrganisateur(sortie(moi, moi, true, true), moi);
        assertThat(membre.organizerId()).isEqualTo(moi);
        assertThat(RECU.get("autorisation")).isEqualTo("Bearer jeton-de-service");

        UUID autre = sortie(UUID.randomUUID(), moi, false, true);
        attendre(() -> acces.exigerOrganisateur(autre, moi), 403);
        attendre(() -> acces.exigerParticipant(autre, moi), 403);
        UUID close = sortie(moi, moi, true, false);
        attendre(() -> acces.exigerParticipant(close, moi), 409);
        attendre(() -> acces.exigerParticipant(UUID.randomUUID(), moi), 404);

        UUID panne = UUID.randomUUID();
        SORTIES.put(panne.toString(), new Reponse(500, "{}"));
        attendre(() -> acces.exigerParticipant(panne, moi), 503);
        UUID routeAbsente = UUID.randomUUID();
        SORTIES.put(routeAbsente.toString(), new Reponse(404, "{}"));
        attendre(() -> acces.exigerParticipant(routeAbsente, moi), 503);
    }
}
