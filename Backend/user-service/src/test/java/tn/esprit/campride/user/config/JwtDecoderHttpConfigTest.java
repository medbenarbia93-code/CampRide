package tn.esprit.campride.user.config;

import static org.assertj.core.api.Assertions.assertThat;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.JwkSetUriJwtDecoderBuilderCustomizer;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.test.util.ReflectionTestUtils;
import tn.esprit.campride.user.security.RecuperationDesCles;

/**
 * The decoder's time-outs, without Docker: decoders built as Spring Boot builds them, against a local server that can
 * fall silent. Short time-outs keep it quick; {@code KeycloakResilienceIT} measures the real defaults.
 */
@Timeout(60)
class JwtDecoderHttpConfigTest {

    private static final Duration CONNECT = Duration.ofMillis(200);
    private static final Duration READ = Duration.ofMillis(500);
    private static final int CALLERS = 8; // queued one behind the other, they would need CALLERS x READ

    private enum Keycloak { ANSWERS, SILENT, STOPS_AFTER_HEADERS, SLOW_ERROR, SLOW_DISCOVERY_SILENT_KEYS }

    private final RSAKey key = tn.esprit.campride.testsupport.EmetteurDeTest.cle();
    private final String token = signer(personne("00000000-0000-4000-8000-000000000001"), key);
    private final AtomicInteger calls = new AtomicInteger();
    private final CountDownLatch released = new CountDownLatch(1);
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private volatile Keycloak mode = Keycloak.ANSWERS;
    private HttpServer server;
    private String issuer;

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(c -> c.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(JwtDecoderHttpConfig.class);

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(threads);
        issuer = "http://127.0.0.1:" + server.getAddress().getPort() + "/realms/campride";
        server.createContext("/", this::serve);
        server.start();
    }

    @AfterEach
    void stopServer() {
        released.countDown();
        server.stop(0);
        threads.shutdownNow();
    }

    private void serve(HttpExchange exchange) throws IOException {
        calls.incrementAndGet();
        boolean discovery = exchange.getRequestURI().getPath().endsWith("openid-configuration");
        try {
            switch (mode) {
                case SILENT -> released.await();
                case STOPS_AFTER_HEADERS -> {
                    exchange.sendResponseHeaders(200, 100);
                    exchange.getResponseBody().flush();
                    released.await();
                }
                case SLOW_ERROR -> {
                    Thread.sleep(300);
                    exchange.sendResponseHeaders(503, -1);
                    exchange.close();
                }
                case SLOW_DISCOVERY_SILENT_KEYS -> {
                    if (!discovery) {
                        released.await();
                    }
                    Thread.sleep(300);
                    answer(exchange, discovery);
                }
                case ANSWERS -> answer(exchange, discovery);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void answer(HttpExchange exchange, boolean discovery) throws IOException {
        byte[] body = (discovery
                ? "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer + "/certs\"}"
                : new JWKSet(key.toPublicJWK()).toString()).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (var out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /** The two ways Spring Boot builds the decoder, with the production customizer. */
    private JwtDecoder decoder(String configuration, RecuperationDesCles recuperation) {
        JwkSetUriJwtDecoderBuilderCustomizer customizer =
                new JwtDecoderHttpConfig().delaisDuDecodeurJwt(recuperation);
        if (configuration.equals("jwk-set-uri")) {
            var builder = NimbusJwtDecoder.withJwkSetUri(issuer + "/certs");
            customizer.customize(builder);
            return builder.build();
        }
        return new SupplierJwtDecoder(() -> {
            var builder = NimbusJwtDecoder.withIssuerLocation(issuer);
            customizer.customize(builder);
            return builder.build();
        });
    }

    /** Decodes as a request does, marked like by the filter: the failure if any, and how long it took. */
    private static Outcome validate(JwtDecoder decoder, RecuperationDesCles recuperation, String jwt) {
        recuperation.debutDeRequete();
        long start = System.nanoTime();
        try {
            decoder.decode(jwt);
            return new Outcome(null, millisSince(start));
        } catch (RuntimeException e) {
            return new Outcome(e, millisSince(start));
        } finally {
            recuperation.finDeRequete();
        }
    }

    private record Outcome(RuntimeException failure, long millis) {
    }

    private static long millisSince(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private List<Outcome> validateTogether(JwtDecoder decoder, RecuperationDesCles recuperation) throws Exception {
        var start = new CountDownLatch(1);
        List<Future<Outcome>> pending = new ArrayList<>();
        for (int i = 0; i < CALLERS; i++) {
            pending.add(threads.submit(() -> {
                start.await();
                return validate(decoder, recuperation, token);
            }));
        }
        start.countDown();
        List<Outcome> outcomes = new ArrayList<>();
        for (Future<Outcome> outcome : pending) {
            outcomes.add(outcome.get(30, TimeUnit.SECONDS));
        }
        return outcomes;
    }

    @ParameterizedTest
    @CsvSource({"jwk-set-uri,SILENT", "issuer,SILENT", "jwk-set-uri,STOPS_AFTER_HEADERS", "issuer,STOPS_AFTER_HEADERS",
            "jwk-set-uri,SLOW_ERROR", "issuer,SLOW_ERROR", "issuer,SLOW_DISCOVERY_SILENT_KEYS"})
    void callersQueuedBehindAFailingKeycloakDoNotAddUpTheirWaits(String configuration, Keycloak failing)
            throws Exception {
        var recuperation = new RecuperationDesCles(CONNECT, READ);
        JwtDecoder decoder = decoder(configuration, recuperation);
        mode = failing;

        List<Outcome> outcomes = validateTogether(decoder, recuperation);

        // unverifiable, not invalid: BadJwtException is what becomes a 401
        assertThat(outcomes).allSatisfy(o -> {
            assertThat(o.failure()).isNotNull().isNotInstanceOf(BadJwtException.class);
            assertThat(o.millis()).isLessThan(2 * READ.toMillis() + 400);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"jwk-set-uri", "issuer"})
    void eachLaterRequestTriesAgainSoThatTheRecoveryIsImmediate(String configuration) {
        var recuperation = new RecuperationDesCles(CONNECT, READ);
        JwtDecoder decoder = decoder(configuration, recuperation);
        mode = Keycloak.SILENT;

        assertThat(validate(decoder, recuperation, token).failure()).isNotNull();
        int afterFirst = calls.get();
        assertThat(validate(decoder, recuperation, token).failure()).isNotNull();
        assertThat(calls.get()).isEqualTo(afterFirst + 1); // one call: no retry, no memory of the failure

        mode = Keycloak.ANSWERS;

        assertThat(validate(decoder, recuperation, token).failure()).isNull();
        String forged = token.substring(0, token.lastIndexOf('.') + 1)
                + signer(personne("00000000-0000-4000-8000-000000000002"), key).split("\\.")[2];
        assertThat(validate(decoder, recuperation, forged).failure()).isInstanceOf(BadJwtException.class);
    }

    @Test
    void theDefaultTimeOutsAre500MillisecondsAnd1Second() {
        context.run(c -> assertTimeouts(c.getBean(RecuperationDesCles.class), 500, 1000));
    }

    @Test
    void theTimeOutsAreConfigurable() {
        context.withPropertyValues("user.security.jwt-connect-timeout=250ms", "user.security.jwt-read-timeout=2s")
                .run(c -> assertTimeouts(c.getBean(RecuperationDesCles.class), 250, 2000));
    }

    private static void assertTimeouts(RecuperationDesCles recuperation, int connect, int read) {
        Object factory = ReflectionTestUtils.getField(recuperation, "fabrique");
        assertThat(ReflectionTestUtils.getField(factory, "connectTimeout")).isEqualTo(connect);
        assertThat(ReflectionTestUtils.getField(factory, "readTimeout")).isEqualTo(read);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0ms", "-1s", "1ns", "", "soon", "30000000d"})
    void aTimeOutThatIsNotAPositiveDurationStopsTheStartUp(String value) {
        for (String property : List.of("user.security.jwt-connect-timeout", "user.security.jwt-read-timeout")) {
            context.withPropertyValues(property + "=" + value).run(c -> assertThat(c).hasFailed());
        }
    }
}
