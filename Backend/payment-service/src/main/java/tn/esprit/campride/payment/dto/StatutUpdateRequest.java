package tn.esprit.campride.payment.dto;

import jakarta.validation.constraints.NotNull;
import tn.esprit.campride.payment.entity.StatutPaiement;

public class StatutUpdateRequest {

    @NotNull(message = "statut is required")
    private StatutPaiement statut;

    public StatutUpdateRequest() {
    }

    public StatutUpdateRequest(StatutPaiement statut) {
        this.statut = statut;
    }

    public StatutPaiement getStatut() {
        return statut;
    }

    public void setStatut(StatutPaiement statut) {
        this.statut = statut;
    }
}

