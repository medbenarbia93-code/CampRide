package tn.esprit.campride.carpooling.keycloak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Disposable Keycloak with the test-only realm. Passwords and client secrets are generated per run, substituted into
 * the realm in memory and never written or printed; tokens are never put in messages.
 */
final class KeycloakServer implements AutoCloseable {

    static final String WRITE_SCOPE = "carpooling.blocages.write";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String userPassword = random();
    private final Map<String, String> clientSecrets = Map.of("booking-service", random(), "other-service", random(),
            "carpooling-user-reader", random());
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final GenericContainer<?> container;

    KeycloakServer() {
        String realm = read("/keycloak/campride-test-realm.json")
                .replace("__USER_PASSWORD__", userPassword)
                .replace("__BOOKING_SECRET__", clientSecrets.get("booking-service"))
                .replace("__OTHER_SECRET__", clientSecrets.get("other-service"))
                .replace("__READER_SECRET__", clientSecrets.get("carpooling-user-reader"));
        container = new GenericContainer<>("quay.io/keycloak/keycloak:25.0") // version of docker-compose.yml
                .withCommand("start-dev", "--import-realm")
                .withEnv("JAVA_OPTS_APPEND", "-Xmx512m")
                .withCopyToContainer(Transferable.of(realm.getBytes(StandardCharsets.UTF_8), 0644),
                        "/opt/keycloak/data/import/campride-realm.json")
                .withExposedPorts(8080)
                .waitingFor(Wait.forHttp("/realms/campride/.well-known/openid-configuration").forPort(8080)
                        .withStartupTimeout(Duration.ofMinutes(4)));
        container.start();
    }

    String issuer() {
        return issuer(container.getHost());
    }

    /** Keycloak derives the issuer from the request host: same realm and keys, different {@code iss}. */
    String alternateIssuer() {
        return issuer(container.getHost().equals("127.0.0.1") ? "localhost" : "127.0.0.1");
    }

    private String issuer(String host) {
        return "http://" + host + ":" + container.getMappedPort(8080) + "/realms/campride";
    }

    /** To configure the application under test; never print it. */
    String clientSecret(String client) {
        return clientSecrets.get(client);
    }

    /** Password grant of a test user; {@code scope} may be null. */
    String userToken(String client, String user, String scope) {
        return accessToken(issuer(), Map.of("grant_type", "password", "client_id", client,
                "username", user, "password", userPassword), scope);
    }

    String userTokenFrom(String issuer, String client, String user) {
        return accessToken(issuer, Map.of("grant_type", "password", "client_id", client,
                "username", user, "password", userPassword), null);
    }

    /** Client-credentials grant of a confidential client; {@code scope} may be null. */
    String serviceToken(String client, String scope) {
        return accessToken(issuer(), Map.of("grant_type", "client_credentials", "client_id", client,
                "client_secret", clientSecrets.get(client)), scope);
    }

    private String accessToken(String issuer, Map<String, String> form, String scope) {
        JsonNode body = tokenRequest(issuer, form, scope);
        if (!body.hasNonNull("access_token")) {
            throw new TokenRefused(body.path("error").asText("unknown"));
        }
        return body.get("access_token").asText();
    }

    /** The error code Keycloak answers when booking-service (with its real secret) tries to log a user in. */
    String bookingUserLoginError(String user) {
        return tokenRequest(issuer(), Map.of("grant_type", "password", "client_id", "booking-service",
                "client_secret", clientSecrets.get("booking-service"), "username", user, "password", userPassword),
                null).path("error").asText("none");
    }

    /** Same for starting the device flow. */
    String bookingDeviceFlowError() {
        return post(issuer() + "/protocol/openid-connect/auth/device", Map.of("client_id", "booking-service",
                "client_secret", clientSecrets.get("booking-service")), null).path("error").asText("none");
    }

    private JsonNode tokenRequest(String issuer, Map<String, String> form, String scope) {
        return post(issuer + "/protocol/openid-connect/token", form, scope);
    }

    private JsonNode post(String url, Map<String, String> form, String scope) {
        String encoded = form.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        if (scope != null) {
            encoded += "&scope=" + URLEncoder.encode(scope, StandardCharsets.UTF_8);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encoded))
                .build();
        try {
            return JSON.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
        } catch (IOException e) {
            throw new IllegalStateException("Token request failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The token endpoint said no; carries only the OAuth error code. */
    static final class TokenRefused extends RuntimeException {
        TokenRefused(String error) {
            super(error);
        }
    }

    @Override
    public void close() {
        container.stop();
    }

    private static String random() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String read(String resource) {
        try (var in = KeycloakServer.class.getResourceAsStream(resource)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
