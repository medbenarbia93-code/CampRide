package tn.esprit.campride.carpooling.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "etape")
public class Etape {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "trajet_id", nullable = false)
    private Trajet trajet;

    @Min(0)
    @Column(nullable = false)
    private int ordre;

    @NotBlank
    @Column(nullable = false)
    private String ville;

    @NotNull
    @Column(nullable = false)
    private LocalDateTime heurePassage;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public Trajet getTrajet() { return trajet; }
    public void setTrajet(Trajet trajet) { this.trajet = trajet; }
    public int getOrdre() { return ordre; }
    public void setOrdre(int ordre) { this.ordre = ordre; }
    public String getVille() { return ville; }
    public void setVille(String ville) { this.ville = ville; }
    public LocalDateTime getHeurePassage() { return heurePassage; }
    public void setHeurePassage(LocalDateTime heurePassage) { this.heurePassage = heurePassage; }
}
