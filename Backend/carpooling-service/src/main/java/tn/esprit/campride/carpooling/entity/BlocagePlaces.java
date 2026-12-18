package tn.esprit.campride.carpooling.entity;

import tn.esprit.campride.carpooling.enums.StatutBlocage;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "blocage_places",
        uniqueConstraints = @UniqueConstraint(name = "uk_blocage_reservation", columnNames = "reservation_id"))
public class BlocagePlaces {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "trajet_id", nullable = false)
    private Trajet trajet;

    @NotNull
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "reservation_id", nullable = false, length = 36)
    private UUID reservationId;

    @Min(1)
    @Column(nullable = false)
    private int nombrePlaces;

    @NotNull
    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal prixTotal;

    @NotNull
    @Column(nullable = false)
    private LocalDateTime expireAt;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StatutBlocage statut;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public Trajet getTrajet() { return trajet; }
    public void setTrajet(Trajet trajet) { this.trajet = trajet; }
    public UUID getReservationId() { return reservationId; }
    public void setReservationId(UUID reservationId) { this.reservationId = reservationId; }
    public int getNombrePlaces() { return nombrePlaces; }
    public void setNombrePlaces(int nombrePlaces) { this.nombrePlaces = nombrePlaces; }
    public BigDecimal getPrixTotal() { return prixTotal; }
    public void setPrixTotal(BigDecimal prixTotal) { this.prixTotal = prixTotal; }
    public LocalDateTime getExpireAt() { return expireAt; }
    public void setExpireAt(LocalDateTime expireAt) { this.expireAt = expireAt; }
    public StatutBlocage getStatut() { return statut; }
    public void setStatut(StatutBlocage statut) { this.statut = statut; }
}
