package tn.esprit.campride.carpooling.repository;

import tn.esprit.campride.carpooling.entity.Trajet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface TrajetRepository extends JpaRepository<Trajet, UUID>, JpaSpecificationExecutor<Trajet> {

    @Override
    @EntityGraph(attributePaths = "vehicule")
    List<Trajet> findAll(Specification<Trajet> spec, Sort sort);

    @EntityGraph(attributePaths = "vehicule")
    Optional<Trajet> findWithVehiculeById(UUID id);
}
