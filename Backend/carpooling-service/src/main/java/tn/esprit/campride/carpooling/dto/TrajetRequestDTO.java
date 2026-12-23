package tn.esprit.campride.carpooling.dto;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Digits;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class TrajetRequestDTO {

    private UUID sortieId;

    @NotNull
    private UUID vehiculeId;

    @NotBlank
    @Size(max = 255)
    private String depart;

    @NotBlank
    @Size(max = 255)
    private String destination;

    @NotNull
    @Future
    private LocalDateTime dateDepart;

    @NotNull
    @PositiveOrZero
    @Digits(integer = 8, fraction = 2) // DECIMAL(10,2): never rounded, never out of range
    private BigDecimal prixParPlace;

    @Positive
    private int placesTotales;

    @Valid
    private List<@NotNull EtapeRequestDTO> etapes = new ArrayList<>();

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
    public int getPlacesTotales() { return placesTotales; }
    public void setPlacesTotales(int placesTotales) { this.placesTotales = placesTotales; }
    public List<EtapeRequestDTO> getEtapes() { return etapes; }
    public void setEtapes(List<EtapeRequestDTO> etapes) { this.etapes = etapes; }
}
