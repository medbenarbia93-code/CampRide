package tn.esprit.campride.carpooling.repository;

import tn.esprit.campride.carpooling.entity.EvenementTraite;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EvenementTraiteRepository extends JpaRepository<EvenementTraite, UUID> {

    boolean existsByEventId(UUID eventId);
}
