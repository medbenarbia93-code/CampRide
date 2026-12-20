package tn.esprit.campride.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Composite primary key of {@link AttributionRole}. */
@Embeddable
public class AttributionRoleId implements Serializable {

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "utilisateur_id", nullable = false, length = 36)
    private UUID utilisateurId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "role_id", nullable = false, length = 36)
    private UUID roleId;

    protected AttributionRoleId() {
    }

    public AttributionRoleId(UUID utilisateurId, UUID roleId) {
        this.utilisateurId = utilisateurId;
        this.roleId = roleId;
    }

    public UUID getUtilisateurId() {
        return utilisateurId;
    }

    public UUID getRoleId() {
        return roleId;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof AttributionRoleId other
                && Objects.equals(utilisateurId, other.utilisateurId) && Objects.equals(roleId, other.roleId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(utilisateurId, roleId);
    }
}
