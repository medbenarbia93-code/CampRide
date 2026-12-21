package tn.esprit.campride.user.rolesync;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tn.esprit.campride.testsupport.RoleSyncTool;

/** The reconciliation rules of tools/role-sync, on in-memory snapshots: no Keycloak, no database, no Docker. */
class RoleSyncPlannerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MEMBER = "00000000-0000-4000-8000-000000000001";
    private static final String DRIVER = "00000000-0000-4000-8000-000000000002";
    private static final String SUSPENDED = "00000000-0000-4000-8000-000000000003";
    private static final String ORGANIZER = "00000000-0000-4000-8000-000000000004";
    private static final String ADMIN = "00000000-0000-4000-8000-000000000005";

    /** user_db and Keycloak agreeing on the five development people. */
    private static final class World {
        final ObjectNode input = JSON.createObjectNode();
        final ArrayNode profiles = input.putObject("db").putArray("profiles");
        final ObjectNode holders = input.putObject("kc").putObject("holders");
        final ObjectNode accounts = ((ObjectNode) input.get("kc")).putObject("accounts");
        final ObjectNode settings = input.putObject("settings");

        World() {
            for (String role : List.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR")) {
                holders.putObject(role);
            }
            settings.putArray("subjects");
            ((ObjectNode) input.get("db")).put("markerConsumed", true);
            person(MEMBER, "ACTIF", "MEMBRE");
            person(DRIVER, "ACTIF", "MEMBRE", "CONDUCTEUR");
            person(SUSPENDED, "SUSPENDU", "MEMBRE", "CONDUCTEUR");
            person(ORGANIZER, "ACTIF", "MEMBRE", "ORGANISATEUR");
            person(ADMIN, "ACTIF", "MEMBRE", "ADMINISTRATEUR");
        }

        /** In user_db and, identically, a direct assignment in Keycloak. */
        World person(String subject, String status, String... roles) {
            ObjectNode profile = profiles.addObject();
            profile.put("subject", subject).put("statut", status);
            ArrayNode list = profile.putArray("roles");
            ObjectNode account = accounts.putObject(subject).put("enabled", true);
            ArrayNode effective = account.putArray("effective");
            for (String role : roles) {
                list.add(role);
                effective.add(role);
                ((ObjectNode) holders.get(role)).put(subject, true);
            }
            return this;
        }

        World databaseRoles(String subject, String... roles) {
            for (JsonNode p : profiles) {
                if (p.path("subject").asText().equals(subject)) {
                    ArrayNode list = ((ObjectNode) p).putArray("roles");
                    for (String role : roles) {
                        list.add(role);
                    }
                }
            }
            return this;
        }

        World keycloakDirect(String subject, String role, boolean held) {
            if (held) {
                ((ObjectNode) holders.get(role)).put(subject, true);
                effective(subject, role, true);
                // as the tool does for a direct role that user_db does not grant: the inheritance was analysed, nothing found
                sources(subject, role, false);
            } else {
                ((ObjectNode) holders.get(role)).remove(subject);
                effective(subject, role, false);
            }
            return this;
        }

        World effective(String subject, String role, boolean held) {
            ArrayNode effective = (ArrayNode) accounts.get(subject).get("effective");
            for (int i = 0; i < effective.size(); i++) {
                if (effective.get(i).asText().equals(role)) {
                    effective.remove(i);
                    break;
                }
            }
            if (held) {
                effective.add(role);
            }
            return this;
        }

        World sources(String subject, String role, boolean unverifiable, String... labels) {
            ObjectNode account = (ObjectNode) accounts.get(subject);
            ObjectNode entry = (account.has("sources") ? (ObjectNode) account.get("sources") : account.putObject("sources"))
                    .putObject(role);
            entry.put("unverifiable", unverifiable);
            ArrayNode list = entry.putArray("labels");
            for (String label : labels) {
                list.add(label);
            }
            return this;
        }

        World disabled(String subject) {
            ((ObjectNode) accounts.get(subject)).put("enabled", false);
            return this;
        }

        World noAccount(String subject) {
            accounts.remove(subject);
            return this;
        }

        World only(String... subjects) {
            ArrayNode list = settings.putArray("subjects");
            for (String subject : subjects) {
                list.add(subject);
            }
            return this;
        }

        JsonNode plan() throws IOException {
            return JSON.readTree(RoleSyncTool.evaluate(input.toString()));
        }
    }

    private static List<String> operations(JsonNode plan) {
        List<String> list = new ArrayList<>();
        plan.path("operations").forEach(op -> list.add(op.path("action").asText() + " " + op.path("role").asText() + " "
                + op.path("subject").asText().substring(24)));
        return list;
    }

    private static List<String> findings(JsonNode plan) {
        List<String> list = new ArrayList<>();
        plan.path("findings").forEach(f -> list.add(f.path("code").asText()
                + (f.has("subject") ? " " + f.path("subject").asText().substring(24) : "")));
        return list;
    }

    private static JsonNode finding(JsonNode plan, String code) {
        for (JsonNode f : plan.path("findings")) {
            if (f.path("code").asText().equals(code)) {
                return f;
            }
        }
        throw new AssertionError("no finding " + code + " in " + findings(plan));
    }

    private static List<String> texts(JsonNode array) {
        List<String> list = new ArrayList<>();
        array.forEach(e -> list.add(e.asText()));
        return list;
    }

    @Test
    void agreeingSystemsNeedNothingAndTheResultIsDeterministic() throws IOException {
        World world = new World();

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(findings(plan)).isEmpty();
        assertThat(plan.path("adminSafety").path("usableNow").asInt()).isEqualTo(1);
        assertThat(RoleSyncTool.evaluate(world.input.toString())).isEqualTo(RoleSyncTool.evaluate(world.input.toString()));
    }

    @Test
    void aSuspensionNeverChangesAnyRole() throws IOException {
        // the suspended driver keeps CONDUCTEUR on both sides: nothing to do, nothing reported
        assertThat(operations(new World().plan())).isEmpty();
        // and one whose Keycloak role is missing gets it back, suspended or not
        World world = new World().keycloakDirect(SUSPENDED, "CONDUCTEUR", false);
        assertThat(operations(world.plan())).containsExactly("ADD CONDUCTEUR 000000000003");
    }

    @Test
    void aRoleOfTheDatabaseMissingInKeycloakIsAddedAndAnExtraOneIsRemoved() throws IOException {
        World world = new World().keycloakDirect(DRIVER, "CONDUCTEUR", false).keycloakDirect(MEMBER, "ORGANISATEUR", true);

        JsonNode plan = world.plan();

        assertThat(operations(plan)).containsExactly("ADD CONDUCTEUR 000000000002", "REMOVE ORGANISATEUR 000000000001");
        assertThat(texts(plan.path("operations").get(0).path("requires"))).containsExactly("additions");
        assertThat(texts(plan.path("operations").get(1).path("requires"))).containsExactly("removals");
        assertThat(plan.path("operations").get(0).path("phase").asInt())
                .isLessThan(plan.path("operations").get(1).path("phase").asInt());
        assertThat(plan.path("summary").path("blocked").asInt()).isZero();
    }

    @Test
    void memberIsNeverProposedForRemoval() throws IOException {
        World world = new World().databaseRoles(MEMBER); // a profile that lost MEMBRE in user_db (it cannot normally)

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(finding(plan, "MEMBRE_NOT_IN_DATABASE").path("severity").asText()).isEqualTo("BLOCKED");
    }

    @Test
    void removingTheDriverRoleNeedsItsOwnAcknowledgementAndWarnsAboutTrips() throws IOException {
        World world = new World().keycloakDirect(MEMBER, "CONDUCTEUR", true);

        JsonNode op = world.plan().path("operations").get(0);

        assertThat(op.path("action").asText()).isEqualTo("REMOVE");
        assertThat(texts(op.path("requires"))).containsExactly("removals", "driver-removal:" + MEMBER);
        assertThat(op.path("warning").asText()).contains("cancel").contains("trips");
    }

    @Test
    void administratorChangesNeedANamedApprovalAndAdditionsComeBeforeRemovals() throws IOException {
        World world = new World().keycloakDirect(ADMIN, "ADMINISTRATEUR", false) // to add
                .keycloakDirect(MEMBER, "ADMINISTRATEUR", true) // to remove (usable administrators exist: the first one is
                .keycloakDirect(MEMBER, "ORGANISATEUR", true); // already usable only if its effective role stays)
        // E keeps the role effectively (a group gives it) so that a usable administrator exists while its direct one is added
        world.effective(ADMIN, "ADMINISTRATEUR", true).sources(ADMIN, "ADMINISTRATEUR", false, "group /Admins");

        JsonNode plan = world.plan();

        List<String> ops = operations(plan);
        assertThat(ops.indexOf("ADD ADMINISTRATEUR 000000000005")).isLessThan(ops.indexOf("REMOVE ADMINISTRATEUR 000000000001"));
        JsonNode add = plan.path("operations").get(0);
        assertThat(add.path("role").asText()).isEqualTo("ADMINISTRATEUR");
        assertThat(texts(add.path("requires"))).contains("additions", "admin:" + ADMIN);
        JsonNode removal = null;
        for (JsonNode op : plan.path("operations")) {
            if (op.path("action").asText().equals("REMOVE") && op.path("role").asText().equals("ADMINISTRATEUR")) {
                removal = op;
            }
        }
        assertThat(removal).isNotNull();
        assertThat(texts(removal.path("requires"))).contains("removals", "admin:" + MEMBER);
        assertThat(removal.path("phase").asInt()).isEqualTo(4);
        assertThat(plan.path("applyRules").asText()).contains("verified before any removal");
    }

    @Test
    void noAdministratorRemovalIsEverProposedWithoutAUsableAdministrator() throws IOException {
        // the only administrator of user_db is disabled in Keycloak: nobody can administer, so nobody is demoted
        World world = new World().disabled(ADMIN).keycloakDirect(MEMBER, "ADMINISTRATEUR", true);

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(finding(plan, "ADMIN_REMOVAL_REFUSED_NO_USABLE_ADMIN").path("severity").asText()).isEqualTo("BLOCKED");
        assertThat(plan.path("adminSafety").path("usableNow").asInt()).isZero();
        assertThat(plan.path("adminSafety").path("administratorRemovalsAllowed").asBoolean()).isFalse();
    }

    @Test
    void theBootstrapPendingCaseNeverDemotesTheAdministratorOfTheRealm() throws IOException {
        // development realm before the one-time initialization: Keycloak has an administrator, user_db has none
        World world = new World().databaseRoles(ADMIN, "MEMBRE").sources(ADMIN, "ADMINISTRATEUR", false);
        ((ObjectNode) world.input.get("db")).put("markerConsumed", false);

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(findings(plan)).contains("ADMIN_REMOVAL_REFUSED_NO_USABLE_ADMIN 000000000005", "BOOTSTRAP_PENDING");
    }

    @Test
    void administratorSafetyIsGlobalEvenWhenSubjectsAreFiltered() throws IOException {
        // E is the only administrator and is not usable; the filter names only the account that would be demoted
        World unusable = new World().disabled(ADMIN).keycloakDirect(MEMBER, "ADMINISTRATEUR", true).only(MEMBER);
        assertThat(operations(unusable.plan())).isEmpty();
        assertThat(unusable.plan().path("adminSafety").path("usableNow").asInt()).isZero();

        // and with a usable administrator that the filter does not name, the removal is allowed
        World usable = new World().keycloakDirect(MEMBER, "ADMINISTRATEUR", true).only(MEMBER);
        assertThat(operations(usable.plan())).containsExactly("REMOVE ADMINISTRATEUR 000000000001");
        assertThat(usable.plan().path("adminSafety").path("usableNow").asInt()).isEqualTo(1);
    }

    @Test
    void aRoleHeldOnlyByInheritanceIsReportedWithItsSourceAndCannotBeRemovedFromHere() throws IOException {
        World world = new World().effective(ORGANIZER, "CONDUCTEUR", true)
                .sources(ORGANIZER, "CONDUCTEUR", false, "group /Parent/Child via composite-role bundle");

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        JsonNode conflict = finding(plan, "INHERITED_ONLY_NOT_IN_DATABASE");
        assertThat(conflict.path("severity").asText()).isEqualTo("BLOCKED");
        assertThat(conflict.path("role").asText()).isEqualTo("CONDUCTEUR");
        assertThat(texts(conflict.path("sources"))).containsExactly("group /Parent/Child via composite-role bundle");
        assertThat(plan.path("summary").path("blocked").asInt()).isEqualTo(1);
    }

    @Test
    void anInheritedRoleWithoutAnExplanationIsStillReported() throws IOException {
        World world = new World().effective(MEMBER, "ADMINISTRATEUR", true);

        JsonNode conflict = finding(world.plan(), "INHERITED_ONLY_NOT_IN_DATABASE");

        assertThat(texts(conflict.path("sources"))).containsExactly("unexplained");
    }

    @Test
    void aRoleTheDatabaseGrantsButOnlyInheritanceProvidesGetsADirectAssignmentAndAWarning() throws IOException {
        World world = new World().keycloakDirect(DRIVER, "CONDUCTEUR", false).effective(DRIVER, "CONDUCTEUR", true)
                .sources(DRIVER, "CONDUCTEUR", false, "group /Drivers");

        JsonNode plan = world.plan();

        assertThat(operations(plan)).containsExactly("ADD CONDUCTEUR 000000000002");
        assertThat(finding(plan, "INHERITED_ONLY_IN_DATABASE").path("severity").asText()).isEqualTo("WARN");
    }

    @Test
    void aRemovalThatInheritanceWouldMakeMeaninglessIsBlockedNotProposed() throws IOException {
        World world = new World().keycloakDirect(MEMBER, "ORGANISATEUR", true)
                .sources(MEMBER, "ORGANISATEUR", false, "group /Parent");

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(texts(finding(plan, "REMOVAL_INEFFECTIVE_INHERITED").path("sources"))).containsExactly("group /Parent");
    }

    @Test
    void aRemovalThatCannotBeCheckedAgainstClientCompositesIsBlocked() throws IOException {
        World world = new World().keycloakDirect(MEMBER, "ORGANISATEUR", true)
                .sources(MEMBER, "ORGANISATEUR", true);

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(finding(plan, "INHERITANCE_UNVERIFIABLE").path("severity").asText()).isEqualTo("BLOCKED");
    }

    @Test
    void aRemovalWhoseInheritanceWasNeverAnalysedIsNotProposed() throws IOException {
        World world = new World().keycloakDirect(MEMBER, "ORGANISATEUR", true);
        ((ObjectNode) world.accounts.get(MEMBER)).remove("sources"); // nothing says the analysis was made

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(finding(plan, "INHERITANCE_UNVERIFIABLE").path("severity").asText()).isEqualTo("BLOCKED");
    }

    @Test
    void aRoleThatAnUnopenableDefaultRoleMayGrantIsNeverRemoved() throws IOException {
        World world = new World().keycloakDirect(MEMBER, "ORGANISATEUR", true).keycloakDirect(DRIVER, "ORGANISATEUR", true);
        ((ObjectNode) world.input.get("kc")).putArray("defaultRoleUnproven").add("ORGANISATEUR");

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(findings(plan)).contains("INHERITANCE_UNVERIFIABLE 000000000001", "INHERITANCE_UNVERIFIABLE 000000000002");
        // another role is not affected, and an addition never depends on it
        World other = new World().keycloakDirect(MEMBER, "CONDUCTEUR", true).keycloakDirect(DRIVER, "CONDUCTEUR", false);
        ((ObjectNode) other.input.get("kc")).putArray("defaultRoleUnproven").add("ORGANISATEUR");
        assertThat(operations(other.plan())).containsExactly("ADD CONDUCTEUR 000000000002", "REMOVE CONDUCTEUR 000000000001");
    }

    @Test
    void aClientCompositeThatCannotBeOpenedBlocksTheRemovalEvenWhenAnotherSourceIsFound() throws IOException {
        World world = new World().keycloakDirect(MEMBER, "CONDUCTEUR", true).sources(MEMBER, "CONDUCTEUR", true, "group /Drivers");

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(findings(plan)).contains("REMOVAL_INEFFECTIVE_INHERITED 000000000001");
    }

    @Test
    void aProfileWithoutAKeycloakAccountIsReportedAndNeverCreated() throws IOException {
        World world = new World().noAccount(ORGANIZER);

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(finding(plan, "MISSING_KEYCLOAK_ACCOUNT").path("severity").asText()).isEqualTo("BLOCKED");
        world.settings.put("allowMissingAccounts", true);
        assertThat(finding(world.plan(), "MISSING_KEYCLOAK_ACCOUNT").path("severity").asText()).isEqualTo("WARN");
        assertThat(world.plan().path("summary").path("blocked").asInt()).isZero();
    }

    @Test
    void mostProfilesLackingAnAccountSuggestsTheWrongRealmOrDatabase() throws IOException {
        World world = new World().noAccount(MEMBER).noAccount(DRIVER).noAccount(SUSPENDED);

        JsonNode plan = world.plan();

        assertThat(plan.path("guard").path("code").asText()).isEqualTo("TARGET_MISMATCH_SUSPECTED");
        world.settings.put("allowMissingAccounts", true);
        assertThat(world.plan().has("guard")).isFalse();
    }

    @Test
    void accountsHoldingRolesWithoutAProfileAreReportedOnlyAndAFilterHidesOthers() throws IOException {
        String stranger = "00000000-0000-4000-8000-0000000000aa";
        World world = new World();
        ((ObjectNode) world.holders.get("CONDUCTEUR")).put(stranger, true);

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(finding(plan, "ORPHAN_ROLE_HOLDER").path("severity").asText()).isEqualTo("WARN");
        assertThat(plan.path("summary").path("blocked").asInt()).isZero();
        assertThat(findings(world.only(MEMBER).plan())).doesNotContain("ORPHAN_ROLE_HOLDER 0000000000aa");
    }

    @Test
    void tooManyRemovalsAreNotProposedAtAll() throws IOException {
        World world = new World();
        for (int i = 0; i < 3; i++) {
            world.keycloakDirect(MEMBER, "ORGANISATEUR", true).keycloakDirect(DRIVER, "ORGANISATEUR", true)
                    .keycloakDirect(SUSPENDED, "ORGANISATEUR", true);
        }
        world.settings.put("maxRemovals", 2);

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(finding(plan, "MAX_REMOVALS_EXCEEDED").path("severity").asText()).isEqualTo("BLOCKED");
        world.settings.put("maxRemovals", 3);
        assertThat(operations(world.plan())).hasSize(3);
    }

    @Test
    void aRealmThatGrantsRolesIndirectlyProposesNothing() throws IOException {
        World world = new World().keycloakDirect(DRIVER, "CONDUCTEUR", false);
        ((ObjectNode) world.input.get("kc")).putArray("realmFindings").addObject()
                .put("code", "REALM_INHERITANCE_DEFAULT_ROLE").put("detail", "the default role contains MEMBRE");

        JsonNode plan = world.plan();

        assertThat(operations(plan)).isEmpty();
        assertThat(finding(plan, "REALM_INHERITANCE_DEFAULT_ROLE").path("severity").asText()).isEqualTo("BLOCKED");
    }

    @Test
    void aDisabledAccountIsReconciledAndFlagged() throws IOException {
        World world = new World().disabled(DRIVER).keycloakDirect(DRIVER, "CONDUCTEUR", false);

        JsonNode plan = world.plan();

        assertThat(operations(plan)).containsExactly("ADD CONDUCTEUR 000000000002");
        assertThat(findings(plan)).contains("ACCOUNT_DISABLED 000000000002");
    }

    @Test
    void anInvalidSubjectIsReportedAndSkipped() throws IOException {
        World world = new World();
        world.profiles.addObject().put("subject", "not-a-uuid").put("statut", "ACTIF").putArray("roles").add("MEMBRE");

        JsonNode plan = world.plan();

        assertThat(findings(plan).stream().anyMatch(f -> f.startsWith("INVALID_SUBJECT"))).isTrue();
        assertThat(operations(plan)).isEmpty();
    }

    @Test
    void thePlanNeverCarriesAnythingButSubjectsRolesAndCodes() throws IOException {
        World world = new World().keycloakDirect(DRIVER, "CONDUCTEUR", false).effective(ORGANIZER, "CONDUCTEUR", true);

        String plan = RoleSyncTool.evaluate(world.input.toString());

        assertThat(plan).doesNotContain("@").doesNotContain("password").doesNotContain("secret").doesNotContain("eyJ")
                .doesNotContain("email").doesNotContain("username");
    }

    // --- the privileges of the database account ---

    private static final String USER = "`campride_rolesync_ro`@`%`";
    private static final List<String> GOOD = List.of(
            "GRANT USAGE ON *.* TO " + USER,
            "GRANT SELECT (`utilisateur_id`, `role_id`) ON `user_db_dev`.`attribution_role` TO " + USER,
            "GRANT SELECT (`version`, `success`) ON `user_db_dev`.`flyway_schema_history` TO " + USER,
            "GRANT SELECT (`id`, `initialise_le`) ON `user_db_dev`.`initialisation_admin` TO " + USER,
            "GRANT SELECT (`id`, `date_action`) ON `user_db_dev`.`journal_administration` TO " + USER,
            "GRANT SELECT (`id`, `code`) ON `user_db_dev`.`role` TO " + USER,
            "GRANT SELECT (`id`, `keycloak_subject`, `statut`) ON `user_db_dev`.`utilisateur` TO " + USER);

    private static List<String> plus(String... more) {
        List<String> list = new ArrayList<>(GOOD);
        list.addAll(List.of(more));
        return list;
    }

    @Test
    void onlyTheExactSelectGrantsOfTheDedicatedAccountAreAccepted() {
        assertThat(RoleSyncTool.grantsRefusal(GOOD, "user_db_dev")).isNull();
    }

    @Test
    void anyOtherPrivilegeIsRefused() {
        assertThat(RoleSyncTool.grantsRefusal(plus("GRANT ALL PRIVILEGES ON *.* TO " + USER), "user_db_dev"))
                .isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(List.of("GRANT ALL PRIVILEGES ON *.* TO `campride`@`%`"), "user_db_dev"))
                .isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(plus("GRANT SELECT ON `user_db_dev`.`utilisateur` TO " + USER), "user_db_dev"))
                .as("table-wide SELECT would expose e-mail addresses").isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(plus("GRANT SELECT (`email`) ON `user_db_dev`.`utilisateur` TO " + USER),
                "user_db_dev")).isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(plus("GRANT INSERT ON `user_db_dev`.`role` TO " + USER), "user_db_dev"))
                .isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(plus("GRANT UPDATE (`code`) ON `user_db_dev`.`role` TO " + USER), "user_db_dev"))
                .isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(plus("GRANT SELECT (`id`) ON `user_db`.`utilisateur` TO " + USER), "user_db_dev"))
                .as("another database").isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(plus("GRANT SELECT (`id`) ON `user_db_dev`.`other_table` TO " + USER), "user_db_dev"))
                .isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(List.of("GRANT USAGE ON *.* TO " + USER + " WITH GRANT OPTION"), "user_db_dev"))
                .isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(plus("GRANT `some_role`@`%` TO " + USER), "user_db_dev"))
                .isEqualTo("PRIVILEGES_NOT_READ_ONLY");
        assertThat(RoleSyncTool.grantsRefusal(GOOD, "user_db")).isEqualTo("PRIVILEGES_NOT_READ_ONLY");
    }

    @Test
    void anAccountThatCannotReadWhatTheToolNeedsIsRefusedWithAClearCode() {
        assertThat(RoleSyncTool.grantsRefusal(GOOD.subList(0, GOOD.size() - 1), "user_db_dev"))
                .isEqualTo("MISSING_DB_PRIVILEGES");
        assertThat(RoleSyncTool.grantsRefusal(List.of("GRANT USAGE ON *.* TO " + USER), "user_db_dev"))
                .isEqualTo("MISSING_DB_PRIVILEGES");
    }

    // --- the tool cannot write by construction ---

    @Test
    void theSourceHasNoWritePathToKeycloakOrTheDatabase() throws IOException {
        String source = Files.readString(RoleSyncTool.SOURCE);

        // U7C.2: outside the Writer class the only POST is still the token request; inside it, the token request and
        // the one addition of a role mapping (see RoleSyncApplyRulesTest for what that class can send)
        int writerStart = source.indexOf("static final class Writer");
        int writerEnd = source.indexOf("static void verifyWriter");
        assertThat(writerStart).isPositive().isLessThan(writerEnd);
        String outsideTheWriter = source.substring(0, writerStart) + source.substring(writerEnd);
        assertThat(outsideTheWriter.split("\\.POST\\(", -1)).as("the only POST is the token request").hasSize(2);
        assertThat(source.substring(writerStart, writerEnd).split("\\.POST\\(", -1)).as("token, and one addition")
                .hasSize(3);
        assertThat(source).doesNotContain(".PUT(", ".DELETE(", ".method(", "executeUpdate", "executeBatch", ".execute(",
                "setReadOnly(false)", "Runtime.getRuntime", "ProcessBuilder");
        assertThat(source).containsPattern("setReadOnly\\(true\\)").containsPattern("TRANSACTION_REPEATABLE_READ");
        // every SQL string of the tool is a SELECT or SHOW GRANTS
        java.util.regex.Matcher sql = java.util.regex.Pattern.compile("executeQuery\\(\\s*\"([A-Z]+)").matcher(source);
        int queries = 0;
        while (sql.find()) {
            queries++;
            assertThat(sql.group(1)).isIn("SELECT", "SHOW");
        }
        assertThat(queries).isGreaterThanOrEqualTo(6);
        // nothing in it knows the Keycloak administrator
        assertThat(source).doesNotContain("admin-cli", "KEYCLOAK_ADMIN", "/realms/master");
    }
}
