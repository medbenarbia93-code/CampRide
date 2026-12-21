package tn.esprit.campride.carpooling.dto;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.LocalDateTime;

public class EtapeRequestDTO {

    @Positive
    private int ordre;

    @NotBlank
    @Size(max = 255)
    private String ville;

    @NotNull
    private LocalDateTime heurePassage;

    public int getOrdre() { return ordre; }
    public void setOrdre(int ordre) { this.ordre = ordre; }
    public String getVille() { return ville; }
    public void setVille(String ville) { this.ville = ville; }
    public LocalDateTime getHeurePassage() { return heurePassage; }
    public void setHeurePassage(LocalDateTime heurePassage) { this.heurePassage = heurePassage; }
}
