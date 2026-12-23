package tn.esprit.campride.equipment.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tn.esprit.campride.equipment.entity.BesoinMateriel;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BesoinRepository extends JpaRepository<BesoinMateriel, UUID> {

    List<BesoinMateriel> findBySortieIdOrderByNom(UUID sortieId);

    /** Row lock serialising the changes to one need's coverage. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BesoinMateriel b where b.id = :id")
    Optional<BesoinMateriel> verrouiller(@Param("id") UUID id);
}
