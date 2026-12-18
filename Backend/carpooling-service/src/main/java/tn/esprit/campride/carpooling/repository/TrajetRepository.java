package tn.esprit.campride.carpooling.repository;

import tn.esprit.campride.carpooling.entity.Trajet;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TrajetRepository extends JpaRepository<Trajet, UUID>, JpaSpecificationExecutor<Trajet> {

    @Override
    @EntityGraph(attributePaths = "vehicule")
    List<Trajet> findAll(Specification<Trajet> spec, Sort sort);

    @EntityGraph(attributePaths = "vehicule")
    Optional<Trajet> findWithVehiculeById(UUID id);

    /**
     * Row lock serializing holds, updates and cancellations of one trip. The wait is bounded by the connection's
     * innodb_lock_wait_timeout (application.yml, CARPOOLING_LOCK_WAIT_SECONDS): MySQL ignores a per-query hint.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Trajet t where t.id = :id")
    Optional<Trajet> findByIdForUpdate(@Param("id") UUID id);
}
