package tn.esprit.campride.carpooling.dto;

import java.time.LocalDate;
import java.util.UUID;

public class TrajetSearchDTO {

    private String depart;
    private String destination;
    private LocalDate date;
    private Integer places;
    private UUID sortieId;

    public String getDepart() { return depart; }
    public void setDepart(String depart) { this.depart = depart; }
    public String getDestination() { return destination; }
    public void setDestination(String destination) { this.destination = destination; }
    public LocalDate getDate() { return date; }
    public void setDate(LocalDate date) { this.date = date; }
    public Integer getPlaces() { return places; }
    public void setPlaces(Integer places) { this.places = places; }
    public UUID getSortieId() { return sortieId; }
    public void setSortieId(UUID sortieId) { this.sortieId = sortieId; }
}
