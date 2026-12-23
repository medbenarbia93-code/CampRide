package tn.esprit.campride.communication;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import tn.esprit.campride.communication.camping.ProprieteDeSortie;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Demande de jeton et appel Feign réels, face à un serveur local jouant Keycloak et Camping. */
class ProprieteDeSortieTest extends AbstractSpringTest {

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

    @Autowired ProprieteDeSortie propriete;

    private static UUID sortie(UUID organisateur, boolean active) {
        UUID id = UUID.randomUUID();
        SORTIES.put(id.toString(), new Reponse(200,
                "{\"outingId\":\"%s\",\"organizerId\":\"%s\",\"active\":%s}".formatted(id, organisateur, active)));
        return id;
    }

    private void attendre(UUID sortie, UUID utilisateur, int statut) {
        assertThatThrownBy(() -> propriete.exigerOrganisateur(sortie, utilisateur))
                .isInstanceOf(ResponseStatusException.class).extracting("statusCode.value").isEqualTo(statut);
    }

    @Test
    void seulLOrganisateurDUneSortieActiveEstAccepte() {
        UUID moi = UUID.randomUUID();
        propriete.exigerOrganisateur(sortie(moi, true), moi);
        assertThat(RECU.get("autorisation")).isEqualTo("Bearer jeton-de-service");

        attendre(sortie(UUID.randomUUID(), true), moi, 403);
        attendre(sortie(moi, false), moi, 409);
        attendre(UUID.randomUUID(), moi, 404);
    }

    @Test
    void uneReponseInexploitableEstUneIndisponibilite() {
        UUID panne = UUID.randomUUID();
        SORTIES.put(panne.toString(), new Reponse(500, "{}"));
        UUID routeAbsente = UUID.randomUUID();
        SORTIES.put(routeAbsente.toString(), new Reponse(404, "{}"));

        attendre(panne, UUID.randomUUID(), 503);
        attendre(routeAbsente, UUID.randomUUID(), 503);
    }
}
