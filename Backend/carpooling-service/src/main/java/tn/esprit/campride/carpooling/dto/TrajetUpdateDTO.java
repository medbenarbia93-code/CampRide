package tn.esprit.campride.carpooling.dto;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** Partial update: null fields are left unchanged. */
public class TrajetUpdateDTO {

    private UUID sortieId;
    private UUID vehiculeId;

    @Pattern(regexp = ".*\\S.*")
    @Size(max = 255)
    private String depart;

    @Pattern(regexp = ".*\\S.*")
    @Size(max = 255)
    private String destination;

    @Future
    private LocalDateTime dateDepart;

    @PositiveOrZero
    @Digits(integer = 8, fraction = 2) // DECIMAL(10,2): never rounded, never out of range
    private BigDecimal prixParPlace;

    @Positive
    private Integer placesTotales;

    public UUID getSortieId() { return sortieId; }
    public void setSortieId(UUID sortieId) { this.sortieId = sortieId; }
    public UUID getVehiculeId() { return vehiculeId; }
    public void setVehiculeId(UUID vehiculeId) { this.vehiculeId = vehiculeId; }
    public String getDepart() { return depart; }
    public void setDepart(String depart) { this.depart = depart; }
    public String getDestination() { return destination; }
    public void setDestination(String destination) { this.destination = destination; }
    public LocalDateTime getDateDepart() { return dateDepart; }
    public void setDateDepart(LocalDateTime dateDepart) { this.dateDepart = dateDepart; }
    public BigDecimal getPrixParPlace() { return prixParPlace; }
    /** Trailing zeros carry no information (12.5000 == 12.50): drop them so @Digits only sees real precision. */
    public void setPrixParPlace(BigDecimal prixParPlace) {
        this.prixParPlace = prixParPlace == null ? null : prixParPlace.stripTrailingZeros();
    }
    public Integer getPlacesTotales() { return placesTotales; }
    public void setPlacesTotales(Integer placesTotales) { this.placesTotales = placesTotales; }
}
