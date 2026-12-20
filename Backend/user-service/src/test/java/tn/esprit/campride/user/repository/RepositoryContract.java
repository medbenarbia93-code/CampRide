package tn.esprit.campride.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.AttributionRoleId;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;

/**
 * Persistence behaviour that must hold on both H2 (default suite) and MySQL (mysql-it). {@code @Transactional} is
 * needed here: the one of {@code @DataJpaTest} on a subclass does not apply to inherited test methods.
 */
@Transactional
public abstract class RepositoryContract {

    @Autowired
    protected UtilisateurRepository utilisateurs;
    @Autowired
    protected RoleRepository roles;
    @Autowired
    protected AttributionRoleRepository attributions;
    @Autowired
    protected TestEntityManager em;

    protected static Utilisateur nouvelUtilisateur() {
        UUID subject = UUID.randomUUID();
        return new Utilisateur(subject, "Test", "Utilisateur", subject + "@campride.test");
    }

    /** Seeded by Flyway on MySQL; created on demand in the Hibernate-generated H2 schema. */
    protected Role role(CodeRole code) {
        return roles.findByCode(code).orElseGet(() -> roles.saveAndFlush(new Role(code, code.name())));
    }

    private void reload() {
        em.flush();
        em.clear();
    }

    @Test
    void savesAUserWithDefaultsAndAnInternalIdDistinctFromTheSubject() {
        Utilisateur saved = utilisateurs.saveAndFlush(nouvelUtilisateur());
        reload();

        Utilisateur found = utilisateurs.findById(saved.getId()).orElseThrow();
        assertThat(found.getId()).isNotNull().isNotEqualTo(found.getKeycloakSubject());
        assertThat(found.getStatut()).isEqualTo(StatutUtilisateur.ACTIF);
        assertThat(found.getCreatedAt()).isNotNull();
        assertThat(found.getTelephone()).isNull();
    }

    @Test
    void findsByKeycloakSubjectAndEmail() {
        Utilisateur saved = utilisateurs.saveAndFlush(nouvelUtilisateur());
        reload();

        assertThat(utilisateurs.findByKeycloakSubject(saved.getKeycloakSubject())).map(Utilisateur::getId)
                .contains(saved.getId());
        assertThat(utilisateurs.findByKeycloakSubject(saved.getId())).isEmpty();
        assertThat(utilisateurs.existsByKeycloakSubject(saved.getKeycloakSubject())).isTrue();
        assertThat(utilisateurs.existsByEmail(saved.getEmail())).isTrue();
        assertThat(utilisateurs.existsByEmail("absent@campride.test")).isFalse();
    }

    @Test
    void updatesProfileFieldsAndStatus() {
        Utilisateur saved = utilisateurs.saveAndFlush(nouvelUtilisateur());
        saved.setTelephone("+216 20 000 000");
        saved.setStatut(StatutUtilisateur.SUSPENDU);
        reload();

        Utilisateur found = utilisateurs.findById(saved.getId()).orElseThrow();
        assertThat(found.getTelephone()).isEqualTo("+216 20 000 000");
        assertThat(found.getStatut()).isEqualTo(StatutUtilisateur.SUSPENDU);
    }

    @Test
    void rejectsADuplicateSubject() {
        Utilisateur first = utilisateurs.saveAndFlush(nouvelUtilisateur());

        assertThatThrownBy(() -> utilisateurs.saveAndFlush(
                new Utilisateur(first.getKeycloakSubject(), "A", "B", "other@campride.test")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsADuplicateEmail() {
        Utilisateur first = utilisateurs.saveAndFlush(nouvelUtilisateur());

        assertThatThrownBy(() -> utilisateurs.saveAndFlush(
                new Utilisateur(UUID.randomUUID(), "A", "B", first.getEmail())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsAMissingRequiredField() {
        assertThatThrownBy(() -> utilisateurs.saveAndFlush(
                new Utilisateur(UUID.randomUUID(), null, "B", "c@campride.test")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsADuplicateRoleCode() {
        role(CodeRole.MEMBRE);

        assertThatThrownBy(() -> roles.saveAndFlush(new Role(CodeRole.MEMBRE, "Autre")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void assignsSeveralRolesAndReadsThemWithoutLoadingTheUser() {
        Utilisateur user = utilisateurs.saveAndFlush(nouvelUtilisateur());
        attributions.saveAndFlush(new AttributionRole(user, role(CodeRole.MEMBRE)));
        attributions.saveAndFlush(new AttributionRole(user, role(CodeRole.CONDUCTEUR)));
        reload();

        var found = attributions.findByIdUtilisateurId(user.getId());

        assertThat(found).extracting(a -> a.getRole().getCode())
                .containsExactlyInAnyOrder(CodeRole.MEMBRE, CodeRole.CONDUCTEUR);
        assertThat(found).allSatisfy(a -> {
            assertThat(a.getDateAttribution()).isNotNull();
            assertThat(a.isNew()).isFalse();
            assertThat(Hibernate.isInitialized(a.getRole())).isTrue();
            assertThat(Hibernate.isInitialized(a.getUtilisateur())).isFalse();
        });
    }

    @Test
    void rejectsADuplicateAssignmentInsteadOfMergingIt() {
        Utilisateur user = utilisateurs.saveAndFlush(nouvelUtilisateur());
        Role membre = role(CodeRole.MEMBRE);
        attributions.saveAndFlush(new AttributionRole(user, membre));
        reload();

        Utilisateur sameUser = utilisateurs.findById(user.getId()).orElseThrow();
        Role sameRole = roles.findById(membre.getId()).orElseThrow();
        assertThatThrownBy(() -> attributions.saveAndFlush(new AttributionRole(sameUser, sameRole)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void removingAnAssignmentKeepsTheUserAndTheRole() {
        Utilisateur user = utilisateurs.saveAndFlush(nouvelUtilisateur());
        Role membre = role(CodeRole.MEMBRE);
        attributions.saveAndFlush(new AttributionRole(user, membre));
        reload();

        attributions.deleteById(new AttributionRoleId(user.getId(), membre.getId()));
        reload();

        assertThat(attributions.findByIdUtilisateurId(user.getId())).isEmpty();
        assertThat(utilisateurs.findById(user.getId())).isPresent();
        assertThat(roles.findById(membre.getId())).isPresent();
    }
}
