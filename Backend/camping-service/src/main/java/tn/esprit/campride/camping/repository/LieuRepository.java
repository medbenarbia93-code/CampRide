package tn.esprit.campride.camping.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import tn.esprit.campride.camping.entity.LieuCamping;

import java.util.UUID;

public interface LieuRepository extends JpaRepository<LieuCamping, UUID> {
}
