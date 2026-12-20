package tn.esprit.campride.user.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The only profile field a caller may write. Identity, name and email come from Keycloak; roles and status are
 * decided by the service. Any other field is refused rather than silently ignored.
 */
public abstract class TelephoneDTO {

    @Size(max = 50, message = "50 caracteres au maximum")
    @Pattern(regexp = "\\+?[0-9 ().-]*[0-9][0-9 ().-]*", message = "numero de telephone invalide")
    @JsonDeserialize(using = ChaineStricteDeserializer.class)
    private String telephone;

    public String getTelephone() {
        return telephone;
    }

    /** A blank number means none. */
    public void setTelephone(String telephone) {
        this.telephone = telephone == null || telephone.isBlank() ? null : telephone.strip();
    }

    @JsonAnySetter
    public void refuserChampInconnu(String nom, Object valeur) {
        throw new IllegalArgumentException("Champ non accepte");
    }
}
