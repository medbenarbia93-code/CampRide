package tn.esprit.campride.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tn.esprit.campride.user.enums.CodeRole;

/** Reference data, one row per code, inserted by the V2 migration. */
@Entity
@Table(name = "role")
public class Role {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, unique = true)
    private CodeRole code;

    @Column(nullable = false, length = 100)
    private String libelle;

    protected Role() {
    }

    public Role(CodeRole code, String libelle) {
        this.code = code;
        this.libelle = libelle;
    }

    public UUID getId() {
        return id;
    }

    public CodeRole getCode() {
        return code;
    }

    public String getLibelle() {
        return libelle;
    }
}
