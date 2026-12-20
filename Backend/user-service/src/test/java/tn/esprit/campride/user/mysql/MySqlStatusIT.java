package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;
import static tn.esprit.campride.testsupport.EmetteurDeTest.verificateur;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.esprit.campride.testsupport.EmetteurDeTest;

/**
 * Status changes over real HTTP on a Flyway-built MySQL schema. To make requests race, a third connection holds the
 * marker row until MySQL reports every request blocked on it.
 */
@ExtendWith(OutputCaptureExtension.class)
class MySqlStatusIT {

    private static String database;
    private static ConfigurableApplicationContext app;
    private static JdbcTemplate jdbc;
    private static String racine;
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private String alice;
    private String bob;
    private String user;

    @BeforeAll
    static void start() {
        database = MySqlSupport.emptyDatabase();
        app = MySqlSupport.start(database,
                "--spring.security.oauth2.resourceserver.jwt.issuer-uri=" + EmetteurDeTest.ISSUER,
                "--spring.datasource.hikari.maximum-pool-size=10");
        jdbc = MySqlSupport.jdbc(database);
        racine = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
    }

    @AfterAll
    static void stop() {
        app.close();
    }

    /** Two active administrators and one driver. */
    @BeforeEach
    void profiles() {
        jdbc.update("delete from journal_administration");
        jdbc.update("delete from attribution_role");
        jdbc.update("delete from utilisateur");
        jdbc.update("update initialisation_admin set initialise_le = null");
        alice = creer("MEMBRE", "ADMINISTRATEUR");
        bob = creer("MEMBRE", "ADMINISTRATEUR");
        user = creer("MEMBRE", "CONDUCTEUR");
    }

    private static String creer(String... codes) {
        String id = UUID.randomUUID().toString();
        String subject = UUID.randomUUID().toString();
        jdbc.update("insert into utilisateur (id, keycloak_subject, prenom, nom, email) values (?, ?, 'a', 'b', ?)",
                id, subject, subject + "@campride.test");
        for (String code : codes) {
            jdbc.update("insert into attribution_role (utilisateur_id, role_id) select ?, id from role "
                    + "where code = ?", id, code);
        }
        return subject;
    }

    private static String status(String subject) {
        return jdbc.queryForObject("select statut from utilisateur where keycloak_subject = ?", String.class, subject);
    }

    private static List<String> assignments() {
        return jdbc.queryForList("select concat(utilisateur_id, ' ', role_id) from attribution_role order by 1",
                String.class);
    }

    private static List<String> journal() {
        return jdbc.queryForList("select action from journal_administration order by date_action", String.class);
    }

    private static long activeAdministrators() {
        return jdbc.queryForObject("select count(*) from attribution_role a join role r on r.id = a.role_id "
                + "join utilisateur u on u.id = a.utilisateur_id "
                + "where r.code = 'ADMINISTRATEUR' and u.statut = 'ACTIF'", Long.class);
    }

    private static CompletableFuture<HttpResponse<String>> send(String methode, String chemin, String token,
                                                                String corps) {
        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(racine + chemin))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(40))
                .method(methode, corps == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(corps));
        if (corps != null) {
            requete.header("Content-Type", "application/json");
        }
        return HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String admin(String subject) {
        return signer(personne(subject, "ADMINISTRATEUR"));
    }

    private static CompletableFuture<HttpResponse<String>> change(String appelant, String cible, String statut) {
        return send("PATCH", "/api/utilisateurs/" + cible + "/statut", admin(appelant),
                "{\"statut\":\"" + statut + "\"}");
    }

    private static CompletableFuture<HttpResponse<String>> revoke(String appelant, String cible) {
        return send("DELETE", "/api/utilisateurs/" + cible + "/roles/ADMINISTRATEUR", admin(appelant), null);
    }

    private interface Requests {
        List<CompletableFuture<HttpResponse<String>>> send();
    }

    /**
     * Holds the marker, sends the requests, waits until all of them are blocked on it (so all have passed the
     * authorization filter), runs {@code meanwhile} in the holding transaction, then releases them.
     */
    private static List<Integer> whileMarkerHeld(Requests requests, String... meanwhile) throws Exception {
        try (Connection holder = MySqlSupport.dataSource(database).getConnection();
             Statement statement = holder.createStatement()) {
            holder.setAutoCommit(false);
            statement.executeQuery("select * from initialisation_admin where id = 1 for update").close();
            List<CompletableFuture<HttpResponse<String>>> sent = requests.send();
            MySqlSupport.awaitMarkerWaiters(database, sent.size(), sent);
            for (String sql : meanwhile) {
                assertThat(statement.executeUpdate(sql)).isPositive();
            }
            holder.commit();
            List<Integer> statuses = new ArrayList<>();
            for (CompletableFuture<HttpResponse<String>> response : sent) {
                statuses.add(response.get(30, TimeUnit.SECONDS).statusCode());
            }
            return statuses.stream().sorted().toList();
        }
    }

    @Test
    void suspensionAndReactivationAreSeenByCarpooling() {
        List<String> before = assignments();
        String machine = signer(verificateur(UUID.randomUUID().toString()));
        String url = "/api/utilisateurs/" + user;
        String expected = "{\"keycloakSubject\":\"" + user + "\",\"statut\":\"%s\","
                + "\"roles\":[\"MEMBRE\",\"CONDUCTEUR\"]}";

        assertThat(change(alice, user, "SUSPENDU").join().statusCode()).isEqualTo(200);
        assertThat(send("GET", url, machine, null).join().body()).isEqualTo(expected.formatted("SUSPENDU"));

        assertThat(change(alice, user, "ACTIF").join().statusCode()).isEqualTo(200);
        assertThat(send("GET", url, machine, null).join().body()).isEqualTo(expected.formatted("ACTIF"));
        assertThat(assignments()).isEqualTo(before);
        assertThat(journal()).containsExactly("SUSPENSION", "REACTIVATION");
    }

    @Test
    void twoAdministratorsSuspendingEachOtherLeaveOne() throws Exception {
        assertThat(whileMarkerHeld(() -> List.of(
                change(alice, bob, "SUSPENDU"), change(bob, alice, "SUSPENDU"))))
                .containsExactly(200, 403);

        assertThat(activeAdministrators()).isOne();
        assertThat(journal()).containsExactly("SUSPENSION");
    }

    @Test
    void revokingAndSuspendingEachOtherLeaveOne() throws Exception {
        assertThat(whileMarkerHeld(() -> List.of(revoke(alice, bob), change(bob, alice, "SUSPENDU"))))
                .containsAnyOf(200, 204).contains(403).hasSize(2);

        assertThat(activeAdministrators()).isOne();
        assertThat(journal()).hasSize(1);
    }

    /** Bob suspends Alice while giving up his own role: whichever goes second is refused. */
    @Test
    void steppingDownWhileSuspendingTheOtherLeavesOne() throws Exception {
        List<Integer> statuses = whileMarkerHeld(() -> List.of(revoke(bob, bob), change(bob, alice, "SUSPENDU")));

        assertThat(statuses).isIn(List.of(204, 403), List.of(200, 409));
        assertThat(activeAdministrators()).isOne();
        assertThat(journal()).hasSize(1);
    }

    @Test
    void theSameSuspensionSentTogetherSucceedsForEach() throws Exception {
        assertThat(whileMarkerHeld(() -> List.of(change(alice, user, "SUSPENDU"), change(bob, user, "SUSPENDU"),
                change(alice, user, "SUSPENDU"))))
                .containsExactly(200, 200, 200);

        assertThat(status(user)).isEqualTo("SUSPENDU");
        assertThat(journal()).containsExactly("SUSPENSION");
    }

    @ParameterizedTest
    @ValueSource(strings = {"role removed", "suspended"})
    void anAdministratorWhoLosesTheRightWhileWaitingChangesNothing(String loss) throws Exception {
        String sql = loss.equals("suspended")
                ? "update utilisateur set statut = 'SUSPENDU' where keycloak_subject = '" + alice + "'"
                : "delete a from attribution_role a join role r on r.id = a.role_id join utilisateur u "
                + "on u.id = a.utilisateur_id where r.code = 'ADMINISTRATEUR' and u.keycloak_subject = '" + alice + "'";

        assertThat(whileMarkerHeld(() -> List.of(change(alice, user, "SUSPENDU"), change(alice, bob, "SUSPENDU")),
                sql)).containsExactly(403, 403);

        assertThat(status(user)).isEqualTo("ACTIF");
        assertThat(status(bob)).isEqualTo("ACTIF");
        assertThat(journal()).isEmpty();
    }

    @Test
    void aDatabaseFailureRollsEverythingBack(CapturedOutput output) {
        jdbc.execute("CREATE TRIGGER refuse_status AFTER UPDATE ON utilisateur "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'panne simulee'");
        try {
            HttpResponse<String> response = change(alice, user, "SUSPENDU").join();

            assertThat(response.statusCode()).isEqualTo(500);
            assertThat(response.body()).doesNotContain("panne simulee", "SQL");
            assertThat(status(user)).isEqualTo("ACTIF");
            assertThat(jdbc.queryForObject("select initialise_le is null from initialisation_admin", Boolean.class))
                    .isTrue();
            assertThat(journal()).isEmpty();
            assertThat(output.getAll()).doesNotContain("panne simulee", alice, user);
        } finally {
            jdbc.execute("DROP TRIGGER refuse_status");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDU", "ACTIF"})
    void aStatusChangeThatCannotBeRecordedIsRolledBack(String wanted, CapturedOutput output) {
        String current = wanted.equals("ACTIF") ? "SUSPENDU" : "ACTIF";
        jdbc.update("update utilisateur set statut = ? where keycloak_subject = ?", current, user);
        jdbc.execute("CREATE TRIGGER refuse_entry BEFORE INSERT ON journal_administration "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'panne simulee'");
        try {
            HttpResponse<String> response = change(alice, user, wanted).join();

            assertThat(response.statusCode()).isEqualTo(500);
            assertThat(response.body()).doesNotContain("panne simulee", "SQL");
            assertThat(status(user)).isEqualTo(current);
            assertThat(journal()).isEmpty();
            assertThat(output.getAll()).doesNotContain("panne simulee", alice, user);
        } finally {
            jdbc.execute("DROP TRIGGER refuse_entry");
        }
    }
}
