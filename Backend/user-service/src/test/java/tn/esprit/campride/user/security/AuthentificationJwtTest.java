package tn.esprit.campride.user.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.revendications;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;
import static tn.esprit.campride.testsupport.EmetteurDeTest.verificateur;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import tn.esprit.campride.testsupport.EmetteurDeTest;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

@ExtendWith(OutputCaptureExtension.class)
class AuthentificationJwtTest extends SecurityTestBase {

    @Autowired
    private RoleRepository roles;
    @Autowired
    private UtilisateurRepository utilisateurs;

    /** For the tests that read a profile: only an existing one answers 200. */
    private void profilExistant() {
        utilisateurs.saveAndFlush(new Utilisateur(UUID.fromString(SUBJECT), "a", "b", "a@campride.test"));
    }

    private static final String SUBJECT = "00000000-0000-4000-8000-00000000000a";
    private static final String PROFIL = "/api/utilisateurs/" + SUBJECT;

    /** The exact expression Carpooling uses to decide that its cached service token must be dropped. */
    private static final Pattern INVALID_TOKEN =
            Pattern.compile("^Bearer\\b.*\\berror\\s*=\\s*\"?invalid_token\\b", Pattern.CASE_INSENSITIVE);

    private static Date dans(long secondes) {
        return Date.from(Instant.now().plusSeconds(secondes));
    }

    private static Named<String> cas(String nom, String token) {
        return Named.of(nom, token);
    }

    static Stream<Named<String>> jetonsRefuses() throws JOSEException {
        String valide = signer(personne(SUBJECT));
        SignedJWT hmac = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), personne(SUBJECT).build());
        hmac.sign(new MACSigner("0123456789012345678901234567890123456789"));
        String[] parties = valide.split("\\.");
        String autrePayload = signer(personne(UUID.randomUUID().toString(), "ADMINISTRATEUR")).split("\\.")[1];
        return Stream.of(
                cas("malformed", "not-a-jwt"),
                cas("expired", signer(personne(SUBJECT).expirationTime(dans(-120)))),
                cas("not yet valid", signer(personne(SUBJECT).notBeforeTime(dans(600)))),
                cas("no expiry", signer(personne(SUBJECT).expirationTime(null))),
                cas("wrong issuer", signer(personne(SUBJECT).issuer(EmetteurDeTest.ISSUER + "-autre"))),
                cas("no issuer", signer(personne(SUBJECT).issuer(null))),
                cas("wrong audience", signer(personne(SUBJECT).audience("carpooling-service"))),
                cas("no audience", signer(personne(SUBJECT).audience((String) null))),
                cas("machine with wrong audience", signer(verificateur(SUBJECT).audience("carpooling-service"))),
                cas("signed with another key", signer(personne(SUBJECT), EmetteurDeTest.cle())),
                cas("tampered payload", parties[0] + "." + autrePayload + "." + parties[2]),
                cas("unsigned", new PlainJWT(personne(SUBJECT).build()).serialize()),
                cas("HMAC signature", hmac.serialize()),
                cas("person without subject", signer(personne(null))),
                cas("person with a non-UUID subject", signer(personne("service-account"))),
                cas("person with a shortened UUID subject", signer(personne("1-2-3-4-5"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("jetonsRefuses")
    void refusesAnInvalidTokenWithTheStandardChallenge(String token) throws Exception {
        var reponse = envoyer(get(PROFIL), token)
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Authentification requise ou invalide"))
                .andExpect(jsonPath("$.path").value(PROFIL))
                .andReturn().getResponse();

        assertThat(reponse.getHeader("WWW-Authenticate")).containsPattern(INVALID_TOKEN);
        assertThat(reponse.getContentAsString()).doesNotContain(token, EmetteurDeTest.ISSUER);
        assertThat(reponse.getHeader("WWW-Authenticate")).doesNotContain(token, EmetteurDeTest.ISSUER);
    }

    @Test
    void challengesAnAnonymousRequestWithoutAnErrorCode() throws Exception {
        envoyer(get(PROFIL), null)
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"));
    }

    @Test
    void ignoresATokenSentAsAQueryParameter() throws Exception {
        envoyer(get(PROFIL).queryParam("access_token", signer(personne(SUBJECT))), null)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void acceptsAnAudienceAmongOthers() throws Exception {
        profilExistant();
        envoyer(get(PROFIL), signer(personne(SUBJECT).audience(List.of("account", "user-service"))))
                .andExpect(status().isOk());
    }

    @Test
    void preservesScopesAndMapsOnlyCampRideRealmRolesForAPerson() throws Exception {
        String token = signer(personne(SUBJECT, "MEMBRE", "CONDUCTEUR", "administrateur", "offline_access")
                .claim("scope", "openid profile")
                .claim("resource_access", Map.of("user-service", Map.of("roles", List.of("ORGANISATEUR")))));

        profilExistant();

        assertThat(autorites(envoyer(get(PROFIL), token).andExpect(status().isOk()).andReturn()))
                .containsExactlyInAnyOrder(
                        "SCOPE_openid", "SCOPE_profile", "ROLE_MEMBRE", "ROLE_CONDUCTEUR", "CALLER_HUMAN");
    }

    @Test
    void toleratesAMalformedRoleClaim() throws Exception {
        profilExistant();

        assertThat(autorites(envoyer(get(PROFIL), signer(personne(SUBJECT).claim("realm_access", "ADMINISTRATEUR")))
                .andExpect(status().isOk()).andReturn()))
                .containsExactly("CALLER_HUMAN");
    }

    @Test
    void readsTheIdentityFromTheTokenAndNeverFromTheRequest() throws Exception {
        roles.saveAndFlush(roles.findByCode(CodeRole.MEMBRE).orElseGet(() -> new Role(CodeRole.MEMBRE, "Membre")));
        String token = signer(personne(SUBJECT.toUpperCase())
                .claim("email", "amal@campride.test").claim("email_verified", true)
                .claim("given_name", "Amal").claim("family_name", "Test"));

        envoyer(post("/api/utilisateurs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\":\"" + UUID.randomUUID() + "\",\"email\":\"autre@campride.test\"}"), token)
                .andExpect(status().isBadRequest());
        envoyer(post("/api/utilisateurs"), token)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.keycloakSubject").value(SUBJECT))
                .andExpect(jsonPath("$.email").value("amal@campride.test"))
                .andExpect(jsonPath("$.prenom").value("Amal"))
                .andExpect(jsonPath("$.nom").value("Test"));
    }

    @Test
    void doesNotTreatAMissingOrTextualEmailVerificationAsVerified() throws Exception {
        for (Object verification : new Object[] {"true", null, false}) {
            envoyer(post("/api/utilisateurs"), signer(personne(SUBJECT).claim("email_verified", verification)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void healthAndApiDocumentationAreAnonymous() throws Exception {
        envoyer(get("/actuator/health"), null).andExpect(status().isOk());
        envoyer(get("/v3/api-docs"), null).andExpect(status().isOk());
    }

    @Test
    void theRestOfTheActuatorAndLogoutAreNotAnswered() throws Exception {
        String token = signer(personne(SUBJECT, "ADMINISTRATEUR"));
        for (var requete : List.of(get("/actuator/info"), get("/actuator/env"), post("/logout"), get("/logout"))) {
            envoyer(requete, null).andExpect(status().isUnauthorized());
        }
        for (var requete : List.of(get("/actuator/info"), get("/actuator/env"), post("/logout"), get("/logout"))) {
            envoyer(requete, token).andExpect(status().isForbidden());
        }
    }

    @Test
    void keepsNoSession() throws Exception {
        profilExistant();
        var resultat = envoyer(get(PROFIL), signer(personne(SUBJECT))).andExpect(status().isOk()).andReturn();

        assertThat(resultat.getRequest().getSession(false)).isNull();
        assertThat(resultat.getResponse().getHeader("Set-Cookie")).isNull();
    }

    @Test
    void writesNeitherTokensNorClaimsToTheLogs(CapturedOutput sortie) throws Exception {
        String refuse = signer(personne(SUBJECT).claim("email", "secret@campride.test").audience("autre"));
        String interdit = signer(revendications("other-client", SUBJECT).claim("email", "secret@campride.test"));

        envoyer(get(PROFIL), refuse).andExpect(status().isUnauthorized());
        envoyer(get(PROFIL), interdit).andExpect(status().isForbidden());

        assertThat(sortie.getAll()).doesNotContain(refuse, interdit, "secret@campride.test");
    }
}
