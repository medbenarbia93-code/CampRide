package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;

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
 * Role changes over real HTTP on a Flyway-built MySQL schema. To make requests race, a third connection holds the
 * marker row until every request is seen waiting for it.
 */
@ExtendWith(OutputCaptureExtension.class)
class MySqlRoleIT {

    private static final String LOCK_MARKER = "select * from initialisation_admin where id = 1 for update";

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

    /** Two active administrators, added behind the service's back, and one member. */
    @BeforeEach
    void profiles() {
        jdbc.update("delete from journal_administration");
        jdbc.update("delete from attribution_role");
        jdbc.update("delete from utilisateur");
        jdbc.update("delete from initialisation_admin");
        jdbc.update("insert into initialisation_admin (id) values (1)");
        alice = creer("MEMBRE", "ADMINISTRATEUR");
        bob = creer("MEMBRE", "ADMINISTRATEUR");
        user = creer("MEMBRE");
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

    private static List<String> roles(String subject) {
        return jdbc.queryForList("select r.code from attribution_role a join role r on r.id = a.role_id "
                + "join utilisateur u on u.id = a.utilisateur_id where u.keycloak_subject = ? order by r.code",
                String.class, subject);
    }

    private static long activeAdministrators() {
        return jdbc.queryForObject("select count(*) from attribution_role a join role r on r.id = a.role_id "
                + "join utilisateur u on u.id = a.utilisateur_id "
                + "where r.code = 'ADMINISTRATEUR' and u.statut = 'ACTIF'", Long.class);
    }

    /** "action role" of each journal entry. */
    private static List<String> journal() {
        return jdbc.queryForList("select concat(action, ' ', role_code) from journal_administration "
                + "order by date_action", String.class);
    }

    private static boolean consumed() {
        return jdbc.queryForObject("select initialise_le is not null from initialisation_admin", Boolean.class);
    }

    private static CompletableFuture<HttpResponse<String>> send(String methode, String chemin, String appelant,
                                                                String corps) {
        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(racine + chemin))
                .header("Authorization", "Bearer " + signer(personne(appelant, "ADMINISTRATEUR")))
                .timeout(Duration.ofSeconds(40))
                .method(methode, corps == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(corps));
        if (corps != null) {
            requete.header("Content-Type", "application/json");
        }
        return HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static CompletableFuture<HttpResponse<String>> assign(String appelant, String cible, String code) {
        return send("POST", "/api/utilisateurs/" + cible + "/roles", appelant, "{\"code\":\"" + code + "\"}");
    }

    private static CompletableFuture<HttpResponse<String>> remove(String appelant, String cible, String code) {
        return send("DELETE", "/api/utilisateurs/" + cible + "/roles/" + code, appelant, null);
    }

    private interface Requests {
        List<CompletableFuture<HttpResponse<String>>> send();
    }

    /**
     * Holds the marker, sends the requests, waits until all of them are blocked on it (so all have passed the
     * authorization filter), runs {@code meanwhile} in the holding transaction, then releases them.
     */
    private static List<HttpResponse<String>> whileMarkerHeld(int expected, Requests requests,
                                                              String... meanwhile) throws Exception {
        try (Connection holder = MySqlSupport.dataSource(database).getConnection();
             Statement statement = holder.createStatement()) {
            holder.setAutoCommit(false);
            statement.executeQuery(LOCK_MARKER).close();
            List<CompletableFuture<HttpResponse<String>>> sent = requests.send();
            MySqlSupport.awaitMarkerWaiters(database, expected, sent);
            for (String sql : meanwhile) {
                assertThat(statement.executeUpdate(sql)).isPositive();
            }
            holder.commit();
            List<HttpResponse<String>> responses = new ArrayList<>();
            for (CompletableFuture<HttpResponse<String>> response : sent) {
                responses.add(response.get(30, TimeUnit.SECONDS));
            }
            return responses;
        }
    }

    private static List<Integer> statuses(List<HttpResponse<String>> responses) {
        return responses.stream().map(HttpResponse::statusCode).sorted().toList();
    }

    @Test
    void twoAdministratorsRevokingEachOtherLeaveOne() throws Exception {
        var responses = whileMarkerHeld(2, () -> List.of(
                remove(alice, bob, "ADMINISTRATEUR"), remove(bob, alice, "ADMINISTRATEUR")));

        assertThat(statuses(responses)).containsExactly(204, 403);
        assertThat(activeAdministrators()).isOne();
        assertThat(journal()).containsExactly("RETRAIT_ROLE ADMINISTRATEUR");
    }

    @Test
    void twoAdministratorsSteppingDownTogetherLeaveOne() throws Exception {
        var responses = whileMarkerHeld(2, () -> List.of(
                remove(alice, alice, "ADMINISTRATEUR"), remove(bob, bob, "ADMINISTRATEUR")));

        assertThat(statuses(responses)).containsExactly(204, 409);
        assertThat(activeAdministrators()).isOne();
        assertThat(journal()).containsExactly("RETRAIT_ROLE ADMINISTRATEUR");
    }

    @Test
    void theSameAssignmentSentTogetherIsMadeOnce() throws Exception {
        var responses = whileMarkerHeld(6, () -> {
            List<CompletableFuture<HttpResponse<String>>> sent = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                sent.add(assign(i % 2 == 0 ? alice : bob, user, "CONDUCTEUR"));
            }
            return sent;
        });

        assertThat(statuses(responses)).containsExactly(201, 409, 409, 409, 409, 409);
        assertThat(roles(user)).containsExactly("MEMBRE", "CONDUCTEUR");
        assertThat(journal()).containsExactly("ATTRIBUTION_ROLE CONDUCTEUR");
    }

    @ParameterizedTest
    @ValueSource(strings = {"role removed", "suspended"})
    void anAdministratorWhoLosesTheRightWhileWaitingChangesNothing(String loss) throws Exception {
        String sql = loss.equals("suspended")
                ? "update utilisateur set statut = 'SUSPENDU' where keycloak_subject = '" + alice + "'"
                : "delete a from attribution_role a join role r on r.id = a.role_id join utilisateur u "
                + "on u.id = a.utilisateur_id where r.code = 'ADMINISTRATEUR' and u.keycloak_subject = '" + alice + "'";
        jdbc.update("insert into attribution_role (utilisateur_id, role_id) select u.id, r.id from utilisateur u, "
                + "role r where u.keycloak_subject = ? and r.code = 'ORGANISATEUR'", user);

        var responses = whileMarkerHeld(2, () -> List.of(
                assign(alice, user, "CONDUCTEUR"), remove(alice, user, "ORGANISATEUR")), sql);

        assertThat(statuses(responses)).containsExactly(403, 403);
        assertThat(roles(user)).containsExactly("MEMBRE", "ORGANISATEUR");
        assertThat(journal()).isEmpty();
    }

    @Test
    void aRefusedChangeStillClosesThePendingBootstrap() {
        assertThat(consumed()).isFalse();

        assertThat(assign(alice, user, "MEMBRE").join().statusCode()).isEqualTo(409);

        assertThat(consumed()).isTrue();
    }

    @Test
    void removingAnAdministratorClosesThePendingBootstrap() {
        assertThat(remove(alice, bob, "ADMINISTRATEUR").join().statusCode()).isEqualTo(204);

        assertThat(consumed()).isTrue();
        assertThat(roles(bob)).containsExactly("MEMBRE");
    }

    @Test
    void withoutTheMarkerRowNothingChanges() {
        jdbc.update("delete from initialisation_admin");

        assertThat(assign(alice, user, "CONDUCTEUR").join().statusCode()).isEqualTo(500);

        assertThat(roles(user)).containsExactly("MEMBRE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"INSERT", "DELETE"})
    void aRoleChangeThatCannotBeRecordedIsRolledBack(String operation, CapturedOutput output) {
        jdbc.execute("CREATE TRIGGER refuse_entry BEFORE INSERT ON journal_administration "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'panne simulee'");
        try {
            HttpResponse<String> response = operation.equals("INSERT")
                    ? assign(alice, user, "CONDUCTEUR").join()
                    : remove(alice, bob, "ADMINISTRATEUR").join();

            assertThat(response.statusCode()).isEqualTo(500);
            assertThat(response.body()).doesNotContain("panne simulee", "SQL");
            assertThat(roles(user)).containsExactly("MEMBRE");
            assertThat(roles(bob)).containsExactly("MEMBRE", "ADMINISTRATEUR");
            assertThat(consumed()).isFalse();
            assertThat(journal()).isEmpty();
            assertThat(output.getAll()).doesNotContain("panne simulee", alice, bob, user);
        } finally {
            jdbc.execute("DROP TRIGGER refuse_entry");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"INSERT", "DELETE"})
    void aDatabaseFailureRollsEverythingBack(String operation, CapturedOutput output) {
        jdbc.execute("CREATE TRIGGER refuse_change AFTER " + operation + " ON attribution_role "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'panne simulee'");
        try {
            HttpResponse<String> response = operation.equals("INSERT")
                    ? assign(alice, user, "CONDUCTEUR").join()
                    : remove(alice, bob, "ADMINISTRATEUR").join();

            assertThat(response.statusCode()).isEqualTo(500);
            assertThat(response.body()).doesNotContain("panne simulee", "SQL");
            assertThat(roles(user)).containsExactly("MEMBRE");
            assertThat(roles(bob)).containsExactly("MEMBRE", "ADMINISTRATEUR");
            assertThat(consumed()).isFalse();
            assertThat(journal()).isEmpty();
            assertThat(output.getAll()).doesNotContain("panne simulee", alice, bob, user);
        } finally {
            jdbc.execute("DROP TRIGGER refuse_change");
        }
    }
}
