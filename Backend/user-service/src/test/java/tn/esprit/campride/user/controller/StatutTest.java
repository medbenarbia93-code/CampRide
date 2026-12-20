package tn.esprit.campride.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.revendications;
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
 * PATCH /api/utilisateurs/{subject}/statut and what suspension changes elsewhere, through the real filter chain.
 * Concurrency is in {@code MySqlStatusIT}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class StatutTest {

    private static final String OWNER = "00000000-0000-4000-8000-0000000000d1";
    private static final String ADMIN = "00000000-0000-4000-8000-0000000000d2";
    private static final String OTHER_ADMIN = "00000000-0000-4000-8000-0000000000d3";
    private static final String UNKNOWN = "00000000-0000-4000-8000-0000000000ff";
    private static final String SUSPEND = "{\"statut\":\"SUSPENDU\"}";
    private static final String REACTIVATE = "{\"statut\":\"ACTIF\"}";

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
        creer(OWNER, StatutUtilisateur.ACTIF, CodeRole.MEMBRE, CodeRole.CONDUCTEUR);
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
            transaction.executeWithoutResult(s -> attributions.saveAndFlush(new AttributionRole(
                    utilisateurs.findById(utilisateur.getId()).orElseThrow(), roles.findByCode(code).orElseThrow())));
        }
    }

    private String statutDe(String subject) {
        return jdbc.queryForObject("select statut from utilisateur where keycloak_subject = ?", String.class, subject);
    }

    private List<String> attributionsEnBase() {
        return jdbc.queryForList("select concat(utilisateur_id, ' ', role_id, ' ', date_attribution) "
                + "from attribution_role order by 1", String.class);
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

    private static String machine() {
        return signer(verificateur(UUID.randomUUID().toString()));
    }

    private static String url(String subject) {
        return "/api/utilisateurs/" + subject;
    }

    private ResultActions envoyer(MockHttpServletRequestBuilder requete, String token) throws Exception {
        if (token != null) {
            requete.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(requete);
    }

    private ResultActions changer(String subject, String corps, String token) throws Exception {
        return envoyer(patch(url(subject) + "/statut").contentType(MediaType.APPLICATION_JSON).content(corps), token);
    }

    private ResultActions lire(String subject, String token) throws Exception {
        return envoyer(get(url(subject)), token);
    }

    private ResultActions modifierTelephone(String subject, String token) throws Exception {
        return envoyer(patch(url(subject)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"telephone\":\"20111222\"}"), token);
    }

    private static String reponse(String subject, String statut) {
        return "{\"keycloakSubject\":\"" + subject + "\",\"statut\":\"" + statut
                + "\",\"roles\":[\"MEMBRE\",\"CONDUCTEUR\"]}";
    }

    @Test
    void suspendsAndReactivatesKeepingEveryRole() throws Exception {
        List<String> avant = attributionsEnBase();

        changer(OWNER, SUSPEND, admin()).andExpect(status().isOk())
                .andExpect(content().json(reponse(OWNER, "SUSPENDU"), true));
        assertThat(statutDe(OWNER)).isEqualTo("SUSPENDU");
        assertThat(statutDe(ADMIN)).isEqualTo("ACTIF");
        assertThat(attributionsEnBase()).isEqualTo(avant);

        changer(OWNER.toUpperCase(), REACTIVATE, admin()).andExpect(status().isOk())
                .andExpect(content().json(reponse(OWNER, "ACTIF"), true));
        assertThat(statutDe(OWNER)).isEqualTo("ACTIF");
        assertThat(attributionsEnBase()).isEqualTo(avant);
    }

    @Test
    void repeatingTheCurrentStatusSucceeds() throws Exception {
        for (String[] cas : new String[][] {{REACTIVATE, "ACTIF"}, {SUSPEND, "SUSPENDU"}}) {
            for (int i = 0; i < 2; i++) {
                changer(OWNER, cas[0], admin()).andExpect(status().isOk())
                        .andExpect(content().json(reponse(OWNER, cas[1]), true));
            }
            assertThat(statutDe(OWNER)).isEqualTo(cas[1]);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "null", "[]", "\"SUSPENDU\"", "not json", "{\"statut\":null}",
            "{\"statut\":\"\"}", "{\"statut\":\"suspendu\"}", "{\"statut\":\" SUSPENDU\"}",
            "{\"statut\":\"INACTIF\"}", "{\"statut\":1}", "{\"statut\":true}", "{\"statut\":[\"SUSPENDU\"]}",
            "{\"statut\":\"SUSPENDU\",\"roles\":[]}", "{\"statut\":\"SUSPENDU\",\"motif\":\"x\"}",
            "{\"status\":\"SUSPENDU\"}"})
    void refusesAnythingButOneKnownStatus(String corps) throws Exception {
        changer(OWNER, corps, admin()).andExpect(status().isBadRequest());

        assertThat(statutDe(OWNER)).isEqualTo("ACTIF");
    }

    @Test
    void refusesAnotherMediaType() throws Exception {
        envoyer(patch(url(OWNER) + "/statut").contentType(MediaType.TEXT_PLAIN).content("SUSPENDU"), admin())
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void onlyAnActiveAdministratorByTokenAndDatabaseChangesAStatus() throws Exception {
        creer(OTHER_ADMIN, StatutUtilisateur.SUSPENDU, CodeRole.ADMINISTRATEUR);
        Map<String, String> refuses = Map.of(
                "owner", membre(OWNER),
                "token role only", signer(personne(OWNER, "ADMINISTRATEUR")),
                "database role only", membre(ADMIN),
                "suspended administrator", signer(personne(OTHER_ADMIN, "ADMINISTRATEUR")),
                "machine", signer(verificateur(ADMIN)),
                "machine with admin roles", signer(verificateur(ADMIN)
                        .claim("realm_access", Map.of("roles", List.of("ADMINISTRATEUR")))),
                "other client", signer(revendications("other-web", ADMIN)
                        .claim("realm_access", Map.of("roles", List.of("ADMINISTRATEUR")))));

        for (var refuse : refuses.entrySet()) {
            for (String cible : List.of(OWNER, UNKNOWN)) {
                changer(cible, SUSPEND, refuse.getValue()).andExpect(status().isForbidden());
            }
        }
        changer(OWNER, SUSPEND, null).andExpect(status().isUnauthorized());

        assertThat(statutDe(OWNER)).isEqualTo("ACTIF");
    }

    @Test
    void nobodyChangesTheirOwnStatus() throws Exception {
        creer(OTHER_ADMIN, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR); // not a matter of being the last one
        for (String soi : List.of(ADMIN, ADMIN.toUpperCase())) {
            for (String corps : List.of(SUSPEND, REACTIVATE)) {
                changer(soi, corps, admin()).andExpect(status().isForbidden());
            }
        }
        assertThat(statutDe(ADMIN)).isEqualTo("ACTIF");
    }

    @Test
    void anUnknownOrMalformedTarget() throws Exception {
        changer(UNKNOWN, SUSPEND, admin()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        changer("not-a-uuid", SUSPEND, admin()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Identifiant invalide"));
        changer("not-a-uuid", SUSPEND, membre(OWNER)).andExpect(status().isForbidden());
    }

    @Test
    void aSuspendedPersonStillReadsButCannotModifyUntilReactivated() throws Exception {
        String owner = membre(OWNER);
        modifierTelephone(OWNER, owner).andExpect(status().isOk());

        changer(OWNER, SUSPEND, admin()).andExpect(status().isOk());

        lire(OWNER, owner).andExpect(status().isOk()).andExpect(jsonPath("$.statut").value("SUSPENDU"));
        envoyer(get(url(OWNER) + "/roles"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.roles.length()").value(2));
        modifierTelephone(OWNER, owner).andExpect(status().isForbidden());

        changer(OWNER, REACTIVATE, admin()).andExpect(status().isOk());

        modifierTelephone(OWNER, owner).andExpect(status().isOk());
    }

    @Test
    void carpoolingSeesTheStatusChangeWithTheSameRoles() throws Exception {
        lire(OWNER, machine()).andExpect(status().isOk()).andExpect(content().json(reponse(OWNER, "ACTIF"), true));

        changer(OWNER, SUSPEND, admin());
        lire(OWNER, machine()).andExpect(status().isOk())
                .andExpect(content().json(reponse(OWNER, "SUSPENDU"), true));

        changer(OWNER, REACTIVATE, admin());
        lire(OWNER, machine()).andExpect(status().isOk()).andExpect(content().json(reponse(OWNER, "ACTIF"), true));
    }

    @Test
    void aSuspendedAdministratorLosesTheRightsAndGetsThemBack() throws Exception {
        creer(OTHER_ADMIN, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR);
        String autre = signer(personne(OTHER_ADMIN, "ADMINISTRATEUR"));
        lire(OWNER, autre).andExpect(status().isOk());

        changer(OTHER_ADMIN, SUSPEND, admin()).andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0]").value("ADMINISTRATEUR"));

        lire(OWNER, autre).andExpect(status().isForbidden());
        changer(ADMIN, SUSPEND, autre).andExpect(status().isForbidden());

        changer(OTHER_ADMIN, REACTIVATE, admin()).andExpect(status().isOk());

        lire(OWNER, autre).andExpect(status().isOk());
    }

    @Test
    void aStatusChangeClosesThePendingBootstrap() throws Exception {
        assertThat(marqueurConsomme()).isFalse();

        changer(UNKNOWN, SUSPEND, admin()).andExpect(status().isNotFound()); // even a refused one

        assertThat(marqueurConsomme()).isTrue();
    }

    @Test
    void aFailureAfterTheWriteRollsItBackAndRevealsNothing(CapturedOutput sortie) throws Exception {
        String token = admin();
        doThrow(new IllegalStateException("secret " + OWNER)).when(attributions).findByIdUtilisateurId(any());

        changer(OWNER, SUSPEND, token).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("Erreur interne"));

        Mockito.reset(attributions);
        assertThat(statutDe(OWNER)).isEqualTo("ACTIF");
        assertThat(marqueurConsomme()).isFalse();
        assertThat(sortie.getAll()).contains("Request failed: PATCH /api/utilisateurs/{subject}/statut")
                .doesNotContain("secret", OWNER);
    }

    @Test
    void theOpenApiDocumentDescribesTheOperation() throws Exception {
        String operation = "$.paths['/api/utilisateurs/{subject}/statut'].patch";
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(operation + ".responses['200']").exists())
                .andExpect(jsonPath(operation + ".responses['403']").exists())
                .andExpect(jsonPath(operation + ".responses['404']").exists())
                .andExpect(jsonPath(operation + ".security[0].bearer").exists())
                .andExpect(jsonPath("$.components.schemas.ModificationStatutRequestDTO.properties.statut.enum.length()")
                        .value(2));
    }
}
