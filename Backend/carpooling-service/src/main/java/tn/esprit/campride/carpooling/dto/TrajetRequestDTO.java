package tn.esprit.campride.carpooling.dto;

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
    private String depart;

    @NotBlank
    private String destination;

    @NotNull
    @Future
    private LocalDateTime dateDepart;

    @NotNull
    @PositiveOrZero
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
    public void setPrixParPlace(BigDecimal prixParPlace) { this.prixParPlace = prixParPlace; }
    public int getPlacesTotales() { return placesTotales; }
    public void setPlacesTotales(int placesTotales) { this.placesTotales = placesTotales; }
    public List<EtapeRequestDTO> getEtapes() { return etapes; }
    public void setEtapes(List<EtapeRequestDTO> etapes) { this.etapes = etapes; }
}
