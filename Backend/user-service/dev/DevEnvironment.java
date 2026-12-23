import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * DEVELOPMENT ONLY. Generates, from the one fixture below, the Keycloak realm and the user_db seed of the CampRide
 * development environment, with credentials generated locally. Not part of the service: nothing here is compiled,
 * packaged or run by Maven, and the service never reads it.
 *
 * <pre>
 *   cd Backend/user-service
 *   java dev/DevEnvironment.java init [--out DIR] [--with-role-sync]
 *                                                    realm, seed and credentials, by default in dev/.generated;
 *                                                    --with-role-sync adds the read-only client of tools/role-sync
 *   java dev/DevEnvironment.java identities          the fixture, as the table of the README
 * </pre>
 *
 * Credentials: DEV_USER_PASSWORD, DEV_READER_SECRET and DEV_KEYCLOAK_ADMIN_PASSWORD are taken from the environment
 * when set (and then written nowhere but the realm), otherwise generated and kept in the output directory.
 * Nothing the tool prints contains a credential.
 */
public final class DevEnvironment {

    // ---------------------------------------------------------------- the fixture: the one authoritative copy

    /**
     * A synthetic person. {@code roles} are the realm roles in Keycloak and the roles expected in user_db at the end of
     * the setup; {@code grantedByBootstrap} are those the seed leaves out because the service grants them itself, at
     * startup, through its one-time administrator initialization.
     */
    record Person(String username, String subject, String firstName, String lastName, String email,
                  List<String> roles, List<String> grantedByBootstrap, String status, String description) {

        List<String> seededRoles() {
            return roles.stream().filter(role -> !grantedByBootstrap.contains(role)).toList();
        }
    }

    static final String EMAIL_DOMAIN = "campride.test"; // reserved by RFC 2606: nothing can ever be delivered there

    static final List<Person> PEOPLE = List.of(
            // ids 1 to 5 are the identities of Carpooling's own test realm
            new Person("membre", "00000000-0000-4000-8000-000000000001", "Dev", "Membre",
                    "membre@" + EMAIL_DOMAIN, List.of("MEMBRE"), List.of(), "ACTIF", "membre actif"),
            new Person("conducteur", "00000000-0000-4000-8000-000000000002", "Dev", "Conducteur",
                    "conducteur@" + EMAIL_DOMAIN, List.of("MEMBRE", "CONDUCTEUR"), List.of(), "ACTIF",
                    "conducteur actif"),
            new Person("conducteur-suspendu", "00000000-0000-4000-8000-000000000003", "Dev", "Conducteur Suspendu",
                    "conducteur.suspendu@" + EMAIL_DOMAIN, List.of("MEMBRE", "CONDUCTEUR"), List.of(), "SUSPENDU",
                    "conducteur suspendu dans user_db"),
            new Person("organisateur", "00000000-0000-4000-8000-000000000004", "Dev", "Organisateur",
                    "organisateur@" + EMAIL_DOMAIN, List.of("MEMBRE", "ORGANISATEUR"), List.of(), "ACTIF",
                    "organisateur actif"),
            new Person("administrateur", "00000000-0000-4000-8000-000000000005", "Dev", "Administrateur",
                    "administrateur@" + EMAIL_DOMAIN, List.of("MEMBRE", "ADMINISTRATEUR"), List.of("ADMINISTRATEUR"),
                    "ACTIF", "administrateur actif (rôle ADMINISTRATEUR accordé par l'initialisation du service)"));

    /** The only database the seed accepts: never user_db, whatever it holds. */
    static final String DEV_DATABASE = "user_db_dev";

    static final String OPT_IN_VARIABLE = "campride_dev_seed";
    static final String OPT_IN_VALUE = "development-database";

    // ---------------------------------------------------------------------------------------------- the command

    private static final String USER_PASSWORD = "DEV_USER_PASSWORD";
    private static final String READER_SECRET = "DEV_READER_SECRET";
    private static final String ADMIN_PASSWORD = "DEV_KEYCLOAK_ADMIN_PASSWORD";
    private static final String ROLESYNC_SECRET = "DEV_ROLESYNC_SECRET";
    private static final Pattern ACCEPTABLE = Pattern.compile("[A-Za-z0-9._~-]{12,128}");
    private static final Path DEFAULT_OUT = Path.of("dev", ".generated");

    public static void main(String[] args) throws IOException {
        try {
            run(args);
        } catch (IllegalArgumentException | IllegalStateException e) {
            System.err.println("dev/DevEnvironment: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException {
        if (args.length >= 1 && args[0].equals("identities")) {
            System.out.print(identitiesTable());
        } else if (args.length >= 1 && args[0].equals("init")) {
            Path out = DEFAULT_OUT;
            boolean roleSync = false;
            for (int i = 1; i < args.length; i++) {
                if (args[i].equals("--out") && i + 1 < args.length) {
                    out = Path.of(args[++i]);
                } else if (args[i].equals("--with-role-sync")) {
                    roleSync = true;
                } else {
                    throw new IllegalArgumentException("unknown argument: " + args[i]);
                }
            }
            init(out, roleSync);
        } else {
            throw new IllegalArgumentException("usage: java dev/DevEnvironment.java init [--out DIR] | identities");
        }
    }

    private static void init(Path out, boolean roleSync) throws IOException {
        Path template = Path.of("dev", "keycloak", "campride-dev-realm.template.json");
        if (!Files.isRegularFile(template)) {
            throw new IllegalArgumentException("run it from Backend/user-service (" + template + " not found)");
        }
        if (out.toAbsolutePath().normalize().toString().contains("/src/")) {
            throw new IllegalArgumentException("the output directory must not be inside src/");
        }
        Files.createDirectories(out);

        Map<String, String> kept = new LinkedHashMap<>(readEnvFile(out.resolve("credentials.env")));
        kept.putAll(readEnvFile(out.resolve("keycloak-admin.env")));
        Map<String, String> generated = new LinkedHashMap<>();
        String userPassword = credential(USER_PASSWORD, USER_PASSWORD, kept, generated);
        String readerSecret = credential(READER_SECRET, READER_SECRET, kept, generated);
        String adminPassword = credential(ADMIN_PASSWORD, "KEYCLOAK_ADMIN_PASSWORD", kept, generated);
        String roleSyncSecret = roleSync ? credential(ROLESYNC_SECRET, ROLESYNC_SECRET, kept, generated) : null;

        writePrivate(out.resolve("campride-dev-realm.json"), realm(Files.readString(template, StandardCharsets.UTF_8),
                userPassword, readerSecret, roleSyncSecret));
        Files.writeString(out.resolve("dev-seed.sql"), seed(), StandardCharsets.UTF_8);

        // what the file holds: every generated credential, kept or new (one supplied by the environment is not in it)
        Map<String, String> inFile = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : Map.of(USER_PASSWORD, userPassword, READER_SECRET, readerSecret).entrySet()) {
            if (generated.containsKey(entry.getKey()) || kept.containsKey(entry.getKey())) {
                inFile.put(entry.getKey(), entry.getValue());
            }
        }
        if (roleSync && (generated.containsKey(ROLESYNC_SECRET) || kept.containsKey(ROLESYNC_SECRET))) {
            inFile.put(ROLESYNC_SECRET, roleSyncSecret);
        } else if (kept.containsKey(ROLESYNC_SECRET)) {
            inFile.put(ROLESYNC_SECRET, kept.get(ROLESYNC_SECRET)); // never dropped by a run without the option
        }
        if (!inFile.isEmpty()) {
            StringBuilder users = new StringBuilder("# Development accounts: every one has this password.\n");
            for (String name : List.of(USER_PASSWORD, READER_SECRET, ROLESYNC_SECRET)) {
                if (inFile.containsKey(name)) {
                    users.append(name.equals(READER_SECRET)
                            ? "# Secret of the client carpooling-user-reader (Carpooling's client credentials).\n"
                            : name.equals(ROLESYNC_SECRET)
                            ? "# Secret of the read-only client campride-role-sync (tools/role-sync).\n" : "")
                            .append(name).append('=').append(inFile.get(name)).append('\n');
                }
            }
            writePrivate(out.resolve("credentials.env"), users.toString());
        }
        if (generated.containsKey(ADMIN_PASSWORD)) {
            writePrivate(out.resolve("keycloak-admin.env"),
                    "KEYCLOAK_ADMIN=admin\nKEYCLOAK_ADMIN_PASSWORD=" + adminPassword + "\n");
        }

        System.out.println("Generated in " + out + ":");
        System.out.println("  campride-dev-realm.json  Keycloak realm (holds the credentials: private, never commit)");
        System.out.println("  dev-seed.sql             user_db seed (no credential)");
        for (String name : roleSync ? List.of(USER_PASSWORD, READER_SECRET, ADMIN_PASSWORD, ROLESYNC_SECRET)
                : List.of(USER_PASSWORD, READER_SECRET, ADMIN_PASSWORD)) {
            System.out.println("  " + name + ": " + (generated.containsKey(name)
                    ? "generated, in " + (name.equals(ADMIN_PASSWORD) ? "keycloak-admin.env" : "credentials.env")
                    : kept.containsKey(name.equals(ADMIN_PASSWORD) ? "KEYCLOAK_ADMIN_PASSWORD" : name)
                    ? "kept from the previous run" : "supplied by the environment"));
        }
        System.out.println("See README.md, section \"Environnement de développement\", for the next steps.");
    }

    /** The environment variable if set, else the value kept by a previous run, else a new one. */
    private static String credential(String variable, String fileKey, Map<String, String> kept,
                                     Map<String, String> generated) {
        String supplied = System.getenv(variable);
        if (supplied != null && !supplied.isEmpty()) {
            return acceptable(variable, supplied);
        }
        if (kept.containsKey(fileKey)) {
            return acceptable(fileKey, kept.get(fileKey));
        }
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        generated.put(variable, value);
        return value;
    }

    private static String acceptable(String name, String value) {
        if (!ACCEPTABLE.matcher(value).matches()) { // the value itself is never echoed
            throw new IllegalArgumentException(name + " must be 12 to 128 characters among letters, digits and . _ ~ -");
        }
        return value;
    }

    private static Map<String, String> readEnvFile(Path file) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        if (Files.isRegularFile(file)) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int equals = line.indexOf('=');
                if (!line.startsWith("#") && equals > 0) {
                    values.put(line.substring(0, equals), line.substring(equals + 1));
                }
            }
        }
        return values;
    }

    /** Owner-only, and never widened: an existing file is replaced, not rewritten in place. */
    private static void writePrivate(Path file, String content) throws IOException {
        Files.deleteIfExists(file);
        try {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(
                    Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)));
        } catch (UnsupportedOperationException e) {
            Files.createFile(file); // not a POSIX file system
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------------------------------------- the realm

    static String realm(String template, String userPassword, String readerSecret, String roleSyncSecret) {
        List<String> accounts = new ArrayList<>(PEOPLE.stream().map(person -> user(person, userPassword)).toList());
        String extraClients = "";
        String extraRealm = "";
        if (roleSyncSecret != null) {
            // read only by construction: view-users and view-realm, no scope beyond them, no audience of any CampRide
            // service, no business role. (view-clients would show every client secret, manage-* could change accounts.)
            extraClients = ",\n    {\n"
                    + "      \"clientId\": \"campride-role-sync\",\n"
                    + "      \"name\": \"CampRide role synchronization (read only)\",\n"
                    + "      \"enabled\": true,\n"
                    + "      \"protocol\": \"openid-connect\",\n"
                    + "      \"publicClient\": false,\n"
                    + "      \"secret\": " + json(roleSyncSecret) + ",\n"
                    + "      \"serviceAccountsEnabled\": true,\n"
                    + "      \"standardFlowEnabled\": false,\n"
                    + "      \"implicitFlowEnabled\": false,\n"
                    + "      \"directAccessGrantsEnabled\": false,\n"
                    + "      \"fullScopeAllowed\": false,\n"
                    + "      \"attributes\": {\"access.token.lifespan\": \"60\"},\n"
                    + "      \"defaultClientScopes\": [\"basic\", \"roles\"],\n"
                    + "      \"optionalClientScopes\": []\n"
                    + "    }";
            accounts.add("    {\n"
                    + "      \"username\": \"service-account-campride-role-sync\",\n"
                    + "      \"enabled\": true,\n"
                    + "      \"serviceAccountClientId\": \"campride-role-sync\",\n"
                    + "      \"clientRoles\": {\"realm-management\": [\"view-users\", \"view-realm\"]}\n"
                    + "    }");
            extraRealm = ",\n  \"clientScopeMappings\": {\"realm-management\": [{\"client\": \"campride-role-sync\", "
                    + "\"roles\": [\"view-users\", \"view-realm\"]}]}";
        }
        String users = accounts.stream().collect(Collectors.joining(",\n", "[\n", "\n  ]"));
        // looked for in the template itself: a generated secret (base64url) may legitimately contain "__"
        String skeleton = template.replace("__USERS__", "").replace("__READER_SECRET__", "")
                .replace("__EXTRA_CLIENTS__", "").replace("__EXTRA_REALM__", "");
        String realm = template.replace("__USERS__", users).replace("__READER_SECRET__", readerSecret)
                .replace("__EXTRA_CLIENTS__", extraClients).replace("__EXTRA_REALM__", extraRealm);
        if (skeleton.contains("__")) {
            throw new IllegalStateException("the realm template has an unresolved placeholder");
        }
        return realm;
    }

    private static String user(Person p, String password) {
        return "    {\n"
                + "      \"id\": " + json(p.subject()) + ",\n"
                + "      \"username\": " + json(p.username()) + ",\n"
                + "      \"enabled\": true,\n"
                + "      \"emailVerified\": true,\n"
                + "      \"firstName\": " + json(p.firstName()) + ",\n"
                + "      \"lastName\": " + json(p.lastName()) + ",\n"
                + "      \"email\": " + json(p.email()) + ",\n"
                + "      \"credentials\": [{\"type\": \"password\", \"value\": " + json(password)
                + ", \"temporary\": false}],\n"
                + "      \"realmRoles\": " + p.roles().stream().map(DevEnvironment::json)
                .collect(Collectors.joining(", ", "[", "]")) + "\n"
                + "    }";
    }

    private static String json(String value) {
        if (!value.matches("[A-Za-z0-9 ._@~-]+")) {
            throw new IllegalStateException("a value of the fixture is not plain text");
        }
        return '"' + value + '"';
    }

    // -------------------------------------------------------------------------------------------------- the seed

    /**
     * Plain SQL that runs unchanged in the mysql client and over JDBC. A guard is a temporary table whose CHECK is
     * violated when the guard fails: MySQL then aborts the script, and the name of the constraint says why. All
     * guards come before the first write, and the writes are one transaction (an error leaves it open and the client
     * ends the session, which rolls it back). The script only ever INSERTs rows that
     * are missing: it updates, deletes and truncates nothing, and never touches the journal or the one-time
     * administrator marker.
     */
    static String seed() {
        StringBuilder sql = new StringBuilder();
        sql.append("-- DEVELOPMENT ONLY. Generated by dev/DevEnvironment.java: do not edit, do not commit.\n")
                .append("-- Inserts the synthetic development profiles that are missing from the development database, and nothing else.\n")
                .append("-- It refuses to run unless the session opted in with: SET @").append(OPT_IN_VARIABLE)
                .append(" = '").append(OPT_IN_VALUE).append("'\n")
                .append("-- and only when the selected database is exactly ").append(DEV_DATABASE)
                .append(": it never selects one itself (no USE), the database is the one given to the client\n\n");

        // First of all, before any other statement. CAST AS BINARY: an exact, case-sensitive, unpadded comparison,
        // whatever the collation of the connection. DATABASE() is NULL when none is selected, and NULL never matches.
        guard(sql, "database", "refused_the_selected_database_is_not_" + DEV_DATABASE,
                "SELECT IF(CAST(DATABASE() AS BINARY) = CAST('" + DEV_DATABASE + "' AS BINARY), 1, 0)");
        guard(sql, "optin", "refused_the_session_did_not_opt_in_to_the_development_seed",
                "SELECT IF(@" + OPT_IN_VARIABLE + " = '" + OPT_IN_VALUE + "', 1, 0)");
        guard(sql, "schema", "refused_flyway_below_v4_start_the_user_service_once",
                "SELECT IF((SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0) = 0 AND "
                        + "(SELECT COALESCE(MAX(CAST(version AS UNSIGNED)), 0) FROM flyway_schema_history "
                        + "WHERE version IS NOT NULL) >= 4, 1, 0)");
        guard(sql, "roles", "refused_a_business_role_is_missing_from_the_role_table",
                "SELECT IF((SELECT COUNT(*) FROM role WHERE code IN ('MEMBRE', 'CONDUCTEUR', 'ORGANISATEUR', "
                        + "'ADMINISTRATEUR')) = 4, 1, 0)");

        sql.append("CREATE TEMPORARY TABLE dev_seed_identities (\n"
                + "  subject VARCHAR(255) NOT NULL PRIMARY KEY, email VARCHAR(255) NOT NULL,\n"
                + "  prenom VARCHAR(100) NOT NULL, nom VARCHAR(100) NOT NULL, statut VARCHAR(20) NOT NULL\n"
                + ") DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;\n");
        sql.append("INSERT INTO dev_seed_identities (subject, email, prenom, nom, statut) VALUES\n")
                .append(PEOPLE.stream().map(p -> "  (" + String.join(", ", literal(p.subject()), literal(p.email()),
                        literal(p.firstName()), literal(p.lastName()), literal(p.status())) + ")")
                        .collect(Collectors.joining(",\n"))).append(";\n");
        sql.append("CREATE TEMPORARY TABLE dev_seed_roles (\n"
                + "  subject VARCHAR(255) NOT NULL, role_code VARCHAR(20) NOT NULL\n"
                + ") DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;\n");
        sql.append("INSERT INTO dev_seed_roles (subject, role_code) VALUES\n")
                .append(PEOPLE.stream().flatMap(p -> p.seededRoles().stream()
                        .map(role -> "  (" + literal(p.subject()) + ", " + literal(role) + ")"))
                        .collect(Collectors.joining(",\n"))).append(";\n\n");

        guard(sql, "subject", "refused_a_profile_has_a_development_subject_but_other_data",
                "SELECT IF(COUNT(*) = 0, 1, 0) FROM dev_seed_identities i JOIN utilisateur u "
                        + "ON u.keycloak_subject = i.subject "
                        + "WHERE NOT (u.email = i.email AND u.prenom = i.prenom AND u.nom = i.nom)");
        guard(sql, "email", "refused_a_development_email_belongs_to_another_subject",
                "SELECT IF(COUNT(*) = 0, 1, 0) FROM dev_seed_identities i JOIN utilisateur u ON u.email = i.email "
                        + "WHERE u.keycloak_subject <> i.subject");
        guard(sql, "internal_id", "refused_an_internal_id_equals_a_development_subject",
                "SELECT IF(COUNT(*) = 0, 1, 0) FROM dev_seed_identities i JOIN utilisateur u ON u.id = i.subject");

        sql.append("-- the profiles to create: those whose subject is not there yet. The others are left as they are.\n")
                .append("CREATE TEMPORARY TABLE dev_seed_new AS SELECT i.subject FROM dev_seed_identities i\n"
                        + "  WHERE NOT EXISTS (SELECT 1 FROM utilisateur u WHERE u.keycloak_subject = i.subject);\n\n")
                .append("START TRANSACTION;\n")
                .append("-- internal ids are generated here: they are never the Keycloak subject\n")
                .append("INSERT INTO utilisateur (id, keycloak_subject, prenom, nom, email, statut)\n"
                        + "  SELECT UUID(), i.subject, i.prenom, i.nom, i.email, i.statut\n"
                        + "  FROM dev_seed_new n JOIN dev_seed_identities i ON i.subject = n.subject;\n")
                .append("INSERT INTO attribution_role (utilisateur_id, role_id)\n"
                        + "  SELECT u.id, r.id FROM dev_seed_roles s JOIN dev_seed_new n ON n.subject = s.subject\n"
                        + "  JOIN utilisateur u ON u.keycloak_subject = s.subject JOIN role r ON r.code = s.role_code;\n")
                .append("COMMIT;\n\n");

        sql.append("SELECT u.keycloak_subject AS subject, u.statut, IF(n.subject IS NULL, 'already there', 'created') "
                + "AS outcome,\n  GROUP_CONCAT(r.code ORDER BY r.code) AS roles\n"
                + "FROM dev_seed_identities i JOIN utilisateur u ON u.keycloak_subject = i.subject\n"
                + "LEFT JOIN dev_seed_new n ON n.subject = i.subject\n"
                + "LEFT JOIN attribution_role a ON a.utilisateur_id = u.id LEFT JOIN role r ON r.id = a.role_id\n"
                + "GROUP BY u.keycloak_subject, u.statut, n.subject ORDER BY u.keycloak_subject;\n");
        sql.append("DROP TEMPORARY TABLE dev_seed_new, dev_seed_roles, dev_seed_identities;\n");
        return sql.toString();
    }

    private static void guard(StringBuilder sql, String name, String constraint, String condition) {
        if (constraint.length() > 64) {
            throw new IllegalStateException("constraint name too long: " + constraint);
        }
        sql.append("CREATE TEMPORARY TABLE dev_seed_guard_").append(name).append(" (ok TINYINT NOT NULL, CONSTRAINT ")
                .append(constraint).append(" CHECK (ok = 1));\n")
                .append("INSERT INTO dev_seed_guard_").append(name).append(" ").append(condition).append(";\n");
    }

    private static String literal(String value) {
        if (!value.matches("[A-Za-z0-9 ._@~-]+")) {
            throw new IllegalStateException("a value of the fixture is not plain text");
        }
        return "'" + value + "'";
    }

    // ----------------------------------------------------------------------------------------- the README table

    static String identitiesTable() {
        List<String> lines = new ArrayList<>();
        lines.add("| Compte | Sujet Keycloak (`sub`) | Rôles Keycloak | Rôles `user_db` après mise en place | Statut |");
        lines.add("|---|---|---|---|---|");
        for (Person p : PEOPLE) {
            lines.add("| `" + p.username() + "` | `" + p.subject() + "` | " + String.join(", ", p.roles()) + " | "
                    + String.join(", ", p.roles()) + " | " + p.status() + " |");
        }
        return String.join("\n", lines) + "\n";
    }
}
