package tn.esprit.campride.user.repository;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.StatutUtilisateur;

public interface UtilisateurRepository extends JpaRepository<Utilisateur, UUID> {

    Optional<Utilisateur> findByKeycloakSubject(UUID keycloakSubject);

    /** Locks the row until the end of the transaction: its status cannot change under a write. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Utilisateur> findWithLockByKeycloakSubject(UUID keycloakSubject);

    boolean existsByKeycloakSubject(UUID keycloakSubject);

    boolean existsByKeycloakSubjectAndStatut(UUID keycloakSubject, StatutUtilisateur statut);

    boolean existsByEmail(String email);
}
