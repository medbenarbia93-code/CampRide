package tn.esprit.campride.equipment.messaging;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface EvenementTraiteRepository extends JpaRepository<EvenementTraite, UUID> {
}
