package tn.esprit.campride.user.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The only thing a caller may supply at registration. Identity, name and email come from the token; roles and status
 * are decided by the service. Any other field is refused rather than silently ignored.
 */
public class InscriptionRequestDTO {

    @Size(max = 50, message = "50 caracteres au maximum")
    @Pattern(regexp = "\\+?[0-9 ().-]*[0-9][0-9 ().-]*", message = "numero de telephone invalide")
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
