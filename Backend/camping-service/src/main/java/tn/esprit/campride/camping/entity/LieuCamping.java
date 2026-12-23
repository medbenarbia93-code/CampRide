package tn.esprit.campride.camping.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.UUID;

@Entity
@Table(name = "lieu_camping")
public class LieuCamping {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 36)
    private UUID id;

    @Column(nullable = false)
    private String nom;

    @Column(nullable = false)
    private String region;

    @Column(nullable = false)
    private double latitude;

    @Column(nullable = false)
    private double longitude;

    @Column(columnDefinition = "TEXT")
    private String informations;

    protected LieuCamping() {
    }

    public LieuCamping(String nom, String region, double latitude, double longitude, String informations) {
        this.nom = nom;
        this.region = region;
        this.latitude = latitude;
        this.longitude = longitude;
        this.informations = informations;
    }

    public UUID getId() { return id; }
    public String getNom() { return nom; }
    public String getRegion() { return region; }
    public double getLatitude() { return latitude; }
    public double getLongitude() { return longitude; }
    public String getInformations() { return informations; }
}
