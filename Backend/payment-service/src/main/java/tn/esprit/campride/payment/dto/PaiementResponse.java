package tn.esprit.campride.payment.dto;

import tn.esprit.campride.payment.entity.MethodePaiement;
import tn.esprit.campride.payment.entity.Paiement;
import tn.esprit.campride.payment.entity.StatutPaiement;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

public class PaiementResponse {

    private String id;
    private String reservationId;
    private String utilisateurId;
    private BigDecimal montant;
    private String devise;
    private MethodePaiement methode;
    private String referenceTransaction;
    private String idempotencyKey;
    private StatutPaiement statut;
    private LocalDateTime createdAt;
    private List<RemboursementResponse> remboursements;

    public PaiementResponse() {
    }

    public static PaiementResponse fromEntity(Paiement p) {
        if (p == null) return null;
        PaiementResponse resp = new PaiementResponse();
        resp.setId(p.getId());
        resp.setReservationId(p.getReservationId());
        resp.setUtilisateurId(p.getUtilisateurId());
        resp.setMontant(p.getMontant());
        resp.setDevise(p.getDevise());
        resp.setMethode(p.getMethode());
        resp.setReferenceTransaction(p.getReferenceTransaction());
        resp.setIdempotencyKey(p.getIdempotencyKey());
        resp.setStatut(p.getStatut());
        resp.setCreatedAt(p.getCreatedAt());
        if (p.getRemboursements() != null) {
            resp.setRemboursements(
                    p.getRemboursements().stream()
                            .map(RemboursementResponse::fromEntity)
                            .collect(Collectors.toList())
            );
        }
        return resp;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getReservationId() {
        return reservationId;
    }

    public void setReservationId(String reservationId) {
        this.reservationId = reservationId;
    }

    public String getUtilisateurId() {
        return utilisateurId;
    }

    public void setUtilisateurId(String utilisateurId) {
        this.utilisateurId = utilisateurId;
    }

    public BigDecimal getMontant() {
        return montant;
    }

    public void setMontant(BigDecimal montant) {
        this.montant = montant;
    }

    public String getDevise() {
        return devise;
    }

    public void setDevise(String devise) {
        this.devise = devise;
    }

    public MethodePaiement getMethode() {
        return methode;
    }

    public void setMethode(MethodePaiement methode) {
        this.methode = methode;
    }

    public String getReferenceTransaction() {
        return referenceTransaction;
    }

    public void setReferenceTransaction(String referenceTransaction) {
        this.referenceTransaction = referenceTransaction;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public StatutPaiement getStatut() {
        return statut;
    }

    public void setStatut(StatutPaiement statut) {
        this.statut = statut;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public List<RemboursementResponse> getRemboursements() {
        return remboursements;
    }

    public void setRemboursements(List<RemboursementResponse> remboursements) {
        this.remboursements = remboursements;
    }
}

