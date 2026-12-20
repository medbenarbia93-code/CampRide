package tn.esprit.campride.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.revendications;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;
import static tn.esprit.campride.testsupport.EmetteurDeTest.verificateur;

import com.nimbusds.jwt.JWTClaimsSet;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tn.esprit.campride.testsupport.EmetteurDeTest;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

/**
 * POST /api/utilisateurs through the real filter chain. Deliberately not {@code @Transactional}: commits and
 * rollbacks are the service's own.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class InscriptionTest {

    private static final String SUBJECT = "00000000-0000-4000-8000-0000000000aa";
    private static final String URL = "/api/utilisateurs";

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> EmetteurDeTest.ISSUER);
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UtilisateurRepository utilisateurs;
    @Autowired
    private RoleRepository roles;
    @SpyBean
    private AttributionRoleRepository attributions;

    @BeforeEach
    void roles() {
        for (CodeRole code : CodeRole.values()) {
            roles.findByCode(code).orElseGet(() -> roles.saveAndFlush(new Role(code, code.name())));
        }
    }

    @AfterEach
    void vider() {
        attributions.deleteAll();
        utilisateurs.deleteAll();
        roles.deleteAll();
    }

    private static JWTClaimsSet.Builder amal() {
        return personne(SUBJECT).claim("email", "amal@campride.test")
                .claim("given_name", "Amal").claim("family_name", "Ben Salah");
    }

    private ResultActions inscrire(String token, String corps) throws Exception {
        var requete = post(URL);
        if (token != null) {
            requete.header("Authorization", "Bearer " + token);
        }
        if (corps != null) {
            requete.contentType(MediaType.APPLICATION_JSON).content(corps);
        }
        return mvc.perform(requete);
    }

    private void rienNEstEnregistre() {
        assertThat(utilisateurs.count()).isZero();
        assertThat(attributions.count()).isZero();
    }

    @Test
    void createsAnActiveMemberProfileAndReturnsItWithoutTheInternalId() throws Exception {
        inscrire(signer(amal()), "{\"telephone\":\" +216 20 000 000 \"}")
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", URL + "/" + SUBJECT))
                .andExpect(content().json("""
                        {"keycloakSubject":"%s","prenom":"Amal","nom":"Ben Salah","email":"amal@campride.test",
                         "telephone":"+216 20 000 000","statut":"ACTIF","roles":["MEMBRE"]}
                        """.formatted(SUBJECT), true));

        Utilisateur profil = utilisateurs.findByKeycloakSubject(UUID.fromString(SUBJECT)).orElseThrow();
        assertThat(profil.getId()).isNotNull().isNotEqualTo(profil.getKeycloakSubject());
        assertThat(profil.getStatut()).isEqualTo(StatutUtilisateur.ACTIF);
        assertThat(profil.getEmail()).isEqualTo("amal@campride.test");
        assertThat(profil.getTelephone()).isEqualTo("+216 20 000 000");
        assertThat(profil.getCreatedAt()).isNotNull();
        assertThat(attributions.findByIdUtilisateurId(profil.getId()))
                .extracting(a -> a.getRole().getCode()).containsExactly(CodeRole.MEMBRE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "{\"telephone\":null}", "{\"telephone\":\"  \"}"})
    void theTelephoneIsOptional(String corps) throws Exception {
        inscrire(signer(amal()), corps.isEmpty() ? null : corps)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.telephone").doesNotExist());
    }

    @Test
    void neverGrantsAPrivilegedRoleFromTheToken() throws Exception {
        String token = signer(personne(SUBJECT, "ADMINISTRATEUR", "ORGANISATEUR", "CONDUCTEUR"));

        inscrire(token, null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roles.length()").value(1))
                .andExpect(jsonPath("$.roles[0]").value("MEMBRE"));

        assertThat(attributions.findAll()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"id\":\"11111111-1111-4111-8111-111111111111\"",
            "\"keycloakSubject\":\"11111111-1111-4111-8111-111111111111\"",
            "\"email\":\"chef@campride.test\"", "\"prenom\":\"X\"", "\"nom\":\"X\"",
            "\"roles\":[\"ADMINISTRATEUR\"]", "\"role\":\"ADMINISTRATEUR\"", "\"statut\":\"SUSPENDU\"",
            "\"createdAt\":\"2020-01-01T00:00:00\"", "\"motDePasse\":\"s3cret-value\"",
            "\"Telephone\":\"1\""})
    void refusesEveryFieldOtherThanTheTelephone(String champ) throws Exception {
        inscrire(signer(amal()), "{\"telephone\":\"20000000\"," + champ + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Requete invalide"))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("s3cret-value"))));

        rienNEstEnregistre();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"telephone\":20111222}", "{\"telephone\":0}", "{\"telephone\":21.6}",
            "{\"telephone\":false}", "{\"telephone\":[]}", "{\"telephone\":true}",
            "{\"telephone\":[\"1\"]}",
            "not json", "[]", "\"texte\"", "{\"telephone\":{}}", "{\"telephone\":\"appelez-moi\"}",
            "{\"telephone\":\"+++\"}", "{\"telephone\":\"123456789012345678901234567890123456789012345678901\"}"})
    void refusesAnInvalidBody(String corps) throws Exception {
        inscrire(signer(amal()), corps)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.path").value(URL));

        rienNEstEnregistre();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0020111222", "007", "+216 20 000 000", "00216 (20) 000-000"})
    void keepsLeadingZerosAndInternationalPrefixes(String telephone) throws Exception {
        inscrire(signer(amal()), "{\"telephone\":\"" + telephone + "\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.telephone").value(telephone));
    }

    @Test
    void refusesAnotherMediaType() throws Exception {
        mvc.perform(post(URL).header("Authorization", "Bearer " + signer(amal()))
                        .contentType(MediaType.TEXT_PLAIN).content("20000000"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415));

        rienNEstEnregistre();
    }

    private static Arguments invalide(String nom, JWTClaimsSet.Builder revendications, String attendue) {
        return Arguments.of(Named.of(nom, signer(revendications)), attendue);
    }

    static Stream<Arguments> revendicationsInvalides() {
        return Stream.of(
                invalide("no email", amal().claim("email", null), "email"),
                invalide("blank email", amal().claim("email", "  "), "email"),
                invalide("numeric email", amal().claim("email", 42), "email"),
                invalide("email without @", amal().claim("email", "amal.campride.test"), "email"),
                invalide("email of 256", amal().claim("email", "a".repeat(246) + "@long.test"), "email"),
                invalide("no given name", amal().claim("given_name", null), "given_name"),
                invalide("blank given name", amal().claim("given_name", " "), "given_name"),
                invalide("given name of 101", amal().claim("given_name", "a".repeat(101)), "given_name"),
                invalide("no family name", amal().claim("family_name", null), "family_name"),
                invalide("family name of 101", amal().claim("family_name", "a".repeat(101)), "family_name"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("revendicationsInvalides")
    void refusesMissingOrOversizedClaimsNamingThemOnly(String token, String attendue) throws Exception {
        inscrire(token, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.length()").value(1))
                .andExpect(jsonPath("$.details[0]").value(attendue));

        rienNEstEnregistre();
    }

    @Test
    void acceptsClaimsAtTheColumnLimits() throws Exception {
        String email = "a".repeat(245) + "@long.test";
        assertThat(email).hasSize(255);

        inscrire(signer(amal().claim("email", email).claim("given_name", "p".repeat(100))
                .claim("family_name", "n".repeat(100))), null).andExpect(status().isCreated());
    }

    @Test
    void anUnverifiedEmailIsForbiddenBeforeAnythingElse() throws Exception {
        inscrire(signer(amal().claim("email_verified", false).claim("given_name", null)), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("L'adresse email doit etre verifiee"));

        rienNEstEnregistre();
    }

    @Test
    void onlyAPersonFromTheFrontendRegisters() throws Exception {
        inscrire(null, null).andExpect(status().isUnauthorized());
        inscrire("not-a-jwt", null).andExpect(status().isUnauthorized());
        inscrire(signer(verificateur(SUBJECT).claim("email", "m@campride.test").claim("email_verified", true)
                .claim("given_name", "M").claim("family_name", "M")), null).andExpect(status().isForbidden());
        inscrire(signer(revendications("other-web", SUBJECT).claim("email_verified", true)), null)
                .andExpect(status().isForbidden());

        rienNEstEnregistre();
    }

    @Test
    void refusesASecondProfileForTheSameSubjectOrEmail() throws Exception {
        inscrire(signer(amal()), null).andExpect(status().isCreated());

        inscrire(signer(amal()), null).andExpect(status().isConflict());
        inscrire(signer(amal().claim("email", "nouvelle@campride.test")), null).andExpect(status().isConflict());
        inscrire(signer(personne(UUID.randomUUID().toString()).claim("email", "amal@campride.test")), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Un profil existe deja pour ce compte ou cet email"))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("amal@"))));

        assertThat(utilisateurs.count()).isOne();
        assertThat(attributions.count()).isOne();
    }

    @Test
    void aFailedRoleAssignmentLeavesNoProfileAndRevealsNothing(CapturedOutput sortie) throws Exception {
        doThrow(new DataIntegrityViolationException("SQL [insert] value 'amal@campride.test'"))
                .when(attributions).saveAndFlush(any());

        inscrire(signer(amal()), null)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("Erreur interne"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SQL"))));

        rienNEstEnregistre();
        assertThat(sortie.getAll()).contains("Request failed: POST " + URL)
                .doesNotContain("amal@campride.test", "SQL [insert]");
    }

    @Test
    void aLockConflictAsksTheCallerToRetry() throws Exception {
        doThrow(new CannotAcquireLockException("deadlock")).when(attributions).saveAndFlush(any());

        inscrire(signer(amal()), null).andExpect(status().isServiceUnavailable());

        rienNEstEnregistre();
    }
}
