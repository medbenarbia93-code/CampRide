package tn.esprit.campride.payment.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import tn.esprit.campride.payment.entity.MethodePaiement;

import java.math.BigDecimal;

public class PaiementRequest {

    @NotBlank(message = "reservationId is required")
    private String reservationId;

    @NotBlank(message = "utilisateurId is required")
    private String utilisateurId;

    @NotNull(message = "montant is required")
    @DecimalMin(value = "0.01", message = "montant must be strictly positive")
    private BigDecimal montant;

    private String devise = "TND";

    private MethodePaiement methode = MethodePaiement.CARTE_SIMULEE;

    @NotBlank(message = "idempotencyKey is required")
    private String idempotencyKey;

    public PaiementRequest() {
    }

    public PaiementRequest(String reservationId, String utilisateurId, BigDecimal montant,
                           String devise, MethodePaiement methode, String idempotencyKey) {
        this.reservationId = reservationId;
        this.utilisateurId = utilisateurId;
        this.montant = montant;
        this.devise = devise;
        this.methode = methode;
        this.idempotencyKey = idempotencyKey;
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

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }
}

