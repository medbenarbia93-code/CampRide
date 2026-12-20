package tn.esprit.campride.carpooling.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import tn.esprit.campride.carpooling.CarpoolingServiceApplication;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Starts the application on the PRODUCTION application.yml (H2 instead of MySQL, no external service) to see which
 * Keycloak addresses it ends up with. Nothing has to listen at those addresses: they are only used on first need.
 */
@ExtendWith(OutputCaptureExtension.class)
class KeycloakConfigurationTest {

    private static final String LOCAL = "http://localhost:8180/realms/campride";
    private static final String TOKEN_PATH = "/protocol/openid-connect/token";

    private static ConfigurableApplicationContext start(String... settings) {
        List<String> args = new ArrayList<>(List.of(
                "--spring.config.location=file:src/main/resources/application.yml",
                "--spring.datasource.url=jdbc:h2:mem:kc_" + UUID.randomUUID() + ";MODE=MySQL",
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.datasource.hikari.connection-init-sql=SELECT 1",
                "--spring.jpa.hibernate.ddl-auto=create-drop",
                "--spring.flyway.enabled=false",
                "--spring.cloud.config.enabled=false",
                "--spring.cloud.config.import-check.enabled=false",
                "--eureka.client.enabled=false",
                "--spring.rabbitmq.port=1",
                "--spring.rabbitmq.listener.simple.auto-startup=false",
                "--carpooling.blocages.expiration.enabled=false",
                "--carpooling.outbox.publisher.enabled=false",
                "--server.port=0",
                "--spring.main.banner-mode=off"));
        for (String setting : settings) {
            args.add("--" + setting);
        }
        return new SpringApplicationBuilder(CarpoolingServiceApplication.class).run(args.toArray(new String[0]));
    }

    private static String issuer(ConfigurableApplicationContext context) {
        return context.getEnvironment().getProperty("spring.security.oauth2.resourceserver.jwt.issuer-uri");
    }

    private static String tokenUri(ConfigurableApplicationContext context) {
        return context.getBean(ClientRegistrationRepository.class).findByRegistrationId("user-service")
                .getProviderDetails().getTokenUri();
    }

    @Test
    void withoutAnyVariable_theLocalKeycloakIsUsed() {
        try (var context = start()) {
            assertThat(issuer(context)).isEqualTo(LOCAL);
            assertThat(tokenUri(context)).isEqualTo(LOCAL + TOKEN_PATH);
        }
    }

    @Test
    void theTokenEndpoint_followsACustomIssuer() {
        String custom = "https://auth.example.org/realms/campride";
        try (var context = start("CARPOOLING_KEYCLOAK_ISSUER_URI=" + custom)) {
            assertThat(issuer(context)).isEqualTo(custom);
            assertThat(tokenUri(context)).isEqualTo(custom + TOKEN_PATH);
        }
    }

    @Test
    void anExplicitTokenEndpoint_winsWithoutMovingTheIssuer() {
        String internal = "http://keycloak:8180/realms/campride" + TOKEN_PATH;
        try (var context = start("CARPOOLING_USER_SERVICE_TOKEN_URI=" + internal)) {
            assertThat(issuer(context)).isEqualTo(LOCAL);
            assertThat(tokenUri(context)).isEqualTo(internal);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "CARPOOLING_KEYCLOAK_ISSUER_URI=",
            "CARPOOLING_KEYCLOAK_ISSUER_URI=https://admin:S3cretValue@auth.example.org/realms/campride",
            "CARPOOLING_USER_SERVICE_TOKEN_URI=keycloak:8180/S3cretValue",
            "CARPOOLING_USER_SERVICE_TOKEN_URI="})
    void anUnusableAddress_stopsStartup_withoutRepeatingIt(String setting, CapturedOutput output) {
        assertThatThrownBy(() -> start(setting)).isInstanceOf(Exception.class);

        assertThat(output.getAll()).doesNotContain("S3cretValue");
    }

    @Test
    void addressRules() {
        for (String valid : List.of(LOCAL, "https://auth.example.org/realms/campride", "http://10.0.0.5/realms/c")) {
            assertThatCode(() -> SecurityConfig.requireKeycloakAddresses(valid, null, null))
                    .doesNotThrowAnyException();
        }
        for (String invalid : List.of("", " ", "localhost:8180/realms/campride", "/realms/campride", "ftp://host/r",
                "http://", "http://host/r S3cretValue", " " + LOCAL, LOCAL + "/", LOCAL + "?a=1", LOCAL + "#S3cretValue",
                "http://u:S3cretValue@host/r")) {
            assertThatThrownBy(() -> SecurityConfig.requireKeycloakAddresses(invalid, null, null))
                    .as("[%s]", invalid)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("CARPOOLING_KEYCLOAK_ISSUER_URI")
                    .hasMessageNotContaining("S3cretValue")
                    .hasNoCause();
        }
        assertThatThrownBy(() -> SecurityConfig.requireKeycloakAddresses(null, "certs", null))
                .hasMessageContaining("jwk-set-uri");
    }

    /**
     * The Docker setup of the README: tokens carry the public issuer, which the container cannot reach, and the keys
     * are fetched from an internal address. The issuer is still required exactly.
     */
    @Test
    void keysFromAnInternalAddress_stillRequireThePublicIssuer() throws Exception {
        String publicIssuer = "http://keycloak.public.invalid/realms/campride";
        RSAKey key = new RSAKeyGenerator(2048).keyID("k").generate();
        HttpServer internal = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        internal.createContext("/certs", exchange -> {
            byte[] keys = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, keys.length);
            exchange.getResponseBody().write(keys);
            exchange.close();
        });
        internal.start();
        try (var context = start("CARPOOLING_KEYCLOAK_ISSUER_URI=" + publicIssuer,
                "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://127.0.0.1:"
                        + internal.getAddress().getPort() + "/certs")) {
            JwtDecoder decoder = context.getBean(JwtDecoder.class);

            assertThat(decoder.decode(token(key, publicIssuer)).getSubject()).isEqualTo("someone");
            assertThatThrownBy(() -> decoder.decode(token(key, "http://127.0.0.1/realms/campride")))
                    .isInstanceOf(JwtException.class).hasMessageContaining("iss");
        } finally {
            internal.stop(0);
        }
    }

    private static String token(RSAKey key, String issuer) {
        var claims = new JWTClaimsSet.Builder().issuer(issuer).subject("someone").audience("carpooling-service")
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        try {
            jwt.sign(new RSASSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return jwt.serialize();
    }
}
