package tn.esprit.campride.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tn.esprit.campride.user.enums.ActionAdministration;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;

/**
 * One successful administrative change. Written once and never changed: there is no setter, and Hibernate ignores
 * updates. Internal identifiers and codes only, never anything else about a person.
 */
@Entity
@Immutable
@Table(name = "journal_administration")
public class JournalAdministration {

    /** The actor of what no person did: the bootstrap. */
    public static final String SYSTEME = "SYSTEM";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    /** UTC, set by the database default of V4. */
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "date_action", nullable = false, insertable = false, updatable = false)
    private LocalDateTime dateAction;

    @Column(name = "acteur_id", nullable = false, updatable = false, length = 36)
    private String acteur;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "cible_id", nullable = false, updatable = false, length = 36)
    private UUID cibleId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private ActionAdministration action;

    @Enumerated(EnumType.STRING)
    @Column(name = "role_code", updatable = false)
    private CodeRole roleCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "ancien_statut", updatable = false)
    private StatutUtilisateur ancienStatut;

    @Enumerated(EnumType.STRING)
    @Column(name = "nouveau_statut", updatable = false)
    private StatutUtilisateur nouveauStatut;

    protected JournalAdministration() {
    }

    private JournalAdministration(String acteur, UUID cibleId, ActionAdministration action) {
        this.acteur = acteur;
        this.cibleId = cibleId;
        this.action = action;
    }

    public static JournalAdministration initialisationAdministrateur(UUID cibleId) {
        JournalAdministration entree = new JournalAdministration(SYSTEME, cibleId,
                ActionAdministration.INITIALISATION_ADMINISTRATEUR);
        entree.roleCode = CodeRole.ADMINISTRATEUR;
        return entree;
    }

    public static JournalAdministration attributionRole(UUID acteurId, UUID cibleId, CodeRole code) {
        JournalAdministration entree = new JournalAdministration(acteurId.toString(), cibleId,
                ActionAdministration.ATTRIBUTION_ROLE);
        entree.roleCode = code;
        return entree;
    }

    public static JournalAdministration retraitRole(UUID acteurId, UUID cibleId, CodeRole code) {
        JournalAdministration entree = new JournalAdministration(acteurId.toString(), cibleId,
                ActionAdministration.RETRAIT_ROLE);
        entree.roleCode = code;
        return entree;
    }

    /** For a status that actually changed: {@code ancien} and {@code nouveau} differ. */
    public static JournalAdministration changementStatut(UUID acteurId, UUID cibleId, StatutUtilisateur ancien,
                                                         StatutUtilisateur nouveau) {
        JournalAdministration entree = new JournalAdministration(acteurId.toString(), cibleId,
                nouveau == StatutUtilisateur.SUSPENDU
                        ? ActionAdministration.SUSPENSION : ActionAdministration.REACTIVATION);
        entree.ancienStatut = ancien;
        entree.nouveauStatut = nouveau;
        return entree;
    }
}
