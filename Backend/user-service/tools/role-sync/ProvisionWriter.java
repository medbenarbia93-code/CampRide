import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * DEVELOPMENT ONLY (phase U7C.2). Provisions, on a disposable or isolated development Keycloak, the one client that
 * may write role assignments for tools/role-sync: {@code campride-role-sync-writer}. It holds NO administrative role.
 * Its whole power is a set of Keycloak fine-grained permissions (preview feature {@code admin-fine-grained-authz},
 * version 1, which the server must be started with): "map-roles" on users, and "map-role" on the roles MEMBRE,
 * CONDUCTEUR and ORGANISATEUR, granted by a policy that names this client alone. ADMINISTRATEUR is not granted.
 *
 * <p>It refuses anything but a loopback Keycloak: the preview feature is approved for disposable containers and
 * isolated development environments only, never for a shared Keycloak. It needs a Keycloak administrator, whose
 * credentials come from the environment (PROVISION_KC_ADMIN_USER, PROVISION_KC_ADMIN_PASSWORD[_FILE]); they are used
 * for the provisioning and are never given to tools/role-sync. The writer is created DISABLED: whoever operates
 * Keycloak enables it for one approved execution and disables it afterwards.
 *
 * <pre>
 *   provision-writer.sh provision --keycloak-url http://127.0.0.1:8180 --realm campride --accept-preview-feature [--secret-out FILE]
 *   provision-writer.sh enable    --keycloak-url ... --realm ...   (the writer can obtain tokens)
 *   provision-writer.sh disable   --keycloak-url ... --realm ...   (kill switch: no token, and live ones stop working)
 *   provision-writer.sh verify    --keycloak-url ... --realm ...   (reads the configuration, writes nothing)
 * </pre>
 *
 * Nothing printed or written contains a credential. The writer's secret goes to --secret-out (0600, never overwritten).
 */
public final class ProvisionWriter {

    static final String WRITER = "campride-role-sync-writer";
    static final String POLICY = "campride-role-sync-writer-only";
    static final List<String> GRANTED = List.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR");
    static final String DENIED = "ADMINISTRATEUR";

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    private final String base;
    private final String realm;
    private String token;

    private ProvisionWriter(String base, String realm) {
        this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.realm = realm;
    }

    static final class Refusal extends RuntimeException {
        final String code;

        Refusal(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (Refusal e) {
            System.err.println("REFUSED [" + e.code + "] " + e.getMessage());
            code = 4;
        } catch (IllegalStateException e) {
            System.err.println("ERROR " + e.getMessage());
            code = 1;
        } catch (RuntimeException e) {
            System.err.println("ERROR unexpected " + e.getClass().getSimpleName());
            code = 1;
        }
        System.exit(code);
    }

    static int run(String[] args) {
        if (args.length == 0 || !Set.of("provision", "enable", "disable", "verify").contains(args[0])) {
            throw new IllegalStateException("usage: ProvisionWriter (provision | enable | disable | verify) [options]");
        }
        String url = null;
        String realm = null;
        Path secretOut = null;
        boolean accepted = false;
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if (a.matches("--.*(secret|password|token|credential).*") && !a.equals("--secret-out")) {
                throw new Refusal("SECRET_ON_COMMAND_LINE", "secrets are never passed as arguments");
            }
            switch (a) {
                case "--accept-preview-feature" -> accepted = true;
                case "--keycloak-url" -> url = value(args, ++i);
                case "--realm" -> realm = value(args, ++i);
                case "--secret-out" -> secretOut = Path.of(value(args, ++i));
                default -> throw new IllegalStateException("unknown option");
            }
        }
        if (url == null || realm == null || !realm.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalStateException("--keycloak-url and --realm are required");
        }
        checkLoopback(url);
        if (args[0].equals("provision") && !accepted) {
            throw new Refusal("PREVIEW_NOT_ACCEPTED", "fine-grained admin permissions are a Keycloak PREVIEW feature, "
                    + "approved for disposable and isolated development servers only: pass --accept-preview-feature");
        }
        ProvisionWriter p = new ProvisionWriter(url, realm);
        p.signIn();
        return switch (args[0]) {
            case "provision" -> p.provision(secretOut);
            case "enable" -> p.setEnabled(true);
            case "disable" -> p.setEnabled(false);
            default -> p.verify();
        };
    }

    private static String value(String[] args, int i) {
        if (i >= args.length) {
            throw new IllegalStateException("an option is incomplete");
        }
        return args[i];
    }

    /** The preview feature never goes near a shared Keycloak: plain http to the loopback interface only. */
    static void checkLoopback(String url) {
        URI uri = URI.create(url);
        String host = uri.getHost();
        boolean loopback = host != null && (host.equals("localhost") || host.equals("[::1]") || host.equals("::1")
                || host.matches("127(\\.\\d{1,3}){3}"));
        if (!loopback || uri.getUserInfo() != null || uri.getQuery() != null
                || !(uri.getPath() == null || uri.getPath().isEmpty() || uri.getPath().equals("/"))) {
            throw new Refusal("NOT_A_LOCAL_DEVELOPMENT_SERVER", "this tool only provisions a Keycloak on the loopback "
                    + "interface (a disposable container or an isolated development server)");
        }
    }

    // ------------------------------------------------------------------------------------------------ commands

    private int provision(Path secretOut) {
        // 1. the writer client: confidential, client credentials only, no scope beyond its own, disabled
        JsonNode existing = firstClient(WRITER);
        if (existing == null) {
            ObjectNode client = JSON.createObjectNode();
            client.put("clientId", WRITER);
            client.put("name", "CampRide role synchronization (writer, fine-grained permissions only)");
            client.put("enabled", false);
            client.put("protocol", "openid-connect");
            client.put("publicClient", false);
            client.put("serviceAccountsEnabled", true);
            client.put("standardFlowEnabled", false);
            client.put("implicitFlowEnabled", false);
            client.put("directAccessGrantsEnabled", false);
            client.put("fullScopeAllowed", false);
            client.putObject("attributes").put("access.token.lifespan", "60");
            client.putArray("defaultClientScopes").add("basic").add("roles");
            client.putArray("optionalClientScopes");
            expect(call("POST", "/clients", client), 201, "creating the writer client");
            System.out.println("writer client created (disabled)");
            existing = firstClient(WRITER);
        } else {
            System.out.println("writer client already exists (left as it is: enabled=" + existing.path("enabled").asBoolean() + ")");
        }
        String writer = existing.path("id").asText();
        verifyNoAdministrativeRoles(writer);
        writeSecret(writer, secretOut);

        // 2. fine-grained permissions: users map-roles, then the three roles, by one policy naming this client only
        String rm = firstClient("realm-management").path("id").asText();
        ObjectNode users = (ObjectNode) expect(call("PUT", "/users-management-permissions",
                JSON.createObjectNode().put("enabled", true)), 200, "enabling the users permissions "
                + "(is Keycloak started with --features=admin-fine-grained-authz?)").body;
        String policy = ensurePolicy(rm, writer);
        attach(rm, users.path("scopePermissions").path("map-roles").asText(), policy, true);
        for (String role : GRANTED) {
            ObjectNode permissions = (ObjectNode) expect(call("PUT", "/roles-by-id/" + roleId(role)
                    + "/management/permissions", JSON.createObjectNode().put("enabled", true)), 200,
                    "enabling the permissions of " + role).body;
            attach(rm, permissions.path("scopePermissions").path("map-role").asText(), policy, true);
        }
        // ADMINISTRATEUR: never attached; removed if an earlier run or a hand left it there
        JsonNode admin = call("GET", "/roles-by-id/" + roleId(DENIED) + "/management/permissions", null).body;
        if (admin != null && admin.path("enabled").asBoolean(false)) {
            attach(rm, admin.path("scopePermissions").path("map-role").asText(), policy, false);
        }
        System.out.println("fine-grained permissions in place for " + GRANTED + "; none for " + DENIED);
        return verify();
    }

    private int setEnabled(boolean enabled) {
        JsonNode client = firstClient(WRITER);
        if (client == null) {
            throw new IllegalStateException("the writer client does not exist: provision first");
        }
        ObjectNode full = (ObjectNode) call("GET", "/clients/" + client.path("id").asText(), null).body; // never a partial body
        full.put("enabled", enabled);
        expect(call("PUT", "/clients/" + client.path("id").asText(), full), 204, "updating the writer client");
        System.out.println("writer " + (enabled ? "ENABLED: disable it when the execution is over" : "disabled"));
        return 0;
    }

    /** Reads, never writes. Exit 0 when the configuration is exactly the approved one, 3 otherwise. */
    private int verify() {
        List<String> problems = new ArrayList<>();
        JsonNode client = firstClient(WRITER);
        if (client == null) {
            System.out.println("MISSING writer client");
            return 3;
        }
        String writer = client.path("id").asText();
        if (client.path("publicClient").asBoolean(true) || !client.path("serviceAccountsEnabled").asBoolean(false)
                || client.path("standardFlowEnabled").asBoolean(true) || client.path("implicitFlowEnabled").asBoolean(true)
                || client.path("directAccessGrantsEnabled").asBoolean(true) || client.path("fullScopeAllowed").asBoolean(true)) {
            problems.add("CLIENT_SETTINGS");
        }
        try {
            verifyNoAdministrativeRoles(writer);
        } catch (Refusal e) {
            problems.add(e.code);
        }
        String rm = firstClient("realm-management").path("id").asText();
        JsonNode users = call("GET", "/users-management-permissions", null).body;
        if (users == null || !users.path("enabled").asBoolean(false)) {
            problems.add("USERS_PERMISSIONS_OFF");
        } else if (!attached(rm, users.path("scopePermissions").path("map-roles").asText(), policyId(rm))) {
            problems.add("USERS_MAP_ROLES_NOT_GRANTED");
        }
        for (String role : GRANTED) {
            JsonNode permissions = call("GET", "/roles-by-id/" + roleId(role) + "/management/permissions", null).body;
            if (permissions == null || !permissions.path("enabled").asBoolean(false)
                    || !attached(rm, permissions.path("scopePermissions").path("map-role").asText(), policyId(rm))) {
                problems.add("ROLE_NOT_GRANTED:" + role);
            }
        }
        JsonNode admin = call("GET", "/roles-by-id/" + roleId(DENIED) + "/management/permissions", null).body;
        if (admin != null && admin.path("enabled").asBoolean(false)
                && attached(rm, admin.path("scopePermissions").path("map-role").asText(), policyId(rm))) {
            problems.add("ADMINISTRATEUR_GRANTED");
        }
        System.out.println("writer enabled: " + client.path("enabled").asBoolean());
        System.out.println(problems.isEmpty() ? "configuration is the approved one" : "PROBLEMS " + problems);
        return problems.isEmpty() ? 0 : 3;
    }

    // ---------------------------------------------------------------------------------------------- the pieces

    private void verifyNoAdministrativeRoles(String writer) {
        JsonNode account = call("GET", "/clients/" + writer + "/service-account-user", null).body;
        if (account == null) {
            throw new Refusal("NO_SERVICE_ACCOUNT", "the writer has no service account");
        }
        JsonNode mappings = call("GET", "/users/" + account.path("id").asText() + "/role-mappings", null).body;
        if (mappings != null && mappings.path("clientMappings").size() > 0) {
            throw new Refusal("WRITER_HOLDS_CLIENT_ROLES", "the writer holds client roles: it must hold none");
        }
        Set<String> business = new TreeSet<>();
        if (mappings != null) {
            mappings.path("realmMappings").forEach(r -> {
                if (Set.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR").contains(r.path("name").asText())) {
                    business.add(r.path("name").asText());
                }
            });
        }
        if (!business.isEmpty()) {
            throw new Refusal("WRITER_HOLDS_BUSINESS_ROLES", "the writer holds CampRide roles: " + business);
        }
    }

    private String ensurePolicy(String rm, String writer) {
        String found = policyId(rm);
        ObjectNode body = JSON.createObjectNode();
        body.put("name", POLICY);
        body.put("type", "client");
        body.put("logic", "POSITIVE");
        body.put("decisionStrategy", "UNANIMOUS");
        body.putArray("clients").add(writer); // this client alone
        if (found == null) {
            expect(call("POST", "/clients/" + rm + "/authz/resource-server/policy/client", body), 201, "creating the policy");
            return policyId(rm);
        }
        body.put("id", found);
        expect(call("PUT", "/clients/" + rm + "/authz/resource-server/policy/client/" + found, body), 201, "updating the policy");
        return found;
    }

    private String policyId(String rm) {
        JsonNode list = call("GET", "/clients/" + rm + "/authz/resource-server/policy?name=" + enc(POLICY), null).body;
        if (list != null) {
            for (JsonNode p : list) {
                if (POLICY.equals(p.path("name").asText())) {
                    return p.path("id").asText();
                }
            }
        }
        return null;
    }

    private Set<String> associated(String rm, String permission) {
        Set<String> ids = new TreeSet<>();
        JsonNode list = call("GET", "/clients/" + rm + "/authz/resource-server/policy/" + permission
                + "/associatedPolicies", null).body;
        if (list != null) {
            list.forEach(p -> ids.add(p.path("id").asText()));
        }
        return ids;
    }

    private boolean attached(String rm, String permission, String policy) {
        return policy != null && !permission.isEmpty() && associated(rm, permission).contains(policy);
    }

    private void attach(String rm, String permission, String policy, boolean present) {
        if (permission.isEmpty()) {
            throw new IllegalStateException("a permission has no identifier");
        }
        JsonNode current = call("GET", "/clients/" + rm + "/authz/resource-server/permission/scope/" + permission, null).body;
        if (current == null) {
            throw new IllegalStateException("a permission cannot be read");
        }
        Set<String> policies = new TreeSet<>(associated(rm, permission));
        boolean changed = present ? policies.add(policy) : policies.remove(policy);
        if (!changed) {
            return;
        }
        ObjectNode body = (ObjectNode) current;
        ArrayNode list = body.putArray("policies");
        policies.forEach(list::add);
        expect(call("PUT", "/clients/" + rm + "/authz/resource-server/permission/scope/" + permission, body), 201,
                "updating a permission");
    }

    private String roleId(String name) {
        JsonNode role = call("GET", "/roles/" + name, null).body;
        if (role == null) {
            throw new IllegalStateException("the realm has no role " + name);
        }
        return role.path("id").asText();
    }

    private JsonNode firstClient(String clientId) {
        JsonNode list = call("GET", "/clients?clientId=" + enc(clientId), null).body;
        return list != null && list.size() > 0 ? list.get(0) : null;
    }

    private void writeSecret(String writer, Path out) {
        if (out == null) {
            return;
        }
        JsonNode secret = call("GET", "/clients/" + writer + "/client-secret", null).body;
        String value = secret == null ? "" : secret.path("value").asText("");
        if (value.isEmpty()) {
            throw new IllegalStateException("the writer has no secret");
        }
        try {
            Files.createDirectories(out.toAbsolutePath().getParent());
            Files.createFile(out, PosixFilePermissions.asFileAttribute(
                    Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)));
            Files.writeString(out, value + "\n", StandardCharsets.UTF_8);
            System.out.println("writer secret written to the file named by --secret-out (0600)");
        } catch (java.nio.file.FileAlreadyExistsException e) {
            throw new Refusal("SECRET_FILE_EXISTS", "--secret-out exists: a secret file is never overwritten");
        } catch (IOException e) {
            throw new IllegalStateException("the secret file cannot be written");
        }
    }

    // ------------------------------------------------------------------------------------------------- the HTTP

    record Answer(int status, JsonNode body) {
    }

    private static Answer expect(Answer answer, int status, String what) {
        if (answer.status < 200 || answer.status >= 300 || (status == 200 && answer.body == null)) {
            throw new IllegalStateException(what + " answered HTTP " + answer.status);
        }
        return answer;
    }

    private void signIn() {
        String user = System.getenv("PROVISION_KC_ADMIN_USER");
        String password = System.getenv("PROVISION_KC_ADMIN_PASSWORD");
        String file = System.getenv("PROVISION_KC_ADMIN_PASSWORD_FILE");
        try {
            if ((password == null || password.isEmpty()) && file != null && !file.isEmpty()) {
                password = Files.readString(Path.of(file), StandardCharsets.UTF_8).strip();
            }
        } catch (IOException e) {
            throw new IllegalStateException("PROVISION_KC_ADMIN_PASSWORD_FILE cannot be read");
        }
        if (user == null || user.isEmpty() || password == null || password.isEmpty()) {
            throw new IllegalStateException("PROVISION_KC_ADMIN_USER and PROVISION_KC_ADMIN_PASSWORD[_FILE] are required");
        }
        String form = "grant_type=password&client_id=admin-cli&username=" + enc(user) + "&password=" + enc(password);
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/realms/master/protocol/openid-connect/token"))
                .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        HttpResponse<String> response = send(request);
        try {
            token = response.statusCode() == 200 ? JSON.readTree(response.body()).path("access_token").asText("") : "";
        } catch (IOException e) {
            token = "";
        }
        if (token.isEmpty()) {
            throw new IllegalStateException("the administrator could not sign in (HTTP " + response.statusCode() + ")");
        }
    }

    private Answer call(String method, String path, JsonNode body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + "/admin/realms/" + realm + path))
                .timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + token)
                .header("Accept", "application/json");
        if (body != null) {
            request.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body.toString()));
        } else {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> response = send(request.build());
        JsonNode parsed = null;
        if (response.statusCode() == 200 && response.body() != null && !response.body().isBlank()) {
            try {
                parsed = JSON.readTree(response.body());
            } catch (IOException e) {
                throw new IllegalStateException("Keycloak answered something unreadable");
            }
        }
        return new Answer(response.statusCode(), parsed);
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException("Keycloak is unreachable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted");
        }
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
