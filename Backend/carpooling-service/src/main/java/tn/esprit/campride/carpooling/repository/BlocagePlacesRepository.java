package tn.esprit.campride.carpooling.repository;

import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BlocagePlacesRepository extends JpaRepository<BlocagePlaces, UUID> {

    Optional<BlocagePlaces> findByReservationId(UUID reservationId);
}
