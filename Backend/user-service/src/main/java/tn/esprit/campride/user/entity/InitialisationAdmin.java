package tn.esprit.campride.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.hibernate.annotations.JdbcType;
import org.hibernate.type.descriptor.jdbc.LocalDateTimeJdbcType;

/** The single row, inserted by the V3 migration, that records whether the first administrator was initialized. */
@Entity
@Table(name = "initialisation_admin")
public class InitialisationAdmin {

    public static final int ID = 1;

    @Id
    private Integer id;

    /** UTC; null while pending. Once set it is never cleared. */
    @JdbcType(LocalDateTimeJdbcType.class) // else the driver shifts this UTC time by the zone of the JVM
    @Column(name = "initialise_le")
    private LocalDateTime initialiseLe;

    protected InitialisationAdmin() {
    }

    public boolean estConsommee() {
        return initialiseLe != null;
    }

    public void consommer() {
        initialiseLe = LocalDateTime.now(ZoneOffset.UTC);
    }
}
