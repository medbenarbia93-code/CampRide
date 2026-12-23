package tn.esprit.campride.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

class SecurityTest extends AbstractGatewayTest {

    // ---- public endpoints ------------------------------------------------------------------------------------

    @Test
    void anonymousTripSearchIsForwardedWithoutAnyToken() {
        web.get().uri("/api/trajets?depart=Tunis&destination=Sfax").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.service").isEqualTo("carpooling-service");
        assertThat(STUBS.get("carpooling-service").last().header("authorization")).isNull();
        assertThat(STUBS.get("carpooling-service").last().uri()).isEqualTo("/api/trajets?depart=Tunis&destination=Sfax");
    }

    @Test
    void anonymousLocationListIsForwarded() {
        web.get().uri("/api/lieux").exchange().expectStatus().isOk();
        assertThat(servedBy()).isEqualTo("camping-service");
    }

    @Test
    void anonymousTripConsultationIsForwarded() {
        web.get().uri("/api/trajets/" + UUID.randomUUID()).exchange().expectStatus().isOk();
        assertThat(servedBy()).isEqualTo("carpooling-service");
    }

    @Test
    void aBrokenTokenOnAPublicEndpointDoesNotMakeTheCallPublicWithItsHeader() {
        // The decoder runs whenever a bearer token is presented, even on a public path: an invalid one is refused.
        web.get().uri("/api/trajets").headers(h -> h.setBearerAuth(Tokens.expired())).exchange().expectStatus().isUnauthorized();
        assertNothingForwarded();
    }

    @Test
    void healthIsPublicButNothingElseOfTheActuatorIs() {
        web.get().uri("/actuator/health").exchange().expectStatus().value(s -> assertThat(s).isIn(200, 503));
        for (String p : List.of("/actuator", "/actuator/gateway/routes", "/actuator/env", "/actuator/beans")) {
            web.get().uri(p).exchange().expectStatus().isUnauthorized();
            web.get().uri(p).headers(h -> h.setBearerAuth(Tokens.valid())).exchange().expectStatus().isForbidden();
        }
        assertNothingForwarded();
    }

    @Test
    void publicOnlyMeansGetOnTheTwoTripPaths() {
        for (var c : List.of(
                new Object[]{HttpMethod.POST, "/api/trajets"}, new Object[]{HttpMethod.PATCH, "/api/trajets/abc"},
                new Object[]{HttpMethod.DELETE, "/api/trajets/abc"}, new Object[]{HttpMethod.POST, "/api/vehicules"},
                new Object[]{HttpMethod.GET, "/api/trajets/abc/anything"})) {
            web.method((HttpMethod) c[0]).uri((String) c[1]).exchange().expectStatus().isUnauthorized();
        }
        assertNothingForwarded();
    }

    // ---- protected endpoints without authentication ------------------------------------------------------------

    static List<String[]> protectedEndpoints() {
        return List.of(
                new String[]{"POST", "/api/trajets"}, new String[]{"POST", "/api/vehicules"},
                new String[]{"GET", "/api/utilisateurs/abc"}, new String[]{"GET", "/api/utilisateurs/abc/vehicules"},
                new String[]{"GET", "/api/utilisateurs/abc/reservations"}, new String[]{"POST", "/api/utilisateurs"},
                new String[]{"POST", "/api/reservations"}, new String[]{"GET", "/api/reservations/1/paiement"},
                new String[]{"GET", "/api/paiements/1"},   // Payment Service itself permits everything: the Gateway does not
                new String[]{"POST", "/api/paiements"}, new String[]{"POST", "/api/paiements/1/remboursements"},
                new String[]{"GET", "/api/sorties/1/participations"}, new String[]{"POST", "/api/sorties"},
                new String[]{"POST", "/api/lieux"},
                new String[]{"GET", "/api/sorties/1/besoins-materiel"}, new String[]{"POST", "/api/besoins-materiel/1/contributions"},
                new String[]{"PATCH", "/api/contributions/1"}, new String[]{"GET", "/api/conversations"},
                new String[]{"GET", "/api/notifications"}, new String[]{"GET", "/api/notifications/flux"});
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("protectedEndpoints")
    void protectedEndpointWithoutTokenIs401Json(String method, String path) {
        web.method(HttpMethod.valueOf(method)).uri(path).exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .expectBody()
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.error").isEqualTo("Unauthorized")
                .jsonPath("$.message").isEqualTo("Authentification requise ou invalide")
                .jsonPath("$.path").isEqualTo(path)
                .jsonPath("$.timestamp").exists()
                .jsonPath("$.details").isArray();
        assertNothingForwarded();
    }

    @Test
    void unknownPathsAreDeniedNotRouted() {
        web.get().uri("/nothing-here").exchange().expectStatus().isUnauthorized();
        web.get().uri("/nothing-here").headers(h -> h.setBearerAuth(Tokens.valid())).exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.status").isEqualTo(403).jsonPath("$.message").isEqualTo("Acces refuse");
        assertNothingForwarded();
    }

    // ---- invalid tokens -------------------------------------------------------------------------------------

    static List<String[]> invalidTokens() {
        return List.of(new String[]{"expired", Tokens.expired()}, new String[]{"not yet valid", Tokens.notYetValid()},
                new String[]{"wrong issuer", Tokens.wrongIssuer()}, new String[]{"signed by another key", Tokens.signedByAnotherKey()},
                new String[]{"unsigned (alg none)", Tokens.unsigned()}, new String[]{"garbage", "not-a-jwt"},
                new String[]{"truncated", Tokens.valid().substring(0, 60)},
                new String[]{"tampered signature", Tokens.valid().replaceAll(".$", "A").replaceAll("\\.[^.]{3}", ".AAA")});
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidTokens")
    void invalidJwtIsRejectedWith401JsonAndNeverForwarded(String label, String token) {
        web.post().uri("/api/trajets").headers(h -> h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectHeader().value(HttpHeaders.WWW_AUTHENTICATE, v -> assertThat(v).startsWith("Bearer"))
                .expectBody()
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.message").isEqualTo("Authentification requise ou invalide")
                .consumeWith(r -> assertThat(new String(r.getResponseBody())).doesNotContain(token));
        assertNothingForwarded();
    }

    @Test
    void aNonBearerSchemeIsNotAToken() {
        web.get().uri("/api/utilisateurs/abc").header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz").exchange()
                .expectStatus().isUnauthorized();
        assertNothingForwarded();
    }

    @Test
    void tokenInTheQueryStringIsNotAccepted() {
        web.get().uri("/api/utilisateurs/abc?access_token=" + Tokens.valid()).exchange().expectStatus().isUnauthorized();
        assertNothingForwarded();
    }

    @Test
    void keycloakUnreachableIs503JsonNotACrashOrAnAcceptance() {
        web.get().uri("/api/utilisateurs/abc").headers(h -> h.setBearerAuth(KEYCLOAK_DOWN_TOKEN)).exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.message").isEqualTo("Service d'authentification indisponible");
        assertNothingForwarded();
    }

    // ---- valid tokens: forwarded untouched, downstream decisions preserved --------------------------------------------

    @Test
    void validJwtIsForwardedUnchangedToTheOwningService() {
        String token = Tokens.valid();
        web.post().uri("/api/trajets").headers(h -> h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"depart\":\"Tunis\"}").exchange().expectStatus().isOk();
        var seen = STUBS.get("carpooling-service").last();
        assertThat(seen.header("authorization")).isEqualTo("Bearer " + token);
        assertThat(seen.body()).isEqualTo("{\"depart\":\"Tunis\"}");
        assertThat(seen.header("content-type")).startsWith("application/json");
    }

    @Test
    void theGatewayDoesNotJudgeRoleScopeAudienceOrAzp() {
        // a member's token, audience "some-other-service": the Gateway forwards; Carpooling would answer 403 itself
        web.post().uri("/api/vehicules").headers(h -> h.setBearerAuth(Tokens.valid())).exchange().expectStatus().isOk();
        web.get().uri("/api/utilisateurs/abc").headers(h -> h.setBearerAuth(Tokens.validForAudience("user-service")))
                .exchange().expectStatus().isOk();
        assertThat(STUBS.get("carpooling-service").received()).hasSize(1);
        assertThat(STUBS.get("user-service").received()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 204, 400, 403, 404, 409, 503})
    void downstreamStatusIsPassedThroughUntouched(int status) {
        web.get().uri("/api/utilisateurs/abc/vehicules").headers(h -> {
            h.setBearerAuth(Tokens.valid());
            h.add("X-Stub-Status", String.valueOf(status));
        }).exchange().expectStatus().isEqualTo(status);
    }

    @Test
    void queryStringAndLocationSemanticsSurvive() {
        web.get().uri("/api/trajets?depart=Tunis&date=2026-12-24&places=2").exchange().expectStatus().isOk();
        assertThat(STUBS.get("carpooling-service").last().uri()).isEqualTo("/api/trajets?depart=Tunis&date=2026-12-24&places=2");
    }

    // ---- internal endpoints & alternative accesses -----------------------------------------------------------------

    static List<String[]> internalEndpoints() {
        return List.of(
                new String[]{"POST", "/api/trajets/00000000-0000-4000-8000-0000000000aa/blocages"},
                new String[]{"GET", "/api/trajets/abc/blocages"}, new String[]{"PUT", "/api/trajets/abc/blocages"},
                new String[]{"DELETE", "/api/trajets/abc/blocages"}, new String[]{"POST", "/api/trajets/abc/blocages/"},
                new String[]{"POST", "/api/trajets/abc/blocages/extra"},
                new String[]{"POST", "/api/trajets/abc/%62locages"},          // encoded letter: same path after decoding
                new String[]{"GET", "/api/paiements/health/db"}, new String[]{"GET", "/api/paiements/health"});
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("internalEndpoints")
    void internalEndpointsAreRefusedWhoeverTheCallerIs(String method, String path) {
        // anonymous
        web.method(HttpMethod.valueOf(method)).uri(raw(path)).exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.message").isEqualTo("Endpoint interne: non accessible par la passerelle");
        // a perfectly valid token, even one that would be accepted downstream
        web.method(HttpMethod.valueOf(method)).uri(raw(path)).headers(h -> h.setBearerAuth(Tokens.valid()))
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isForbidden()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertNothingForwarded();
    }

    /** An absolute URI taken as is: the client must not re-encode a "%" of the path. */
    private java.net.URI raw(String path) {
        return java.net.URI.create("http://localhost:" + port + path);
    }

    @Test
    void discoveryStyleRoutesDoNotExist() {
        for (String p : List.of("/carpooling-service/api/trajets/abc/blocages", "/CARPOOLING-SERVICE/api/trajets/abc/blocages",
                "/carpooling-service/api/trajets", "/user-service/api/utilisateurs/abc", "/payment-service/api/paiements/health/db")) {
            web.post().uri(p).headers(h -> h.setBearerAuth(Tokens.valid())).exchange().expectStatus().isForbidden();
            web.post().uri(p).exchange().expectStatus().isUnauthorized();
        }
        assertNothingForwarded();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "/api/vehicules/../trajets/abc/blocages", "/api/vehicules/%2e%2e/trajets/abc/blocages",
            "/api/vehicules/%2E%2E/trajets/abc/blocages", "/api//trajets/abc/blocages", "/api/trajets/abc;x=1/blocages",
            "/api/trajets/abc%2Fblocages", "/api/trajets/abc%5Cblocages", "/api/trajets/abc%252Fblocages",
            "/api/trajets/./abc", "/api/trajets/abc%00"})
    void ambiguousPathsAreRefusedBeforeRouting(String path) throws Exception {
        // sent byte for byte: neither the test client nor the Gateway may normalize them into something innocent
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + Tokens.valid())
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{}")).build();
        var response = java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("Chemin de requete refuse");
        assertNothingForwarded();
    }

    @Test
    void theOriginalPathOfAForwardedRequestIsNeverRewrittenIntoAnInternalOne() {
        web.get().uri("/api/vehicules/abc/blocages").headers(h -> h.setBearerAuth(Tokens.valid())).exchange().expectStatus().isOk();
        assertThat(STUBS.get("carpooling-service").last().uri()).isEqualTo("/api/vehicules/abc/blocages");
    }

    // ---- no secrets in the response -------------------------------------------------------------------------------

    @Test
    void errorBodiesNeverEchoTheToken() {
        String token = Tokens.expired();
        web.get().uri("/api/utilisateurs/abc").headers(h -> h.setBearerAuth(token)).exchange().expectStatus().isUnauthorized()
                .expectBody(String.class).value(b -> assertThat(b).doesNotContain(token).doesNotContain("eyJ"));
    }
}
