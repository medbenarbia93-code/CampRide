package tn.esprit.campride.carpooling.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.validation.constraints.*;
import java.util.UUID;

@Entity
@Table(name = "vehicule")
public class Vehicule {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @NotNull
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 36)
    private UUID proprietaireId;

    @NotBlank
    @Column(nullable = false, length = 100)
    private String marque;

    @NotBlank
    @Column(nullable = false, length = 100)
    private String modele;

    @NotBlank
    @Column(nullable = false, length = 50)
    private String plaque;

    @Min(1)
    @Column(nullable = false)
    private int places;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getProprietaireId() { return proprietaireId; }
    public void setProprietaireId(UUID proprietaireId) { this.proprietaireId = proprietaireId; }
    public String getMarque() { return marque; }
    public void setMarque(String marque) { this.marque = marque; }
    public String getModele() { return modele; }
    public void setModele(String modele) { this.modele = modele; }
    public String getPlaque() { return plaque; }
    public void setPlaque(String plaque) { this.plaque = plaque; }
    public int getPlaces() { return places; }
    public void setPlaces(int places) { this.places = places; }
}
