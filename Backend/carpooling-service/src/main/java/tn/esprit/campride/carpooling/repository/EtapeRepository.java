package tn.esprit.campride.carpooling.repository;

import tn.esprit.campride.carpooling.entity.Etape;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EtapeRepository extends JpaRepository<Etape, UUID> {

    List<Etape> findByTrajetIdOrderByOrdreAsc(UUID trajetId);
}
