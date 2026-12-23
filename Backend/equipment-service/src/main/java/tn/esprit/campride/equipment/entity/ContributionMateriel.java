package tn.esprit.campride.equipment.entity;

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
import tn.esprit.campride.equipment.enums.StatutContribution;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "contribution_materiel")
public class ContributionMateriel {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "besoin_id", nullable = false)
    private BesoinMateriel besoin;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 36, updatable = false)
    private UUID utilisateurId;

    @Column(nullable = false)
    private int quantiteProposee;

    @Column(columnDefinition = "TEXT")
    private String commentaire;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StatutContribution statut = StatutContribution.ACCEPTEE;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    protected ContributionMateriel() {
    }

    public ContributionMateriel(BesoinMateriel besoin, UUID utilisateurId, int quantite, String commentaire,
                                LocalDateTime createdAt) {
        this.besoin = besoin;
        this.utilisateurId = utilisateurId;
        this.quantiteProposee = quantite;
        this.commentaire = commentaire;
        this.createdAt = createdAt;
    }

    public void modifier(int quantite, String commentaire) {
        this.quantiteProposee = quantite;
        this.commentaire = commentaire;
    }

    public void retirer() {
        this.statut = StatutContribution.RETIREE;
    }

    public UUID getId() { return id; }
    public BesoinMateriel getBesoin() { return besoin; }
    public UUID getUtilisateurId() { return utilisateurId; }
    public int getQuantiteProposee() { return quantiteProposee; }
    public String getCommentaire() { return commentaire; }
    public StatutContribution getStatut() { return statut; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
