package tn.esprit.campride.user.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import tn.esprit.campride.user.enums.StatutUtilisateur;

/** The status to set, and nothing else. */
public class ModificationStatutRequestDTO {

    @NotNull(message = "obligatoire")
    @Pattern(regexp = "ACTIF|SUSPENDU", message = "statut inconnu")
    @JsonDeserialize(using = ChaineStricteDeserializer.class) // else 1 would be read as text
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"ACTIF", "SUSPENDU"})
    private String statut;

    public String getStatut() {
        return statut;
    }

    public void setStatut(String statut) {
        this.statut = statut;
    }

    /** Only once validated. Not a bean getter, so that it is neither read nor documented as a field. */
    public StatutUtilisateur valeur() {
        return StatutUtilisateur.valueOf(statut);
    }

    @JsonAnySetter
    public void refuserChampInconnu(String nom, Object valeur) {
        throw new IllegalArgumentException("Champ non accepte");
    }
}
