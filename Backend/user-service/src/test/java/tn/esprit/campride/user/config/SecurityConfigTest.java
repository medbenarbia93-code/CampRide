package tn.esprit.campride.user.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.mock.env.MockEnvironment;
import tn.esprit.campride.user.UserServiceApplication;

/** A blank or malformed value must stop the service instead of switching a check off. */
class SecurityConfigTest {

    private static final String ISSUER = "http://localhost:8180/realms/campride";
    private static final List<String> AUDIENCE = List.of("user-service");

    private static void validate(String issuer, String jwks, List<String> audiences, String web, String machine) {
        SecurityConfig.requireValidConfiguration(issuer, jwks, audiences, web, machine);
    }

    @Test
    void acceptsAValidConfiguration() {
        assertThatCode(() -> validate(ISSUER, null, AUDIENCE, "campride-web", "carpooling-user-reader"))
                .doesNotThrowAnyException();
        assertThatCode(() -> validate("https://auth.example.tn/realms/campride",
                "http://keycloak:8180/certs", AUDIENCE, "web", "machine")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "localhost:8180/realms/campride", "not a url", "ftp://host/realm",
            "http:///realm", "http://user:pass@host/realm", ISSUER + "/", ISSUER + "?a=b", ISSUER + "#f"})
    void refusesAMalformedIssuer(String issuer) {
        assertThatThrownBy(() -> validate(issuer, null, AUDIENCE, "web", "machine"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("issuer-uri");
    }

    @Test
    void refusesAMalformedKeyUrl() {
        for (String jwks : List.of("", "certs")) {
            assertThatThrownBy(() -> validate(ISSUER, jwks, AUDIENCE, "web", "machine"))
                    .hasMessageContaining("jwk-set-uri");
        }
    }

    @Test
    void refusesMissingOrBlankAudiences() {
        for (List<String> audiences : List.of(List.<String>of(), List.of(""), List.of("user-service", " "))) {
            assertThatThrownBy(() -> validate(ISSUER, null, audiences, "web", "machine"))
                    .hasMessageContaining("audiences");
        }
    }

    @Test
    void refusesBlankOrIdenticalClients() {
        assertThatThrownBy(() -> validate(ISSUER, null, AUDIENCE, " ", "machine"))
                .hasMessageContaining("frontend-client-id");
        assertThatThrownBy(() -> validate(ISSUER, null, AUDIENCE, "web", ""))
                .hasMessageContaining("driver-verification-client-id");
        assertThatThrownBy(() -> validate(ISSUER, null, AUDIENCE, "same", "same"))
                .hasMessageContaining("must be different");
    }

    @ParameterizedTest
    @CsvSource({
            "--spring.security.oauth2.resourceserver.jwt.issuer-uri=, issuer-uri",
            "--spring.security.oauth2.resourceserver.jwt.issuer-uri=http://u:s3cret@host/r, issuer-uri",
            "--spring.security.oauth2.resourceserver.jwt.audiences=, audiences",
            "--user.security.frontend-client-id=, frontend-client-id",
            "--user.security.driver-verification-client-id=campride-web, must be different"})
    void theApplicationDoesNotStart(String argument, String expected) {
        assertThatThrownBy(() -> new SpringApplicationBuilder(UserServiceApplication.class)
                .run("--server.port=0", argument).close())
                .hasStackTraceContaining(expected)
                .satisfies(e -> assertThat(org.assertj.core.util.Throwables.getStackTrace(e))
                        .doesNotContain("s3cret"));
    }

    @Test
    void theProductionDefaultsAreTheAgreedOnes() throws IOException {
        var environment = new MockEnvironment(); // no environment variable of this machine interferes
        new YamlPropertySourceLoader()
                .load("production", new FileSystemResource("src/main/resources/application.yml"))
                .forEach(environment.getPropertySources()::addLast);

        assertThat(environment.getProperty("spring.security.oauth2.resourceserver.jwt.issuer-uri")).isEqualTo(ISSUER);
        assertThat(environment.getProperty("spring.security.oauth2.resourceserver.jwt.audiences"))
                .isEqualTo("user-service");
        assertThat(environment.getProperty("user.security.frontend-client-id")).isEqualTo("campride-web");
        assertThat(environment.getProperty("user.security.driver-verification-client-id"))
                .isEqualTo("carpooling-user-reader");
    }
}
