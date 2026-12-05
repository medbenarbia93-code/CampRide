package tn.esprit.campride.payment.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import tn.esprit.campride.payment.entity.Paiement;
import tn.esprit.campride.payment.entity.StatutPaiement;

import java.util.List;
import java.util.Optional;

@Repository
public interface PaiementRepository extends JpaRepository<Paiement, String> {

    Optional<Paiement> findByIdempotencyKey(String idempotencyKey);

    Optional<Paiement> findByReferenceTransaction(String referenceTransaction);

    List<Paiement> findByReservationId(String reservationId);

    List<Paiement> findByUtilisateurId(String utilisateurId);

    List<Paiement> findByStatut(StatutPaiement statut);
}

