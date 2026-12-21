package tn.esprit.campride.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;
import static tn.esprit.campride.testsupport.EmetteurDeTest.verificateur;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tn.esprit.campride.testsupport.EmetteurDeTest;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

/**
 * The role endpoints through the real filter chain, not {@code @Transactional}: commits and rollbacks are the
 * service's own. Concurrency is in {@code MySqlRoleIT}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class RoleTest {

    private static final String OWNER = "00000000-0000-4000-8000-0000000000c1";
    private static final String ADMIN = "00000000-0000-4000-8000-0000000000c2";
    private static final String OTHER_ADMIN = "00000000-0000-4000-8000-0000000000c3";
    private static final String UNKNOWN = "00000000-0000-4000-8000-0000000000ff";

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
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;
    @SpyBean
    private AttributionRoleRepository attributions;

    @BeforeEach
    void profiles() {
        jdbc.update("update initialisation_admin set initialise_le = null");
        for (CodeRole code : CodeRole.values()) {
            roles.save(new Role(code, code.name()));
        }
        creer(OWNER, StatutUtilisateur.ACTIF, CodeRole.MEMBRE);
        creer(ADMIN, StatutUtilisateur.ACTIF, CodeRole.MEMBRE, CodeRole.ADMINISTRATEUR);
    }

    @AfterEach
    void vider() {
        attributions.deleteAll();
        utilisateurs.deleteAll();
        roles.deleteAll();
    }

    private void creer(String subject, StatutUtilisateur statut, CodeRole... codes) {
        Utilisateur utilisateur = new Utilisateur(UUID.fromString(subject), "Amal", "Test",
                subject + "@campride.test");
        utilisateur.setStatut(statut);
        utilisateurs.saveAndFlush(utilisateur);
        for (CodeRole code : codes) {
            attribuer(subject, code);
        }
    }

    /** Directly in the database, without the service. */
    private void attribuer(String subject, CodeRole code) {
        transaction.executeWithoutResult(status -> attributions.saveAndFlush(new AttributionRole(
                profil(subject), roles.findByCode(code).orElseThrow())));
    }

    private Utilisateur profil(String subject) {
        return utilisateurs.findByKeycloakSubject(UUID.fromString(subject)).orElseThrow();
    }

    private List<CodeRole> rolesDe(String subject) {
        return transaction.execute(status -> attributions.findByIdUtilisateurId(profil(subject).getId()).stream()
                .map(a -> a.getRole().getCode()).sorted().toList());
    }

    private boolean marqueurConsomme() {
        return jdbc.queryForObject("select initialise_le is not null from initialisation_admin", Boolean.class);
    }

    private static String membre(String subject) {
        return signer(personne(subject, "MEMBRE"));
    }

    private static String admin() {
        return signer(personne(ADMIN, "ADMINISTRATEUR"));
    }

    private static String url(String subject) {
        return "/api/utilisateurs/" + subject + "/roles";
    }

    private ResultActions envoyer(MockHttpServletRequestBuilder requete, String token) throws Exception {
        if (token != null) {
            requete.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(requete);
    }

    private ResultActions lire(String subject, String token) throws Exception {
        return envoyer(get(url(subject)), token);
    }

    private ResultActions ajouter(String subject, String corps, String token) throws Exception {
        return envoyer(post(url(subject)).contentType(MediaType.APPLICATION_JSON).content(corps), token);
    }

    private ResultActions ajouter(String subject, CodeRole code) throws Exception {
        return ajouter(subject, "{\"code\":\"" + code + "\"}", admin());
    }

    private ResultActions retirer(String subject, Object code, String token) throws Exception {
        return envoyer(delete(url(subject) + "/" + code), token);
    }

    // --- consultation ---

    @Test
    void theOwnerEvenSuspendedAndAnActiveAdministratorReadTheRoles() throws Exception {
        String attendu = "{\"keycloakSubject\":\"" + OWNER + "\",\"roles\":[\"MEMBRE\"]}";
        lire(OWNER, membre(OWNER)).andExpect(status().isOk()).andExpect(content().json(attendu, true));
        lire(OWNER, admin()).andExpect(status().isOk()).andExpect(content().json(attendu, true));

        jdbc.update("update utilisateur set statut = 'SUSPENDU' where keycloak_subject = ?", OWNER);

        lire(OWNER, membre(OWNER)).andExpect(status().isOk()).andExpect(content().json(attendu, true));
    }

    @Test
    void othersAndMachinesCannotReadWhetherTheProfileExistsOrNot() throws Exception {
        creer(OTHER_ADMIN, StatutUtilisateur.ACTIF, CodeRole.MEMBRE);
        for (String subject : List.of(OWNER, UNKNOWN)) {
            lire(subject, null).andExpect(status().isUnauthorized());
            lire(subject, membre(OTHER_ADMIN)).andExpect(status().isForbidden());
            lire(subject, signer(verificateur(subject))).andExpect(status().isForbidden());
        }
    }

    @Test
    void anAuthorizedReadOfAnUnknownOrMalformedSubject() throws Exception {
        for (String token : List.of(admin(), membre(UNKNOWN))) {
            lire(UNKNOWN, token).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        }
        lire("not-a-uuid", admin()).andExpect(status().isBadRequest());
    }

    // --- authorization of changes ---

    @Test
    void onlyAnActiveAdministratorByTokenAndDatabaseChangesRoles() throws Exception {
        creer(OTHER_ADMIN, StatutUtilisateur.SUSPENDU, CodeRole.ADMINISTRATEUR);
        attribuer(OWNER, CodeRole.CONDUCTEUR);
        String corps = "{\"code\":\"ORGANISATEUR\"}";
        Map<String, String> refuses = Map.of(
                "owner", membre(OWNER),
                "token role only", signer(personne(OWNER, "ADMINISTRATEUR")),
                "database role only", membre(ADMIN),
                "suspended administrator", signer(personne(OTHER_ADMIN, "ADMINISTRATEUR")),
                "machine", signer(verificateur(ADMIN)),
                "machine with admin roles", signer(verificateur(ADMIN)
                        .claim("realm_access", Map.of("roles", List.of("ADMINISTRATEUR")))));

        for (var refuse : refuses.entrySet()) {
            ajouter(OWNER, corps, refuse.getValue()).andExpect(status().isForbidden());
            retirer(OWNER, "CONDUCTEUR", refuse.getValue()).andExpect(status().isForbidden());
            ajouter(UNKNOWN, corps, refuse.getValue()).andExpect(status().isForbidden());
        }
        ajouter(OWNER, corps, null).andExpect(status().isUnauthorized());
        retirer(OWNER, "CONDUCTEUR", null).andExpect(status().isUnauthorized());

        assertThat(rolesDe(OWNER)).containsExactly(CodeRole.MEMBRE, CodeRole.CONDUCTEUR);
    }

    // --- assignment ---

    @ParameterizedTest
    @EnumSource(value = CodeRole.class, names = "MEMBRE", mode = EnumSource.Mode.EXCLUDE)
    void assignsEveryRoleKeepingTheOthers(CodeRole code) throws Exception {
        ajouter(OWNER, code)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", url(OWNER)))
                .andExpect(jsonPath("$.roles.length()").value(2))
                .andExpect(jsonPath("$.roles[1]").value(code.name()));

        assertThat(rolesDe(OWNER)).containsExactly(CodeRole.MEMBRE, code);
        assertThat(rolesDe(ADMIN)).containsExactly(CodeRole.MEMBRE, CodeRole.ADMINISTRATEUR);
    }

    @Test
    void aMissingMemberRoleCanBeAssignedAndASuspendedUserCanReceiveRoles() throws Exception {
        creer(OTHER_ADMIN, StatutUtilisateur.SUSPENDU);

        ajouter(OTHER_ADMIN, CodeRole.MEMBRE).andExpect(status().isCreated());

        assertThat(rolesDe(OTHER_ADMIN)).containsExactly(CodeRole.MEMBRE);
    }

    @Test
    void aDuplicateAssignmentIsAConflict() throws Exception {
        ajouter(OWNER, CodeRole.CONDUCTEUR).andExpect(status().isCreated());

        ajouter(OWNER, CodeRole.CONDUCTEUR).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Role deja attribue"));
        ajouter(OWNER, CodeRole.MEMBRE).andExpect(status().isConflict());

        assertThat(rolesDe(OWNER)).containsExactly(CodeRole.MEMBRE, CodeRole.CONDUCTEUR);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "null", "[]", "not json", "{\"code\":null}", "{\"code\":\"\"}",
            "{\"code\":\"PILOTE\"}", "{\"code\":\"conducteur\"}", "{\"code\":\" CONDUCTEUR\"}",
            "{\"code\":\"ROLE_CONDUCTEUR\"}", "{\"code\":1}", "{\"code\":true}", "{\"code\":[\"CONDUCTEUR\"]}",
            "{\"code\":\"CONDUCTEUR\",\"subject\":\"x\"}", "{\"code\":\"CONDUCTEUR\",\"libelle\":\"x\"}",
            "{\"role\":\"CONDUCTEUR\"}"})
    void refusesAnythingButOneKnownCode(String corps) throws Exception {
        ajouter(OWNER, corps, admin()).andExpect(status().isBadRequest());

        assertThat(rolesDe(OWNER)).containsExactly(CodeRole.MEMBRE);
    }

    @Test
    void anUnknownOrMalformedTargetOfAChange() throws Exception {
        ajouter(UNKNOWN, CodeRole.CONDUCTEUR).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        retirer(UNKNOWN, "CONDUCTEUR", admin()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        ajouter("not-a-uuid", CodeRole.CONDUCTEUR).andExpect(status().isBadRequest());
        retirer("not-a-uuid", "CONDUCTEUR", admin()).andExpect(status().isBadRequest());
    }

    // --- removal ---

    @Test
    void removesOnlyTheRequestedRole() throws Exception {
        attribuer(OWNER, CodeRole.CONDUCTEUR);
        attribuer(OWNER, CodeRole.ORGANISATEUR);

        retirer(OWNER, "CONDUCTEUR", admin()).andExpect(status().isNoContent()).andExpect(content().string(""));

        assertThat(rolesDe(OWNER)).containsExactly(CodeRole.MEMBRE, CodeRole.ORGANISATEUR);
        assertThat(rolesDe(ADMIN)).containsExactly(CodeRole.MEMBRE, CodeRole.ADMINISTRATEUR);
        retirer(OWNER, "CONDUCTEUR", admin()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Role non attribue"))
                .andExpect(jsonPath("$.code").doesNotExist());
    }

    @Test
    void theMemberRoleCannotBeRemoved() throws Exception {
        for (String subject : List.of(OWNER, ADMIN)) {
            retirer(subject, "MEMBRE", admin()).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("Le role MEMBRE ne peut pas etre retire"));
        }
        assertThat(rolesDe(OWNER)).containsExactly(CodeRole.MEMBRE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PILOTE", "conducteur", "1"})
    void refusesAnUnknownCodeInThePath(String code) throws Exception {
        retirer(OWNER, code, admin()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Role inconnu"));
    }

    @Test
    void theLastActiveAdministratorKeepsTheRoleEvenIfASuspendedOneExists() throws Exception {
        creer(OTHER_ADMIN, StatutUtilisateur.SUSPENDU, CodeRole.ADMINISTRATEUR);

        retirer(ADMIN, "ADMINISTRATEUR", admin()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message")
                        .value("Le dernier administrateur actif ne peut pas perdre ce role"));
        assertThat(rolesDe(ADMIN)).contains(CodeRole.ADMINISTRATEUR);

        // removing it from the suspended one takes no active administrator away
        retirer(OTHER_ADMIN, "ADMINISTRATEUR", admin()).andExpect(status().isNoContent());
    }

    @Test
    void anAdministratorStepsDownWhenAnotherRemainsAndLosesTheRightAtOnce() throws Exception {
        creer(OTHER_ADMIN, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR);
        String token = admin();

        retirer(ADMIN, "ADMINISTRATEUR", token).andExpect(status().isNoContent());

        retirer(OTHER_ADMIN, "ADMINISTRATEUR", token).andExpect(status().isForbidden());
        lire(OWNER, token).andExpect(status().isForbidden());
    }

    // --- bootstrap marker ---

    @Test
    void anyRoleChangeClosesThePendingBootstrapEvenWhenRefused() throws Exception {
        assertThat(marqueurConsomme()).isFalse(); // the administrator was added behind the service's back

        ajouter(OWNER, CodeRole.MEMBRE).andExpect(status().isConflict());

        assertThat(marqueurConsomme()).isTrue();
    }

    @Test
    void readingDoesNotTouchTheMarker() throws Exception {
        lire(OWNER, admin()).andExpect(status().isOk());

        assertThat(marqueurConsomme()).isFalse();
    }

    // --- rollback ---

    @Test
    void aFailureAfterTheAssignmentRollsItBackAndRevealsNothing(CapturedOutput sortie) throws Exception {
        String token = admin();
        doThrow(new IllegalStateException("secret " + OWNER)).when(attributions).findByIdUtilisateurId(any());

        ajouter(OWNER, "{\"code\":\"CONDUCTEUR\"}", token).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("Erreur interne"));

        Mockito.reset(attributions);
        assertThat(rolesDe(OWNER)).containsExactly(CodeRole.MEMBRE);
        assertThat(marqueurConsomme()).isFalse();
        assertThat(sortie.getAll()).contains("Request failed: POST /api/utilisateurs/{subject}/roles")
                .doesNotContain("secret", OWNER);
    }

    @Test
    void theOpenApiDocumentDescribesTheRoleOperations() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.securitySchemes.bearer.scheme").value("bearer"))
                .andExpect(jsonPath("$.paths['/api/utilisateurs/{subject}/roles'].get.responses['200']").exists())
                .andExpect(jsonPath("$.paths['/api/utilisateurs/{subject}/roles'].post.responses['201']").exists())
                .andExpect(jsonPath("$.paths['/api/utilisateurs/{subject}/roles'].post.responses['409']").exists())
                .andExpect(jsonPath("$.paths['/api/utilisateurs/{subject}/roles'].post.responses['200']")
                        .doesNotExist())
                .andExpect(jsonPath("$.paths['/api/utilisateurs/{subject}/roles/{code}'].delete.responses['204']")
                        .exists())
                .andExpect(jsonPath("$.components.schemas.AttributionRoleRequestDTO.properties.code.enum.length()")
                        .value(CodeRole.values().length));
    }
}
