package tn.esprit.campride.user.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Expiry, key rotation and outages, against a real Keycloak reached through a {@link Relay}. Each test starts its own
 * application, so nothing is cached before it says so, with the production defaults: the libraries' clock tolerance
 * and key cache, and the service's decoder time-outs.
 *
 * <p>A request for a member's own, unregistered profile is the probe: 404 means the token was accepted and the caller
 * allowed, 401 that it was refused, 503 that it could not be checked.
 */
@ExtendWith(OutputCaptureExtension.class)
@Timeout(value = 4, unit = TimeUnit.MINUTES)
class KeycloakResilienceIT {

    private static final String MEMBRE = "00000000-0000-4000-8000-000000000001";
    private static final String PROBE = "/api/utilisateurs/" + MEMBRE;
    private static final int ACCEPTED = 404;
    private static final int REFUSED = 401;
    private static final int UNVERIFIABLE = 503;
    private static final int CLOCK_TOLERANCE = 60; // JwtTimestampValidator's default
    private static final int CARPOOLING_READ_TIMEOUT = 3000; // its Feign client's, in milliseconds

    private static KeycloakServer keycloak;

    private Relay relay;
    private ConfigurableApplicationContext app;

    @BeforeAll
    static void startKeycloak() {
        keycloak = new KeycloakServer();
    }

    @AfterAll
    static void stopKeycloak() {
        keycloak.close();
    }

    @BeforeEach
    void startApplication() {
        relay = new Relay(keycloak.host(), keycloak.port());
        app = UserServiceApp.startOnH2(relay.issuer());
    }

    @AfterEach
    void stopApplication(CapturedOutput output) {
        relay.up(); // releases anything still waiting on it
        app.close();
        relay.close();
        keycloak.assertNothingLeaked(output.getAll());
    }

    private String token() {
        return keycloak.userToken(relay.issuer(), "membre");
    }

    private HttpResponse<String> probe(String token) {
        return UserServiceApp.call(UserServiceApp.address(app), "GET", PROBE, token, null);
    }

    private int status(String token) {
        return probe(token).statusCode();
    }

    private static String kid(String token) {
        return UserServiceApp.header(token).path("kid").asText();
    }

    /** The same claims under a key id nobody has: anyone can make one, without any secret. */
    private static String withUnknownKid(String token) {
        String header = "{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"" + UUID.randomUUID() + "\"}";
        return Base64.getUrlEncoder().withoutPadding().encodeToString(header.getBytes(StandardCharsets.UTF_8))
                + token.substring(token.indexOf('.'));
    }

    private static void sleepUntil(long epochSecond) throws InterruptedException {
        long millis = epochSecond * 1000 - System.currentTimeMillis();
        if (millis > 0) {
            Thread.sleep(millis);
        }
    }

    // --- expiry ---

    @Test
    void anExpiredTokenIsAcceptedOnlyWithinTheClockTolerance() throws InterruptedException {
        String token;
        keycloak.setAccessTokenLifespan(5);
        try {
            token = token();
        } finally {
            keycloak.setAccessTokenLifespan(300);
        }
        JsonNode claims = UserServiceApp.claims(token);
        long expiry = claims.path("exp").asLong();
        assertThat(expiry - claims.path("iat").asLong()).isEqualTo(5);
        assertThat(Math.abs(claims.path("iat").asLong() - Instant.now().getEpochSecond()))
                .as("the clocks of Keycloak and of this JVM agree").isLessThan(4);

        sleepUntil(expiry + 5);
        assertThat(status(token)).isEqualTo(ACCEPTED);

        sleepUntil(expiry + CLOCK_TOLERANCE + 5);
        HttpResponse<String> late = probe(token);
        assertThat(late.statusCode()).isEqualTo(REFUSED);
        assertThat(late.headers().firstValue("www-authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).contains("invalid_token"));
    }

    // --- key rotation ---

    @Test
    void aNewKeyIsFetchedOnceAndTheOldTokenStaysValid() {
        String before = token();
        assertThat(status(before)).isEqualTo(ACCEPTED);
        keycloak.rotateSigningKey();
        String after = token();
        assertThat(kid(after)).isNotEqualTo(kid(before));
        int downloads = relay.keyDownloads();

        assertThat(status(before)).isEqualTo(ACCEPTED); // its key is cached
        assertThat(relay.keyDownloads()).isEqualTo(downloads);
        assertThat(status(after)).isEqualTo(ACCEPTED);
        assertThat(status(after)).isEqualTo(ACCEPTED);
        assertThat(status(before)).isEqualTo(ACCEPTED); // Keycloak still publishes it
        assertThat(relay.keyDownloads()).isEqualTo(downloads + 1);
    }

    @Test
    void aKeyRemovedInKeycloakStaysTrustedUntilTheKeysAreDownloadedAgain() {
        keycloak.rotateSigningKey();
        String withRemovedKey = token();
        assertThat(status(withRemovedKey)).isEqualTo(ACCEPTED);
        keycloak.rotateSigningKey();
        keycloak.removeSigningKey(kid(withRemovedKey));
        String current = token();
        int downloads = relay.keyDownloads();

        assertThat(status(withRemovedKey)).isEqualTo(ACCEPTED); // Keycloak is not asked
        assertThat(relay.keyDownloads()).isEqualTo(downloads);

        assertThat(status(current)).isEqualTo(ACCEPTED); // an unknown kid: the keys are downloaded again
        assertThat(status(withRemovedKey)).isEqualTo(REFUSED);
    }

    @Test
    void everyUnknownKeyIdCausesADownload() {
        String token = token();
        assertThat(status(token)).isEqualTo(ACCEPTED);
        int downloads = relay.keyDownloads();

        for (int i = 0; i < 5; i++) {
            assertThat(status(withUnknownKid(token))).isEqualTo(REFUSED);
        }

        // no throttling: unauthenticated callers can make the service call Keycloak at their own pace
        assertThat(relay.keyDownloads()).isEqualTo(downloads + 5);
    }

    // --- outages ---

    @Test
    void duringAnOutageCachedKeysWorkAndNewOnesGive503UntilKeycloakReturns() {
        String cached = token();
        assertThat(status(cached)).isEqualTo(ACCEPTED);
        keycloak.rotateSigningKey();
        String newKey = token();

        relay.down();

        assertThat(status(cached)).isEqualTo(ACCEPTED);
        HttpResponse<String> unverifiable = probe(newKey);
        assertThat(unverifiable.statusCode()).isEqualTo(UNVERIFIABLE);
        assertThat(unverifiable.body()).doesNotContain("127.0.0.1", "realms", "Exception");
        assertThat(status(withUnknownKid(cached))).isEqualTo(UNVERIFIABLE);
        assertThat(status(cached)).isEqualTo(ACCEPTED); // a failed download does not empty the cache

        relay.up();

        assertThat(status(newKey)).isEqualTo(ACCEPTED);
        assertThat(status(cached)).isEqualTo(ACCEPTED);
    }

    @Test
    void startedDuringAnOutageTheServiceIsUpAndRecoversByItself() {
        String token = token();
        relay.down();

        assertThat(UserServiceApp.call(UserServiceApp.address(app), "GET", "/actuator/health", null, null)
                .statusCode()).isNotEqualTo(UNVERIFIABLE);
        assertThat(status(token)).isEqualTo(UNVERIFIABLE);
        assertThat(status(token)).isEqualTo(UNVERIFIABLE);

        relay.up();

        assertThat(status(token)).isEqualTo(ACCEPTED);
    }

    // --- a Keycloak that accepts connections and does not answer ---

    @ParameterizedTest
    @EnumSource(Keys.class)
    void startedAgainstASilentKeycloakItAnswers503InTimeAndRecovers(Keys keys) throws Exception {
        restart(keys);
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        jdbc.update("insert into role (id, code, libelle) values (?, ?, ?)",
                UUID.randomUUID().toString(), "MEMBRE", "MEMBRE");
        String token = token();
        relay.silent();

        Timed first = timed(token);
        assertUnverifiable(first);
        List<Timed> together = together(Collections.nCopies(10, token));
        together.forEach(KeycloakResilienceIT::assertUnverifiable);
        Timed registration = timed("POST", "/api/utilisateurs", token, "{}");
        assertUnverifiable(registration);
        assertThat(rows(jdbc)).isZero();
        measure(keys + " cold, silent: first request", first.millis());
        measure(keys + " cold, silent: slowest of 10 concurrent", slowest(together));

        relay.up();

        assertThat(status(token)).isEqualTo(ACCEPTED);
        assertThat(status(token.substring(0, token.lastIndexOf('.') + 1) + "AAAA")).isEqualTo(REFUSED);
        assertThat(timed("POST", "/api/utilisateurs", token, "{}").status()).isEqualTo(201); // it would have written
        assertThat(rows(jdbc)).isEqualTo(2); // the profile and its MEMBRE
    }

    @ParameterizedTest
    @EnumSource(Keys.class)
    void whileKeycloakIsSilentCachedKeysWorkAndOtherTokensGet503InTime(Keys keys) throws Exception {
        restart(keys);
        String cached = token();
        assertThat(status(cached)).isEqualTo(ACCEPTED);
        keycloak.rotateSigningKey();
        String newKey = token();
        relay.silent();

        Timed known = timed(cached);
        assertThat(known.status()).isEqualTo(ACCEPTED);
        assertThat(known.millis()).isLessThan(500); // Keycloak is not asked
        Timed rotated = timed(newKey);
        assertUnverifiable(rotated);
        assertUnverifiable(timed(withUnknownKid(cached)));
        List<String> mixed = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            mixed.add(newKey);
            mixed.add(withUnknownKid(cached));
        }
        mixed.add(cached);
        List<Timed> together = together(mixed);
        together.subList(0, 10).forEach(KeycloakResilienceIT::assertUnverifiable);
        assertThat(together.get(10).status()).isEqualTo(ACCEPTED);
        assertThat(together.get(10).millis()).isLessThan(500);
        measure(keys + " cached key while silent", known.millis());
        measure(keys + " unknown key while silent: one request", rotated.millis());
        measure(keys + " unknown key while silent: slowest of 10 concurrent", slowest(together));

        relay.up();

        assertThat(status(newKey)).isEqualTo(ACCEPTED);
        assertThat(status(cached)).isEqualTo(ACCEPTED);
        assertThat(status(withUnknownKid(cached))).isEqualTo(REFUSED); // reachable again: invalid, not unverifiable
    }

    /** The longest sequence: a discovery document that almost times out, then keys that never come. */
    @Test
    void aSlowDiscoveryFollowedBySilentKeysStaysWithinTheBudget() throws Exception {
        String token = token();
        relay.slowDiscoverySilentKeys(900);

        List<Timed> together = together(Collections.nCopies(10, token));
        together.forEach(KeycloakResilienceIT::assertUnverifiable);
        Timed later = timed(token);
        assertUnverifiable(later);
        measure("discovery after 900 ms then silent keys: slowest of 10 concurrent", slowest(together));
        measure("discovery after 900 ms then silent keys: a later request", later.millis());

        relay.up();

        assertThat(status(token)).isEqualTo(ACCEPTED);
    }

    // --- timing ---

    /** Where the service learns its keys: the two configurations Spring Boot offers. */
    private enum Keys { ISSUER_DISCOVERY, JWK_SET_URI }

    private record Timed(HttpResponse<String> response, long millis) {
        int status() {
            return response.statusCode();
        }
    }

    private void restart(Keys keys) {
        if (keys == Keys.JWK_SET_URI) {
            app.close();
            app = UserServiceApp.startOnH2(relay.issuer(), "--spring.security.oauth2.resourceserver.jwt.jwk-set-uri="
                    + relay.issuer() + "/protocol/openid-connect/certs");
        }
    }

    private CompletableFuture<Timed> send(String method, String path, String token, String body) {
        long start = System.nanoTime();
        return UserServiceApp.callAsync(UserServiceApp.address(app), method, path, token, body)
                .thenApply(response -> new Timed(response, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
    }

    private Timed timed(String token) throws Exception {
        return timed("GET", PROBE, token, null);
    }

    private Timed timed(String method, String path, String token, String body) throws Exception {
        return send(method, path, token, body).get(30, TimeUnit.SECONDS);
    }

    private List<Timed> together(List<String> tokens) throws Exception {
        List<CompletableFuture<Timed>> pending = tokens.stream().map(t -> send("GET", PROBE, t, null)).toList();
        List<Timed> answers = new ArrayList<>();
        for (CompletableFuture<Timed> answer : pending) {
            answers.add(answer.get(30, TimeUnit.SECONDS));
        }
        return answers;
    }

    /** A generic 503, inside Carpooling's read time-out, that does not call the token invalid. */
    private static void assertUnverifiable(Timed answer) {
        assertThat(answer.status()).isEqualTo(UNVERIFIABLE);
        assertThat(answer.millis()).isLessThan(CARPOOLING_READ_TIMEOUT);
        assertThat(answer.response().headers().firstValue("www-authenticate")).isEmpty();
        assertThat(answer.response().body()).contains("Service momentanement indisponible")
                .doesNotContain("127.0.0.1", "realms", "invalid_token", "Exception");
    }

    private static long rows(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select (select count(*) from utilisateur) + (select count(*) from attribution_role)"
                + " + (select count(*) from journal_administration)", Long.class);
    }

    private static long slowest(List<Timed> answers) {
        return answers.stream().mapToLong(Timed::millis).max().orElseThrow();
    }

    private static void measure(String what, long millis) {
        System.out.println("MEASURE " + what + ": " + millis + " ms");
    }
}
