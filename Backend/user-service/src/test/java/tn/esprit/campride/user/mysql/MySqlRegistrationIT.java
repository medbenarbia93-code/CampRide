package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.esprit.campride.testsupport.EmetteurDeTest;

/** Registration over real HTTP, against the real application on a Flyway-built MySQL schema. */
@ExtendWith(OutputCaptureExtension.class)
class MySqlRegistrationIT {

    private static final int SIMULTANEOUS = 8;

    private static String database;
    private static ConfigurableApplicationContext app;
    private static JdbcTemplate jdbc;
    private static URI url;
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeAll
    static void start() {
        database = MySqlSupport.emptyDatabase();
        app = MySqlSupport.start(database,
                "--spring.security.oauth2.resourceserver.jwt.issuer-uri=" + EmetteurDeTest.ISSUER,
                "--spring.datasource.hikari.maximum-pool-size=10");
        jdbc = MySqlSupport.jdbc(database);
        url = URI.create("http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port")
                + "/api/utilisateurs");
    }

    @AfterAll
    static void stop() {
        app.close();
    }

    @BeforeEach
    void noProfiles() {
        jdbc.update("delete from attribution_role");
        jdbc.update("delete from utilisateur");
    }

    private static String token(String subject, String email) {
        return signer(personne(subject).claim("email", email));
    }

    private static CompletableFuture<HttpResponse<String>> envoyer(String token) {
        HttpRequest requete = HttpRequest.newBuilder(url)
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        return HTTP.sendAsync(requete, HttpResponse.BodyHandlers.ofString());
    }

    private static int statut(String subject, String email) {
        return envoyer(token(subject, email)).join().statusCode();
    }

    /** Releases all requests at the same instant. */
    private static List<Integer> simultaneously(List<String> tokens) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tokens.size());
        try {
            CountDownLatch depart = new CountDownLatch(1);
            List<Future<Integer>> resultats = new ArrayList<>();
            for (String token : tokens) {
                resultats.add(pool.submit(() -> {
                    depart.await();
                    return envoyer(token).join().statusCode();
                }));
            }
            depart.countDown();
            List<Integer> statuts = new ArrayList<>();
            for (Future<Integer> resultat : resultats) {
                statuts.add(resultat.get(60, TimeUnit.SECONDS));
            }
            return statuts;
        } finally {
            pool.shutdownNow();
        }
    }

    private static long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    private static void assertExactlyOneRegistration(List<Integer> statuts) {
        assertThat(statuts).filteredOn(s -> s == 201).hasSize(1);
        assertThat(statuts).filteredOn(s -> s == 409).hasSize(statuts.size() - 1);
        assertThat(count("utilisateur")).isOne();
        assertThat(count("attribution_role")).isOne();
    }

    @Test
    void theMemberRoleComesFromTheFlywaySeed() {
        String subject = UUID.randomUUID().toString();

        assertThat(statut(subject, "membre@campride.test")).isEqualTo(201);

        assertThat(jdbc.queryForObject("select role_id from attribution_role", String.class))
                .isEqualTo("a1000000-0000-4000-8000-000000000001");
        assertThat(jdbc.queryForObject("select keycloak_subject from utilisateur", String.class)).isEqualTo(subject);
        assertThat(jdbc.queryForObject("select statut from utilisateur", String.class)).isEqualTo("ACTIF");
    }

    @Test
    void identicalRequestsSentTogetherCreateOneProfile(CapturedOutput sortie) throws Exception {
        for (int round = 0; round < 5; round++) {
            noProfiles();
            String token = token(UUID.randomUUID().toString(), "double" + round + "@campride.test");

            assertExactlyOneRegistration(simultaneously(java.util.Collections.nCopies(SIMULTANEOUS, token)));
        }
        assertThat(sortie.getAll()).doesNotContain("@campride.test", "Duplicate entry");
    }

    @Test
    void oneEmailClaimedTogetherByDifferentSubjectsGoesToOne() throws Exception {
        for (int round = 0; round < 3; round++) {
            noProfiles();
            List<String> tokens = new ArrayList<>();
            for (int i = 0; i < SIMULTANEOUS; i++) {
                tokens.add(token(UUID.randomUUID().toString(), "partage@campride.test"));
            }

            assertExactlyOneRegistration(simultaneously(tokens));
        }
    }

    @Test
    void oneSubjectRegisteringTogetherWithDifferentEmailsGetsOneProfile() throws Exception {
        String subject = UUID.randomUUID().toString();
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < SIMULTANEOUS; i++) {
            tokens.add(token(subject, "variante" + i + "@campride.test"));
        }

        assertExactlyOneRegistration(simultaneously(tokens));
    }

    @Test
    void emailUniquenessIgnoresCase() {
        assertThat(statut(UUID.randomUUID().toString(), "casse@campride.test")).isEqualTo(201);

        assertThat(statut(UUID.randomUUID().toString(), "CASSE@campride.test")).isEqualTo(409);
    }

    /**
     * Forces the race past the service's own check: another transaction holds the same value, uncommitted, so it is
     * invisible to the check and the request blocks on the unique index.
     */
    private static HttpResponse<String> registerWhileAnotherTransactionHolds(
            String subject, String email, String concurrentSubject, String concurrentEmail,
            boolean commit) throws Exception {
        try (Connection other = MySqlSupport.dataSource(database).getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement ps = other.prepareStatement("insert into utilisateur "
                    + "(id, keycloak_subject, prenom, nom, email) values (?, ?, 'a', 'b', ?)")) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, concurrentSubject);
                ps.setString(3, concurrentEmail);
                ps.executeUpdate();
            }
            CompletableFuture<HttpResponse<String>> reponse = envoyer(token(subject, email));
            long limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (jdbc.queryForObject("select count(*) from information_schema.innodb_trx "
                    + "where trx_state = 'LOCK WAIT'", Long.class) == 0) {
                assertThat(reponse).as("the request must be blocked by the unique index").isNotDone();
                assertThat(System.nanoTime()).isLessThan(limite);
                Thread.sleep(200);
            }
            if (commit) {
                other.commit();
            } else {
                other.rollback();
            }
            return reponse.get(30, TimeUnit.SECONDS);
        }
    }

    @Test
    void theUniqueConstraintOnTheSubjectIsTheFinalSafeguard() throws Exception {
        String subject = UUID.randomUUID().toString();

        var reponse = registerWhileAnotherTransactionHolds(subject, "moi@campride.test",
                subject, "autre@campride.test", true);

        assertThat(reponse.statusCode()).isEqualTo(409);
        assertThat(reponse.body()).doesNotContain("Duplicate", "SQL", "@campride.test");
        assertThat(count("utilisateur")).isOne();
        assertThat(count("attribution_role")).isZero();
    }

    @Test
    void theUniqueConstraintOnTheEmailIsTheFinalSafeguard() throws Exception {
        var reponse = registerWhileAnotherTransactionHolds(UUID.randomUUID().toString(), "pris@campride.test",
                UUID.randomUUID().toString(), "pris@campride.test", true);

        assertThat(reponse.statusCode()).isEqualTo(409);
        assertThat(count("utilisateur")).isOne();
    }

    @Test
    void aConcurrentAttemptThatRollsBackDoesNotBlockRegistration() throws Exception {
        String subject = UUID.randomUUID().toString();

        var reponse = registerWhileAnotherTransactionHolds(subject, "libre@campride.test",
                subject, "libre@campride.test", false);

        assertThat(reponse.statusCode()).isEqualTo(201);
        assertThat(count("utilisateur")).isOne();
        assertThat(count("attribution_role")).isOne();
    }

    @Test
    void aDatabaseFailureOnTheRoleAssignmentRollsTheProfileBack(CapturedOutput sortie) {
        String subject = UUID.randomUUID().toString();
        jdbc.execute("CREATE TRIGGER refuse_attribution BEFORE INSERT ON attribution_role "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'panne simulee'");
        try {
            var reponse = envoyer(token(subject, "annule@campride.test")).join();

            assertThat(reponse.statusCode()).isEqualTo(500);
            assertThat(reponse.body()).doesNotContain("panne simulee", "SQL", "annule@campride.test");
            assertThat(count("utilisateur")).isZero();
            assertThat(sortie.getAll()).doesNotContain("annule@campride.test", "panne simulee");
        } finally {
            jdbc.execute("DROP TRIGGER refuse_attribution");
        }

        assertThat(statut(subject, "annule@campride.test")).isEqualTo(201);
    }
}
