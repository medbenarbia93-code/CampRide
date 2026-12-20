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
import java.sql.PreparedStatement;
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
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.esprit.campride.testsupport.EmetteurDeTest;

/** Registration, consultation and modification over real HTTP, with the production configuration on MySQL. */
@ExtendWith(OutputCaptureExtension.class)
class MySqlProfilIT {

    private static String database;
    private static ConfigurableApplicationContext app;
    private static JdbcTemplate jdbc;
    private static String racine;
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private String subject;
    private String token;
    private String profil;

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

    @BeforeEach
    void register() {
        jdbc.update("delete from attribution_role");
        jdbc.update("delete from utilisateur");
        subject = UUID.randomUUID().toString();
        token = signer(personne(subject));
        HttpResponse<String> inscription = envoyer("POST", "/api/utilisateurs", token, "{\"telephone\":\"1\"}")
                .join();
        assertThat(inscription.statusCode()).isEqualTo(201);
        profil = inscription.headers().firstValue("Location").orElseThrow();
    }

    private static CompletableFuture<HttpResponse<String>> envoyer(String methode, String chemin, String token,
                                                                   String corps) {
        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(racine + chemin))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(30))
                .method(methode, corps == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(corps));
        if (corps != null) {
            requete.header("Content-Type", "application/json");
        }
        return HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String telephone() {
        return jdbc.queryForObject("select telephone from utilisateur", String.class);
    }

    private static CompletableFuture<HttpResponse<String>> modifier(String chemin, String token, String telephone) {
        return envoyer("PATCH", chemin, token, "{\"telephone\":\"" + telephone + "\"}");
    }

    @Test
    void theRegisteredProfileIsReadByItsLocation() {
        HttpResponse<String> lecture = envoyer("GET", profil, token, null).join();

        assertThat(profil).isEqualTo("/api/utilisateurs/" + subject);
        assertThat(lecture.statusCode()).isEqualTo(200);
        assertThat(lecture.body()).contains("\"keycloakSubject\":\"" + subject + "\"", "\"telephone\":\"1\"",
                "\"statut\":\"ACTIF\"", "\"roles\":[\"MEMBRE\"]");
    }

    @Test
    void aMachineReadsOnlyTheVerificationFieldsAndTheErrorCode() {
        String machine = signer(verificateur(UUID.randomUUID().toString()));

        assertThat(envoyer("GET", profil, machine, null).join().body()).isEqualTo(
                "{\"keycloakSubject\":\"" + subject + "\",\"statut\":\"ACTIF\",\"roles\":[\"MEMBRE\"]}");
        HttpResponse<String> inconnu = envoyer("GET", "/api/utilisateurs/" + UUID.randomUUID(), machine, null)
                .join();
        assertThat(inconnu.statusCode()).isEqualTo(404);
        assertThat(inconnu.body()).contains("\"code\":\"USER_NOT_FOUND\"");
    }

    @Test
    void simultaneousUpdatesAllSucceedAndOneValueRemains() {
        for (int tour = 0; tour < 5; tour++) {
            List<CompletableFuture<HttpResponse<String>>> envois = new ArrayList<>();
            List<String> valeurs = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                valeurs.add(tour + "00000" + i);
                envois.add(modifier(profil, token, valeurs.get(i)));
            }

            for (int i = 0; i < envois.size(); i++) {
                HttpResponse<String> reponse = envois.get(i).join();
                assertThat(reponse.statusCode()).isEqualTo(200);
                assertThat(reponse.body()).contains("\"telephone\":\"" + valeurs.get(i) + "\"");
            }
            assertThat(valeurs).contains(telephone());
        }
    }

    /**
     * Another transaction changes the status and keeps the row locked: the authorization check still sees ACTIF, so
     * only the re-check on the locked row can see the suspension.
     */
    private HttpResponse<String> modifyWhileASuspensionIsPending(boolean commit) throws Exception {
        try (Connection other = MySqlSupport.dataSource(database).getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement ps = other.prepareStatement(
                    "update utilisateur set statut = 'SUSPENDU' where keycloak_subject = ?")) {
                ps.setString(1, subject);
                assertThat(ps.executeUpdate()).isOne();
            }
            CompletableFuture<HttpResponse<String>> reponse = modifier(profil, token, "99999999");
            long limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (jdbc.queryForObject("select count(*) from information_schema.innodb_trx "
                    + "where trx_state = 'LOCK WAIT'", Long.class) == 0) {
                assertThat(reponse).as("the update must wait for the row lock").isNotDone();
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
    void aSuspensionCommittedDuringTheRequestPreventsTheWrite() throws Exception {
        HttpResponse<String> reponse = modifyWhileASuspensionIsPending(true);

        assertThat(reponse.statusCode()).isEqualTo(403);
        assertThat(reponse.body()).contains("\"message\":\"Acces refuse\"");
        assertThat(telephone()).isEqualTo("1");
        assertThat(jdbc.queryForObject("select statut from utilisateur", String.class)).isEqualTo("SUSPENDU");
    }

    @Test
    void aSuspensionThatRollsBackDoesNot() throws Exception {
        assertThat(modifyWhileASuspensionIsPending(false).statusCode()).isEqualTo(200);
        assertThat(telephone()).isEqualTo("99999999");
    }

    @Test
    void aDatabaseFailureLeavesTheProfileUnchangedAndUnlogged(CapturedOutput sortie) {
        jdbc.execute("CREATE TRIGGER refuse_modification BEFORE UPDATE ON utilisateur "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'panne simulee'");
        try {
            HttpResponse<String> reponse = modifier(profil, token, "99999999").join();

            assertThat(reponse.statusCode()).isEqualTo(500);
            assertThat(reponse.body()).doesNotContain("panne simulee", "SQL", "99999999");
            assertThat(telephone()).isEqualTo("1");
            assertThat(sortie.getAll()).doesNotContain("panne simulee", "99999999", subject);
        } finally {
            jdbc.execute("DROP TRIGGER refuse_modification");
        }
    }
}
