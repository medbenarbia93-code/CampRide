package tn.esprit.campride.carpooling.dto;

import java.util.UUID;

public class VehiculeResponseDTO {

    private UUID id;
    private UUID proprietaireId;
    private String marque;
    private String modele;
    private String plaque;
    private int places;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getProprietaireId() { return proprietaireId; }
    public void setProprietaireId(UUID proprietaireId) { this.proprietaireId = proprietaireId; }
    public String getMarque() { return marque; }
    public void setMarque(String marque) { this.marque = marque; }
    public String getModele() { return modele; }
    public void setModele(String modele) { this.modele = modele; }
    public String getPlaque() { return plaque; }
    public void setPlaque(String plaque) { this.plaque = plaque; }
    public int getPlaces() { return places; }
    public void setPlaces(int places) { this.places = places; }
}
