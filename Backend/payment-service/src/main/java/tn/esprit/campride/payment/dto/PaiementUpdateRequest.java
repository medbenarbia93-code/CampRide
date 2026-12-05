package tn.esprit.campride.payment.dto;

import jakarta.validation.constraints.DecimalMin;
import tn.esprit.campride.payment.entity.MethodePaiement;
import tn.esprit.campride.payment.entity.StatutPaiement;

import java.math.BigDecimal;

public class PaiementUpdateRequest {

    @DecimalMin(value = "0.01", message = "montant must be strictly positive")
    private BigDecimal montant;

    private String devise;

    private MethodePaiement methode;

    private StatutPaiement statut;

    public PaiementUpdateRequest() {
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

    public StatutPaiement getStatut() {
        return statut;
    }

    public void setStatut(StatutPaiement statut) {
        this.statut = statut;
    }
}

