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
import tn.esprit.campride.camping.enums.StatutParticipation;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "participation")
public class Participation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sortie_id", nullable = false)
    private SortieCamping sortie;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 36)
    private UUID utilisateurId;

    @Column(nullable = false)
    private LocalDateTime dateInscription;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StatutParticipation statut;

    protected Participation() {
    }

    public Participation(SortieCamping sortie, UUID utilisateurId) {
        this.sortie = sortie;
        this.utilisateurId = utilisateurId;
    }

    public void confirmer(LocalDateTime date) {
        this.statut = StatutParticipation.CONFIRMEE;
        this.dateInscription = date;
    }

    public void annuler() {
        this.statut = StatutParticipation.ANNULEE;
    }

    public UUID getId() { return id; }
    public UUID getUtilisateurId() { return utilisateurId; }
    public LocalDateTime getDateInscription() { return dateInscription; }
    public StatutParticipation getStatut() { return statut; }
}
