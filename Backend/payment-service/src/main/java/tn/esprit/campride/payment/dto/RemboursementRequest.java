package tn.esprit.campride.payment.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

public class RemboursementRequest {

    @NotNull(message = "montant is required")
    @DecimalMin(value = "0.01", message = "montant must be strictly positive")
    private BigDecimal montant;

    private String motif;

    public RemboursementRequest() {
    }

    public RemboursementRequest(BigDecimal montant, String motif) {
        this.montant = montant;
        this.motif = motif;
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
}

