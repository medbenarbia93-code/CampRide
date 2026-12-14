package tn.esprit.campride.communication.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import tn.esprit.campride.communication.domain.ProcessedEvent;

import java.util.UUID;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, UUID> {
}
