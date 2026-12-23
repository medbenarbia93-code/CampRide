package tn.esprit.campride.carpooling.dto;

import java.time.LocalDateTime;
import java.util.UUID;

public class EtapeResponseDTO {

    private UUID id;
    private int ordre;
    private String ville;
    private LocalDateTime heurePassage;

    public EtapeResponseDTO() { }

    public EtapeResponseDTO(UUID id, int ordre, String ville, LocalDateTime heurePassage) {
        this.id = id;
        this.ordre = ordre;
        this.ville = ville;
        this.heurePassage = heurePassage;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public int getOrdre() { return ordre; }
    public void setOrdre(int ordre) { this.ordre = ordre; }
    public String getVille() { return ville; }
    public void setVille(String ville) { this.ville = ville; }
    public LocalDateTime getHeurePassage() { return heurePassage; }
    public void setHeurePassage(LocalDateTime heurePassage) { this.heurePassage = heurePassage; }
}
