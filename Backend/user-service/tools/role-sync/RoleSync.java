import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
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
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OPERATOR TOOL, READ ONLY (phase U7B): compares the business roles of user_db with the direct realm-role assignments
 * of Keycloak and writes a plan. It changes nothing, neither in Keycloak (it only ever issues GET requests, besides the
 * token request) nor in user_db (a SELECT-only account, a read-only session, and a refusal to run with any other
 * privilege). There is no apply command yet.
 *
 * <p>Not part of the service: it is never compiled, packaged or started by Maven, and the service never reads it. Run
 * it from Backend/user-service with the JDBC driver and Jackson on the class path (see tools/role-sync/rolesync.sh):
 * <pre>
 *   rolesync.sh check-access --keycloak-url URL --realm R --expect-issuer ISS --expect-database DB
 *   rolesync.sh plan         --keycloak-url URL --realm R --expect-issuer ISS --expect-database DB [--out FILE]
 *   rolesync.sh print-db-account-sql --database DB --account NAME [--host HOST]
 * </pre>
 * Secrets only ever come from the environment or from files readable by their owner alone: ROLESYNC_KC_CLIENT_ID,
 * ROLESYNC_KC_CLIENT_SECRET[_FILE], ROLESYNC_DB_URL, ROLESYNC_DB_USER, ROLESYNC_DB_PASSWORD[_FILE]. Nothing that is
 * printed or written contains a secret, a token, an e-mail address or a name.
 *
 * <p>Exit codes: 0 converged, 1 error, 2 differences (a plan was written), 3 blocked items need an operator,
 * 4 refused by a safeguard (wrong target, privileges, insecure transport...).
 */
public final class RoleSync {

    static final List<String> MANAGED = List.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR");
    static final String MEMBRE = "MEMBRE";
    static final String CONDUCTEUR = "CONDUCTEUR";
    static final String ADMINISTRATEUR = "ADMINISTRATEUR";
    /** What the synchronization client may hold in realm-management: view-users implies query-users and query-groups. */
    static final Set<String> READ_ONLY_ROLES = Set.of("view-users", "view-realm", "query-users", "query-groups");
    static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    static final String NIL = "00000000-0000-0000-0000-000000000000";
    static final int PLAN_MINUTES = 15;

    /** The user_db objects read, and the only columns of them. */
    static final Map<String, List<String>> READABLE = Map.of(
            "utilisateur", List.of("id", "keycloak_subject", "statut"),
            "attribution_role", List.of("utilisateur_id", "role_id"),
            "role", List.of("id", "code"),
            "initialisation_admin", List.of("id", "initialise_le"),
            "journal_administration", List.of("id", "date_action"),
            "flyway_schema_history", List.of("version", "success"));

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    /** A safeguard said no: exit 4. */
    static final class Refusal extends RuntimeException {
        final String code;

        Refusal(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** Something went wrong: exit 1. The message never carries a secret or a response body. */
    static final class Failure extends RuntimeException {
        Failure(String message) {
            super(message);
        }
    }

    // ------------------------------------------------------------------------------------------------------ main

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (Refusal e) {
            System.err.println("REFUSED [" + e.code + "] " + e.getMessage());
            code = 4;
        } catch (Failure e) {
            System.err.println("ERROR " + e.getMessage());
            code = 1;
        } catch (RuntimeException e) {
            System.err.println("ERROR unexpected " + e.getClass().getSimpleName()); // the type only
            code = 1;
        }
        System.exit(code);
    }

    record Options(String command, String keycloakUrl, String realm, String expectIssuer, String expectDatabase,
                   Path out, boolean overwrite, Set<String> subjects, int maxRemovals, boolean allowMissing,
                   boolean redact, String account, String host, String database, Path plan, boolean executing,
                   String approve, Set<String> acknowledged, Path lockFile, Path auditDir) {
        Options withScope(Set<String> newSubjects, int newMaxRemovals, boolean newAllowMissing) {
            return new Options(command, keycloakUrl, realm, expectIssuer, expectDatabase, out, overwrite, newSubjects,
                    newMaxRemovals, newAllowMissing, redact, account, host, database, plan, executing, approve, acknowledged,
                    lockFile, auditDir);
        }
    }

    static int run(String[] args) {
        Options o = parse(args);
        return switch (o.command()) {
            case "print-db-account-sql" -> {
                System.out.print(accountSql(o.database(), o.account(), o.host()));
                yield 0;
            }
            case "check-access" -> checkAccess(o);
            case "plan" -> plan(o);
            case "apply" -> apply(o);
            default -> throw new Failure("unknown command");
        };
    }

    static Options parse(String[] args) {
        if (args.length == 0) {
            throw new Failure("usage: RoleSync (check-access | plan | apply | print-db-account-sql) [options]; see the README");
        }
        String command = args[0];
        if (!Set.of("check-access", "plan", "apply", "print-db-account-sql").contains(command)) {
            throw new Failure("unknown command");
        }
        Map<String, String> values = new LinkedHashMap<>();
        Set<String> flags = new HashSet<>();
        Set<String> subjects = new TreeSet<>();
        Set<String> acknowledged = new TreeSet<>();
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if (!a.startsWith("--")) {
                throw new Failure("unexpected argument");
            }
            String name = a.substring(2);
            if (name.matches(".*(secret|password|token|credential).*")) {
                // a secret on the command line would show in the process list
                throw new Refusal("SECRET_ON_COMMAND_LINE",
                        "secrets are never passed as arguments: use the environment or a 0600 file");
            }
            if (Set.of("overwrite", "allow-missing-accounts", "redact", "execute").contains(name)) {
                flags.add(name);
                continue;
            }
            if (!Set.of("keycloak-url", "realm", "expect-issuer", "expect-database", "out", "subject", "max-removals",
                    "account", "host", "database", "plan", "approve", "lock-file", "audit-dir", "acknowledge-suspended")
                    .contains(name) || i + 1 >= args.length) {
                throw new Failure("unknown or incomplete option --" + (name.length() > 30 ? "?" : name));
            }
            String value = args[++i];
            if (name.equals("subject") || name.equals("acknowledge-suspended")) {
                if (!UUID.matcher(value).matches()) {
                    throw new Failure("--" + name + " must be a canonical lowercase UUID");
                }
                (name.equals("subject") ? subjects : acknowledged).add(value);
            } else if (values.put(name, value) != null) {
                throw new Failure("--" + name + " given twice");
            }
        }
        int maxRemovals = 5;
        if (values.containsKey("max-removals")) {
            try {
                maxRemovals = Integer.parseInt(values.get("max-removals"));
            } catch (NumberFormatException e) {
                throw new Failure("--max-removals must be a number");
            }
            if (maxRemovals < 0 || maxRemovals > 10000) {
                throw new Failure("--max-removals is out of range");
            }
        }
        Options o = new Options(command, values.get("keycloak-url"), values.get("realm"), values.get("expect-issuer"),
                values.get("expect-database"), values.containsKey("out") ? Path.of(values.get("out")) : null,
                flags.contains("overwrite"), subjects, maxRemovals, flags.contains("allow-missing-accounts"),
                flags.contains("redact"), values.get("account"), values.getOrDefault("host", "%"),
                values.get("database"), values.containsKey("plan") ? Path.of(values.get("plan")) : null,
                flags.contains("execute"), values.get("approve"), acknowledged,
                values.containsKey("lock-file") ? Path.of(values.get("lock-file")) : Path.of("tools", "role-sync", ".out", "apply.lock"),
                values.containsKey("audit-dir") ? Path.of(values.get("audit-dir")) : Path.of("tools", "role-sync", ".out"));
        if (command.equals("print-db-account-sql")) {
            require(o.database(), "--database");
            require(o.account(), "--account");
            return o;
        }
        require(o.keycloakUrl(), "--keycloak-url");
        require(o.realm(), "--realm");
        require(o.expectIssuer(), "--expect-issuer");
        require(o.expectDatabase(), "--expect-database"); // no default: the target is always named explicitly
        if (!o.realm().matches("[A-Za-z0-9._-]{1,64}")) {
            throw new Failure("--realm has an unexpected form");
        }
        if (!o.expectDatabase().matches("[A-Za-z0-9_]{1,64}")) {
            throw new Failure("--expect-database has an unexpected form");
        }
        checkTransport(o.keycloakUrl());
        if (command.equals("apply")) {
            if (o.plan() == null) {
                throw new Failure("--plan is required");
            }
            if (o.executing() && o.approve() == null) {
                throw new Failure("--execute needs --approve with the full fingerprint of the reviewed plan");
            }
            if (!o.executing() && (o.approve() != null || !o.acknowledged().isEmpty())) {
                throw new Failure("--approve and --acknowledge-suspended only apply with --execute");
            }
        }
        return o;
    }

    private static void require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new Failure(name + " is required");
        }
    }

    /** https anywhere; plain http only to the loopback interface itself, never by name resolution. */
    static void checkTransport(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new Failure("--keycloak-url is not a URL");
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getPath() == null || uri.getPath().isEmpty() || uri.getPath().equals("/"))) {
            throw new Failure("--keycloak-url must be scheme://host[:port] only");
        }
        if ("https".equals(scheme)) {
            return;
        }
        if (!"http".equals(scheme) || !isLoopback(host)) {
            throw new Refusal("INSECURE_TRANSPORT", "plain http is only accepted for the loopback interface");
        }
    }

    static boolean isLoopback(String host) {
        String h = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        return h.equals("localhost") || h.equals("::1") || h.matches("127(\\.\\d{1,3}){3}");
    }

    // ------------------------------------------------------------------------------------------------ secrets

    static String secret(String variable) {
        String direct = System.getenv(variable);
        String file = System.getenv(variable + "_FILE");
        if (direct != null && !direct.isEmpty() && file != null && !file.isEmpty()) {
            throw new Failure(variable + " and " + variable + "_FILE are both set");
        }
        if (direct != null && !direct.isEmpty()) {
            return direct;
        }
        if (file == null || file.isEmpty()) {
            throw new Failure(variable + " (or " + variable + "_FILE) is not set");
        }
        Path path = Path.of(file);
        try {
            if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
                if (permissions.stream().anyMatch(p -> p.name().startsWith("GROUP_") || p.name().startsWith("OTHERS_"))) {
                    throw new Refusal("SECRET_FILE_TOO_OPEN", variable + "_FILE must be readable by its owner only (0600)");
                }
            }
            String value = Files.readString(path, StandardCharsets.UTF_8).strip();
            if (value.isEmpty()) {
                throw new Failure(variable + "_FILE is empty");
            }
            return value;
        } catch (IOException e) {
            throw new Failure(variable + "_FILE cannot be read");
        }
    }

    static String environment(String variable) {
        String value = System.getenv(variable);
        if (value == null || value.isBlank()) {
            throw new Failure(variable + " is not set");
        }
        return value;
    }

    // ------------------------------------------------------------------------------------------------ Keycloak

    /** An answer of the administration API. The body of a refusal is never kept. */
    record Reply(int status, JsonNode body) {
        boolean ok() {
            return status == 200;
        }
    }

    /**
     * Read access to Keycloak. The only methods are GET on a closed list of paths, and the token request: nothing here
     * can create, change or delete anything.
     */
    static final class Keycloak {
        private final String base;
        private final String realm;
        private final String clientId;
        private final String clientSecret;
        private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
        private final Pattern allowed;
        private String token;
        private JsonNode claims;

        Keycloak(String url, String realm, String clientId, String clientSecret) {
            this.base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
            this.realm = realm;
            this.clientId = clientId;
            this.clientSecret = clientSecret;
            String r = Pattern.quote("/admin/realms/" + realm);
            String id = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
            this.allowed = Pattern.compile("^(" + Pattern.quote("/realms/" + realm + "/.well-known/openid-configuration")
                    + "|" + r
                    + "|" + r + "/roles/[A-Za-z0-9._-]{1,100}(/composites|/users\\?[A-Za-z0-9=&]{1,60})?"
                    + "|" + r + "/roles-by-id/" + id + "(/composites)?"
                    + "|" + r + "/users/" + id + "(/groups|/role-mappings|/role-mappings/realm/composite)?"
                    + "|" + r + "/groups/" + id + "(/role-mappings|/role-mappings/realm/composite)?"
                    + ")$");
        }

        JsonNode claims() {
            token();
            return claims;
        }

        private String token() {
            if (token == null) {
                refresh();
            }
            return token;
        }

        private void refresh() {
            String form = "grant_type=client_credentials&client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret);
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/realms/" + realm
                            + "/protocol/openid-connect/token")).timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();
            HttpResponse<String> response = send(request);
            if (response.statusCode() != 200) {
                throw new Failure("the token request was refused (HTTP " + response.statusCode() + ")");
            }
            try {
                token = JSON.readTree(response.body()).path("access_token").asText("");
                String[] parts = token.split("\\.");
                if (parts.length != 3) {
                    throw new Failure("the token endpoint did not return a token");
                }
                claims = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
            } catch (IOException | IllegalArgumentException e) {
                throw new Failure("the token endpoint answered something unreadable");
            }
        }

        /** GET on an allowed path. A 401 renews the token once; other statuses are returned for the caller to judge. */
        Reply get(String path) {
            String bare = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
            if (!allowed.matcher(path).matches() && !allowed.matcher(bare).matches()) {
                throw new IllegalStateException("path outside the read-only list");
            }
            for (int attempt = 0; ; attempt++) {
                HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                        .timeout(Duration.ofSeconds(20)).header("Accept", "application/json").GET();
                if (path.startsWith("/admin/")) {
                    request.header("Authorization", "Bearer " + token());
                }
                HttpResponse<String> response = send(request.build());
                if (response.statusCode() == 401 && attempt == 0 && path.startsWith("/admin/")) {
                    token = null;
                    continue;
                }
                JsonNode body = null;
                if (response.statusCode() == 200) {
                    try {
                        body = JSON.readTree(response.body());
                    } catch (IOException e) {
                        throw new Failure("Keycloak answered something unreadable");
                    }
                }
                return new Reply(response.statusCode(), body);
            }
        }

        private HttpResponse<String> send(HttpRequest request) {
            try {
                return http.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                throw new Failure("Keycloak is unreachable");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Failure("interrupted");
            }
        }

        private String admin(String suffix) {
            return "/admin/realms/" + realm + suffix;
        }

        /** 200 or 404 are answers; 403 means the client lacks a permission; anything else is an error. */
        JsonNode need(String path, String what) {
            Reply reply = get(path);
            if (reply.status() == 403) {
                throw new Refusal("MISSING_PERMISSION", "Keycloak denied " + what
                        + ": the client lacks a read permission (run check-access)");
            }
            if (!reply.ok()) {
                throw new Failure(what + " answered HTTP " + reply.status());
            }
            return reply.body();
        }

        JsonNode realmRepresentation() {
            return need(admin(""), "the realm");
        }

        String issuer() {
            Reply reply = get("/realms/" + realm + "/.well-known/openid-configuration");
            if (!reply.ok()) {
                throw new Failure("the realm's discovery document is unavailable (HTTP " + reply.status() + ")");
            }
            return reply.body().path("issuer").asText("");
        }

        /** A role by its identifier: null when there is none. Used to check, right before a write, which role it is. */
        JsonNode roleById(String id) {
            Reply reply = get(admin("/roles-by-id/" + id));
            if (reply.status() == 404) {
                return null;
            }
            if (reply.status() == 403) {
                throw new Refusal("MISSING_PERMISSION", "Keycloak denied the roles: the client lacks view-realm");
            }
            if (!reply.ok()) {
                throw new Failure("a role answered HTTP " + reply.status());
            }
            return reply.body();
        }

        /** Null when the role does not exist. */
        JsonNode role(String name) {
            Reply reply = get(admin("/roles/" + name));
            if (reply.status() == 404) {
                return null;
            }
            if (reply.status() == 403) {
                throw new Refusal("MISSING_PERMISSION", "Keycloak denied the roles: the client lacks view-realm");
            }
            if (!reply.ok()) {
                throw new Failure("a role answered HTTP " + reply.status());
            }
            return reply.body();
        }

        /** Subject -> enabled, of the users holding the role DIRECTLY. Nothing else of the representations is kept. */
        Map<String, Boolean> holders(String role) {
            Map<String, Boolean> holders = new TreeMap<>();
            int page = 100;
            for (int first = 0; first < 1_000_000; first += page) {
                JsonNode list = need(admin("/roles/" + role + "/users?briefRepresentation=true&first=" + first
                        + "&max=" + page), "the holders of a role");
                for (JsonNode user : list) {
                    holders.put(user.path("id").asText(), user.path("enabled").asBoolean(false));
                }
                if (list.size() < page) {
                    break;
                }
            }
            return holders;
        }

        /** Null when there is no such account. */
        JsonNode user(String subject) {
            Reply reply = get(admin("/users/" + subject));
            if (reply.status() == 404) {
                return null;
            }
            if (reply.status() == 403) {
                throw new Refusal("MISSING_PERMISSION", "Keycloak denied the users: the client lacks view-users");
            }
            if (!reply.ok()) {
                throw new Failure("an account answered HTTP " + reply.status());
            }
            return reply.body();
        }

        /** Effective realm role names (direct, composites, groups, default roles). Null when there is no account. */
        Set<String> effective(String subject) {
            Reply reply = get(admin("/users/" + subject + "/role-mappings/realm/composite"));
            if (reply.status() == 404) {
                return null;
            }
            if (!reply.ok()) {
                throw new Failure("the effective roles answered HTTP " + reply.status());
            }
            Set<String> names = new TreeSet<>();
            reply.body().forEach(role -> names.add(role.path("name").asText()));
            return names;
        }

        /** Role name -> identifier of the DIRECT realm-role assignments of an account. Null when there is no account. */
        Map<String, String> directRealmRoles(String subject) {
            Reply reply = get(admin("/users/" + subject + "/role-mappings"));
            if (reply.status() == 404) {
                return null;
            }
            if (!reply.ok()) {
                throw new Failure("the role mappings of an account answered HTTP " + reply.status());
            }
            Map<String, String> direct = new TreeMap<>();
            reply.body().path("realmMappings").forEach(r -> direct.put(r.path("name").asText(), r.path("id").asText()));
            return direct;
        }

        JsonNode mappings(String path, String what) {
            return need(admin(path), what);
        }

        JsonNode groupsOf(String subject) {
            return need(admin("/users/" + subject + "/groups"), "the groups of an account");
        }

        JsonNode group(String id) {
            return need(admin("/groups/" + id), "a group");
        }

        /** Effective realm roles of a group (its own, composites and client composites included). */
        Set<String> groupEffective(String id) {
            Set<String> names = new TreeSet<>();
            need(admin("/groups/" + id + "/role-mappings/realm/composite"), "the effective roles of a group")
                    .forEach(role -> names.add(role.path("name").asText()));
            return names;
        }

        JsonNode composites(String roleId) {
            return need(admin("/roles-by-id/" + roleId + "/composites"), "the composites of a role");
        }
    }

    static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** Keeps the claims check in one place: who this token is, and nothing it should not be. */
    static void verifyClient(Keycloak keycloak, String clientId, List<String> report) {
        JsonNode claims = keycloak.claims();
        if (!clientId.equals(claims.path("azp").asText())) {
            throw new Refusal("CLIENT_MISMATCH", "the token was not issued to the configured client");
        }
        Set<String> management = new TreeSet<>();
        claims.path("resource_access").path("realm-management").path("roles").forEach(r -> management.add(r.asText()));
        Set<String> excess = new TreeSet<>(management);
        excess.removeAll(READ_ONLY_ROLES);
        if (!excess.isEmpty()) {
            throw new Refusal("EXCESS_PRIVILEGES", "the client holds realm-management roles beyond reading: " + excess);
        }
        Set<String> business = new TreeSet<>();
        claims.path("realm_access").path("roles").forEach(r -> {
            if (MANAGED.contains(r.asText())) {
                business.add(r.asText());
            }
        });
        if (!business.isEmpty()) {
            throw new Refusal("BUSINESS_ROLES_ON_SYNC_CLIENT", "the synchronization client must hold no CampRide role: " + business);
        }
        Set<String> audience = new TreeSet<>();
        if (claims.path("aud").isArray()) {
            claims.path("aud").forEach(a -> audience.add(a.asText()));
        } else if (claims.has("aud")) {
            audience.add(claims.path("aud").asText());
        }
        audience.removeAll(Set.of("realm-management", "account", "broker"));
        if (!audience.isEmpty()) {
            throw new Refusal("AUDIENCE_NOT_ISOLATED", "the token is also usable against: " + audience
                    + " (use a dedicated client, not a business one)");
        }
        report.add("client roles in realm-management: " + management);
    }

    // ------------------------------------------------------------------------------------------------ database

    record Profile(String subject, String statut, Set<String> roles) {
    }

    record DbSnapshot(String database, String serverUuid, long flywayVersion, long flywayFailed, boolean markerPresent,
                      boolean markerConsumed, long journalEntries, String journalLatest, List<Profile> profiles) {
    }

    static final class Database implements AutoCloseable {
        private final Connection connection;

        Database() {
            String url = environment("ROLESYNC_DB_URL");
            if (!url.startsWith("jdbc:mysql://") || url.matches("(?i).*[?&;](user|password)=.*")) {
                throw new Failure("ROLESYNC_DB_URL must be a jdbc:mysql:// URL without credentials");
            }
            Properties properties = new Properties();
            properties.setProperty("user", environment("ROLESYNC_DB_USER"));
            properties.setProperty("password", secret("ROLESYNC_DB_PASSWORD"));
            properties.setProperty("connectTimeout", "5000");
            properties.setProperty("socketTimeout", "30000");
            properties.setProperty("allowMultiQueries", "false");
            try {
                connection = DriverManager.getConnection(url, properties);
                connection.setAutoCommit(false);
                connection.setReadOnly(true);
                connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            } catch (SQLException e) {
                throw new Failure("the database refused the connection (SQLState " + e.getSQLState() + ")");
            }
        }

        /** A named advisory lock of the server, held by this session: needs no privilege, writes nothing. */
        void acquireLock(String name) {
            try (java.sql.PreparedStatement s = connection.prepareStatement("SELECT GET_LOCK(?, 0)")) {
                s.setString(1, name);
                try (ResultSet rs = s.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) != 1) {
                        throw new Refusal("LOCK_HELD", "another synchronization execution holds the database lock");
                    }
                }
            } catch (SQLException e) {
                throw new Failure("the database lock cannot be taken (SQLState " + e.getSQLState() + ")");
            }
        }

        /** Still ours? A dropped connection or a released lock stops the execution. */
        void assertLockHeld(String name) {
            try (java.sql.PreparedStatement s = connection.prepareStatement("SELECT IS_USED_LOCK(?) = CONNECTION_ID()")) {
                s.setString(1, name);
                try (ResultSet rs = s.executeQuery()) {
                    if (!rs.next() || rs.getInt(1) != 1) {
                        throw new Halt("LOCK_LOST", "ownership of the database lock was lost");
                    }
                }
            } catch (SQLException e) {
                throw new Halt("LOCK_LOST", "ownership of the database lock cannot be confirmed");
            }
        }

        /** Accepts exactly SELECT on the columns the tool reads, in the expected database: nothing wider, nothing else. */
        void verifyReadOnly(String expectedDatabase) {
            List<String> grants = new ArrayList<>();
            try (Statement s = connection.createStatement(); ResultSet rs = s.executeQuery("SHOW GRANTS FOR CURRENT_USER()")) {
                while (rs.next()) {
                    grants.add(rs.getString(1));
                }
            } catch (SQLException e) {
                throw new Failure("the privileges could not be read (SQLState " + e.getSQLState() + ")");
            }
            checkGrants(grants, expectedDatabase);
        }

        /**
         * One consistent snapshot per call. Under REPEATABLE READ the snapshot lasts as long as the transaction, so
         * every call ends any open transaction first and ends its own with a commit: the next call can never be served
         * the previous call's snapshot.
         */
        DbSnapshot read(String expectedDatabase) {
            try {
                connection.rollback();
            } catch (SQLException e) {
                throw new Failure("user_db could not be read (SQLState " + e.getSQLState() + ")");
            }
            try (Statement s = connection.createStatement()) {
                String database;
                String serverUuid;
                try (ResultSet rs = s.executeQuery("SELECT DATABASE(), @@server_uuid")) {
                    rs.next();
                    database = rs.getString(1);
                    serverUuid = rs.getString(2);
                }
                if (!expectedDatabase.equals(database)) { // exact: DATABASE() is NULL when none is selected
                    throw new Refusal("WRONG_DATABASE", "the connected database is not the expected one");
                }
                long failed;
                long version;
                try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0")) {
                    rs.next();
                    failed = rs.getLong(1);
                }
                try (ResultSet rs = s.executeQuery("SELECT COALESCE(MAX(CAST(version AS UNSIGNED)), 0) "
                        + "FROM flyway_schema_history WHERE version IS NOT NULL AND success = 1")) {
                    rs.next();
                    version = rs.getLong(1);
                }
                if (failed > 0 || version < 4) {
                    throw new Refusal("SCHEMA_NOT_READY", "user_db has a failed migration or is below V4");
                }
                boolean present = false;
                boolean consumed = false;
                try (ResultSet rs = s.executeQuery("SELECT initialise_le IS NOT NULL FROM initialisation_admin WHERE id = 1")) {
                    if (rs.next()) {
                        present = true;
                        consumed = rs.getBoolean(1);
                    }
                }
                long entries;
                String latest;
                try (ResultSet rs = s.executeQuery("SELECT COUNT(id), MAX(date_action) FROM journal_administration")) {
                    rs.next();
                    entries = rs.getLong(1);
                    latest = rs.getString(2);
                }
                Map<String, Profile> profiles = new LinkedHashMap<>();
                try (ResultSet rs = s.executeQuery("SELECT u.keycloak_subject, u.statut, r.code FROM utilisateur u "
                        + "LEFT JOIN attribution_role a ON a.utilisateur_id = u.id LEFT JOIN role r ON r.id = a.role_id "
                        + "ORDER BY u.keycloak_subject, r.code")) {
                    while (rs.next()) {
                        Profile p = profiles.computeIfAbsent(rs.getString(1),
                                subject -> new Profile(subject, valueOf(rs), new TreeSet<>()));
                        if (rs.getString(3) != null) {
                            p.roles().add(rs.getString(3));
                        }
                    }
                }
                connection.commit();
                return new DbSnapshot(database, serverUuid, version, failed, present, consumed, entries, latest,
                        new ArrayList<>(profiles.values()));
            } catch (SQLException e) {
                throw new Failure("user_db could not be read (SQLState " + e.getSQLState() + ")");
            }
        }

        private static String valueOf(ResultSet rs) {
            try {
                return rs.getString(2);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void close() {
            try {
                connection.rollback();
                connection.close();
            } catch (SQLException e) {
                // nothing was written; nothing to report
            }
        }
    }

    /** Package-visible for the tests. */
    static void checkGrants(List<String> grants, String expectedDatabase) {
        Map<String, Set<String>> covered = new TreeMap<>();
        Pattern grant = Pattern.compile("^GRANT (.+) ON (.+) TO (.+?)( WITH GRANT OPTION)?$");
        Pattern object = Pattern.compile("^`([^`]+)`\\.`([^`]+)`$");
        for (String line : grants) {
            Matcher m = grant.matcher(line);
            if (!m.matches() || m.group(4) != null) {
                throw new Refusal("PRIVILEGES_NOT_READ_ONLY", "the database account has a privilege the tool does not recognise");
            }
            List<String> privileges = splitPrivileges(m.group(1));
            if (m.group(2).equals("*.*")) {
                if (!privileges.equals(List.of("USAGE"))) {
                    throw new Refusal("PRIVILEGES_NOT_READ_ONLY", "the database account has global privileges: "
                            + "use the dedicated read-only account (print-db-account-sql)");
                }
                continue;
            }
            Matcher o = object.matcher(m.group(2));
            if (!o.matches() || !o.group(1).equals(expectedDatabase) || !READABLE.containsKey(o.group(2))) {
                throw new Refusal("PRIVILEGES_NOT_READ_ONLY", "the database account has privileges outside the expected "
                        + "tables of the expected database");
            }
            for (String privilege : privileges) {
                Matcher p = Pattern.compile("^SELECT \\((.*)\\)$").matcher(privilege);
                if (!p.matches()) { // table-wide SELECT, or anything but SELECT, is more than the tool needs
                    throw new Refusal("PRIVILEGES_NOT_READ_ONLY", "the database account may do more than SELECT the "
                            + "columns the tool reads (" + o.group(2) + ")");
                }
                for (String column : p.group(1).split(",")) {
                    String name = column.strip().replace("`", "");
                    if (!READABLE.get(o.group(2)).contains(name)) {
                        throw new Refusal("PRIVILEGES_NOT_READ_ONLY", "the database account can read a column the tool "
                                + "does not need (" + o.group(2) + ")");
                    }
                    covered.computeIfAbsent(o.group(2), t -> new TreeSet<>()).add(name);
                }
            }
        }
        for (Map.Entry<String, List<String>> table : READABLE.entrySet()) {
            if (!covered.getOrDefault(table.getKey(), Set.of()).containsAll(table.getValue())) {
                throw new Refusal("MISSING_DB_PRIVILEGES", "the database account cannot read what the tool needs ("
                        + table.getKey() + "): create it with print-db-account-sql");
            }
        }
    }

    /** "SELECT (`a`, `b`), INSERT" -> ["SELECT (`a`, `b`)", "INSERT"]; plain privileges are upper-cased. */
    static List<String> splitPrivileges(String list) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        StringBuilder current = new StringBuilder();
        for (char c : list.toCharArray()) {
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }
            if (c == ',' && depth == 0) {
                parts.add(current.toString().strip());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString().strip());
        return parts.stream().map(p -> p.startsWith("SELECT (") ? p : p.toUpperCase()).toList();
    }

    static String accountSql(String database, String account, String host) {
        if (!database.matches("[A-Za-z0-9_]{1,64}") || !account.matches("[A-Za-z0-9_]{1,32}")
                || !host.matches("[A-Za-z0-9_.%:-]{1,60}")) {
            throw new Failure("--database, --account or --host has an unexpected form");
        }
        String who = "'" + account + "'@'" + host + "'";
        StringBuilder sql = new StringBuilder();
        sql.append("-- Read-only account of the role synchronization. Run it as a database administrator.\n")
                .append("-- The password is generated by MySQL and shown once, in the result of CREATE USER.\n")
                .append("-- Nothing here grants anything but SELECT on the columns the tool reads (no e-mail, name or phone).\n")
                .append("CREATE USER ").append(who).append(" IDENTIFIED BY RANDOM PASSWORD WITH MAX_USER_CONNECTIONS 2;\n");
        for (Map.Entry<String, List<String>> table : new TreeMap<>(READABLE).entrySet()) {
            sql.append("GRANT SELECT (").append(String.join(", ", table.getValue())).append(") ON `").append(database)
                    .append("`.`").append(table.getKey()).append("` TO ").append(who).append(";\n");
        }
        return sql.toString();
    }

    // -------------------------------------------------------------------------------------- snapshot collection

    private static Keycloak keycloak(Options o) {
        return new Keycloak(o.keycloakUrl(), o.realm(), environment("ROLESYNC_KC_CLIENT_ID"),
                secret("ROLESYNC_KC_CLIENT_SECRET"));
    }

    /** The checks that say whether this is the intended Keycloak. Returns the realm representation. */
    private static JsonNode verifyKeycloakTarget(Keycloak keycloak, Options o) {
        if (!o.expectIssuer().equals(keycloak.issuer())) {
            throw new Refusal("WRONG_ISSUER", "the realm's issuer is not the expected one");
        }
        verifyClient(keycloak, environment("ROLESYNC_KC_CLIENT_ID"), new ArrayList<>());
        JsonNode realm = keycloak.realmRepresentation();
        if (!o.realm().equals(realm.path("realm").asText())) {
            throw new Refusal("WRONG_REALM", "the realm's name is not the expected one");
        }
        return realm;
    }

    private static Database database(Options o) {
        Database database = new Database();
        try {
            database.verifyReadOnly(o.expectDatabase());
            return database;
        } catch (RuntimeException e) {
            database.close();
            throw e;
        }
    }

    // ---- check-access

    static int checkAccess(Options o) {
        List<String> lines = new ArrayList<>();
        Keycloak keycloak = keycloak(o);
        if (!o.expectIssuer().equals(keycloak.issuer())) {
            throw new Refusal("WRONG_ISSUER", "the realm's issuer is not the expected one");
        }
        verifyClient(keycloak, environment("ROLESYNC_KC_CLIENT_ID"), lines);
        String realm = "/admin/realms/" + o.realm();
        String[][] probes = {
                {"realm", realm}, {"role", realm + "/roles/MEMBRE"}, {"role composites", realm + "/roles/MEMBRE/composites"},
                {"role holders", realm + "/roles/MEMBRE/users?briefRepresentation=true&first=0&max=1"},
                {"composites by id", realm + "/roles-by-id/" + NIL + "/composites"},
                {"account", realm + "/users/" + NIL}, {"account role mappings", realm + "/users/" + NIL + "/role-mappings"},
                {"account effective roles", realm + "/users/" + NIL + "/role-mappings/realm/composite"},
                {"account groups", realm + "/users/" + NIL + "/groups"}, {"group", realm + "/groups/" + NIL},
                {"group role mappings", realm + "/groups/" + NIL + "/role-mappings"},
                {"group effective roles", realm + "/groups/" + NIL + "/role-mappings/realm/composite"}};
        List<String> denied = new ArrayList<>();
        for (String[] probe : probes) {
            Reply reply = keycloak.get(probe[1]);
            boolean fine = reply.status() == 200 || reply.status() == 404; // 404: authorised, and nobody has the nil id
            lines.add((fine ? "OK     " : "DENIED ") + probe[0] + " (HTTP " + reply.status() + ")");
            if (!fine) {
                denied.add(probe[0]);
            }
        }
        if (!denied.isEmpty()) {
            lines.forEach(System.out::println);
            throw new Refusal("MISSING_PERMISSION", "the client lacks permissions for: " + denied
                    + " (it needs view-users and view-realm, nothing else)");
        }
        JsonNode realmRepresentation = keycloak.realmRepresentation();
        if (!o.realm().equals(realmRepresentation.path("realm").asText())) {
            throw new Refusal("WRONG_REALM", "the realm's name is not the expected one");
        }
        try (Database database = database(o)) {
            DbSnapshot snapshot = database.read(o.expectDatabase());
            lines.add("OK     database " + snapshot.database() + " (read-only account, schema V" + snapshot.flywayVersion()
                    + ", " + snapshot.profiles().size() + " profiles)");
        }
        lines.forEach(System.out::println);
        System.out.println("check-access: the client is read-only and sufficient; the target matches");
        return 0;
    }

    // ---- apply (phase U7C.2): additions of MEMBRE, CONDUCTEUR and ORGANISATEUR, nothing else

    static final int APPLY_MAX_AGE_MINUTES = 10;
    static final int APPLY_MAX_OPERATIONS = 50;
    static final int WRITER_MAX_TOKEN_SECONDS = 120;
    /** The only roles this tool ever writes. ADMINISTRATEUR and every removal belong to a later phase. */
    static final Set<String> WRITABLE = Set.of(MEMBRE, CONDUCTEUR, "ORGANISATEUR");

    record PlannedOp(int id, String subject, String role) {
    }

    record Outcome(int id, String subject, String role, String result, int http) {
    }

    /** The run stops here, with a code for the report. Nothing further is attempted. */
    static final class Halt extends RuntimeException {
        final String code;

        Halt(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** The answer to a write is unknown (timeout, connection reset): the outcome is established by reading, never assumed. */
    static final class Uncertain extends RuntimeException {
        Uncertain() {
            super("the outcome of a write is unknown");
        }
    }

    /** What an operator approves: a hash of the whole plan as it was reviewed (itself excluded). */
    static String fingerprint(ObjectNode report) {
        ObjectNode copy = report.deepCopy();
        copy.remove("planFingerprint");
        return sha256(canonical(copy));
    }

    /**
     * The only code that can change Keycloak. It signs in with its own client, and can issue exactly one kind of request:
     * a POST that adds one realm role to one user, to the one realm, with the identifier and the name of one of the three
     * allowed roles. There is no other method here, so a removal cannot be issued by this class, whatever the plan says.
     */
    static final class Writer {
        private final String base;
        private final String realm;
        private final String clientId;
        private final String clientSecret;
        private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
        private final Pattern target;
        private String token;
        private JsonNode claims;

        Writer(String url, String realm, String clientId, String clientSecret) {
            this.base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
            this.realm = realm;
            this.clientId = clientId;
            this.clientSecret = clientSecret;
            this.target = Pattern.compile("^" + Pattern.quote("/admin/realms/" + realm + "/users/")
                    + "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/role-mappings/realm$");
        }

        JsonNode claims() {
            if (token == null) {
                refresh();
            }
            return claims;
        }

        private void refresh() {
            String form = "grant_type=client_credentials&client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret);
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/realms/" + realm
                            + "/protocol/openid-connect/token")).timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();
            HttpResponse<String> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                throw new Failure("Keycloak is unreachable");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Failure("interrupted");
            }
            if (response.statusCode() != 200) {
                throw new Failure("the writer's token request was refused (HTTP " + response.statusCode() + ")");
            }
            try {
                String fresh = JSON.readTree(response.body()).path("access_token").asText("");
                String[] parts = fresh.split("\\.");
                if (parts.length != 3) {
                    throw new Failure("the token endpoint did not return a token");
                }
                claims = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
                token = fresh;
            } catch (IOException | IllegalArgumentException e) {
                throw new Failure("the token endpoint answered something unreadable");
            }
        }

        /**
         * Adds one direct realm role. Returns the HTTP status; a lost answer is {@link Uncertain}. A 401 renews the token
         * once (the request is idempotent). Nothing of the response body is kept.
         */
        int addRealmRole(String subject, String roleId, String roleName) {
            if (roleName == null || roleId == null || subject == null || !WRITABLE.contains(roleName)
                    || !UUID.matcher(roleId).matches() || !UUID.matcher(subject).matches()) {
                throw new IllegalStateException("not a permitted write");
            }
            String path = "/admin/realms/" + realm + "/users/" + subject + "/role-mappings/realm";
            if (!target.matcher(path).matches()) {
                throw new IllegalStateException("not a permitted write");
            }
            ArrayNode body = JSON.createArrayNode();
            body.addObject().put("id", roleId).put("name", roleName);
            for (int attempt = 0; ; attempt++) {
                if (token == null) {
                    refresh();
                }
                HttpRequest request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20))
                        .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
                int status;
                try {
                    status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                } catch (IOException e) {
                    throw new Uncertain();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Failure("interrupted");
                }
                if (status == 401 && attempt == 0) {
                    token = null;
                    continue;
                }
                return status;
            }
        }
    }

    /** The writer must be nothing but a credential for the three mappings: no role of any kind, no audience. */
    static void verifyWriter(Writer writer, String writerClientId, String readerClientId) {
        if (writerClientId.equals(readerClientId)) {
            throw new Refusal("WRITER_IS_READER", "the writer must be a client of its own, not the read-only client");
        }
        JsonNode claims = writer.claims();
        if (!writerClientId.equals(claims.path("azp").asText())) {
            throw new Refusal("CLIENT_MISMATCH", "the writer token was not issued to the configured client");
        }
        if (claims.path("resource_access").size() > 0) {
            throw new Refusal("WRITER_EXCESS_PRIVILEGES", "the writer holds client roles: it must hold none "
                    + "(its power comes from the fine-grained permissions, not from realm-management)");
        }
        Set<String> business = new TreeSet<>();
        claims.path("realm_access").path("roles").forEach(r -> {
            if (MANAGED.contains(r.asText())) {
                business.add(r.asText());
            }
        });
        if (!business.isEmpty()) {
            throw new Refusal("BUSINESS_ROLES_ON_SYNC_CLIENT", "the writer must hold no CampRide role: " + business);
        }
        if (claims.has("aud") && claims.path("aud").size() + (claims.path("aud").isArray() ? 0 : 1) > 0) {
            throw new Refusal("AUDIENCE_NOT_ISOLATED", "the writer token must carry no audience");
        }
        long lifetime = claims.path("exp").asLong(0) - claims.path("iat").asLong(0);
        if (lifetime <= 0 || lifetime > WRITER_MAX_TOKEN_SECONDS) {
            throw new Refusal("WRITER_TOKEN_TOO_LONG", "the writer's tokens must live at most " + WRITER_MAX_TOKEN_SECONDS
                    + " seconds");
        }
    }

    /** One execution at a time on this machine, and ownership that is checked again before every write. */
    static final class LocalLock implements AutoCloseable {
        private final java.nio.channels.FileChannel channel;
        private final java.nio.channels.FileLock lock;
        private final Path path;
        private final Object fileKey;

        private LocalLock(java.nio.channels.FileChannel channel, java.nio.channels.FileLock lock, Path path, Object fileKey) {
            this.channel = channel;
            this.lock = lock;
            this.path = path;
            this.fileKey = fileKey;
        }

        static LocalLock acquire(Path file) {
            try {
                Path absolute = file.toAbsolutePath();
                Files.createDirectories(absolute.getParent());
                java.nio.channels.FileChannel channel;
                try {
                    channel = java.nio.channels.FileChannel.open(absolute, java.nio.file.StandardOpenOption.CREATE,
                            java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.READ);
                    try {
                        Files.setPosixFilePermissions(absolute, Set.of(PosixFilePermission.OWNER_READ,
                                PosixFilePermission.OWNER_WRITE));
                    } catch (UnsupportedOperationException e) {
                        // no POSIX permissions here
                    }
                } catch (IOException e) {
                    throw new Failure("the execution lock cannot be opened");
                }
                java.nio.channels.FileLock lock;
                try {
                    lock = channel.tryLock();
                } catch (java.nio.channels.OverlappingFileLockException e) {
                    lock = null;
                } catch (IOException e) {
                    channel.close();
                    throw new Failure("the execution lock cannot be taken");
                }
                if (lock == null) {
                    channel.close();
                    throw new Refusal("LOCK_HELD", "another synchronization execution is running");
                }
                return new LocalLock(channel, lock, absolute, Files.readAttributes(absolute,
                        java.nio.file.attribute.BasicFileAttributes.class).fileKey());
            } catch (IOException e) {
                throw new Failure("the execution lock cannot be taken");
            }
        }

        /** Lost means: released, closed, or the file replaced by another one. Nothing more is written then. */
        void assertHeld() {
            try {
                Object now = Files.exists(path) ? Files.readAttributes(path,
                        java.nio.file.attribute.BasicFileAttributes.class).fileKey() : null;
                if (!lock.isValid() || !channel.isOpen() || !java.util.Objects.equals(fileKey, now)) {
                    throw new Halt("LOCK_LOST", "ownership of the execution lock was lost");
                }
            } catch (IOException e) {
                throw new Halt("LOCK_LOST", "ownership of the execution lock cannot be confirmed");
            }
        }

        @Override
        public void close() {
            try {
                lock.release();
                channel.close();
            } catch (IOException e) {
                // the lock disappears with the process anyway
            }
        }
    }

    static String lockName(String database) {
        return "rolesync-" + sha256(database).substring(0, 32);
    }

    /** The plan file, checked as a document: a file of this tool, unmodified, of a supported version. */
    static ObjectNode loadPlan(Path file) {
        byte[] bytes;
        try {
            if (!Files.isRegularFile(file)) {
                throw new Failure("the plan file does not exist");
            }
            if (file.getFileSystem().supportedFileAttributeViews().contains("posix")
                    && Files.getPosixFilePermissions(file).stream()
                    .anyMatch(p -> p.name().startsWith("GROUP_") || p.name().startsWith("OTHERS_"))) {
                throw new Refusal("PLAN_FILE_TOO_OPEN", "the plan must be readable by its owner only (0600)");
            }
            if (Files.size(file) > (1 << 20)) {
                throw new Refusal("PLAN_UNREADABLE", "the plan file is too large");
            }
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            throw new Failure("the plan file cannot be read");
        }
        JsonNode node;
        try {
            node = JSON.readTree(bytes);
        } catch (IOException e) {
            throw new Refusal("PLAN_UNREADABLE", "the plan file is not valid JSON");
        }
        if (!(node instanceof ObjectNode plan) || !"role-sync".equals(plan.path("tool").asText())) {
            throw new Refusal("PLAN_UNREADABLE", "this is not a plan of this tool");
        }
        if (plan.path("schemaVersion").asInt(0) != 2) {
            throw new Refusal("PLAN_SCHEMA_UNSUPPORTED", "only plans of schema version 2 can be applied: make a new plan");
        }
        if (!UUID.matcher(plan.path("planId").asText()).matches()
                || !plan.path("planFingerprint").asText().matches("[0-9a-f]{64}")
                || !plan.path("planFingerprint").asText().equals(fingerprint(plan))) {
            throw new Refusal("PLAN_MODIFIED", "the plan does not match its fingerprint: it was edited or damaged");
        }
        return plan;
    }

    static void checkPlanTarget(ObjectNode plan, Options o) {
        JsonNode target = plan.path("target");
        if (!o.realm().equals(target.path("realm").asText()) || !o.expectIssuer().equals(target.path("issuer").asText())
                || !o.expectDatabase().equals(target.path("database").asText())) {
            throw new Refusal("PLAN_TARGET_MISMATCH", "the plan was made for another realm, issuer or database");
        }
    }

    /** At most ten minutes old, never from the future, and never past its own expiry. */
    static Instant planDeadline(ObjectNode plan, Instant now) {
        Instant generated;
        Instant expires;
        try {
            generated = Instant.parse(plan.path("generatedAt").asText());
            expires = Instant.parse(plan.path("expiresAt").asText());
        } catch (java.time.format.DateTimeParseException e) {
            throw new Refusal("PLAN_UNREADABLE", "the plan has no valid dates");
        }
        if (generated.isAfter(now.plusSeconds(60))) {
            throw new Refusal("PLAN_FROM_THE_FUTURE", "the plan is dated in the future");
        }
        Instant deadline = generated.plus(Duration.ofMinutes(APPLY_MAX_AGE_MINUTES));
        if (expires.isBefore(deadline)) {
            deadline = expires;
        }
        if (now.isAfter(deadline)) {
            throw new Refusal("PLAN_EXPIRED", "the plan is too old to apply (at most " + APPLY_MAX_AGE_MINUTES
                    + " minutes): make a new one");
        }
        return deadline;
    }

    /** Separates what this phase may do from what it must leave: every other operation is reported and left alone. */
    static void classify(ObjectNode plan, List<PlannedOp> executable, List<Outcome> deferred) {
        Set<String> seen = new HashSet<>();
        for (JsonNode op : plan.path("operations")) {
            String subject = op.path("subject").asText();
            String action = op.path("action").asText();
            String role = op.path("role").asText();
            if (!UUID.matcher(subject).matches() || !MANAGED.contains(role) || !Set.of("ADD", "REMOVE").contains(action)
                    || !op.path("id").canConvertToInt() || !seen.add(action + "/" + role + "/" + subject)) {
                throw new Refusal("PLAN_UNREADABLE", "an operation of the plan is malformed or repeated");
            }
            int id = op.path("id").asInt();
            if (action.equals("ADD") && WRITABLE.contains(role)) {
                executable.add(new PlannedOp(id, subject, role));
            } else if (action.equals("ADD")) {
                deferred.add(new Outcome(id, subject, role, "DEFERRED_ADMINISTRATOR", 0));
            } else {
                deferred.add(new Outcome(id, subject, role, "DEFERRED_REMOVAL", 0));
            }
        }
    }

    /** The plan, recomputed from scratch, must be the plan that was reviewed: same world, same operations. */
    static void confirmRecomputation(ObjectNode plan, Built fresh) {
        JsonNode a = plan.path("target");
        JsonNode b = fresh.report().path("target");
        for (String field : List.of("realm", "issuer", "realmId", "database", "databaseServerUuid", "flywayVersion")) {
            if (!a.path(field).asText().equals(b.path(field).asText())) { // as text: 4 read from a file is not 4L
                throw new Refusal("TARGET_CHANGED", "the target is not the one the plan was made for (" + field + ")");
            }
        }
        if (!canonical(a.path("roles")).equals(canonical(b.path("roles")))) {
            throw new Refusal("ROLE_IDENTITY_CHANGED", "a role of the target is not the one the plan was made with");
        }
        if (!plan.path("baseline").path("fingerprint").equals(fresh.report().path("baseline").path("fingerprint"))
                || !canonical(plan.path("operations")).equals(canonical(fresh.report().path("operations")))) {
            throw new Refusal("PLAN_STALE", "user_db or Keycloak changed since the plan was made: make a new plan");
        }
    }

    static Options scopeOf(ObjectNode plan, Options o) {
        JsonNode scope = plan.path("scope");
        Set<String> subjects = new TreeSet<>();
        for (JsonNode s : scope.path("subjects")) {
            if (!UUID.matcher(s.asText()).matches()) {
                throw new Refusal("PLAN_UNREADABLE", "the plan's scope is malformed");
            }
            subjects.add(s.asText());
        }
        int maxRemovals = scope.path("maxRemovals").asInt(5);
        if (maxRemovals < 0 || maxRemovals > 10000) {
            throw new Refusal("PLAN_UNREADABLE", "the plan's scope is malformed");
        }
        return o.withScope(subjects, maxRemovals, scope.path("allowMissingAccounts").asBoolean(false));
    }

    static int apply(Options o) {
        Instant started = Instant.now();
        ObjectNode plan = loadPlan(o.plan());
        checkPlanTarget(plan, o);
        Instant deadline = planDeadline(plan, started);
        String planId = plan.path("planId").asText();
        String fingerprint = plan.path("planFingerprint").asText();
        if (o.executing() && !fingerprint.equals(o.approve())) {
            throw new Refusal("APPROVAL_MISMATCH", "--approve must be the full fingerprint of the plan that was reviewed");
        }
        List<PlannedOp> executable = new ArrayList<>();
        List<Outcome> deferred = new ArrayList<>();
        classify(plan, executable, deferred);
        if (executable.size() > APPLY_MAX_OPERATIONS) {
            throw new Refusal("TOO_MANY_OPERATIONS", executable.size() + " additions exceed the limit of "
                    + APPLY_MAX_OPERATIONS + " per execution: nothing is truncated, narrow the plan with --subject");
        }
        Path ledger = o.auditDir().resolve("apply-" + planId + ".started");
        Path report = o.auditDir().resolve("apply-" + planId + ".json");
        if (o.executing() && (Files.exists(ledger) || Files.exists(report))) {
            throw new Refusal("PLAN_ALREADY_EXECUTED", "this plan was already used: an execution is never repeated, "
                    + "make a new plan");
        }
        Options scoped = scopeOf(plan, o);
        Keycloak keycloak = keycloak(o);
        Writer writer = null;
        List<Outcome> outcomes = new ArrayList<>();
        Set<String> acknowledgedUsed = new TreeSet<>();
        String stopCode = null;
        RuntimeException failure = null;
        boolean claimed = false;
        LocalLock localLock = o.executing() ? LocalLock.acquire(o.lockFile()) : null;
        try {
            JsonNode realm = verifyKeycloakTarget(keycloak, o);
            try (Database database = database(o)) {
                if (o.executing()) {
                    database.acquireLock(lockName(o.expectDatabase()));
                }
                Built fresh = buildPlan(scoped, keycloak, realm, database, Instant.now());
                confirmRecomputation(plan, fresh);
                Map<String, String> statuses = new TreeMap<>();
                fresh.db().profiles().forEach(p -> statuses.put(p.subject(), p.statut()));
                Map<String, String> roleIds = new TreeMap<>();
                plan.path("target").path("roles").fields().forEachRemaining(e -> roleIds.put(e.getKey(), e.getValue().asText()));

                List<PlannedOp> toWrite = new ArrayList<>();
                for (PlannedOp op : executable) {
                    boolean suspended = !"ACTIF".equals(statuses.get(op.subject()));
                    if (!roleIds.containsKey(op.role())) {
                        throw new Refusal("ROLE_IDENTITY_CHANGED", "the plan has no identity for " + op.role());
                    }
                    if (suspended && !o.acknowledged().contains(op.subject())) {
                        outcomes.add(new Outcome(op.id(), op.subject(), op.role(), "SKIPPED_SUSPENDED", 0));
                    } else {
                        if (suspended) {
                            acknowledgedUsed.add(op.subject());
                        }
                        toWrite.add(op);
                    }
                }
                if (!acknowledgedUsed.equals(o.acknowledged())) {
                    throw new Refusal("ACKNOWLEDGEMENT_UNUSED", "--acknowledge-suspended names an account that has no "
                            + "pending addition while suspended");
                }
                if (!o.executing()) {
                    return dryRun(plan, toWrite, outcomes, deferred, deadline, o.redact());
                }
                if (toWrite.isEmpty()) {
                    System.out.println("Nothing to write.");
                } else {
                    writer = new Writer(o.keycloakUrl(), o.realm(), environment("ROLESYNC_WRITER_CLIENT_ID"),
                            secret("ROLESYNC_WRITER_CLIENT_SECRET"));
                    verifyWriter(writer, environment("ROLESYNC_WRITER_CLIENT_ID"), environment("ROLESYNC_KC_CLIENT_ID"));
                }
                claimLedger(ledger);
                claimed = true;
                try {
                    for (PlannedOp op : toWrite) {
                        outcomes.add(writeOne(op, plan, roleIds.get(op.role()), statuses.get(op.subject()), keycloak, writer,
                                database, localLock, scoped, deadline));
                    }
                } catch (Halt h) {
                    stopCode = h.code;
                    failure = new Failure("stopped: " + h.code + " (" + h.getMessage() + ")");
                } catch (RuntimeException e) {
                    stopCode = e instanceof Refusal r ? r.code : "ERROR";
                    failure = e;
                }
                Set<Integer> done = new HashSet<>();
                outcomes.forEach(out -> done.add(out.id()));
                for (PlannedOp op : toWrite) {
                    if (!done.contains(op.id())) {
                        outcomes.add(new Outcome(op.id(), op.subject(), op.role(), "NOT_ATTEMPTED", 0));
                    }
                }
            }
        } finally {
            if (localLock != null) {
                localLock.close();
            }
        }
        if (claimed) {
            writeAudit(report, plan, started, stopCode, outcomes, deferred);
        }
        if (failure != null) {
            throw failure;
        }
        outcomes.sort(Comparator.comparingInt(Outcome::id));
        for (Outcome out : outcomes) {
            System.out.println("  " + out.result() + " " + out.role() + " " + shown(out.subject(), o.redact()));
        }
        long applied = outcomes.stream().filter(out -> out.result().startsWith("ADDED") || out.result().equals("ALREADY_PRESENT"))
                .count();
        System.out.println("Executed: " + applied + " of " + outcomes.size() + " additions confirmed; "
                + deferred.size() + " operations left to a later phase. Report: " + report);
        return applied == outcomes.size() && deferred.isEmpty() ? 0 : 2;
    }

    private static int dryRun(ObjectNode plan, List<PlannedOp> toWrite, List<Outcome> skipped, List<Outcome> deferred,
                              Instant deadline, boolean redact) {
        System.out.println("DRY RUN: nothing is written. Plan " + plan.path("planId").asText() + " is valid until " + deadline);
        System.out.println("Fingerprint to approve: " + plan.path("planFingerprint").asText());
        for (PlannedOp op : toWrite) {
            System.out.println("  WOULD ADD " + op.role() + " " + shown(op.subject(), redact));
        }
        for (Outcome out : skipped) {
            System.out.println("  " + out.result() + " " + out.role() + " " + shown(out.subject(), redact)
                    + " (add --acknowledge-suspended " + shown(out.subject(), redact) + " to include it)");
        }
        for (Outcome out : deferred) {
            System.out.println("  " + out.result() + " " + out.role() + " " + shown(out.subject(), redact));
        }
        System.out.println("The recomputation matches the plan. To write: --execute --approve <fingerprint>.");
        return !toWrite.isEmpty() ? 2 : skipped.isEmpty() && deferred.isEmpty() ? 0 : 3;
    }

    /** Created exclusively: the second execution of a plan can not start, whoever runs it. */
    private static void claimLedger(Path ledger) {
        try {
            Files.createDirectories(ledger.toAbsolutePath().getParent());
            try {
                Files.createFile(ledger, PosixFilePermissions.asFileAttribute(
                        Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)));
            } catch (UnsupportedOperationException e) {
                Files.createFile(ledger);
            }
            Files.writeString(ledger, "started " + Instant.now() + "\n");
        } catch (java.nio.file.FileAlreadyExistsException e) {
            throw new Refusal("PLAN_ALREADY_EXECUTED", "this plan was already used");
        } catch (IOException e) {
            throw new Failure("the execution record cannot be created: nothing was written");
        }
    }

    /** Everything that is checked, and then done, for one addition. Throws Halt at the first thing that is not as expected. */
    private static Outcome writeOne(PlannedOp op, ObjectNode plan, String roleId, String statut, Keycloak keycloak,
                                    Writer writer, Database database, LocalLock localLock, Options o, Instant deadline) {
        if (Instant.now().isAfter(deadline)) {
            throw new Halt("PLAN_EXPIRED", "the plan expired during the execution");
        }
        localLock.assertHeld();
        database.assertLockHeld(lockName(o.expectDatabase()));

        JsonNode role = keycloak.roleById(roleId);
        if (role == null || !op.role().equals(role.path("name").asText()) || !roleId.equals(role.path("id").asText())) {
            throw new Halt("ROLE_IDENTITY_CHANGED", "a role is no longer the one the plan was made with");
        }
        if (role.path("composite").asBoolean(true)) {
            throw new Halt("ROLE_IS_COMPOSITE", "a role to assign has become composite");
        }
        DbSnapshot db = database.read(o.expectDatabase());
        if (!db.serverUuid().equals(plan.path("target").path("databaseServerUuid").asText())) {
            throw new Halt("TARGET_CHANGED", "the database server is not the one of the plan");
        }
        Profile profile = db.profiles().stream().filter(p -> p.subject().equals(op.subject())).findFirst().orElse(null);
        if (profile == null || !profile.roles().contains(op.role()) || !statut.equals(profile.statut())) {
            throw new Halt("STATE_CHANGED", "a profile no longer grants this role or changed status");
        }
        Map<String, String> before = keycloak.directRealmRoles(op.subject());
        if (before == null) {
            throw new Halt("ACCOUNT_GONE", "an account no longer exists");
        }
        if (before.containsKey(op.role())) {
            if (!roleId.equals(before.get(op.role()))) {
                throw new Halt("ROLE_IDENTITY_CHANGED", "an assignment points to another role of the same name");
            }
            return new Outcome(op.id(), op.subject(), op.role(), "ALREADY_PRESENT", 0);
        }

        localLock.assertHeld();
        int http;
        String result = "ADDED_VERIFIED";
        try {
            http = writer.addRealmRole(op.subject(), roleId, op.role());
        } catch (Uncertain e) {
            http = -1;
        }
        if (http == -1 || http >= 500) { // unknown outcome: read before doing anything else
            Map<String, String> now = keycloak.directRealmRoles(op.subject());
            if (now != null && roleId.equals(now.get(op.role()))) {
                result = "ADDED_VERIFIED_AFTER_UNCERTAIN";
                http = 0;
            } else {
                localLock.assertHeld();
                try {
                    http = writer.addRealmRole(op.subject(), roleId, op.role()); // idempotent: safe to repeat once
                } catch (Uncertain e) {
                    throw new Halt("UNCERTAIN_RESPONSE", "the outcome of a write could not be established");
                }
            }
        }
        if (http != 204 && !result.equals("ADDED_VERIFIED_AFTER_UNCERTAIN")) {
            throw new Halt(http == 403 ? "WRITE_FORBIDDEN" : http == 404 ? "WRITE_TARGET_MISSING" : "UNEXPECTED_RESPONSE",
                    "a write was answered HTTP " + http);
        }
        Map<String, String> after = keycloak.directRealmRoles(op.subject());
        Set<String> expected = new TreeSet<>(before.keySet());
        expected.add(op.role());
        if (after == null || !roleId.equals(after.get(op.role())) || !after.keySet().equals(expected)) {
            throw new Halt("VERIFICATION_FAILED", "the assignment is not as expected after the write");
        }
        return new Outcome(op.id(), op.subject(), op.role(), result, http);
    }

    /** No token, secret, e-mail or name: identifiers, roles, results and times only. Never overwrites a report. */
    private static void writeAudit(Path file, ObjectNode plan, Instant started, String stopCode, List<Outcome> outcomes,
                                   List<Outcome> deferred) {
        ObjectNode audit = JSON.createObjectNode();
        audit.put("schemaVersion", 1);
        audit.put("tool", "role-sync");
        audit.put("kind", "apply-report");
        audit.put("planId", plan.path("planId").asText());
        audit.put("planFingerprint", plan.path("planFingerprint").asText());
        audit.put("startedAt", started.toString());
        audit.put("finishedAt", Instant.now().toString());
        audit.put("outcome", stopCode == null ? "COMPLETED" : "STOPPED");
        if (stopCode != null) {
            audit.put("stopCode", stopCode);
        }
        ArrayNode list = audit.putArray("operations");
        List<Outcome> all = new ArrayList<>(outcomes);
        all.addAll(deferred);
        all.sort(Comparator.comparingInt(Outcome::id));
        for (Outcome out : all) {
            ObjectNode node = list.addObject();
            node.put("id", out.id());
            node.put("subject", out.subject());
            node.put("action", out.result().equals("DEFERRED_REMOVAL") ? "REMOVE" : "ADD");
            node.put("role", out.role());
            node.put("result", out.result());
            if (out.http() > 0) {
                node.put("httpStatus", out.http());
            }
        }
        try {
            write(file, audit.toPrettyString() + "\n", false);
        } catch (Failure e) {
            System.err.println("WARNING the audit report could not be written");
        }
    }

    // ---- plan

    static int plan(Options o) {
        Instant now = Instant.now();
        Path out = o.out() != null ? o.out() : Path.of("tools", "role-sync", ".out", "plan.json");
        prepareOutput(out, o.overwrite());
        Keycloak keycloak = keycloak(o);
        JsonNode realm = verifyKeycloakTarget(keycloak, o);
        Built built;
        try (Database database = database(o)) {
            built = buildPlan(o, keycloak, realm, database, now);
        }
        ObjectNode report = built.report();
        write(out, report.toPrettyString() + "\n", o.overwrite());
        summarize(report, out, o.redact());
        return report.path("exitCode").asInt();
    }

    /** What a comparison produced: the plan itself, and the snapshot it was computed from. */
    record Built(ObjectNode report, ObjectNode input, DbSnapshot db) {
    }

    /**
     * Reads user_db, reads Keycloak twice, reads user_db again, and refuses if anything moved. Used by {@code plan} and,
     * as the independent recomputation, by {@code apply}.
     */
    static Built buildPlan(Options o, Keycloak keycloak, JsonNode realm, Database database, Instant now) {
        DbSnapshot first = database.read(o.expectDatabase());
        ObjectNode kc = collect(keycloak, realm, first, o);
        ObjectNode kcAgain = collect(keycloak, realm, first, o); // everything about Keycloak, read a second time
        DbSnapshot second = database.read(o.expectDatabase()); // a new transaction, hence a new snapshot
        // never assume that nothing moved while the plan was being built: both sides, compared in full
        if (!canonical(snapshotJson(first)).equals(canonical(snapshotJson(second))) || !canonical(kc).equals(canonical(kcAgain))) {
            throw new Failure("the state changed while the plan was being built: nothing was written, retry");
        }

        ObjectNode input = JSON.createObjectNode();
        ObjectNode settings = input.putObject("settings");
        settings.put("maxRemovals", o.maxRemovals());
        settings.put("allowMissingAccounts", o.allowMissing());
        ArrayNode subjects = settings.putArray("subjects");
        o.subjects().forEach(subjects::add);
        ObjectNode db = input.putObject("db");
        db.set("profiles", profilesJson(first));
        db.put("markerPresent", first.markerPresent());
        db.put("markerConsumed", first.markerConsumed());
        input.set("kc", kc);

        ObjectNode result = Planner.plan(input);
        ObjectNode guard = (ObjectNode) result.get("guard");
        if (guard != null) {
            throw new Refusal(guard.path("code").asText(), guard.path("detail").asText());
        }
        String fingerprint = sha256(canonical(input));
        ObjectNode report = JSON.createObjectNode();
        report.put("schemaVersion", 2);
        report.put("tool", "role-sync");
        report.put("planId", java.util.UUID.randomUUID().toString());
        report.put("mode", "plan-only: nothing was changed");
        report.put("generatedAt", now.toString());
        report.put("expiresAt", now.plus(Duration.ofMinutes(PLAN_MINUTES)).toString());
        ObjectNode target = report.putObject("target");
        target.put("realm", o.realm());
        target.put("issuer", o.expectIssuer());
        target.put("realmId", realm.path("id").asText());
        target.put("database", first.database());
        target.put("databaseServerUuid", first.serverUuid());
        target.put("flywayVersion", first.flywayVersion());
        ObjectNode roleIds = target.putObject("roles"); // which roles these names mean, as Keycloak says it now
        for (String name : MANAGED) {
            JsonNode role = keycloak.role(name);
            if (role != null) {
                roleIds.put(name, role.path("id").asText());
            }
        }
        ObjectNode scope = report.putObject("scope");
        ArrayNode scopeSubjects = scope.putArray("subjects");
        o.subjects().forEach(scopeSubjects::add);
        scope.put("allProfiles", o.subjects().isEmpty());
        scope.put("maxRemovals", o.maxRemovals());
        scope.put("allowMissingAccounts", o.allowMissing());
        ObjectNode baseline = report.putObject("baseline");
        baseline.put("fingerprint", fingerprint);
        baseline.put("bootstrapMarkerConsumed", first.markerConsumed());
        ObjectNode journal = baseline.putObject("administrationJournal");
        journal.put("entries", first.journalEntries());
        journal.put("latest", first.journalLatest());
        journal.put("note", "informational only: it shows how much was recorded when the plan was made and does not "
                + "prove that any individual assignment was authorized");
        report.set("adminSafety", result.get("adminSafety"));
        report.set("operations", result.get("operations"));
        report.set("findings", result.get("findings"));
        report.set("summary", result.get("summary"));
        int exit = result.path("summary").path("blocked").asInt() > 0 ? 3
                : result.path("summary").path("operations").asInt() > 0 ? 2 : 0;
        report.put("exitCode", exit);
        report.put("planFingerprint", fingerprint(report)); // what an operator approves: the whole plan, as reviewed
        return new Built(report, input, first);
    }

    /** Keycloak side of the snapshot: realm findings, holders, and the accounts the plan needs to look at. */
    private static ObjectNode collect(Keycloak keycloak, JsonNode realm, DbSnapshot db, Options o) {
        ObjectNode kc = JSON.createObjectNode();
        Inheritance inheritance = new Inheritance(keycloak, realm);
        ArrayNode realmFindings = kc.putArray("realmFindings");
        inheritance.preflight().forEach(f -> realmFindings.add(f));
        kc.set("holders", holdersOnly(keycloak));
        ObjectNode holders = (ObjectNode) kc.get("holders");
        ArrayNode unproven = kc.putArray("defaultRoleUnproven");

        Set<String> needed = new TreeSet<>();
        for (Profile p : db.profiles()) {
            boolean admin = p.roles().contains(ADMINISTRATEUR) && "ACTIF".equals(p.statut());
            boolean inScope = o.subjects().isEmpty() || o.subjects().contains(p.subject());
            if (UUID.matcher(p.subject()).matches() && (inScope || admin)) {
                needed.add(p.subject());
            }
        }
        Map<String, Profile> bySubject = new LinkedHashMap<>();
        db.profiles().forEach(p -> bySubject.put(p.subject(), p));
        ObjectNode accounts = kc.putObject("accounts");
        if (realmFindings.size() > 0) {
            return kc; // the realm itself is ambiguous: no account is examined
        }
        for (String subject : needed) {
            Set<String> effective = keycloak.effective(subject);
            if (effective == null) {
                continue; // no such account: absent from the map
            }
            JsonNode user = keycloak.user(subject);
            ObjectNode account = accounts.putObject(subject);
            account.put("enabled", user != null && user.path("enabled").asBoolean(false));
            ArrayNode eff = account.putArray("effective");
            effective.forEach(eff::add);
            Set<String> wanted = new TreeSet<>();
            for (String role : MANAGED) {
                if (!effective.contains(role)) {
                    continue;
                }
                boolean direct = holders.path(role).has(subject);
                boolean inDatabase = bySubject.get(subject).roles().contains(role);
                if (!direct || !inDatabase) { // inherited-only, or about to be removed: where else could it come from?
                    wanted.add(role);
                }
            }
            if (!wanted.isEmpty()) {
                ObjectNode sources = account.putObject("sources");
                Inheritance.Explanation explanation = inheritance.explain(subject, wanted);
                for (String role : wanted) {
                    ObjectNode entry = sources.putObject(role);
                    ArrayNode labels = entry.putArray("labels");
                    explanation.labels().getOrDefault(role, new TreeSet<>()).forEach(labels::add);
                    entry.put("unverifiable", explanation.unverifiable());
                    entry.put("holdsDefaultRole", explanation.holdsDefaultRole());
                }
            }
        }
        // A default role that leads to a client composite cannot be opened. It is cleared role by role, by evidence:
        // an account that holds the default role and does not hold the role proves the default role does not grant it.
        if (inheritance.defaultRoleHidden()) {
            Map<String, Set<String>> known = new LinkedHashMap<>();
            accounts.fields().forEachRemaining(entry -> {
                Set<String> names = new TreeSet<>();
                entry.getValue().path("effective").forEach(r -> names.add(r.asText()));
                known.put(entry.getKey(), names);
            });
            Set<String> noAccount = new TreeSet<>();
            List<String> candidates = new ArrayList<>(known.keySet());
            int extra = 0;
            for (Profile p : db.profiles()) {
                if (extra < 10 && UUID.matcher(p.subject()).matches() && !known.containsKey(p.subject())) {
                    candidates.add(p.subject());
                    extra++;
                }
            }
            for (String role : MANAGED) {
                boolean proven = false;
                for (String candidate : candidates) {
                    if (noAccount.contains(candidate)) {
                        continue;
                    }
                    Set<String> effective = known.containsKey(candidate) ? known.get(candidate) : keycloak.effective(candidate);
                    if (effective == null) {
                        noAccount.add(candidate);
                        continue;
                    }
                    known.putIfAbsent(candidate, effective);
                    if (!effective.contains(role) && inheritance.holdsDefaultRole(candidate)) {
                        proven = true;
                        break;
                    }
                }
                if (!proven) {
                    unproven.add(role);
                }
            }
        }
        return kc;
    }

    private static ObjectNode holdersOnly(Keycloak keycloak) {
        ObjectNode holders = JSON.createObjectNode();
        for (String role : MANAGED) {
            ObjectNode byId = holders.putObject(role);
            if (keycloak.role(role) != null) {
                keycloak.holders(role).forEach(byId::put);
            }
        }
        return holders;
    }

    /** Everything the plan depends on in user_db, for the comparison of the two reads. */
    private static ObjectNode snapshotJson(DbSnapshot db) {
        ObjectNode node = JSON.createObjectNode();
        node.set("profiles", profilesJson(db));
        node.put("markerPresent", db.markerPresent());
        node.put("markerConsumed", db.markerConsumed());
        node.put("journalEntries", db.journalEntries());
        node.put("journalLatest", db.journalLatest());
        node.put("flywayVersion", db.flywayVersion());
        return node;
    }

    private static ArrayNode profilesJson(DbSnapshot db) {
        ArrayNode profiles = JSON.createArrayNode();
        for (Profile p : db.profiles()) {
            ObjectNode node = profiles.addObject();
            node.put("subject", p.subject());
            node.put("statut", p.statut());
            ArrayNode roles = node.putArray("roles");
            p.roles().forEach(roles::add);
        }
        return profiles;
    }

    /**
     * Why does a managed role still apply to an account without its direct assignment? Default role, composite roles
     * (nested), groups (nested). Client-role composites cannot be opened without view-clients, which would also show
     * client secrets: they are reported as unverifiable instead.
     */
    static final class Inheritance {
        record Explanation(Map<String, Set<String>> labels, boolean unverifiable, boolean holdsDefaultRole) {
        }

        private final Keycloak keycloak;
        private final JsonNode realm;
        private final Map<String, Expansion> expansions = new LinkedHashMap<>();

        Inheritance(Keycloak keycloak, JsonNode realm) {
            this.keycloak = keycloak;
            this.realm = realm;
        }

        /** Realm-wide ambiguities that make a per-account reconciliation meaningless. */
        List<ObjectNode> preflight() {
            List<ObjectNode> findings = new ArrayList<>();
            for (String name : MANAGED) {
                JsonNode role = keycloak.role(name);
                if (role == null) {
                    findings.add(finding("REALM_ROLE_MISSING", name, "the realm has no such role"));
                } else if (role.path("composite").asBoolean(false)) {
                    Set<String> inside = new TreeSet<>(expand(role.path("id").asText()));
                    inside.retainAll(MANAGED);
                    inside.remove(name);
                    if (!inside.isEmpty()) {
                        findings.add(finding("REALM_INHERITANCE_COMPOSITE", name, "this role is a composite that contains "
                                + inside + ": roles would be granted indirectly to everyone who holds it"));
                    }
                }
            }
            JsonNode defaultRole = realm.path("defaultRole");
            if (defaultRole.has("id")) {
                Set<String> inside = new TreeSet<>(expand(defaultRole.path("id").asText()));
                inside.retainAll(MANAGED);
                if (!inside.isEmpty()) {
                    findings.add(finding("REALM_INHERITANCE_DEFAULT_ROLE", null, "the realm's default role contains "
                            + inside + ": every account would hold them"));
                }
            }
            return findings;
        }

        private static ObjectNode finding(String code, String role, String detail) {
            ObjectNode node = JSON.createObjectNode();
            node.put("code", code);
            if (role != null) {
                node.put("role", role);
            }
            node.put("detail", detail);
            return node;
        }

        /**
         * Realm role names reachable below a role, through nested composites. Client roles are not opened (that needs
         * view-clients): a client role that is itself a composite makes the expansion {@code hidden}, because it may
         * lead anywhere.
         */
        Set<String> expand(String roleId) {
            return expandWithHidden(roleId).names();
        }

        record Expansion(Set<String> names, boolean hidden) {
        }

        Expansion expandWithHidden(String roleId) {
            Expansion cached = expansions.get(roleId);
            if (cached != null) {
                return cached;
            }
            boolean hidden = false;
            Set<String> names = new TreeSet<>();
            Set<String> seen = new HashSet<>(List.of(roleId));
            List<String> queue = new ArrayList<>(List.of(roleId));
            for (int depth = 0; depth < 10 && !queue.isEmpty(); depth++) {
                List<String> next = new ArrayList<>();
                for (String id : queue) {
                    for (JsonNode child : keycloak.composites(id)) {
                        if (child.path("clientRole").asBoolean(false)) {
                            hidden |= child.path("composite").asBoolean(false);
                            continue;
                        }
                        names.add(child.path("name").asText());
                        if (child.path("composite").asBoolean(false) && seen.add(child.path("id").asText())) {
                            next.add(child.path("id").asText());
                        }
                    }
                }
                queue = next;
            }
            Expansion result = new Expansion(names, hidden || !queue.isEmpty()); // too deep to follow: also hidden
            expansions.put(roleId, result);
            return result;
        }

        /** Whether the default role leads somewhere that cannot be opened. */
        boolean defaultRoleHidden() {
            JsonNode defaultRole = realm.path("defaultRole");
            return defaultRole.has("id") && expandWithHidden(defaultRole.path("id").asText()).hidden();
        }

        /** An account that holds the default role directly: what the default role grants, it grants this account. */
        boolean holdsDefaultRole(String subject) {
            return holdsDefaultRole(keycloak.mappings("/users/" + subject + "/role-mappings", "the role mappings of an account"));
        }

        private boolean holdsDefaultRole(JsonNode directMappings) {
            String name = realm.path("defaultRole").path("name").asText("");
            for (JsonNode mapped : directMappings.path("realmMappings")) {
                if (mapped.path("name").asText().equals(name)) {
                    return true;
                }
            }
            return false;
        }

        Explanation explain(String subject, Set<String> roles) {
            Map<String, Set<String>> labels = new TreeMap<>();
            boolean[] unverifiable = {false};
            JsonNode defaultRole = realm.path("defaultRole");
            JsonNode direct = keycloak.mappings("/users/" + subject + "/role-mappings", "the role mappings of an account");
            // the default role is a source only for an account that holds it (a mapping made when the account was created)
            boolean holdsDefault = holdsDefaultRole(direct);
            if (defaultRole.has("id") && holdsDefault) {
                Set<String> inside = expand(defaultRole.path("id").asText());
                roles.stream().filter(inside::contains).forEach(r -> add(labels, r, "default-role"));
            }
            mappings(direct, "direct composite", roles, labels, unverifiable);
            JsonNode groups = keycloak.groupsOf(subject);
            Set<String> visited = new HashSet<>();
            for (JsonNode membership : groups) {
                String id = membership.path("id").asText();
                for (int depth = 0; depth < 20 && id != null && !id.isEmpty() && visited.add(id); depth++) {
                    JsonNode group = keycloak.group(id);
                    String path = group.path("path").asText();
                    // the group's own effective roles: composites and client-role composites are expanded by Keycloak
                    // itself, so a group is never hidden inheritance, whatever it is made of
                    Set<String> effective = keycloak.groupEffective(id);
                    roles.stream().filter(effective::contains).forEach(r -> add(labels, r, "group " + path));
                    id = group.path("parentId").asText(null);
                }
            }
            return new Explanation(labels, unverifiable[0], holdsDefault);
        }

        private void mappings(JsonNode all, String via, Set<String> roles, Map<String, Set<String>> labels,
                              boolean[] unverifiable) {
            for (JsonNode mapped : all.path("realmMappings")) {
                String name = mapped.path("name").asText();
                if (roles.contains(name) && !via.equals("direct composite")) {
                    add(labels, name, via);
                }
                if (mapped.path("composite").asBoolean(false) && !MANAGED.contains(name)
                        && !name.equals(realm.path("defaultRole").path("name").asText())) {
                    Expansion inside = expandWithHidden(mapped.path("id").asText());
                    unverifiable[0] |= inside.hidden(); // a client composite below it may grant anything
                    for (String role : roles) {
                        if (inside.names().contains(role)) {
                            add(labels, role, (via.equals("direct composite") ? "" : via + " via ") + "composite-role " + name);
                        }
                    }
                }
            }
            all.path("clientMappings").fields().forEachRemaining(entry -> {
                for (JsonNode mapped : entry.getValue().path("mappings")) {
                    if (mapped.path("composite").asBoolean(false)) {
                        unverifiable[0] = true; // may contain a managed role; needs view-clients to open
                    }
                }
            });
        }

        private static void add(Map<String, Set<String>> labels, String role, String label) {
            labels.computeIfAbsent(role, r -> new TreeSet<>()).add(label);
        }
    }

    // ------------------------------------------------------------------------------------------- the planner

    /** The comparison itself: a pure function of a snapshot, so it can be tested without any server. */
    public static String evaluate(String inputJson) throws IOException {
        return Planner.plan(JSON.readTree(inputJson)).toPrettyString();
    }

    static final class Planner {
        private record Op(String subject, String action, String role, int phase) {
        }

        static ObjectNode plan(JsonNode in) {
            Set<String> filter = new TreeSet<>();
            in.path("settings").path("subjects").forEach(s -> filter.add(s.asText()));
            int maxRemovals = in.path("settings").path("maxRemovals").asInt(5);
            boolean allowMissing = in.path("settings").path("allowMissingAccounts").asBoolean(false);
            JsonNode kc = in.path("kc");
            ArrayNode findings = JSON.createArrayNode();
            ObjectNode result = JSON.createObjectNode();

            for (JsonNode f : kc.path("realmFindings")) {
                ObjectNode node = findings.addObject();
                node.put("severity", "BLOCKED");
                node.put("code", f.path("code").asText());
                if (f.has("role")) {
                    node.put("role", f.path("role").asText());
                }
                node.put("detail", f.path("detail").asText());
            }
            if (!kc.path("realmFindings").isEmpty()) { // the realm itself is ambiguous: nothing is proposed
                result.set("operations", JSON.createArrayNode());
                result.set("findings", findings);
                result.set("adminSafety", JSON.createObjectNode().put("usableNow", 0).put("usableAfterPlan", 0)
                        .put("administratorRemovalsAllowed", false).put("computedGlobally", true));
                result.set("summary", summary(0, findings));
                return result;
            }

            Map<String, JsonNode> profiles = new TreeMap<>();
            for (JsonNode p : in.path("db").path("profiles")) {
                profiles.put(p.path("subject").asText(), p);
            }
            Map<String, Set<String>> holders = new LinkedHashMap<>();
            for (String role : MANAGED) {
                Set<String> ids = new TreeSet<>();
                kc.path("holders").path(role).fieldNames().forEachRemaining(ids::add);
                holders.put(role, ids);
            }
            JsonNode accounts = kc.path("accounts");

            // administrator safety is global: it never depends on which subjects were asked for
            Set<String> administrators = new TreeSet<>();
            for (Map.Entry<String, JsonNode> e : profiles.entrySet()) {
                if (UUID.matcher(e.getKey()).matches() && roles(e.getValue()).contains(ADMINISTRATEUR)
                        && "ACTIF".equals(e.getValue().path("statut").asText())) {
                    administrators.add(e.getKey());
                }
            }
            Set<String> usable = new TreeSet<>();
            for (String subject : administrators) {
                JsonNode account = accounts.path(subject);
                if (account.path("enabled").asBoolean(false) && contains(account.path("effective"), ADMINISTRATEUR)) {
                    usable.add(subject);
                }
            }

            List<Op> ops = new ArrayList<>();
            List<String> scope = new ArrayList<>();
            for (String subject : profiles.keySet()) {
                if (filter.isEmpty() || filter.contains(subject)) {
                    scope.add(subject);
                }
            }
            for (String subject : filter) {
                if (!profiles.containsKey(subject)) {
                    add(findings, "WARN", "SUBJECT_NOT_IN_DATABASE", subject, null,
                            "no profile has this subject", null);
                }
            }
            int missing = 0;
            int examined = 0;
            for (String subject : scope) {
                JsonNode profile = profiles.get(subject);
                if (!UUID.matcher(subject).matches()) {
                    add(findings, "BLOCKED", "INVALID_SUBJECT", null, null,
                            "a profile has a subject that is not a canonical lowercase UUID", null);
                    continue;
                }
                examined++;
                if (!accounts.has(subject)) {
                    missing++;
                    add(findings, allowMissing ? "WARN" : "BLOCKED", "MISSING_KEYCLOAK_ACCOUNT", subject, null,
                            "the profile has no Keycloak account; accounts are never created by this tool", null);
                    continue;
                }
                JsonNode account = accounts.get(subject);
                Set<String> wanted = roles(profile);
                Set<String> effective = new TreeSet<>();
                account.path("effective").forEach(r -> effective.add(r.asText()));
                int before = ops.size();
                for (String role : MANAGED) {
                    boolean inDatabase = wanted.contains(role);
                    boolean direct = holders.get(role).contains(subject);
                    boolean effectiveRole = effective.contains(role);
                    JsonNode sourceNode = account.path("sources").path(role);
                    List<String> sources = new ArrayList<>();
                    sourceNode.path("labels").forEach(l -> sources.add(l.asText()));
                    boolean unverifiable = sourceNode.path("unverifiable").asBoolean(false);
                    // fail closed: no analysis for this role, or a default role that may grant it unseen
                    boolean unproven = !sourceNode.has("labels")
                            || (sourceNode.path("holdsDefaultRole").asBoolean(true) && contains(kc.path("defaultRoleUnproven"), role));
                    if (inDatabase && !direct) {
                        ops.add(new Op(subject, "ADD", role, role.equals(ADMINISTRATEUR) ? 2 : 1));
                        if (effectiveRole) {
                            add(findings, "WARN", "INHERITED_ONLY_IN_DATABASE", subject, role,
                                    "the account already holds this role without a direct assignment (inherited); "
                                            + "a direct assignment is proposed", sources);
                        }
                    } else if (!inDatabase && direct) {
                        if (role.equals(MEMBRE)) {
                            add(findings, "BLOCKED", "MEMBRE_NOT_IN_DATABASE", subject, role,
                                    "MEMBRE is never removed by this tool; the profile lacks it in user_db", null);
                        } else if (!sources.isEmpty()) {
                            add(findings, "BLOCKED", "REMOVAL_INEFFECTIVE_INHERITED", subject, role,
                                    "the role would remain effective through inheritance after its direct assignment is "
                                            + "removed: fix the source in Keycloak first", sources);
                        } else if (unverifiable || unproven) {
                            add(findings, "BLOCKED", "INHERITANCE_UNVERIFIABLE", subject, role,
                                    "whether the role would remain effective after the removal cannot be established: a "
                                            + "client role with composites cannot be opened without view-clients (which "
                                            + "would expose client secrets), or the inheritance was not analysed: check it "
                                            + "by hand", null);
                        } else {
                            ops.add(new Op(subject, "REMOVE", role, role.equals(ADMINISTRATEUR) ? 4 : 3));
                        }
                    } else if (!inDatabase && !direct && effectiveRole) {
                        add(findings, "BLOCKED", "INHERITED_ONLY_NOT_IN_DATABASE", subject, role,
                                "the account holds this role only through inheritance and user_db does not grant it: "
                                        + "this tool cannot remove it", sources.isEmpty() ? List.of("unexplained") : sources);
                    }
                }
                if (ops.size() > before && !account.path("enabled").asBoolean(false)) {
                    add(findings, "WARN", "ACCOUNT_DISABLED", subject, null,
                            "the account is disabled; its roles are reconciled all the same", null);
                }
            }

            // holders that no profile accounts for: reported, never touched
            Map<String, Set<String>> orphans = new TreeMap<>();
            for (String role : MANAGED) {
                for (String id : holders.get(role)) {
                    if (!profiles.containsKey(id) && (filter.isEmpty() || filter.contains(id))) {
                        orphans.computeIfAbsent(id, k -> new TreeSet<>()).add(role);
                    }
                }
            }
            int listed = 0;
            for (Map.Entry<String, Set<String>> orphan : orphans.entrySet()) {
                if (listed++ >= 200) {
                    add(findings, "INFO", "ORPHAN_ROLE_HOLDERS_TRUNCATED", null, null,
                            (orphans.size() - 200) + " more accounts hold roles without a profile", null);
                    break;
                }
                add(findings, "WARN", "ORPHAN_ROLE_HOLDER", orphan.getKey(), null,
                        "the account holds " + orphan.getValue() + " directly and has no profile in user_db: reported only",
                        null);
            }
            if (usable.isEmpty() && administrators.isEmpty()
                    && holders.get(ADMINISTRATEUR).size() > 0 && !in.path("db").path("markerConsumed").asBoolean(true)) {
                add(findings, "INFO", "BOOTSTRAP_PENDING", null, ADMINISTRATEUR,
                        "the one-time administrator initialization has not happened yet", null);
            }

            // administrator removals: never when there is no usable administrator right now
            List<Op> kept = new ArrayList<>();
            for (Op op : ops) {
                if (op.action().equals("REMOVE") && op.role().equals(ADMINISTRATEUR) && usable.isEmpty()) {
                    add(findings, "BLOCKED", "ADMIN_REMOVAL_REFUSED_NO_USABLE_ADMIN", op.subject(), ADMINISTRATEUR,
                            "no usable administrator exists (active in user_db, enabled and holding the role in "
                                    + "Keycloak): no administrator removal is proposed", null);
                } else {
                    kept.add(op);
                }
            }
            ops = kept;
            long removals = ops.stream().filter(op -> op.action().equals("REMOVE")).count();
            if (removals > maxRemovals) {
                add(findings, "BLOCKED", "MAX_REMOVALS_EXCEEDED", null, null,
                        removals + " removals exceed the limit of " + maxRemovals + ": none is proposed", null);
                ops = ops.stream().filter(op -> !op.action().equals("REMOVE"))
                        .collect(Collectors.toCollection(ArrayList::new));
            }

            if (!allowMissing && examined > 0 && missing * 2 > examined) {
                result.set("guard", JSON.createObjectNode().put("code", "TARGET_MISMATCH_SUSPECTED")
                        .put("detail", "most profiles have no account in this realm: wrong database or wrong realm?"));
            }

            Set<String> afterPlan = new TreeSet<>(usable);
            for (String subject : administrators) {
                final String s = subject;
                if (accounts.path(s).path("enabled").asBoolean(false)
                        && ops.stream().anyMatch(op -> op.subject().equals(s) && op.action().equals("ADD")
                        && op.role().equals(ADMINISTRATEUR))) {
                    afterPlan.add(s);
                }
            }
            ObjectNode safety = result.putObject("adminSafety");
            safety.put("computedGlobally", true);
            safety.put("administratorsInDatabase", administrators.size());
            safety.put("usableNow", usable.size());
            safety.put("usableAfterPlan", afterPlan.size());
            safety.put("administratorRemovalsAllowed", !usable.isEmpty());
            safety.put("note", "usable = ACTIF with ADMINISTRATEUR in user_db, an enabled Keycloak account, and the role "
                    + "effective in Keycloak");

            ops.sort(Comparator.comparingInt(Op::phase).thenComparing(Op::subject)
                    .thenComparingInt(op -> MANAGED.indexOf(op.role())));
            ArrayNode operations = result.putArray("operations");
            int id = 1;
            for (Op op : ops) {
                ObjectNode node = operations.addObject();
                node.put("id", id++);
                node.put("subject", op.subject());
                node.put("action", op.action());
                node.put("role", op.role());
                node.put("phase", op.phase());
                ArrayNode requires = node.putArray("requires");
                requires.add(op.action().equals("ADD") ? "additions" : "removals");
                if (op.role().equals(ADMINISTRATEUR)) {
                    requires.add("admin:" + op.subject());
                }
                if (op.action().equals("REMOVE") && op.role().equals(CONDUCTEUR)) {
                    requires.add("driver-removal:" + op.subject());
                    node.put("warning", "the driver can no longer cancel own trips once the role is gone: cancel or "
                            + "reassign upcoming trips first");
                }
            }
            result.put("applyRules", "phases run in order; every administrator addition (phase 2) must be verified "
                    + "before any removal (phases 3 and 4); there is no apply command yet");
            result.set("findings", findings);
            result.set("summary", summary(ops.size(), findings));
            return result;
        }

        private static ObjectNode summary(int operations, ArrayNode findings) {
            ObjectNode summary = JSON.createObjectNode();
            summary.put("operations", operations);
            int blocked = 0;
            int warnings = 0;
            for (JsonNode f : findings) {
                if (f.path("severity").asText().equals("BLOCKED")) {
                    blocked++;
                } else if (f.path("severity").asText().equals("WARN")) {
                    warnings++;
                }
            }
            summary.put("blocked", blocked);
            summary.put("warnings", warnings);
            return summary;
        }

        private static void add(ArrayNode findings, String severity, String code, String subject, String role,
                                String detail, List<String> sources) {
            ObjectNode node = findings.addObject();
            node.put("severity", severity);
            node.put("code", code);
            if (subject != null) {
                node.put("subject", subject);
            }
            if (role != null) {
                node.put("role", role);
            }
            node.put("detail", detail);
            if (sources != null) {
                ArrayNode list = node.putArray("sources");
                sources.forEach(list::add);
            }
        }

        private static Set<String> roles(JsonNode profile) {
            Set<String> roles = new TreeSet<>();
            profile.path("roles").forEach(r -> {
                if (MANAGED.contains(r.asText())) {
                    roles.add(r.asText());
                }
            });
            return roles;
        }

        private static boolean contains(JsonNode array, String value) {
            for (JsonNode element : array) {
                if (element.asText().equals(value)) {
                    return true;
                }
            }
            return false;
        }
    }

    // ------------------------------------------------------------------------------------------------ output

    static String canonical(JsonNode node) {
        try {
            return JSON.writer().with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsString(JSON.treeToValue(node, Object.class));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Before anything is read: an existing plan is refused, or, with --overwrite, removed. Whatever happens next, no
     * earlier plan can be mistaken for the result of this run.
     */
    static void prepareOutput(Path file, boolean overwrite) {
        try {
            if (Files.exists(file)) {
                if (!overwrite) {
                    throw new Failure("the output file exists: use --overwrite");
                }
                Files.delete(file);
            }
        } catch (IOException e) {
            throw new Failure("the output file cannot be replaced");
        }
    }

    /** Owner-only, never overwriting unless asked; complete or absent (written aside, then moved into place). */
    static void write(Path file, String content, boolean overwrite) {
        Path temporary = null;
        try {
            Path directory = file.toAbsolutePath().getParent();
            Files.createDirectories(directory);
            if (Files.exists(file) && !overwrite) {
                throw new Failure("the output file exists: use --overwrite");
            }
            try {
                temporary = Files.createTempFile(directory, ".plan-", ".tmp", PosixFilePermissions.asFileAttribute(
                        Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)));
            } catch (UnsupportedOperationException e) {
                temporary = Files.createTempFile(directory, ".plan-", ".tmp");
            }
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            Files.move(temporary, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new Failure("the output file cannot be written");
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException e) {
                    // nothing more to do
                }
            }
        }
    }

    private static String shown(String subject, boolean redact) {
        return redact && subject.length() > 8 ? subject.substring(0, 8) + "..." : subject;
    }

    private static void summarize(ObjectNode report, Path out, boolean redact) {
        System.out.println("Plan written to " + out + " (valid " + PLAN_MINUTES + " minutes; nothing was changed)");
        System.out.println("Plan fingerprint: " + report.path("planFingerprint").asText());
        JsonNode safety = report.path("adminSafety");
        System.out.println("Administrators: " + safety.path("usableNow").asInt() + " usable now, "
                + safety.path("usableAfterPlan").asInt() + " after the plan");
        for (JsonNode op : report.path("operations")) {
            System.out.println("  " + op.path("action").asText() + " " + op.path("role").asText() + " "
                    + shown(op.path("subject").asText(), redact));
        }
        for (JsonNode f : report.path("findings")) {
            System.out.println("  " + f.path("severity").asText() + " " + f.path("code").asText()
                    + (f.has("role") ? " " + f.path("role").asText() : "")
                    + (f.has("subject") ? " " + shown(f.path("subject").asText(), redact) : ""));
        }
        JsonNode summary = report.path("summary");
        System.out.println("Summary: " + summary.path("operations").asInt() + " operations, "
                + summary.path("blocked").asInt() + " blocked, " + summary.path("warnings").asInt() + " warnings");
    }
}
