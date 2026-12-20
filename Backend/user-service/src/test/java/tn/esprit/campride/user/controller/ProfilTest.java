package tn.esprit.campride.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;
import static tn.esprit.campride.testsupport.EmetteurDeTest.verificateur;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tn.esprit.campride.testsupport.EmetteurDeTest;
import tn.esprit.campride.user.dto.ModificationProfilRequestDTO;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;
import tn.esprit.campride.user.service.ProfilService;

/**
 * GET and PATCH /api/utilisateurs/{subject} through the real filter chain. Deliberately not {@code @Transactional}:
 * with open-in-view off, a lazy load outside the service would fail here as in production.
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class ProfilTest {

    private static final String OWNER = "00000000-0000-4000-8000-0000000000a1";
    private static final String ADMIN = "00000000-0000-4000-8000-0000000000a2";
    private static final String OTHER = "00000000-0000-4000-8000-0000000000a3";
    private static final String UNKNOWN = "00000000-0000-4000-8000-0000000000ff";
    private static final String URL = "/api/utilisateurs/";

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
    @Autowired
    private ProfilService profils;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private EntityManagerFactory entities;
    @Autowired
    private TransactionTemplate transaction;
    @SpyBean
    private AttributionRoleRepository attributions;

    @BeforeEach
    void profiles() {
        for (CodeRole code : CodeRole.values()) {
            roles.save(new Role(code, code.name()));
        }
        creer(OWNER, "owner@campride.test", "20111222", StatutUtilisateur.ACTIF, CodeRole.MEMBRE);
        creer(ADMIN, "admin@campride.test", null, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR);
    }

    @AfterEach
    void vider() {
        attributions.deleteAll();
        utilisateurs.deleteAll();
        roles.deleteAll();
    }

    private Utilisateur creer(String subject, String email, String telephone, StatutUtilisateur statut,
                              CodeRole... codes) {
        Utilisateur utilisateur = new Utilisateur(UUID.fromString(subject), "Amal", "Ben Salah", email);
        utilisateur.setTelephone(telephone);
        utilisateur.setStatut(statut);
        utilisateurs.saveAndFlush(utilisateur);
        for (CodeRole code : codes) {
            attribuer(utilisateur.getId(), code);
        }
        return utilisateur;
    }

    private void attribuer(UUID utilisateurId, CodeRole code) {
        transaction.executeWithoutResult(status -> attributions.saveAndFlush(new AttributionRole(
                utilisateurs.findById(utilisateurId).orElseThrow(), roles.findByCode(code).orElseThrow())));
    }

    private void suspendre(String subject) {
        Utilisateur utilisateur = profil(subject);
        utilisateur.setStatut(StatutUtilisateur.SUSPENDU);
        utilisateurs.saveAndFlush(utilisateur);
    }

    private Utilisateur profil(String subject) {
        return utilisateurs.findByKeycloakSubject(UUID.fromString(subject)).orElseThrow();
    }

    private static String membre(String subject) {
        return signer(personne(subject, "MEMBRE"));
    }

    private static String administrateur() {
        return signer(personne(ADMIN, "ADMINISTRATEUR"));
    }

    private static String machine() {
        return signer(verificateur(UUID.randomUUID().toString()));
    }

    private ResultActions envoyer(MockHttpServletRequestBuilder requete, String token) throws Exception {
        return mvc.perform(requete.header("Authorization", "Bearer " + token));
    }

    private ResultActions lire(String subject, String token) throws Exception {
        return envoyer(get(URL + subject), token);
    }

    private ResultActions modifier(String subject, String token, String corps) throws Exception {
        return envoyer(patch(URL + subject).contentType(MediaType.APPLICATION_JSON).content(corps), token);
    }

    private static String profilComplet(String telephone, String statut) {
        return """
                {"keycloakSubject":"%s","prenom":"Amal","nom":"Ben Salah","email":"owner@campride.test",
                 %s"statut":"%s","roles":["MEMBRE"]}
                """.formatted(OWNER, telephone == null ? "\"telephone\":null," : "\"telephone\":\"" + telephone
                + "\",", statut);
    }

    // --- consultation ---

    @Test
    void theOwnerAndAnActiveAdministratorReadTheFullProfileWithoutTheInternalId() throws Exception {
        for (String token : List.of(membre(OWNER), administrateur())) {
            lire(OWNER, token)
                    .andExpect(status().isOk())
                    .andExpect(content().json(profilComplet("20111222", "ACTIF"), true));
        }
    }

    @Test
    void aSuspendedProfileIsReadWithItsStatus() throws Exception {
        suspendre(OWNER);

        lire(OWNER, membre(OWNER)).andExpect(status().isOk()).andExpect(jsonPath("$.statut").value("SUSPENDU"));
        lire(OWNER, administrateur()).andExpect(status().isOk());
        lire(OWNER, machine()).andExpect(status().isOk()).andExpect(jsonPath("$.statut").value("SUSPENDU"));
    }

    private JsonNode reponseMachine(String subject, String token) throws Exception {
        String corps = lire(subject, token).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(corps).doesNotContain("Amal", "Ben Salah", "@campride.test", "20111222",
                profil(subject).getId().toString());
        JsonNode reponse = json.readTree(corps);
        List<String> champs = new ArrayList<>();
        reponse.fieldNames().forEachRemaining(champs::add);
        assertThat(champs).containsExactlyInAnyOrder("keycloakSubject", "statut", "roles");
        assertThat(reponse.get("keycloakSubject").asText()).isEqualTo(subject);
        assertThat(reponse.get("roles").isArray()).isTrue();
        reponse.get("roles").forEach(role -> assertThat(role.isTextual()).isTrue());
        return reponse;
    }

    @Test
    void aMachineReceivesExactlyTheThreeVerificationFields() throws Exception {
        attribuer(profil(OWNER).getId(), CodeRole.CONDUCTEUR);

        JsonNode reponse = reponseMachine(OWNER, machine());

        assertThat(reponse.get("statut").asText()).isEqualTo("ACTIF");
        assertThat(json.convertValue(reponse.get("roles"), List.class)).containsExactly("MEMBRE", "CONDUCTEUR");
    }

    @Test
    void aMachineCarryingAdminRolesStillReceivesOnlyTheMinimalResponse() throws Exception {
        for (String subject : new String[] {ADMIN, OWNER}) { // an administrator's subject, and the target's own
            String token = signer(verificateur(subject).claim("realm_access",
                    Map.of("roles", List.of("ADMINISTRATEUR", "MEMBRE"))));

            reponseMachine(OWNER, token);
        }
    }

    static Stream<Map<String, Object>> revendicationsInattendues() {
        List<String> admin = List.of("ADMINISTRATEUR");
        return Stream.of(
                Map.of("realm_access", "ADMINISTRATEUR"),
                Map.of("realm_access", Map.of("roles", "ADMINISTRATEUR")),
                Map.of("resource_access", Map.of("user-service", Map.of("roles", admin))),
                Map.of("roles", admin, "groups", admin, "statut", "ACTIF",
                        "authorities", List.of("ROLE_ADMINISTRATEUR", "CALLER_HUMAN")),
                Map.of("scope", EmetteurDeTest.SCOPE + " ROLE_ADMINISTRATEUR CALLER_HUMAN"),
                Map.of("email", "owner@campride.test", "email_verified", true, "given_name", "Amal"));
    }

    @ParameterizedTest
    @MethodSource("revendicationsInattendues")
    void unexpectedMachineClaimsNeitherWidenTheResponseNorAllowAWrite(Map<String, Object> revendications)
            throws Exception {
        var constructeur = verificateur(OWNER);
        revendications.forEach(constructeur::claim);
        String token = signer(constructeur);

        reponseMachine(OWNER, token);
        modifier(OWNER, token, "{\"telephone\":\"99999999\"}").andExpect(status().isForbidden());
        assertThat(profil(OWNER).getTelephone()).isEqualTo("20111222");
    }

    @Test
    void aProfileWithoutRolesGivesAnEmptyListNotNull() throws Exception {
        creer(OTHER, "other@campride.test", null, StatutUtilisateur.ACTIF);

        assertThat(reponseMachine(OTHER, machine()).get("roles")).isEmpty();
    }

    @Test
    void anAuthorizedLookupOfAnUnknownProfileIsUserNotFound() throws Exception {
        for (String token : List.of(machine(), administrateur(), membre(UNKNOWN))) {
            lire(UNKNOWN, token)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"))
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.details").isEmpty());
        }
    }

    @Test
    void anotherPersonCannotTellWhetherAProfileExists() throws Exception {
        for (String cible : List.of(OWNER, UNKNOWN, "not-a-uuid")) {
            lire(cible, membre(OTHER))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message").value("Acces refuse"))
                    .andExpect(jsonPath("$.code").doesNotExist());
            modifier(cible, membre(OTHER), "{}").andExpect(status().isForbidden());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-uuid", "1-2-3-4-5", "00000000000040008000000000000001",
            "00000000-0000-4000-8000-00000000000g"})
    void aMalformedSubjectIsRefusedWithoutBeingEchoed(String subject) throws Exception {
        for (String token : List.of(machine(), administrateur())) {
            lire(subject, token)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Identifiant invalide"))
                    .andExpect(jsonPath("$.code").doesNotExist());
        }
        lire(subject, membre(OWNER)).andExpect(status().isForbidden());
        modifier(subject, membre(OWNER), "{}").andExpect(status().isForbidden());
    }

    @Test
    void theInternalIdDoesNotFindTheProfile() throws Exception {
        lire(profil(OWNER).getId().toString(), machine()).andExpect(status().isNotFound());
    }

    // --- modification ---

    @Test
    void theOwnerChangesTheTelephoneAndNothingElse() throws Exception {
        Utilisateur avant = profil(OWNER);
        String token = signer(personne(OWNER, "MEMBRE").claim("given_name", "Autre").claim("family_name", "Autre")
                .claim("email", "autre@campride.test"));

        modifier(OWNER.toUpperCase(), token, "{\"telephone\":\" +216 55 000 000 \"}")
                .andExpect(status().isOk())
                .andExpect(content().json(profilComplet("+216 55 000 000", "ACTIF"), true));

        Utilisateur apres = profil(OWNER);
        assertThat(apres.getTelephone()).isEqualTo("+216 55 000 000");
        assertThat(List.of(apres.getId(), apres.getPrenom(), apres.getNom(), apres.getEmail(), apres.getStatut(),
                apres.getCreatedAt())).isEqualTo(List.of(avant.getId(), avant.getPrenom(), avant.getNom(),
                avant.getEmail(), avant.getStatut(), avant.getCreatedAt()));
    }

    @Test
    void anOmittedTelephoneIsKept() throws Exception {
        modifier(OWNER, membre(OWNER), "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.telephone").value("20111222"));

        assertThat(profil(OWNER).getTelephone()).isEqualTo("20111222");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"telephone\":null}", "{\"telephone\":\"\"}", "{\"telephone\":\"   \"}"})
    void anExplicitNullOrBlankTelephoneRemovesIt(String corps) throws Exception {
        modifier(OWNER, membre(OWNER), corps)
                .andExpect(status().isOk())
                .andExpect(content().json(profilComplet(null, "ACTIF"), true));

        assertThat(profil(OWNER).getTelephone()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0020111222", "007", "+216 20 000 000", "00216 (20) 000-000"})
    void keepsLeadingZerosAndInternationalPrefixes(String telephone) throws Exception {
        modifier(OWNER, membre(OWNER), "{\"telephone\":\"" + telephone + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.telephone").value(telephone));

        assertThat(profil(OWNER).getTelephone()).isEqualTo(telephone);
    }

    @Test
    void acceptsATelephoneAtTheColumnLimit() throws Exception {
        String telephone = "1".repeat(50);

        modifier(OWNER, membre(OWNER), "{\"telephone\":\"" + telephone + "\"}").andExpect(status().isOk());

        assertThat(profil(OWNER).getTelephone()).isEqualTo(telephone);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"telephone\":\"123456789012345678901234567890123456789012345678901\"}",
            "{\"telephone\":\"appelez-moi\"}", "{\"telephone\":\"+++\"}", "{\"telephone\":true}",
            "{\"telephone\":{}}", "{\"telephone\":[\"1\"]}", "", "null", "[]", "not json",
            "{\"telephone\":20111222}", "{\"telephone\":0}", "{\"telephone\":21.6}",
            "{\"telephone\":false}", "{\"telephone\":[]}"})
    void refusesAnInvalidBodyAndKeepsTheTelephone(String corps) throws Exception {
        modifier(OWNER, membre(OWNER), corps)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        assertThat(profil(OWNER).getTelephone()).isEqualTo("20111222");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"id\":\"11111111-1111-4111-8111-111111111111\"",
            "\"keycloakSubject\":\"11111111-1111-4111-8111-111111111111\"",
            "\"email\":\"chef@campride.test\"", "\"prenom\":\"X\"", "\"nom\":\"X\"",
            "\"roles\":[\"ADMINISTRATEUR\"]", "\"statut\":\"SUSPENDU\"", "\"createdAt\":\"2020-01-01T00:00:00\"",
            "\"telephoneFourni\":false", "\"Telephone\":\"1\"", "\"motDePasse\":\"s3cret-value\""})
    void refusesProtectedAndUnknownFieldsAndChangesNothing(String champ) throws Exception {
        modifier(OWNER, membre(OWNER), "{\"telephone\":\"99999999\"," + champ + "}")
                .andExpect(status().isBadRequest());

        lire(OWNER, membre(OWNER)).andExpect(content().json(profilComplet("20111222", "ACTIF"), true));
    }

    @Test
    void refusesAnotherMediaType() throws Exception {
        envoyer(patch(URL + OWNER).contentType(MediaType.TEXT_PLAIN).content("1"), membre(OWNER))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void onlyAnActiveOwnerModifies() throws Exception {
        String corps = "{\"telephone\":\"99999999\"}";
        modifier(OWNER, administrateur(), corps).andExpect(status().isForbidden());
        modifier(OWNER, machine(), corps).andExpect(status().isForbidden());
        modifier(OWNER, signer(verificateur(OWNER)), corps).andExpect(status().isForbidden());
        modifier(UNKNOWN, membre(UNKNOWN), corps).andExpect(status().isForbidden());
        mvc.perform(patch(URL + OWNER).contentType(MediaType.APPLICATION_JSON).content(corps))
                .andExpect(status().isUnauthorized());
        suspendre(OWNER);
        modifier(OWNER, membre(OWNER), corps).andExpect(status().isForbidden());
        modifier(OWNER, membre(OWNER), "{}").andExpect(status().isForbidden());

        assertThat(profil(OWNER).getTelephone()).isEqualTo("20111222");
    }

    /** As if the account had been suspended after the request was authorized. */
    @Test
    void theWriteTransactionChecksEligibilityItself() {
        ModificationProfilRequestDTO modification = new ModificationProfilRequestDTO();
        modification.setTelephone("99999999");
        suspendre(OWNER);

        for (String subject : new String[] {OWNER, UNKNOWN}) {
            assertThatThrownBy(() -> profils.modifier(UUID.fromString(subject), modification))
                    .isInstanceOf(AccessDeniedException.class);
        }
        assertThat(profil(OWNER).getTelephone()).isEqualTo("20111222");
    }

    @Test
    void aFailureAfterTheWriteRollsItBackAndRevealsNothing(CapturedOutput sortie) throws Exception {
        doThrow(new IllegalStateException("owner@campride.test 99999999")).when(attributions)
                .findByIdUtilisateurId(any());

        modifier(OWNER, membre(OWNER), "{\"telephone\":\"99999999\"}")
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("Erreur interne"))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("99999999"))));

        assertThat(profil(OWNER).getTelephone()).isEqualTo("20111222");
        assertThat(sortie.getAll()).contains("Request failed: PATCH /api/utilisateurs/{subject}")
                .doesNotContain("owner@campride.test", "99999999", OWNER);
    }

    // --- queries and registration ---

    private long requetes(ResultActionsSupplier appel) throws Exception {
        Statistics statistiques = entities.unwrap(SessionFactory.class).getStatistics();
        statistiques.clear();
        appel.get().andExpect(status().isOk());
        return statistiques.getPrepareStatementCount();
    }

    private interface ResultActionsSupplier {
        ResultActions get() throws Exception;
    }

    @Test
    void usesNoMoreQueriesThanNeeded() throws Exception {
        // profile, then assignments with their roles
        assertThat(requetes(() -> lire(OWNER, membre(OWNER)))).isEqualTo(2);
        assertThat(requetes(() -> lire(OWNER, machine()))).isEqualTo(2);
        // eligibility, locked profile, update, roles; no update when nothing was supplied
        assertThat(requetes(() -> modifier(OWNER, membre(OWNER), "{\"telephone\":\"1\"}"))).isEqualTo(4);
        assertThat(requetes(() -> modifier(OWNER, membre(OWNER), "{}"))).isEqualTo(3);
    }

    @Test
    void theLocationGivenByRegistrationLeadsToTheProfile() throws Exception {
        String token = signer(personne(OTHER));
        var inscription = envoyer(post("/api/utilisateurs"), token).andExpect(status().isCreated()).andReturn()
                .getResponse();

        envoyer(get(inscription.getHeader("Location")), token)
                .andExpect(status().isOk())
                .andExpect(content().json(inscription.getContentAsString(), true));
    }
}
