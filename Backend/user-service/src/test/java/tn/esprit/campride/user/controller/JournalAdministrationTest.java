package tn.esprit.campride.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tn.esprit.campride.testsupport.EmetteurDeTest;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.JournalAdministrationRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

/** What the role and status endpoints record. MySQL, rollbacks and concurrency are in the {@code MySql*IT} tests. */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class JournalAdministrationTest {

    private static final String OWNER = "00000000-0000-4000-8000-0000000000e1";
    private static final String ADMIN = "00000000-0000-4000-8000-0000000000e2";
    private static final String UNKNOWN = "00000000-0000-4000-8000-0000000000ff";
    private static final String SUSPEND = "{\"statut\":\"SUSPENDU\"}";
    private static final String REACTIVATE = "{\"statut\":\"ACTIF\"}";
    private static final String DRIVER = "{\"code\":\"CONDUCTEUR\"}";

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> EmetteurDeTest.ISSUER);
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UtilisateurRepository utilisateurs;
    @Autowired
    private AttributionRoleRepository attributions;
    @Autowired
    private RoleRepository roles;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;
    @SpyBean
    private JournalAdministrationRepository journal;

    private String ownerId;
    private String adminId;

    @BeforeEach
    void profiles() {
        jdbc.update("delete from journal_administration");
        for (CodeRole code : CodeRole.values()) {
            roles.save(new Role(code, code.name()));
        }
        ownerId = creer(OWNER, CodeRole.MEMBRE);
        adminId = creer(ADMIN, CodeRole.MEMBRE, CodeRole.ADMINISTRATEUR);
    }

    @AfterEach
    void vider() {
        attributions.deleteAll();
        utilisateurs.deleteAll();
        roles.deleteAll();
    }

    private String creer(String subject, CodeRole... codes) {
        Utilisateur utilisateur = utilisateurs.saveAndFlush(
                new Utilisateur(UUID.fromString(subject), "Amal", "Test", subject + "@campride.test"));
        for (CodeRole code : codes) {
            transaction.executeWithoutResult(s -> attributions.saveAndFlush(new AttributionRole(
                    utilisateurs.findById(utilisateur.getId()).orElseThrow(), roles.findByCode(code).orElseThrow())));
        }
        return utilisateur.getId().toString();
    }

    private int envoyer(MockHttpServletRequestBuilder requete, String token, String corps) throws Exception {
        requete.header("Authorization", "Bearer " + token);
        if (corps != null) {
            requete.contentType(MediaType.APPLICATION_JSON).content(corps);
        }
        return mvc.perform(requete).andReturn().getResponse().getStatus();
    }

    private static String admin() {
        return signer(personne(ADMIN, "ADMINISTRATEUR"));
    }

    private static String url(String subject) {
        return "/api/utilisateurs/" + subject;
    }

    private int assign(String subject, String corps) throws Exception {
        return envoyer(post(url(subject) + "/roles"), admin(), corps);
    }

    private int remove(String subject, String code) throws Exception {
        return envoyer(delete(url(subject) + "/roles/" + code), admin(), null);
    }

    private int status(String subject, String corps) throws Exception {
        return envoyer(patch(url(subject) + "/statut"), admin(), corps);
    }

    /** "actor target action role old new" of each entry, oldest first. */
    private List<String> entries() {
        return jdbc.query("select * from journal_administration order by date_action",
                (rs, i) -> String.join(" ", rs.getString("acteur_id"), rs.getString("cible_id"),
                        rs.getString("action"), rs.getString("role_code"), rs.getString("ancien_statut"),
                        rs.getString("nouveau_statut")));
    }

    private String entry(String action, String role, String old, String updated) {
        return String.join(" ", adminId, ownerId, action, role, old, updated);
    }

    @Test
    void recordsEachChangeWithInternalIdentifiersAndCodesOnly() throws Exception {
        assertThat(assign(OWNER, DRIVER)).isEqualTo(201);
        assertThat(remove(OWNER, "CONDUCTEUR")).isEqualTo(204);
        assertThat(status(OWNER, SUSPEND)).isEqualTo(200);
        assertThat(status(OWNER, REACTIVATE)).isEqualTo(200);

        assertThat(entries()).containsExactly(
                entry("ATTRIBUTION_ROLE", "CONDUCTEUR", "null", "null"),
                entry("RETRAIT_ROLE", "CONDUCTEUR", "null", "null"),
                entry("SUSPENSION", "null", "ACTIF", "SUSPENDU"),
                entry("REACTIVATION", "null", "SUSPENDU", "ACTIF"));
        String everything = jdbc.queryForList("select * from journal_administration").toString();
        assertThat(everything).doesNotContain(OWNER, ADMIN, "Amal", "campride.test", "Bearer");
        assertThat(jdbc.queryForObject("select count(distinct id) from journal_administration "
                + "where date_action is not null", Long.class)).isEqualTo(4);
    }

    @Test
    void repeatingTheCurrentStatusRecordsNothingNew() throws Exception {
        assertThat(status(OWNER, REACTIVATE)).isEqualTo(200);
        assertThat(entries()).isEmpty();

        assertThat(status(OWNER, SUSPEND)).isEqualTo(200);
        assertThat(status(OWNER, SUSPEND)).isEqualTo(200);

        assertThat(entries()).containsExactly(entry("SUSPENSION", "null", "ACTIF", "SUSPENDU"));
    }

    @Test
    void refusedRequestsRecordNothing() throws Exception {
        String owner = signer(personne(OWNER, "ADMINISTRATEUR")); // the token role alone

        assertThat(envoyer(post(url(OWNER) + "/roles"), owner, DRIVER)).isEqualTo(403);
        assertThat(envoyer(patch(url(ADMIN) + "/statut"), owner, SUSPEND)).isEqualTo(403);
        assertThat(status(ADMIN, SUSPEND)).isEqualTo(403);          // own status
        assertThat(status(UNKNOWN, SUSPEND)).isEqualTo(404);
        assertThat(status("not-a-uuid", SUSPEND)).isEqualTo(400);
        assertThat(status(OWNER, "{\"statut\":\"PARTI\"}")).isEqualTo(400);
        assertThat(assign(UNKNOWN, DRIVER)).isEqualTo(404);
        assertThat(assign(OWNER, "{\"code\":\"MEMBRE\"}")).isEqualTo(409);       // duplicate
        assertThat(assign(OWNER, "{\"code\":\"PILOTE\"}")).isEqualTo(400);
        assertThat(remove(OWNER, "MEMBRE")).isEqualTo(409);
        assertThat(remove(OWNER, "CONDUCTEUR")).isEqualTo(404);                  // not assigned
        assertThat(remove(ADMIN, "ADMINISTRATEUR")).isEqualTo(409);              // last one

        assertThat(entries()).isEmpty();
    }

    @Test
    void registrationIsNotAnAdministrativeChange() throws Exception {
        assertThat(envoyer(post("/api/utilisateurs"), signer(personne(UNKNOWN)), "{}")).isEqualTo(201);

        assertThat(entries()).isEmpty();
    }

    @Test
    void aChangeThatCannotBeRecordedIsNotMade(CapturedOutput sortie) throws Exception {
        assertThat(assign(OWNER, "{\"code\":\"ORGANISATEUR\"}")).isEqualTo(201);
        List<String> before = entries();
        doThrow(new DataIntegrityViolationException("secret " + OWNER)).when(journal).saveAndFlush(any());

        assertThat(assign(OWNER, DRIVER)).isEqualTo(500);
        assertThat(remove(OWNER, "ORGANISATEUR")).isEqualTo(500);
        assertThat(status(OWNER, SUSPEND)).isEqualTo(500);

        Mockito.reset(journal);
        assertThat(attributions.findByIdUtilisateurId(UUID.fromString(ownerId)))
                .extracting(a -> a.getRole().getCode())
                .containsExactlyInAnyOrder(CodeRole.MEMBRE, CodeRole.ORGANISATEUR);
        assertThat(utilisateurs.existsByKeycloakSubjectAndStatut(UUID.fromString(OWNER), StatutUtilisateur.ACTIF))
                .isTrue();
        assertThat(entries()).isEqualTo(before);
        assertThat(sortie.getAll()).doesNotContain("secret", OWNER);
    }
}
