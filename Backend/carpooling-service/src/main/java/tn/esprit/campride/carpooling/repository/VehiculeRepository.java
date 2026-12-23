package tn.esprit.campride.carpooling.repository;

import tn.esprit.campride.carpooling.entity.Vehicule;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VehiculeRepository extends JpaRepository<Vehicule, UUID> {

    List<Vehicule> findByProprietaireId(UUID proprietaireId);
}
