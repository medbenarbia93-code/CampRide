package tn.esprit.campride.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.LocalDateTime;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;
import org.springframework.data.domain.Persistable;

/**
 * A role held by a user. No JPA cascade: removing an assignment never touches the user or the role.
 *
 * <p>{@link Persistable} because the key is assigned by the application: without it, saving an assignment that
 * already exists would silently merge into it instead of failing on the primary key.
 */
@Entity
@Table(name = "attribution_role")
public class AttributionRole implements Persistable<AttributionRoleId> {

    @EmbeddedId
    private AttributionRoleId id;

    @MapsId("utilisateurId")
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "utilisateur_id", nullable = false)
    private Utilisateur utilisateur;

    @MapsId("roleId")
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "role_id", nullable = false)
    private Role role;

    /** Set by the database default. */
    @Generated(event = EventType.INSERT)
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "date_attribution", nullable = false, insertable = false, updatable = false)
    private LocalDateTime dateAttribution;

    @Transient
    private boolean nouvelle = true;

    protected AttributionRole() {
    }

    /** Both arguments must be persisted and managed: build and save the assignment within one transaction. */
    public AttributionRole(Utilisateur utilisateur, Role role) {
        this.id = new AttributionRoleId(utilisateur.getId(), role.getId());
        this.utilisateur = utilisateur;
        this.role = role;
    }

    @Override
    public AttributionRoleId getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return nouvelle;
    }

    @PostLoad
    @PostPersist
    void marquerEnregistree() {
        nouvelle = false;
    }

    public Utilisateur getUtilisateur() {
        return utilisateur;
    }

    public Role getRole() {
        return role;
    }

    public LocalDateTime getDateAttribution() {
        return dateAttribution;
    }
}
