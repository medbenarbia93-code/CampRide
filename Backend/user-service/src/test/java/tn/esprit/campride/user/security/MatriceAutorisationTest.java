package tn.esprit.campride.user.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.esprit.campride.testsupport.EmetteurDeTest.SCOPE;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.revendications;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;
import static tn.esprit.campride.testsupport.EmetteurDeTest.verificateur;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tn.esprit.campride.testsupport.ObservationAppelant;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.AttributionRoleId;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;

/** The approved authorization matrix, row by row, through the real filter chain and user_db (H2). */
class MatriceAutorisationTest extends SecurityTestBase {

    /** The expression Carpooling uses to recognise a missing scope. */
    private static final Pattern INSUFFICIENT_SCOPE =
            Pattern.compile("^Bearer\\b.*\\berror\\s*=\\s*\"?insufficient_scope\\b", Pattern.CASE_INSENSITIVE);

    private static final String PROPRIETAIRE = "00000000-0000-4000-8000-00000000000a";
    private static final String AUTRE = "00000000-0000-4000-8000-00000000000b";
    private static final String ADMIN = "00000000-0000-4000-8000-00000000000c";
    private static final String ADMIN_JETON_SEUL = "00000000-0000-4000-8000-00000000000d";
    private static final String ADMIN_BASE_SEULE = "00000000-0000-4000-8000-00000000000e";
    private static final String ADMIN_SUSPENDU = "00000000-0000-4000-8000-00000000000f";

    @Autowired
    private UtilisateurRepository utilisateurs;
    @Autowired
    private RoleRepository roles;
    @Autowired
    private AttributionRoleRepository attributions;

    private Utilisateur admin;

    @BeforeEach
    void profils() {
        creer(PROPRIETAIRE, StatutUtilisateur.ACTIF, CodeRole.MEMBRE);
        creer(AUTRE, StatutUtilisateur.ACTIF, CodeRole.MEMBRE);
        admin = creer(ADMIN, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR);
        creer(ADMIN_JETON_SEUL, StatutUtilisateur.ACTIF, CodeRole.MEMBRE);
        creer(ADMIN_BASE_SEULE, StatutUtilisateur.ACTIF, CodeRole.ADMINISTRATEUR);
        creer(ADMIN_SUSPENDU, StatutUtilisateur.SUSPENDU, CodeRole.ADMINISTRATEUR);
        role(CodeRole.CONDUCTEUR); // assignable by the matrix
    }

    private Utilisateur creer(String subject, StatutUtilisateur statut, CodeRole code) {
        Utilisateur utilisateur = new Utilisateur(UUID.fromString(subject), "a", "b", subject + "@campride.test");
        utilisateur.setStatut(statut);
        utilisateurs.saveAndFlush(utilisateur);
        attributions.saveAndFlush(new AttributionRole(utilisateur, role(code)));
        return utilisateur;
    }

    private Role role(CodeRole code) {
        return roles.findByCode(code).orElseGet(() -> roles.saveAndFlush(new Role(code, code.name())));
    }

    @Test
    void campingReaderIsIsolatedFromHumansAndDriverReader() throws Exception {
        String cible = "/api/utilisateurs/" + PROPRIETAIRE;
        var claims = verificateur(ADMIN).claim("azp","camping-user-reader");
        envoyer(get(cible), signer(claims)).andExpect(status().isForbidden());
        String camping = signer(claims.claim("scope","users.organizer-verification.read"));
        envoyer(get(cible), camping).andExpect(status().isOk())
                .andExpect(jsonPath("$.keycloakSubject").value(PROPRIETAIRE))
                .andExpect(jsonPath("$.email").doesNotExist());
        envoyer(modification(cible), camping).andExpect(status().isForbidden());
    }

    private static String membre(String subject) {
        return signer(personne(subject, "MEMBRE"));
    }

    private static String administrateur(String subject) {
        return signer(personne(subject, "ADMINISTRATEUR"));
    }

    /** Worst case for a machine token: an active administrator's subject and every role. */
    private static String machineAvecTousLesRoles(String subject) {
        return signer(verificateur(subject).claim("realm_access",
                Map.of("roles", List.of("MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR"))));
    }

    private static MockHttpServletRequestBuilder modification(String cible) {
        return patch(cible).contentType(MediaType.APPLICATION_JSON).content("{}");
    }

    private static MockHttpServletRequestBuilder statut(String cible, String statut) {
        return patch(cible + "/statut").contentType(MediaType.APPLICATION_JSON)
                .content("{\"statut\":\"" + statut + "\"}");
    }

    private record Ligne(String nom, java.util.function.Supplier<MockHttpServletRequestBuilder> requete,
                         int... attendus) {
    }

    @Test
    void matrix() throws Exception {
        String cible = "/api/utilisateurs/" + PROPRIETAIRE;
        List<String> appelants = new ArrayList<>();
        appelants.add(null);                                  // anonymous
        appelants.add(membre(PROPRIETAIRE));                  // owner
        appelants.add(membre(AUTRE));                         // another person
        appelants.add(administrateur(ADMIN));                 // active administrator
        appelants.add(administrateur(ADMIN_JETON_SEUL));      // role in the token only
        appelants.add(membre(ADMIN_BASE_SEULE));              // role in user_db only
        appelants.add(administrateur(ADMIN_SUSPENDU));        // suspended administrator
        appelants.add(machineAvecTousLesRoles(ADMIN));        // driver verification

        //                                                                 anon own other admin jwt  db  susp machine
        List<Ligne> lignes = List.of(
                // every person here already has a profile: 409 means authorized and refused by the business rule
                new Ligne("register", () -> post("/api/utilisateurs"),      401, 409, 409, 409, 409, 409, 409, 403),
                new Ligne("read profile", () -> get(cible),                 401, 200, 403, 200, 403, 403, 403, 200),
                new Ligne("update profile", () -> modification(cible),      401, 200, 403, 403, 403, 403, 403, 403),
                new Ligne("read roles", () -> get(cible + "/roles"),        401, 200, 403, 200, 403, 403, 403, 403),
                new Ligne("assign role", () -> post(cible + "/roles").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"CONDUCTEUR\"}"),            401, 403, 403, 201, 403, 403, 403, 403),
                new Ligne("remove role", () -> delete(cible + "/roles/CONDUCTEUR"),
                                                                            401, 403, 403, 204, 403, 403, 403, 403),
                new Ligne("change status", () -> statut(cible, "SUSPENDU"), 401, 403, 403, 200, 403, 403, 403, 403),
                new Ligne("unlisted method", () -> put(cible),              401, 403, 403, 403, 403, 403, 403, 403),
                new Ligne("unlisted list", () -> get("/api/utilisateurs"),  401, 403, 403, 403, 403, 403, 403, 403),
                new Ligne("unlisted path", () -> get("/api/interne"),       401, 403, 403, 403, 403, 403, 403, 403),
                new Ligne("trailing slash", () -> get(cible + "/"),         401, 403, 403, 403, 403, 403, 403, 403));

        for (Ligne ligne : lignes) {
            List<Integer> obtenus = new ArrayList<>();
            for (String appelant : appelants) {
                var reponse = envoyer(ligne.requete().get(), appelant).andReturn().getResponse();
                obtenus.add(reponse.getStatus());
                // every refusal here is about identity, ownership or role, never about a scope
                if (reponse.getStatus() == 403) {
                    assertThat(reponse.getHeader("WWW-Authenticate")).as(ligne.nom()).isNull();
                }
                if (reponse.getStatus() >= 400) {
                    assertThat(reponse.getContentAsString()).doesNotContain("@campride.test");
                }
            }
            assertThat(obtenus).as(ligne.nom())
                    .containsExactlyElementsOf(java.util.Arrays.stream(ligne.attendus()).boxed().toList());
        }
    }

    @Test
    void anOwnershipRefusalIsAJsonBodyWithoutAScopeChallenge() throws Exception {
        String cible = "/api/utilisateurs/" + PROPRIETAIRE;
        envoyer(get(cible), membre(AUTRE))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Acces refuse"))
                .andExpect(jsonPath("$.path").value(cible))
                .andExpect(header().doesNotExist("WWW-Authenticate"));
    }

    /** Every profile's subject, telephone and status, and the number of role assignments. */
    private List<String> etatDeLaBase() {
        List<String> etat = new ArrayList<>(utilisateurs.findAll().stream()
                .map(u -> u.getKeycloakSubject() + " " + u.getTelephone() + " " + u.getStatut())
                .sorted().toList());
        etat.add("attributions " + attributions.count());
        return etat;
    }

    /** The callers the matrix above has no column for, on the three implemented endpoints. */
    @Test
    void suspendedOwnerWrongClientAndMissingScope() throws Exception {
        String suspendu = "00000000-0000-4000-8000-000000000010";
        creer(suspendu, StatutUtilisateur.SUSPENDU, CodeRole.MEMBRE);
        String cible = "/api/utilisateurs/" + PROPRIETAIRE;

        String proprietaireSuspendu = membre(suspendu);
        envoyer(get("/api/utilisateurs/" + suspendu), proprietaireSuspendu).andExpect(status().isOk());
        envoyer(modification("/api/utilisateurs/" + suspendu), proprietaireSuspendu)
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("WWW-Authenticate"));
        envoyer(post("/api/utilisateurs"), proprietaireSuspendu).andExpect(status().isConflict());

        // another client is refused for what it is, with or without the scope
        for (String scope : new String[] {SCOPE, null}) {
            String token = signer(revendications("other-service", PROPRIETAIRE).claim("scope", scope));
            for (var requete : List.of(get(cible), modification(cible), post("/api/utilisateurs"))) {
                envoyer(requete, token)
                        .andExpect(status().isForbidden())
                        .andExpect(header().doesNotExist("WWW-Authenticate"));
            }
        }

        // the right client without its scope: only the request the scope would open says so
        String sansScope = signer(verificateur(PROPRIETAIRE).claim("scope", "profile"));
        String defi = envoyer(get(cible), sansScope).andExpect(status().isForbidden())
                .andReturn().getResponse().getHeader("WWW-Authenticate");
        assertThat(defi).containsPattern(INSUFFICIENT_SCOPE);
        for (var requete : List.of(modification(cible), post("/api/utilisateurs"), get(cible + "/roles"))) {
            envoyer(requete, sansScope)
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("WWW-Authenticate"));
        }
    }

    @Test
    void noRefusedCallerChangesTheDatabaseOrLearnsTheProfile() throws Exception {
        utilisateurs.findByKeycloakSubject(UUID.fromString(PROPRIETAIRE)).orElseThrow().setTelephone("20111222");
        utilisateurs.flush();
        String cible = "/api/utilisateurs/" + PROPRIETAIRE;
        String corps = "{\"telephone\":\"99999999\"}";
        List<String> avant = etatDeLaBase();

        List<String> refuses = new ArrayList<>(List.of(membre(AUTRE), administrateur(ADMIN),
                administrateur(ADMIN_JETON_SEUL), membre(ADMIN_BASE_SEULE), administrateur(ADMIN_SUSPENDU),
                machineAvecTousLesRoles(PROPRIETAIRE), signer(verificateur(PROPRIETAIRE).claim("scope", null)),
                signer(revendications("other-web", PROPRIETAIRE)), "not-a-jwt"));
        refuses.add(null);
        for (String appelant : refuses) {
            var reponse = envoyer(patch(cible).contentType(MediaType.APPLICATION_JSON).content(corps), appelant)
                    .andReturn().getResponse();
            assertThat(reponse.getStatus()).isIn(401, 403);
            assertThat(reponse.getContentAsString()).doesNotContain("20111222", "@campride.test", "\"statut\"");
        }
        // registering again, as the owner, changes nothing either
        envoyer(post("/api/utilisateurs").contentType(MediaType.APPLICATION_JSON).content(corps),
                membre(PROPRIETAIRE)).andExpect(status().isConflict());

        assertThat(etatDeLaBase()).isEqualTo(avant);
    }

    @Test
    void aRefusalDoesNotRevealWhetherTheProfileExists() throws Exception {
        for (String cible : List.of(PROPRIETAIRE, UUID.randomUUID().toString(), "not-a-uuid")) {
            envoyer(get("/api/utilisateurs/" + cible), membre(AUTRE)).andExpect(status().isForbidden());
        }
    }

    @Test
    void ownershipComparesSubjectsNotTheirSpelling() throws Exception {
        envoyer(get("/api/utilisateurs/" + PROPRIETAIRE.toUpperCase()), membre(PROPRIETAIRE))
                .andExpect(status().isOk());
        envoyer(get("/api/utilisateurs/0-0-4000-8000-a"), membre(PROPRIETAIRE)).andExpect(status().isForbidden());
    }

    @Test
    void theInternalIdIsNotASubject() throws Exception {
        envoyer(get("/api/utilisateurs/" + admin.getId()), membre(ADMIN)).andExpect(status().isForbidden());
    }

    @Test
    void aSuspendedPersonReadsButCannotModify() throws Exception {
        String cible = "/api/utilisateurs/" + ADMIN_SUSPENDU;

        envoyer(get(cible), administrateur(ADMIN_SUSPENDU)).andExpect(status().isOk());
        envoyer(patch(cible), administrateur(ADMIN_SUSPENDU)).andExpect(status().isForbidden());
    }

    @Test
    void registrationNeedsNoProfileButModificationDoes() throws Exception {
        String nouveau = UUID.randomUUID().toString();

        String cible = "/api/utilisateurs/" + nouveau;

        // reading is authorized without a profile: there is just nothing to find
        envoyer(get(cible), signer(personne(nouveau)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        envoyer(modification(cible), signer(personne(nouveau))).andExpect(status().isForbidden());
        envoyer(post("/api/utilisateurs"), signer(personne(nouveau))).andExpect(status().isCreated());
        envoyer(get(cible), signer(personne(nouveau))).andExpect(status().isOk());
        envoyer(modification(cible), signer(personne(nouveau))).andExpect(status().isOk());
    }

    @Test
    void anAdministratorCannotChangeTheirOwnStatusHoweverTheSubjectIsWritten() throws Exception {
        String shortForm = "0-0-4000-8000-c"; // UUID.fromString would read it as ADMIN
        for (String soi : List.of(ADMIN, ADMIN.toUpperCase())) {
            envoyer(statut("/api/utilisateurs/" + soi, "SUSPENDU"), administrateur(ADMIN))
                    .andExpect(status().isForbidden());
        }
        // not their subject, nor anyone's: refused as malformed, so it can never be read as theirs
        for (String malformed : List.of(shortForm, "not-a-uuid")) {
            envoyer(statut("/api/utilisateurs/" + malformed, "SUSPENDU"), administrateur(ADMIN))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void losingTheRoleInUserDbTakesEffectWhileTheTokenStillCarriesIt() throws Exception {
        String token = administrateur(ADMIN);
        String cible = "/api/utilisateurs/" + PROPRIETAIRE;
        envoyer(statut(cible, "ACTIF"), token).andExpect(status().isOk());

        attributions.deleteById(new AttributionRoleId(admin.getId(), role(CodeRole.ADMINISTRATEUR).getId()));
        attributions.flush();

        envoyer(statut(cible, "ACTIF"), token).andExpect(status().isForbidden());
    }

    @Test
    void theVerifierIsServedForTheRequestedSubjectAndStaysItself() throws Exception {
        String compteDeService = UUID.randomUUID().toString();

        envoyer(get("/api/utilisateurs/" + PROPRIETAIRE), signer(verificateur(compteDeService)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keycloakSubject").value(PROPRIETAIRE))
                .andExpect(header().string(ObservationAppelant.APPELANT, compteDeService));
    }

    @Test
    void theVerifierNeverGainsRolesOrOwnership() throws Exception {
        String sienne = "/api/utilisateurs/" + PROPRIETAIRE; // the token's own subject is the requested one
        String token = machineAvecTousLesRoles(PROPRIETAIRE);

        var lecture = envoyer(get(sienne), token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andReturn();
        assertThat(autorites(lecture)).containsExactlyInAnyOrder("SCOPE_" + SCOPE, "CALLER_DRIVER_VERIFIER");
        envoyer(modification(sienne), token).andExpect(status().isForbidden());
        envoyer(get(sienne + "/roles"), token).andExpect(status().isForbidden());
    }

    @Test
    void theVerifierNeedsNoSubject() throws Exception {
        envoyer(get("/api/utilisateurs/" + PROPRIETAIRE), signer(verificateur(null))).andExpect(status().isOk());
    }

    @Test
    void theVerifierWithoutItsScopeIsToldThatTheScopeIsMissing() throws Exception {
        for (String scope : new String[] {null, "", "profile", SCOPE + ".extra"}) {
            envoyer(get("/api/utilisateurs/" + PROPRIETAIRE), signer(verificateur(AUTRE).claim("scope", scope)))
                    .andExpect(status().isForbidden())
                    .andExpect(header().string("WWW-Authenticate",
                            org.hamcrest.Matchers.containsString("error=\"insufficient_scope\"")));
        }
    }

    @Test
    void theScopeAloneIsNotEnough() throws Exception {
        for (String client : new String[] {"other-service", "Carpooling-User-Reader", null}) {
            envoyer(get("/api/utilisateurs/" + PROPRIETAIRE),
                    signer(revendications(client, AUTRE).claim("scope", SCOPE)))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("WWW-Authenticate"));
        }
    }

    @Test
    void aPersonHoldingTheScopeIsNotTheVerifier() throws Exception {
        String cible = "/api/utilisateurs/" + PROPRIETAIRE;

        envoyer(get(cible), signer(personne(AUTRE).claim("scope", SCOPE))).andExpect(status().isForbidden());
        // served as the person it is: the full profile, without the verifier's authority
        var lecture = envoyer(get(cible), signer(personne(PROPRIETAIRE).claim("scope", SCOPE)))
                .andExpect(jsonPath("$.email").value(PROPRIETAIRE + "@campride.test"))
                .andReturn();
        assertThat(autorites(lecture)).contains("CALLER_HUMAN").doesNotContain("CALLER_DRIVER_VERIFIER");
    }

    @Test
    void anUnknownClientGetsNothingEvenForItsOwnSubject() throws Exception {
        String token = signer(revendications("other-web", ADMIN)
                .claim("realm_access", Map.of("roles", List.of("ADMINISTRATEUR"))));

        envoyer(get("/api/utilisateurs/" + ADMIN), token).andExpect(status().isForbidden());
        envoyer(post("/api/utilisateurs"), token).andExpect(status().isForbidden());
        envoyer(patch("/api/utilisateurs/" + PROPRIETAIRE + "/statut"), token).andExpect(status().isForbidden());
    }
}
