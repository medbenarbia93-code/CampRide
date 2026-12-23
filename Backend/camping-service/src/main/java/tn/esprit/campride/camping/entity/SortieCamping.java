package tn.esprit.campride.camping.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tn.esprit.campride.camping.enums.StatutSortie;

import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "sortie_camping")
public class SortieCamping {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 36, updatable = false)
    private UUID organisateurId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "lieu_id", nullable = false)
    private LieuCamping lieu;

    @Column(nullable = false)
    private String titre;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false)
    private LocalDate dateDebut;

    @Column(nullable = false)
    private LocalDate dateFin;

    @Column(nullable = false)
    private int capaciteMax;

    /** Only PLANIFIEE and ANNULEE are stored; EN_COURS and TERMINEE follow from the dates (see statutAu). */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StatutSortie statut = StatutSortie.PLANIFIEE;

    protected SortieCamping() {
    }

    public SortieCamping(UUID organisateurId, LieuCamping lieu, String titre, String description,
                         LocalDate dateDebut, LocalDate dateFin, int capaciteMax) {
        this.organisateurId = organisateurId;
        this.lieu = lieu;
        this.titre = titre;
        this.description = description;
        this.dateDebut = dateDebut;
        this.dateFin = dateFin;
        this.capaciteMax = capaciteMax;
    }

    public StatutSortie statutAu(LocalDate jour) {
        if (statut == StatutSortie.ANNULEE) {
            return statut;
        }
        if (jour.isAfter(dateFin)) {
            return StatutSortie.TERMINEE;
        }
        return jour.isBefore(dateDebut) ? StatutSortie.PLANIFIEE : StatutSortie.EN_COURS;
    }

    public UUID getId() { return id; }
    public UUID getOrganisateurId() { return organisateurId; }
    public LieuCamping getLieu() { return lieu; }
    public void setLieu(LieuCamping lieu) { this.lieu = lieu; }
    public String getTitre() { return titre; }
    public void setTitre(String titre) { this.titre = titre; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public LocalDate getDateDebut() { return dateDebut; }
    public void setDateDebut(LocalDate dateDebut) { this.dateDebut = dateDebut; }
    public LocalDate getDateFin() { return dateFin; }
    public void setDateFin(LocalDate dateFin) { this.dateFin = dateFin; }
    public int getCapaciteMax() { return capaciteMax; }
    public void setCapaciteMax(int capaciteMax) { this.capaciteMax = capaciteMax; }
    public void annuler() { this.statut = StatutSortie.ANNULEE; }
}
