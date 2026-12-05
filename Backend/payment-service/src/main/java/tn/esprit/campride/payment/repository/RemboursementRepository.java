package tn.esprit.campride.payment.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import tn.esprit.campride.payment.entity.Remboursement;

import java.util.List;

@Repository
public interface RemboursementRepository extends JpaRepository<Remboursement, String> {

    List<Remboursement> findByPaiementId(String paiementId);
}

