package tn.esprit.campride.user.keycloak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

/**
 * A disposable Keycloak holding the test-only realm, on a dynamic port. The user password, the client secret and the
 * password of its administrator are generated per run: they are never written to disk, and neither they nor any token
 * are ever put in a message. The administrator serves the tests alone, to rotate keys and shorten token lifetimes;
 * the User Service never receives it.
 */
public final class KeycloakServer implements AutoCloseable {

    public static final String WEB = "campride-web";
    static final String OTHER_WEB = "test-other-web";
    public static final String READER = "carpooling-user-reader";
    public static final String VERIFICATION_SCOPE = "users.driver-verification.read";
    private static final String REDIRECT = "http://localhost:4200/callback";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicInteger ROTATIONS = new AtomicInteger();
    private static final Pattern LOGIN_FORM = Pattern.compile("<form[^>]*id=\"kc-form-login\"[^>]*action=\"([^\"]+)\"");

    private final String userPassword;
    private final String readerSecret;
    private final String adminPassword;
    private final int containerPort;
    private final List<String> issued = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10)).build(); // redirects are never followed
    private final GenericContainer<?> container;

    /** The test-only realm, with credentials generated for this run. */
    public KeycloakServer() {
        this(random(), random(), random());
    }

    private KeycloakServer(String userPassword, String readerSecret, String adminPassword) {
        this(read("/keycloak/campride-test-realm.json").replace("__USER_PASSWORD__", userPassword)
                .replace("__READER_SECRET__", readerSecret), userPassword, readerSecret, adminPassword, 8080,
                Map.of(), null);
    }

    /**
     * The development realm exactly as dev/DevEnvironment.java generated it in {@code generated}, started the way
     * the README starts it: on port 8180 like the shared Compose file, with the generated administrator, and with
     * {@code hostname} as KC_HOSTNAME when given.
     */
    public static KeycloakServer development(Path generated, String hostname) throws IOException {
        Map<String, String> credentials = new LinkedHashMap<>();
        for (String file : List.of("credentials.env", "keycloak-admin.env")) {
            for (String line : Files.readAllLines(generated.resolve(file))) {
                if (!line.startsWith("#") && line.contains("=")) {
                    credentials.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
                }
            }
        }
        Map<String, String> env = new LinkedHashMap<>();
        if (hostname != null) {
            env.put("KC_HOSTNAME", hostname);
        }
        return new KeycloakServer(Files.readString(generated.resolve("campride-dev-realm.json")),
                credentials.get("DEV_USER_PASSWORD"), credentials.get("DEV_READER_SECRET"),
                credentials.get("KEYCLOAK_ADMIN_PASSWORD"), 8180, env, null);
    }

    /**
     * The development realm on a server started with preview features (for example admin-fine-grained-authz), its
     * database kept in {@code data} so that the same realm can be started again, with or without the feature.
     */
    public static KeycloakServer developmentWithFeatures(Path generated, String features, Path data) throws IOException {
        Map<String, String> credentials = new LinkedHashMap<>();
        for (String file : List.of("credentials.env", "keycloak-admin.env")) {
            for (String line : Files.readAllLines(generated.resolve(file))) {
                if (!line.startsWith("#") && line.contains("=")) {
                    credentials.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
                }
            }
        }
        Map<String, String> env = new LinkedHashMap<>();
        if (features != null) {
            env.put("KC_FEATURES", features);
        }
        return new KeycloakServer(Files.readString(generated.resolve("campride-dev-realm.json")),
                credentials.get("DEV_USER_PASSWORD"), credentials.get("DEV_READER_SECRET"),
                credentials.get("KEYCLOAK_ADMIN_PASSWORD"), 8180, env, data);
    }

    private KeycloakServer(String realm, String userPassword, String readerSecret, String adminPassword,
                           int containerPort, Map<String, String> env, Path data) {
        this.userPassword = userPassword;
        this.readerSecret = readerSecret;
        this.adminPassword = adminPassword;
        this.containerPort = containerPort;
        GenericContainer<?> keycloak = new GenericContainer<>("quay.io/keycloak/keycloak:25.0") // as docker-compose.yml
                .withCommand("start-dev", "--import-realm")
                .withEnv("JAVA_OPTS_APPEND", "-Xmx512m")
                .withEnv("KEYCLOAK_ADMIN", "admin")
                .withEnv("KEYCLOAK_ADMIN_PASSWORD", adminPassword)
                .withEnv("KC_HTTP_PORT", String.valueOf(containerPort))
                .withEnv(env)
                .withCopyToContainer(Transferable.of(realm.getBytes(StandardCharsets.UTF_8), 0644),
                        "/opt/keycloak/data/import/campride-realm.json")
                .withExposedPorts(containerPort)
                .waitingFor(Wait.forHttp("/realms/campride/.well-known/openid-configuration").forPort(containerPort)
                        .withStartupTimeout(Duration.ofMinutes(4)));
        if (data != null) {
            data.toFile().setWritable(true, false); // the server runs as another user than the tests
            data.toFile().setReadable(true, false);
            data.toFile().setExecutable(true, false);
            keycloak.withFileSystemBind(data.toString(), "/opt/keycloak/data/h2", org.testcontainers.containers.BindMode.READ_WRITE);
        }
        keycloak.start();
        container = keycloak;
    }

    /** The password of the setup administrator of this disposable server (test use only). */
    public String adminPassword() {
        return adminPassword;
    }

    public String issuer() {
        return issuer(container.getHost());
    }

    public String host() {
        return container.getHost();
    }

    public int port() {
        return container.getMappedPort(containerPort);
    }

    /** Keycloak derives the issuer from the request's host: same realm and keys, another {@code iss}. */
    public String alternateIssuer() {
        return issuer(container.getHost().equals("127.0.0.1") ? "localhost" : "127.0.0.1");
    }

    private String issuer(String host) {
        return "http://" + host + ":" + container.getMappedPort(containerPort) + "/realms/campride";
    }

    /** What the token endpoint returned; only {@code error} is ever safe to show. */
    public record Tokens(String access, String id, String error) {
    }

    /** A person signing in through the authorization code flow with PKCE, as the frontend does. */
    public Tokens signIn(String issuer, String client, String user, String extraScope) {
        String verifier = random();
        Map<String, String> query = authorizationRequest(client, extraScope);
        query.put("code_challenge", challenge(verifier));
        query.put("code_challenge_method", "S256");

        HttpResponse<String> page = send(HttpRequest.newBuilder(URI.create(
                issuer + "/protocol/openid-connect/auth?" + encode(query))));
        if (page.statusCode() == 302) {
            return new Tokens(null, null, parameter(location(page), "error"));
        }
        Matcher form = LOGIN_FORM.matcher(page.body());
        if (!form.find()) {
            return new Tokens(null, null, "no_login_form_" + page.statusCode());
        }
        // sent back by hand: the cookies are marked Secure, which a cookie manager would withhold over http
        String cookies = page.headers().allValues("set-cookie").stream()
                .map(cookie -> cookie.substring(0, cookie.indexOf(';')))
                .collect(Collectors.joining("; "));
        HttpResponse<String> login = send(form(form.group(1).replace("&amp;", "&"),
                Map.of("username", user, "password", userPassword, "credentialId", ""))
                .header("Cookie", cookies));
        String location = location(login);
        if (!location.startsWith(REDIRECT)) {
            // e.g. a required action Keycloak imposes before it issues anything
            String action = parameter(location, "execution");
            return new Tokens(null, null, action != null ? "required_action_" + action
                    : "login_not_completed_" + login.statusCode());
        }
        return tokens(send(form(issuer + "/protocol/openid-connect/token", Map.of("grant_type",
                "authorization_code", "client_id", client, "code", parameter(location, "code"),
                "redirect_uri", REDIRECT, "code_verifier", verifier))));
    }

    public String userToken(String user) {
        return userToken(issuer(), user);
    }

    /** Signed in through another address of this server, which then is the token's issuer. */
    public String userToken(String issuer, String user) {
        return required(signIn(issuer, WEB, user, null));
    }

    /** The client-credentials grant as Carpooling sends it (client_secret_basic). */
    public Tokens clientCredentials(String client, String secret, String scope) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("grant_type", "client_credentials");
        if (scope != null) {
            fields.put("scope", scope);
        }
        String basic = Base64.getEncoder().encodeToString((client + ":" + secret).getBytes(StandardCharsets.UTF_8));
        return tokens(send(form(issuer() + "/protocol/openid-connect/token", fields)
                .header("Authorization", "Basic " + basic)));
    }

    public String machineToken(String scope) {
        return required(clientCredentials(READER, readerSecret, scope));
    }

    /** The password grant, which the realm must refuse to the frontend client. */
    public Tokens passwordGrant(String client, String user) {
        return tokens(send(form(issuer() + "/protocol/openid-connect/token",
                Map.of("grant_type", "password", "client_id", client, "username", user, "password", userPassword))));
    }

    /** An authorization request without PKCE: the error Keycloak redirects back with. */
    public String errorWithoutPkce(String client) {
        HttpResponse<String> answer = send(HttpRequest.newBuilder(URI.create(
                issuer() + "/protocol/openid-connect/auth?" + encode(authorizationRequest(client, null)))));
        return answer.statusCode() == 302 ? parameter(location(answer), "error") : "answered_" + answer.statusCode();
    }

    // --- administration of the disposable server ---

    void setAccessTokenLifespan(int seconds) {
        admin("PUT", "", Map.of("accessTokenLifespan", seconds));
    }

    /** A new RSA key of higher priority than any before: tokens are signed with it from now on, old keys remain. */
    void rotateSigningKey() {
        admin("POST", "/components", Map.of("name", "rotation-" + random(), "providerId", "rsa-generated",
                "providerType", "org.keycloak.keys.KeyProvider", "config", Map.of(
                        "priority", List.of(String.valueOf(200 + ROTATIONS.incrementAndGet())),
                        "algorithm", List.of("RS256"), "keySize", List.of("2048"))));
    }

    /** Removes the key with this id: the server no longer publishes it. */
    void removeSigningKey(String kid) {
        for (JsonNode key : admin("GET", "/keys", null).path("keys")) {
            if (kid.equals(key.path("kid").asText())) {
                admin("DELETE", "/components/" + key.path("providerId").asText(), null);
                return;
            }
        }
        throw new IllegalStateException("No such signing key");
    }

    /** The address clients use, e.g. http://localhost:49152. */
    public String baseUrl() {
        return "http://" + container.getHost() + ":" + container.getMappedPort(containerPort);
    }

    /**
     * Provisions fixtures with the setup administrator of this disposable container. It is never what the tools under
     * test run with. A conflict (already there) is not an error; other failures are.
     */
    public JsonNode setup(String method, String path, Object body) {
        return adminCall(method, path, body, true);
    }

    private JsonNode admin(String method, String path, Object body) {
        return adminCall(method, path, body, false);
    }

    private JsonNode adminCall(String method, String path, Object body, boolean tolerateConflict) {
        String token = required(tokens(send(form(issuer().replace("/realms/campride", "/realms/master")
                + "/protocol/openid-connect/token", Map.of("grant_type", "password", "client_id", "admin-cli",
                "username", "admin", "password", adminPassword)))));
        try {
            HttpResponse<String> answer = send(HttpRequest.newBuilder(URI.create(
                            issuer().replace("/realms/campride", "/admin/realms/campride") + path))
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))));
            if (tolerateConflict && answer.statusCode() == 409) {
                return JSON.createObjectNode();
            }
            if (answer.statusCode() >= 300) {
                throw new IllegalStateException("Admin request " + method + " " + path + " answered "
                        + answer.statusCode());
            }
            return answer.body() == null || answer.body().isEmpty() ? JSON.createObjectNode()
                    : JSON.readTree(answer.body());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Fails, without quoting anything, if a log contains a credential or a token of this run. */
    public void assertNothingLeaked(String log) {
        List<String> sensitive = new ArrayList<>(issued);
        sensitive.add(userPassword);
        sensitive.add(readerSecret);
        sensitive.add(adminPassword);
        if (sensitive.stream().anyMatch(log::contains)) {
            throw new AssertionError("A password, secret or token reached the logs");
        }
    }

    @Override
    public void close() {
        container.stop();
    }

    private Map<String, String> authorizationRequest(String client, String extraScope) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", client);
        query.put("redirect_uri", REDIRECT);
        query.put("scope", extraScope == null ? "openid" : "openid " + extraScope);
        query.put("state", random());
        return query;
    }

    private Tokens tokens(HttpResponse<String> response) {
        try {
            JsonNode body = JSON.readTree(response.body());
            String access = body.path("access_token").asText(null);
            String id = body.path("id_token").asText(null);
            if (access != null) {
                issued.add(access);
            }
            if (id != null) {
                issued.add(id);
            }
            return new Tokens(access, id, body.path("error").asText(null));
        } catch (IOException e) {
            throw new IllegalStateException("The token endpoint did not answer JSON: " + response.statusCode());
        }
    }

    private static String required(Tokens tokens) {
        if (tokens.access() == null) {
            throw new IllegalStateException("No token: " + tokens.error());
        }
        return tokens.access();
    }

    private static HttpRequest.Builder form(String url, Map<String, String> fields) {
        return HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(fields)));
    }

    private static String encode(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return http.send(request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException("Keycloak request failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("location").orElse("");
    }

    private static String parameter(String url, String name) {
        Matcher matcher = Pattern.compile("[?&]" + name + "=([^&#]+)").matcher(url);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String random() {
        byte[] bytes = new byte[32];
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
