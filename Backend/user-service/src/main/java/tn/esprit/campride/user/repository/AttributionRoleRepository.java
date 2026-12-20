package tn.esprit.campride.user.repository;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.AttributionRoleId;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;

public interface AttributionRoleRepository extends JpaRepository<AttributionRole, AttributionRoleId> {

    /** The assignments of one user (internal id), with each role loaded. */
    @EntityGraph(attributePaths = "role")
    List<AttributionRole> findByIdUtilisateurId(UUID utilisateurId);

    boolean existsByRoleCode(CodeRole code);

    boolean existsByRoleCodeAndUtilisateurStatutAndUtilisateurIdNot(
            CodeRole code, StatutUtilisateur statut, UUID utilisateurId);

    boolean existsByUtilisateurKeycloakSubjectAndUtilisateurStatutAndRoleCode(
            UUID keycloakSubject, StatutUtilisateur statut, CodeRole code);
}
