package tn.esprit.campride.user.repository;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.StatutUtilisateur;

public interface UtilisateurRepository extends JpaRepository<Utilisateur, UUID> {

    Optional<Utilisateur> findByKeycloakSubject(UUID keycloakSubject);

    boolean existsByKeycloakSubject(UUID keycloakSubject);

    boolean existsByKeycloakSubjectAndStatut(UUID keycloakSubject, StatutUtilisateur statut);

    boolean existsByEmail(String email);
}
