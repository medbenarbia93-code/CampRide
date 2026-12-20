package tn.esprit.campride.user.keycloak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tn.esprit.campride.user.UserServiceApplication;

/** The running application as its callers see it: started on H2 where needed, and spoken to over real HTTP. */
public final class UserServiceApp {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final AtomicInteger DATABASES = new AtomicInteger();

    private UserServiceApp() {
    }

    /** The PRODUCTION application.yml, with H2 in place of MySQL (the full-stack tests use the real one). */
    public static ConfigurableApplicationContext startOnH2(String issuer, String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--spring.config.location=" + productionConfig(),
                "--spring.datasource.url=jdbc:h2:mem:keycloak_it_" + DATABASES.incrementAndGet()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.flyway.enabled=false",
                "--spring.jpa.hibernate.ddl-auto=create-drop",
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--spring.cloud.config.enabled=false",
                "--spring.cloud.config.import-check.enabled=false",
                "--eureka.client.enabled=false"));
        if (issuer != null) {
            args.add("--USER_KEYCLOAK_ISSUER_URI=" + issuer); // the variable production reads; null keeps its default
        }
        args.addAll(List.of(extra));
        return new SpringApplicationBuilder(UserServiceApplication.class).run(args.toArray(new String[0]));
    }

    public static String address(ConfigurableApplicationContext app) {
        return "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
    }

    private static HttpRequest request(String address, String method, String path, String token, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(address + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return request.build();
    }

    public static HttpResponse<String> call(String address, String method, String path, String token, String body) {
        try {
            return HTTP.send(request(address, method, path, token, body), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Without waiting and without a time limit of the caller's own. */
    static CompletableFuture<HttpResponse<String>> callAsync(String address, String method, String path, String token,
                                                             String body) {
        return HTTP.sendAsync(request(address, method, path, token, body), HttpResponse.BodyHandlers.ofString());
    }

    public static JsonNode json(String body) {
        try {
            return JSON.readTree(body);
        } catch (IOException e) {
            throw new IllegalStateException("Not JSON");
        }
    }

    public static JsonNode json(HttpResponse<String> response) {
        try {
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new IllegalStateException("The answer is not JSON: " + response.statusCode());
        }
    }

    public static JsonNode header(String token) {
        return part(token, 0);
    }

    public static JsonNode claims(String token) {
        return part(token, 1);
    }

    private static JsonNode part(String token, int index) {
        try {
            return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[index]));
        } catch (IOException e) {
            throw new IllegalStateException("Not a JWT"); // never quotes the token
        }
    }

    private static String productionConfig() {
        try {
            Enumeration<URL> all = UserServiceApp.class.getClassLoader().getResources("application.yml");
            while (all.hasMoreElements()) {
                URL url = all.nextElement();
                if (url.getPath().contains("/classes/") && !url.getPath().contains("/test-classes/")) {
                    return url.toExternalForm();
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("production application.yml not found on the classpath");
    }
}
