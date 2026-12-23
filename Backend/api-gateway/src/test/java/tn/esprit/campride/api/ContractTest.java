package tn.esprit.campride.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

/**
 * The two contract points of the technical dossier that the Gateway enforces:
 * anonymous consultation of outings (and only that), and administrator-only refund requests.
 */
class ContractTest extends AbstractGatewayTest {

    // ---- public outings ------------------------------------------------------------------------------------------

    @Test
    void anonymousOutingSearchIsForwardedToCampingWithoutAnyToken() {
        web.get().uri("/api/sorties?lieu=Tabarka&dateDebut=2027-01-10").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.service").isEqualTo("camping-service");
        assertThat(STUBS.get("camping-service").last().header("authorization")).isNull();
        assertThat(STUBS.get("camping-service").last().uri()).isEqualTo("/api/sorties?lieu=Tabarka&dateDebut=2027-01-10");
    }

    @Test
    void anonymousOutingConsultationIsForwardedToCamping() {
        web.get().uri("/api/sorties/7").exchange().expectStatus().isOk();
        assertThat(servedBy()).isEqualTo("camping-service");
    }

    @Test
    void aBrokenTokenOnAPublicOutingIsStillRefused() {
        web.get().uri("/api/sorties").headers(h -> h.setBearerAuth(Tokens.expired())).exchange().expectStatus().isUnauthorized();
        assertNothingForwarded();
    }

    static List<String[]> protectedOutingEndpoints() {
        return List.of(
                // creation, modification, cancellation
                new String[]{"POST", "/api/sorties"}, new String[]{"PATCH", "/api/sorties/7"}, new String[]{"DELETE", "/api/sorties/7"},
                new String[]{"PUT", "/api/sorties/7"}, new String[]{"POST", "/api/sorties/7"},
                // participations (list, join, leave)
                new String[]{"GET", "/api/sorties/7/participations"}, new String[]{"POST", "/api/sorties/7/participations"},
                new String[]{"DELETE", "/api/sorties/7/participations/abc"}, new String[]{"GET", "/api/sorties/7/participations/"},
                // equipment needs nested under an outing
                new String[]{"GET", "/api/sorties/7/besoins-materiel"}, new String[]{"POST", "/api/sorties/7/besoins-materiel"},
                new String[]{"GET", "/api/sorties/7/besoins-materiel/restants"},
                // anything else below an outing, and deeper shapes
                new String[]{"GET", "/api/sorties/7/anything"}, new String[]{"GET", "/api/sorties/7/a/b"},
                // the other camping resources are not opened by this rule
                new String[]{"GET", "/api/lieux/7"}, new String[]{"POST", "/api/lieux"});
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("protectedOutingEndpoints")
    void everythingElseUnderOutingsStaysProtected(String method, String path) {
        web.method(HttpMethod.valueOf(method)).uri(path).exchange().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.status").isEqualTo(401);
        assertNothingForwarded();
        // ... and with a valid token the Gateway lets the request through to the owner, which decides
        web.method(HttpMethod.valueOf(method)).uri(path).headers(h -> h.setBearerAuth(Tokens.valid()))
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isOk();
        assertThat(servedBy()).isIn("camping-service", "equipment-service");
    }

    @Test
    void publicOutingRuleIsGetOnly() {
        web.get().uri("/api/sorties/7/participations").exchange().expectStatus().isUnauthorized();
        for (HttpMethod m : List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)) {
            web.method(m).uri("/api/sorties").exchange().expectStatus().isUnauthorized();
            web.method(m).uri("/api/sorties/7").exchange().expectStatus().isUnauthorized();
        }
        assertNothingForwarded();
    }

    // ---- refunds -------------------------------------------------------------------------------------------------

    static final String REFUND = "/api/paiements/9/remboursements";
    static final String BODY = "{\"montant\":10}";

    @Test
    void anonymousRefundRequestIs401() {
        web.post().uri(REFUND).contentType(MediaType.APPLICATION_JSON).bodyValue(BODY).exchange().expectStatus().isUnauthorized();
        assertNothingForwarded();
    }

    @ParameterizedTest(name = "roles {0}")
    @ValueSource(strings = {"MEMBRE", "MEMBRE,CONDUCTEUR", "MEMBRE,ORGANISATEUR", "administrateur", "ADMINISTRATEURS", ""})
    void ordinaryAuthenticatedUsersCannotRequestARefund(String roles) {
        String token = Tokens.withRealmRoles(roles.isEmpty() ? new String[0] : roles.split(","));
        web.post().uri(REFUND).headers(h -> h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().isForbidden()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403).jsonPath("$.message").isEqualTo("Acces refuse");
        assertNothingForwarded();
    }

    @Test
    void aTokenWithoutRealmAccessAndRoleLookalikesCannotRequestARefund() {
        for (String token : List.of(Tokens.valid(), Tokens.withRoleLookalikes())) {
            web.post().uri(REFUND).headers(h -> h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                    .exchange().expectStatus().isForbidden();
        }
        assertNothingForwarded();
    }

    @Test
    void anAdministratorRequestIsForwardedUnchangedToPayment() {
        String token = Tokens.withRealmRoles("MEMBRE", "ADMINISTRATEUR");
        web.post().uri(REFUND).headers(h -> h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.service").isEqualTo("payment-service");
        var seen = STUBS.get("payment-service").last();
        assertThat(seen.method()).isEqualTo("POST");
        assertThat(seen.uri()).isEqualTo(REFUND);
        assertThat(seen.body()).isEqualTo(BODY);
        assertThat(seen.header("authorization")).isEqualTo("Bearer " + token);
    }

    @Test
    void trailingSlashAndSubPathVariantsOfTheRefundCreationAreProtectedToo() {
        String member = Tokens.withRealmRoles("MEMBRE");
        for (String p : List.of(REFUND + "/", REFUND + "/extra")) {
            web.post().uri(p).headers(h -> h.setBearerAuth(member)).exchange().expectStatus().isForbidden();
        }
        assertNothingForwarded();
    }

    @Test
    void theRefundRuleDoesNotChangeTheOtherPaymentOperations() {
        // only POST .../remboursements is reserved here; the rest keeps the earlier rule: any valid JWT
        String member = Tokens.withRealmRoles("MEMBRE");
        web.get().uri(REFUND).headers(h -> h.setBearerAuth(member)).exchange().expectStatus().isOk();
        web.get().uri("/api/paiements/9").headers(h -> h.setBearerAuth(member)).exchange().expectStatus().isOk();
        web.post().uri("/api/paiements").headers(h -> h.setBearerAuth(member)).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}").exchange().expectStatus().isOk();
        web.get().uri("/api/reservations/1/paiement").headers(h -> h.setBearerAuth(member)).exchange().expectStatus().isOk();
    }
}
