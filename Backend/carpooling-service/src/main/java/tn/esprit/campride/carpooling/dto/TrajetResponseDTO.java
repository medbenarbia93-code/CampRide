package tn.esprit.campride.carpooling.dto;

import tn.esprit.campride.carpooling.enums.StatutTrajet;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class TrajetResponseDTO {

    private UUID id;
    private UUID conducteurId;
    private UUID sortieId;
    private UUID vehiculeId;
    private String vehiculeMarque;
    private String vehiculeModele;
    private String depart;
    private String destination;
    private LocalDateTime dateDepart;
    private BigDecimal prixParPlace;
    private int placesTotales;
    private int placesDisponibles;
    private StatutTrajet statut;
    /** Populated by consulterTrajet only; empty in search results. */
    private List<EtapeResponseDTO> etapes = new ArrayList<>();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getConducteurId() { return conducteurId; }
    public void setConducteurId(UUID conducteurId) { this.conducteurId = conducteurId; }
    public UUID getSortieId() { return sortieId; }
    public void setSortieId(UUID sortieId) { this.sortieId = sortieId; }
    public UUID getVehiculeId() { return vehiculeId; }
    public void setVehiculeId(UUID vehiculeId) { this.vehiculeId = vehiculeId; }
    public String getVehiculeMarque() { return vehiculeMarque; }
    public void setVehiculeMarque(String vehiculeMarque) { this.vehiculeMarque = vehiculeMarque; }
    public String getVehiculeModele() { return vehiculeModele; }
    public void setVehiculeModele(String vehiculeModele) { this.vehiculeModele = vehiculeModele; }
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
    public int getPlacesDisponibles() { return placesDisponibles; }
    public void setPlacesDisponibles(int placesDisponibles) { this.placesDisponibles = placesDisponibles; }
    public StatutTrajet getStatut() { return statut; }
    public void setStatut(StatutTrajet statut) { this.statut = statut; }
    public List<EtapeResponseDTO> getEtapes() { return etapes; }
    public void setEtapes(List<EtapeResponseDTO> etapes) { this.etapes = etapes; }
}
