package tn.esprit.campride.camping;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tn.esprit.campride.camping.exception.ErreurMetier;
import tn.esprit.campride.camping.service.VerificationOrganisateur;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real token request and Feign call, against a local stand-in for Keycloak and User Service. */
@SpringBootTest
class VerificationOrganisateurTest {

    private record Reponse(int statut, String corps) {
    }

    private static final Map<String, Reponse> PROFILS = new ConcurrentHashMap<>();
    private static final Map<String, String> RECU = new ConcurrentHashMap<>();
    private static final HttpServer SERVEUR = demarrer();

    private static HttpServer demarrer() {
        try {
            HttpServer serveur = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            serveur.createContext("/token", e -> {
                RECU.put("jeton", new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                repondre(e, new Reponse(200,
                        "{\"access_token\":\"jeton-de-service\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
            });
            serveur.createContext("/api/utilisateurs/", e -> {
                RECU.put("autorisation", String.valueOf(e.getRequestHeaders().getFirst("Authorization")));
                String sub = e.getRequestURI().getPath().substring("/api/utilisateurs/".length());
                repondre(e, PROFILS.getOrDefault(sub, new Reponse(404, "{\"code\":\"USER_NOT_FOUND\"}")));
            });
            serveur.start();
            return serveur;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void repondre(HttpExchange echange, Reponse reponse) throws IOException {
        byte[] corps = reponse.corps().getBytes(StandardCharsets.UTF_8);
        echange.getResponseHeaders().set("Content-Type", "application/json");
        echange.sendResponseHeaders(reponse.statut(), corps.length);
        echange.getResponseBody().write(corps);
        echange.close();
    }

    @DynamicPropertySource
    static void adresses(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + SERVEUR.getAddress().getPort();
        registry.add("spring.security.oauth2.client.provider.keycloak.token-uri", () -> base + "/token");
        registry.add("spring.cloud.discovery.client.simple.instances.user-service[0].uri", () -> base);
    }

    @AfterAll
    static void arreter() {
        SERVEUR.stop(0);
    }

    @Autowired VerificationOrganisateur verification;

    private static UUID profil(String statut, String roles) {
        UUID sub = UUID.randomUUID();
        PROFILS.put(sub.toString(), new Reponse(200,
                "{\"keycloakSubject\":\"%s\",\"statut\":\"%s\",\"roles\":[%s]}".formatted(sub, statut, roles)));
        return sub;
    }

    private void attendre(UUID sub, int statut) {
        assertThatThrownBy(() -> verification.verifier(sub)).isInstanceOf(ErreurMetier.class)
                .extracting("statut.value").isEqualTo(statut);
    }

    @Test
    void seulUnOrganisateurActifEstAccepte() {
        verification.verifier(profil("ACTIF", "\"MEMBRE\",\"ORGANISATEUR\""));
        assertThat(RECU.get("autorisation")).isEqualTo("Bearer jeton-de-service");
        assertThat(RECU.get("jeton")).contains("grant_type=client_credentials",
                "scope=users.organizer-verification.read");

        attendre(profil("SUSPENDU", "\"ORGANISATEUR\""), 403);
        attendre(profil("ACTIF", "\"MEMBRE\""), 403);
        attendre(UUID.randomUUID(), 403); // unknown to User Service
    }

    @Test
    void uneReponseInexploitableEstUneIndisponibilite() {
        UUID panne = UUID.randomUUID();
        PROFILS.put(panne.toString(), new Reponse(500, "{}"));
        UUID routeAbsente = UUID.randomUUID();
        PROFILS.put(routeAbsente.toString(), new Reponse(404, "{}"));
        UUID autre = profil("ACTIF", "\"ORGANISATEUR\"");
        UUID interroge = UUID.randomUUID();
        PROFILS.put(interroge.toString(), PROFILS.get(autre.toString())); // answers about somebody else

        attendre(panne, 503);
        attendre(routeAbsente, 503);
        attendre(interroge, 503);
    }
}
