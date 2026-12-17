package tn.esprit.campride.carpooling.dto;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

public class VehiculeRequestDTO {

    @NotBlank
    @Size(max = 255)
    private String marque;

    @NotBlank
    @Size(max = 255)
    private String modele;

    @NotBlank
    @Size(max = 255)
    private String plaque;

    @Positive
    private int places;

    public String getMarque() { return marque; }
    public void setMarque(String marque) { this.marque = marque; }
    public String getModele() { return modele; }
    public void setModele(String modele) { this.modele = modele; }
    public String getPlaque() { return plaque; }
    public void setPlaque(String plaque) { this.plaque = plaque; }
    public int getPlaces() { return places; }
    public void setPlaces(int places) { this.places = places; }
}
