package tn.esprit.campride.payment.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tn.esprit.campride.payment.dto.*;
import tn.esprit.campride.payment.service.PaiementService;

import java.util.List;

@RestController

public class PaiementController {

    private final PaiementService paiementService;

    public PaiementController(PaiementService paiementService) {
        this.paiementService = paiementService;
    }

    private boolean allowed(String owner) {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth.getName().equals(owner) || auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMINISTRATEUR".equals(a.getAuthority()));
    }

    @GetMapping("/api/reservations/{reservationId}/paiement")
    public ResponseEntity<PaiementResponse> reservation(@PathVariable String reservationId) {
        var payments = paiementService.getPaiementsByReservation(reservationId).stream()
                .filter(p -> allowed(p.getUtilisateurId())).toList();
        if (payments.size() > 1) return ResponseEntity.status(HttpStatus.CONFLICT).build();
        return ResponseEntity.of(payments.stream().findFirst());
    }

    @PostMapping("/api/paiements")
    public ResponseEntity<PaiementResponse> initierPaiement(@Valid @RequestBody PaiementRequest request) {
        PaiementResponse response = paiementService.traiterPaiement(request);
        return new ResponseEntity<>(response, HttpStatus.CREATED);
    }

    @GetMapping("/api/paiements")
    public ResponseEntity<List<PaiementResponse>> getAllPaiements() {
        return ResponseEntity.ok(paiementService.getAllPaiements());
    }

    @GetMapping("/api/paiements/{id}")
    public ResponseEntity<PaiementResponse> getPaiementById(@PathVariable String id) {
        return paiementService.getPaiementById(id)
                .filter(p -> allowed(p.getUtilisateurId()))
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/api/paiements/reservation/{reservationId}")
    public ResponseEntity<List<PaiementResponse>> getPaiementsByReservation(@PathVariable String reservationId) {
        return ResponseEntity.ok(paiementService.getPaiementsByReservation(reservationId).stream()
                .filter(p -> allowed(p.getUtilisateurId())).toList());
    }

    @GetMapping("/api/paiements/utilisateur/{utilisateurId}")
    public ResponseEntity<List<PaiementResponse>> getPaiementsByUtilisateur(@PathVariable String utilisateurId) {
        if (!allowed(utilisateurId)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(paiementService.getPaiementsByUtilisateur(utilisateurId));
    }

    @PutMapping("/api/paiements/{id}")
    public ResponseEntity<PaiementResponse> updatePaiement(
            @PathVariable String id,
            @Valid @RequestBody PaiementUpdateRequest request) {
        return ResponseEntity.ok(paiementService.updatePaiement(id, request));
    }

    @PatchMapping("/api/paiements/{id}/statut")
    public ResponseEntity<PaiementResponse> updateStatut(
            @PathVariable String id,
            @Valid @RequestBody StatutUpdateRequest request) {
        return ResponseEntity.ok(paiementService.updateStatut(id, request.getStatut()));
    }

    @DeleteMapping("/api/paiements/{id}")
    public ResponseEntity<Void> deletePaiement(@PathVariable String id) {
        paiementService.deletePaiement(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/paiements/{id}/remboursements")
    public ResponseEntity<RemboursementResponse> creerRemboursement(
            @PathVariable String id,
            @Valid @RequestBody RemboursementRequest request) {
        RemboursementResponse response = paiementService.creerRemboursement(id, request);
        return new ResponseEntity<>(response, HttpStatus.CREATED);
    }

    @GetMapping("/api/paiements/{id}/remboursements")
    public ResponseEntity<List<RemboursementResponse>> getRemboursementsByPaiement(@PathVariable String id) {
        if (!getPaiementById(id).getStatusCode().is2xxSuccessful()) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(paiementService.getRemboursementsByPaiement(id));
    }

    @GetMapping("/api/paiements/{id}/remboursements/{remboursementId}")
    public ResponseEntity<RemboursementResponse> getRemboursementById(
            @PathVariable String id,
            @PathVariable String remboursementId) {
        if (!getPaiementById(id).getStatusCode().is2xxSuccessful()) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(paiementService.getRemboursementById(id, remboursementId));
    }

    @DeleteMapping("/api/paiements/{id}/remboursements/{remboursementId}")
    public ResponseEntity<Void> deleteRemboursement(
            @PathVariable String id,
            @PathVariable String remboursementId) {
        paiementService.deleteRemboursement(id, remboursementId);
        return ResponseEntity.noContent().build();
    }

    /**
     * Endpoint de vérification de connectivité et communication avec la base de données payment_db.
     */
    @GetMapping("/api/paiements/health/db")
    public ResponseEntity<DatabaseStatusResponse> checkDatabaseHealth() {
        DatabaseStatusResponse status = paiementService.checkDatabaseConnection();
        if (status.isConnected()) {
            return ResponseEntity.ok(status);
        } else {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(status);
        }
    }
}

