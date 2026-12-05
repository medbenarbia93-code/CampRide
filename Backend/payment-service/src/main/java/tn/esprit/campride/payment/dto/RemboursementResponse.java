package tn.esprit.campride.payment.dto;

import tn.esprit.campride.payment.entity.Remboursement;
import tn.esprit.campride.payment.entity.StatutRemboursement;

import java.math.BigDecimal;

public class RemboursementResponse {

    private String id;
    private String paiementId;
    private BigDecimal montant;
    private String motif;
    private StatutRemboursement statut;

    public RemboursementResponse() {
    }

    public RemboursementResponse(String id, String paiementId, BigDecimal montant, String motif, StatutRemboursement statut) {
        this.id = id;
        this.paiementId = paiementId;
        this.montant = montant;
        this.motif = motif;
        this.statut = statut;
    }

    public static RemboursementResponse fromEntity(Remboursement entity) {
        if (entity == null) return null;
        String pId = entity.getPaiement() != null ? entity.getPaiement().getId() : null;
        return new RemboursementResponse(
                entity.getId(),
                pId,
                entity.getMontant(),
                entity.getMotif(),
                entity.getStatut()
        );
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getPaiementId() {
        return paiementId;
    }

    public void setPaiementId(String paiementId) {
        this.paiementId = paiementId;
    }

    public BigDecimal getMontant() {
        return montant;
    }

    public void setMontant(BigDecimal montant) {
        this.montant = montant;
    }

    public String getMotif() {
        return motif;
    }

    public void setMotif(String motif) {
        this.motif = motif;
    }

    public StatutRemboursement getStatut() {
        return statut;
    }

    public void setStatut(StatutRemboursement statut) {
        this.statut = statut;
    }
}

