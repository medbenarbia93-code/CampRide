package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.repository.RepositoryContract;

/** The repository contract on the schema that Flyway creates, validated by Hibernate. */
@DataJpaTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class MySqlRepositoryIT extends RepositoryContract {

    private static final String DATABASE = MySqlSupport.emptyDatabase();

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MySqlSupport.url(DATABASE));
        registry.add("spring.datasource.username", MySqlSupport.MYSQL::getUsername);
        registry.add("spring.datasource.password", MySqlSupport.MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    }

    @Test
    void emailUniquenessIgnoresCase() {
        Utilisateur first = utilisateurs.saveAndFlush(nouvelUtilisateur());

        assertThatThrownBy(() -> utilisateurs.saveAndFlush(
                new Utilisateur(UUID.randomUUID(), "A", "B", first.getEmail().toUpperCase())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void uuidsAreStoredAsCanonicalText() {
        Utilisateur user = utilisateurs.saveAndFlush(nouvelUtilisateur());

        Object[] row = (Object[]) em.getEntityManager()
                .createNativeQuery("select id, keycloak_subject from utilisateur").getSingleResult();

        assertThat(row).containsExactly(user.getId().toString(), user.getKeycloakSubject().toString());
    }

    @Test
    void databaseRemovesTheAssignmentsOfADeletedUser() {
        Utilisateur user = utilisateurs.saveAndFlush(nouvelUtilisateur());
        attributions.saveAndFlush(new AttributionRole(user, role(CodeRole.MEMBRE)));
        em.clear();

        utilisateurs.deleteById(user.getId());
        utilisateurs.flush();
        em.clear();

        assertThat(attributions.count()).isZero();
        assertThat(roles.count()).isEqualTo(4);
    }
}
