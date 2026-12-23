package tn.esprit.campride.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/**
 * The real application (real application.yml: real route table, real security and CORS configuration), with only two
 * things replaced: Eureka by a static instance list (so {@code lb://} routes are really load-balanced) pointing at
 * recording stubs, and Keycloak's key set by a local RSA key (so tokens are really verified: signature, issuer, exp).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + Tokens.ISSUER})
@Import(AbstractGatewayTest.TestDecoder.class)
abstract class AbstractGatewayTest {

    /** Token the test decoder treats as "Keycloak cannot be reached". */
    static final String KEYCLOAK_DOWN_TOKEN = "keycloak.down.token";

    static final List<String> SERVICES = List.of("user-service", "carpooling-service", "booking-service",
            "camping-service", "equipment-service", "payment-service", "communication-service");
    static final Map<String, StubService> STUBS = new LinkedHashMap<>();

    static {
        SERVICES.forEach(s -> STUBS.put(s, new StubService(s)));
    }

    @org.springframework.boot.test.web.server.LocalServerPort
    protected int port;

    /** A client of the real server (real Host header, real sockets): not a mocked exchange. */
    protected WebTestClient web;

    @DynamicPropertySource
    static void discovery(DynamicPropertyRegistry registry) {
        STUBS.forEach((name, stub) -> registry.add(
                "spring.cloud.discovery.client.simple.instances." + name + "[0].uri", () -> "http://localhost:" + stub.port()));
    }

    @BeforeEach
    void resetStubs() {
        web = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        STUBS.values().forEach(StubService::reset);
    }

    /** The service that received something, failing when more than one did. */
    protected static String servedBy() {
        List<String> hit = STUBS.values().stream().filter(s -> !s.received().isEmpty()).map(s -> s.name).toList();
        if (hit.size() > 1) {
            throw new AssertionError("several services were called: " + hit);
        }
        return hit.isEmpty() ? null : hit.get(0);
    }

    protected static void assertNothingForwarded() {
        List<String> hit = STUBS.values().stream().filter(s -> !s.received().isEmpty()).map(s -> s.name).toList();
        if (!hit.isEmpty()) {
            throw new AssertionError("expected no downstream call, but reached: " + hit);
        }
    }

    @TestConfiguration
    static class TestDecoder {
        @Bean
        ReactiveJwtDecoder reactiveJwtDecoder() throws Exception {
            NimbusReactiveJwtDecoder nimbus = NimbusReactiveJwtDecoder.withPublicKey(Tokens.KEY.toRSAPublicKey()).build();
            OAuth2TokenValidator<Jwt> validator = JwtValidators.createDefaultWithIssuer(Tokens.ISSUER);
            nimbus.setJwtValidator(validator);
            return token -> {
                if (KEYCLOAK_DOWN_TOKEN.equals(token)) {
                    return Mono.error(new JwtException("key set unavailable"));
                }
                return nimbus.decode(token);
            };
        }
    }
}
