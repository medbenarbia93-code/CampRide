package tn.esprit.campride.payment.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tn.esprit.campride.payment.dto.*;
import tn.esprit.campride.payment.service.PaiementService;

import java.util.List;

@RestController
@RequestMapping("/api/paiements")
public class PaiementController {

    private final PaiementService paiementService;

    public PaiementController(PaiementService paiementService) {
        this.paiementService = paiementService;
    }

    @PostMapping
    public ResponseEntity<PaiementResponse> initierPaiement(@Valid @RequestBody PaiementRequest request) {
        PaiementResponse response = paiementService.traiterPaiement(request);
        return new ResponseEntity<>(response, HttpStatus.CREATED);
    }

    @GetMapping
    public ResponseEntity<List<PaiementResponse>> getAllPaiements() {
        return ResponseEntity.ok(paiementService.getAllPaiements());
    }

    @GetMapping("/{id}")
    public ResponseEntity<PaiementResponse> getPaiementById(@PathVariable String id) {
        return paiementService.getPaiementById(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/reservation/{reservationId}")
    public ResponseEntity<List<PaiementResponse>> getPaiementsByReservation(@PathVariable String reservationId) {
        return ResponseEntity.ok(paiementService.getPaiementsByReservation(reservationId));
    }

    @GetMapping("/utilisateur/{utilisateurId}")
    public ResponseEntity<List<PaiementResponse>> getPaiementsByUtilisateur(@PathVariable String utilisateurId) {
        return ResponseEntity.ok(paiementService.getPaiementsByUtilisateur(utilisateurId));
    }

    @PutMapping("/{id}")
    public ResponseEntity<PaiementResponse> updatePaiement(
            @PathVariable String id,
            @Valid @RequestBody PaiementUpdateRequest request) {
        return ResponseEntity.ok(paiementService.updatePaiement(id, request));
    }

    @PatchMapping("/{id}/statut")
    public ResponseEntity<PaiementResponse> updateStatut(
            @PathVariable String id,
            @Valid @RequestBody StatutUpdateRequest request) {
        return ResponseEntity.ok(paiementService.updateStatut(id, request.getStatut()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deletePaiement(@PathVariable String id) {
        paiementService.deletePaiement(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/remboursements")
    public ResponseEntity<RemboursementResponse> creerRemboursement(
            @PathVariable String id,
            @Valid @RequestBody RemboursementRequest request) {
        RemboursementResponse response = paiementService.creerRemboursement(id, request);
        return new ResponseEntity<>(response, HttpStatus.CREATED);
    }

    @GetMapping("/{id}/remboursements")
    public ResponseEntity<List<RemboursementResponse>> getRemboursementsByPaiement(@PathVariable String id) {
        return ResponseEntity.ok(paiementService.getRemboursementsByPaiement(id));
    }

    @GetMapping("/{id}/remboursements/{remboursementId}")
    public ResponseEntity<RemboursementResponse> getRemboursementById(
            @PathVariable String id,
            @PathVariable String remboursementId) {
        return ResponseEntity.ok(paiementService.getRemboursementById(id, remboursementId));
    }

    @DeleteMapping("/{id}/remboursements/{remboursementId}")
    public ResponseEntity<Void> deleteRemboursement(
            @PathVariable String id,
            @PathVariable String remboursementId) {
        paiementService.deleteRemboursement(id, remboursementId);
        return ResponseEntity.noContent().build();
    }

    /**
     * Endpoint de vérification de connectivité et communication avec la base de données payment_db.
     */
    @GetMapping("/health/db")
    public ResponseEntity<DatabaseStatusResponse> checkDatabaseHealth() {
        DatabaseStatusResponse status = paiementService.checkDatabaseConnection();
        if (status.isConnected()) {
            return ResponseEntity.ok(status);
        } else {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(status);
        }
    }
}

