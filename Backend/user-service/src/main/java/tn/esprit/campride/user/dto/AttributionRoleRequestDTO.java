package tn.esprit.campride.user.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import tn.esprit.campride.user.enums.CodeRole;

/** The role to assign, and nothing else. */
public class AttributionRoleRequestDTO {

    @NotNull(message = "obligatoire")
    @Pattern(regexp = "MEMBRE|CONDUCTEUR|ORGANISATEUR|ADMINISTRATEUR", message = "role inconnu")
    @JsonDeserialize(using = ChaineStricteDeserializer.class) // else 1 would be read as text
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
            allowableValues = {"MEMBRE", "CONDUCTEUR", "ORGANISATEUR", "ADMINISTRATEUR"})
    private String code;

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    /** Only once validated. Not a bean getter, so that it is neither read nor documented as a field. */
    public CodeRole role() {
        return CodeRole.valueOf(code);
    }

    @JsonAnySetter
    public void refuserChampInconnu(String nom, Object valeur) {
        throw new IllegalArgumentException("Champ non accepte");
    }
}
