package tn.esprit.campride.equipment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tn.esprit.campride.equipment.enums.StatutBesoin;

import java.util.UUID;

@Entity
@Table(name = "besoin_materiel")
public class BesoinMateriel {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 36, updatable = false)
    private UUID sortieId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID organisateurId;

    @Column(nullable = false)
    private String nom;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false)
    private int quantiteRequise;

    @Column(nullable = false, length = 50)
    private String unite;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StatutBesoin statut = StatutBesoin.OUVERT;

    protected BesoinMateriel() {
    }

    public BesoinMateriel(UUID sortieId, UUID organisateurId, String nom, String description, int quantiteRequise,
                          String unite) {
        this.sortieId = sortieId;
        this.organisateurId = organisateurId;
        this.nom = nom;
        this.description = description;
        this.quantiteRequise = quantiteRequise;
        this.unite = unite;
    }

    /** COUVERT once the accepted quantities reach the requirement; a cancelled need stays cancelled. */
    public void actualiser(long quantiteAcceptee) {
        if (statut != StatutBesoin.ANNULE) {
            statut = quantiteAcceptee >= quantiteRequise ? StatutBesoin.COUVERT : StatutBesoin.OUVERT;
        }
    }

    public void annuler() {
        statut = StatutBesoin.ANNULE;
    }

    public UUID getId() { return id; }
    public UUID getSortieId() { return sortieId; }
    public UUID getOrganisateurId() { return organisateurId; }
    public String getNom() { return nom; }
    public String getDescription() { return description; }
    public int getQuantiteRequise() { return quantiteRequise; }
    public String getUnite() { return unite; }
    public StatutBesoin getStatut() { return statut; }
}
