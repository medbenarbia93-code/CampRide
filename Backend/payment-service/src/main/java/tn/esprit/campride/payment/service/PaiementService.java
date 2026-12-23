package tn.esprit.campride.payment.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.payment.dto.*;
import tn.esprit.campride.payment.entity.*;
import tn.esprit.campride.payment.exception.ResourceNotFoundException;
import tn.esprit.campride.payment.repository.PaiementRepository;
import tn.esprit.campride.payment.repository.RemboursementRepository;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class PaiementService {

    private static final Logger log = LoggerFactory.getLogger(PaiementService.class);

    private final PaiementRepository paiementRepository;
    private final RemboursementRepository remboursementRepository;
    private final DataSource dataSource;

    public PaiementService(PaiementRepository paiementRepository,
                           RemboursementRepository remboursementRepository,
                           DataSource dataSource) {
        this.paiementRepository = paiementRepository;
        this.remboursementRepository = remboursementRepository;
        this.dataSource = dataSource;
    }

    @Transactional
    public PaiementResponse traiterPaiement(PaiementRequest request) {
        // Idempotency check: if request was already processed, return existing record
        Optional<Paiement> existing = paiementRepository.findByIdempotencyKey(request.getIdempotencyKey());
        if (existing.isPresent()) {
            log.info("Paiement déjà existant avec idempotencyKey={}", request.getIdempotencyKey());
            return PaiementResponse.fromEntity(existing.get());
        }

        Paiement paiement = new Paiement();
        paiement.setId(UUID.randomUUID().toString());
        paiement.setReservationId(request.getReservationId());
        paiement.setUtilisateurId(request.getUtilisateurId());
        paiement.setMontant(request.getMontant());
        paiement.setDevise((request.getDevise() != null && !request.getDevise().isBlank()) ? request.getDevise() : "TND");
        paiement.setMethode(request.getMethode() != null ? request.getMethode() : MethodePaiement.CARTE_SIMULEE);
        paiement.setIdempotencyKey(request.getIdempotencyKey());
        paiement.setReferenceTransaction("TXN-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        paiement.setCreatedAt(LocalDateTime.now());
        paiement.setStatut(StatutPaiement.REUSSI); // Simulation nominale réussie

        Paiement saved = paiementRepository.save(paiement);
        log.info("Paiement enregistré avec succès : id={}, ref={}, montant={}",
                saved.getId(), saved.getReferenceTransaction(), saved.getMontant());

        return PaiementResponse.fromEntity(saved);
    }

    @Transactional(readOnly = true)
    public List<PaiementResponse> getAllPaiements() {
        return paiementRepository.findAll().stream()
                .map(PaiementResponse::fromEntity)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public Optional<PaiementResponse> getPaiementById(String id) {
        return paiementRepository.findById(id).map(PaiementResponse::fromEntity);
    }

    @Transactional(readOnly = true)
    public List<PaiementResponse> getPaiementsByReservation(String reservationId) {
        return paiementRepository.findByReservationId(reservationId).stream()
                .map(PaiementResponse::fromEntity)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<PaiementResponse> getPaiementsByUtilisateur(String utilisateurId) {
        return paiementRepository.findByUtilisateurId(utilisateurId).stream()
                .map(PaiementResponse::fromEntity)
                .collect(Collectors.toList());
    }

    @Transactional
    public PaiementResponse updatePaiement(String id, PaiementUpdateRequest request) {
        Paiement paiement = paiementRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Paiement non trouvé avec id: " + id));

        if (request.getMontant() != null) {
            paiement.setMontant(request.getMontant());
        }
        if (request.getDevise() != null && !request.getDevise().isBlank()) {
            paiement.setDevise(request.getDevise());
        }
        if (request.getMethode() != null) {
            paiement.setMethode(request.getMethode());
        }
        if (request.getStatut() != null) {
            paiement.setStatut(request.getStatut());
        }

        Paiement saved = paiementRepository.save(paiement);
        log.info("Paiement mis à jour : id={}, statut={}", saved.getId(), saved.getStatut());
        return PaiementResponse.fromEntity(saved);
    }

    @Transactional
    public PaiementResponse updateStatut(String id, StatutPaiement statut) {
        Paiement paiement = paiementRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Paiement non trouvé avec id: " + id));
        paiement.setStatut(statut);
        Paiement saved = paiementRepository.save(paiement);
        log.info("Statut du paiement mis à jour : id={}, statut={}", saved.getId(), saved.getStatut());
        return PaiementResponse.fromEntity(saved);
    }

    @Transactional
    public void deletePaiement(String id) {
        if (!paiementRepository.existsById(id)) {
            throw new ResourceNotFoundException("Paiement non trouvé avec id: " + id);
        }
        paiementRepository.deleteById(id);
        log.info("Paiement supprimé : id={}", id);
    }

    @Transactional(readOnly = true)
    public List<RemboursementResponse> getRemboursementsByPaiement(String paiementId) {
        if (!paiementRepository.existsById(paiementId)) {
            throw new ResourceNotFoundException("Paiement non trouvé avec id: " + paiementId);
        }
        return remboursementRepository.findByPaiementId(paiementId).stream()
                .map(RemboursementResponse::fromEntity)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public RemboursementResponse getRemboursementById(String paiementId, String remboursementId) {
        Remboursement remboursement = remboursementRepository.findById(remboursementId)
                .filter(r -> r.getPaiement() != null && paiementId.equals(r.getPaiement().getId()))
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Remboursement non trouvé avec id: " + remboursementId + " pour le paiement: " + paiementId));
        return RemboursementResponse.fromEntity(remboursement);
    }

    @Transactional
    public void deleteRemboursement(String paiementId, String remboursementId) {
        Paiement paiement = paiementRepository.findById(paiementId)
                .orElseThrow(() -> new ResourceNotFoundException("Paiement non trouvé avec id: " + paiementId));

        Remboursement target = paiement.getRemboursements().stream()
                .filter(r -> remboursementId.equals(r.getId()))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Remboursement non trouvé avec id: " + remboursementId + " pour le paiement: " + paiementId));

        paiement.getRemboursements().remove(target);
        remboursementRepository.delete(target);

        BigDecimal totalRembourse = paiement.getRemboursements().stream()
                .filter(r -> r.getStatut() != StatutRemboursement.REFUSE)
                .map(Remboursement::getMontant)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        if (totalRembourse.compareTo(BigDecimal.ZERO) == 0) {
            paiement.setStatut(StatutPaiement.REUSSI);
        } else if (totalRembourse.compareTo(paiement.getMontant()) < 0) {
            paiement.setStatut(StatutPaiement.PARTIELLEMENT_REMBOURSE);
        } else {
            paiement.setStatut(StatutPaiement.REMBOURSE);
        }
        paiementRepository.save(paiement);
        log.info("Remboursement supprimé : id={}, paiementId={}", remboursementId, paiementId);
    }

    @Transactional
    public RemboursementResponse creerRemboursement(String paiementId, RemboursementRequest request) {
        Paiement paiement = paiementRepository.lockById(paiementId)
                .orElseThrow(() -> new ResourceNotFoundException("Paiement non trouvé avec id: " + paiementId));

        if (paiement.getStatut() != StatutPaiement.REUSSI &&
            paiement.getStatut() != StatutPaiement.PARTIELLEMENT_REMBOURSE) {
            throw new IllegalStateException("Seul un paiement REUSSI ou PARTIELLEMENT_REMBOURSE peut être remboursé");
        }

        // Calculate total already refunded
        BigDecimal totalRembourse = paiement.getRemboursements().stream()
                .filter(r -> r.getStatut() != StatutRemboursement.REFUSE)
                .map(Remboursement::getMontant)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal nouveauTotal = totalRembourse.add(request.getMontant());
        if (nouveauTotal.compareTo(paiement.getMontant()) > 0) {
            throw new IllegalArgumentException("Le montant du remboursement dépasse le montant total payé");
        }

        Remboursement remboursement = new Remboursement();
        remboursement.setId(UUID.randomUUID().toString());
        remboursement.setPaiement(paiement);
        remboursement.setMontant(request.getMontant());
        remboursement.setMotif(request.getMotif());
        remboursement.setStatut(StatutRemboursement.TERMINE);

        paiement.getRemboursements().add(remboursement);

        if (nouveauTotal.compareTo(paiement.getMontant()) >= 0) {
            paiement.setStatut(StatutPaiement.REMBOURSE);
        } else {
            paiement.setStatut(StatutPaiement.PARTIELLEMENT_REMBOURSE);
        }

        Remboursement saved = remboursementRepository.save(remboursement);
        paiementRepository.save(paiement);

        log.info("Remboursement effectué : id={}, montant={}, paiementId={}",
                saved.getId(), saved.getMontant(), paiement.getId());

        return RemboursementResponse.fromEntity(saved);
    }

    public DatabaseStatusResponse checkDatabaseConnection() {
        DatabaseStatusResponse status = new DatabaseStatusResponse();
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            status.setConnected(true);
            status.setDatabaseName(connection.getCatalog());
            status.setDatabaseProductName(metaData.getDatabaseProductName());
            status.setDatabaseProductVersion(metaData.getDatabaseProductVersion());
            status.setJdbcUrl(metaData.getURL());
            status.setPaiementCount(paiementRepository.count());
            status.setRemboursementCount(remboursementRepository.count());
            status.setMessage("Connexion à payment_db établie avec succès. Communication bidirectionnelle opérationnelle.");
        } catch (Exception e) {
            status.setConnected(false);
            status.setMessage("Échec de connexion à la base de données : " + e.getMessage());
            log.error("Erreur de connexion à la base de données", e);
        }
        return status;
    }
}

