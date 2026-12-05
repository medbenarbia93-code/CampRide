package tn.esprit.campride.payment.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "paiement")
public class Paiement {

    @Id
    @Column(name = "id", length = 36, nullable = false)
    private String id;

    @Column(name = "reservation_id", length = 36, nullable = false)
    private String reservationId;

    @Column(name = "utilisateur_id", length = 36, nullable = false)
    private String utilisateurId;

    @Column(name = "montant", precision = 10, scale = 2, nullable = false)
    private BigDecimal montant;

    @Column(name = "devise", length = 10, nullable = false)
    private String devise = "TND";

    @Enumerated(EnumType.STRING)
    @Column(name = "methode", nullable = false)
    private MethodePaiement methode = MethodePaiement.CARTE_SIMULEE;

    @Column(name = "reference_transaction", length = 255, unique = true)
    private String referenceTransaction;

    @Column(name = "idempotency_key", length = 255, nullable = false, unique = true)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "statut", nullable = false)
    private StatutPaiement statut = StatutPaiement.EN_ATTENTE;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @OneToMany(mappedBy = "paiement", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<Remboursement> remboursements = new ArrayList<>();

    public Paiement() {
    }

    public Paiement(String reservationId, String utilisateurId, BigDecimal montant, String devise,
                    MethodePaiement methode, String idempotencyKey) {
        this.reservationId = reservationId;
        this.utilisateurId = utilisateurId;
        this.montant = montant;
        this.devise = (devise != null && !devise.isBlank()) ? devise : "TND";
        this.methode = (methode != null) ? methode : MethodePaiement.CARTE_SIMULEE;
        this.idempotencyKey = idempotencyKey;
        this.statut = StatutPaiement.EN_ATTENTE;
    }

    @PrePersist
    public void prePersist() {
        if (this.id == null || this.id.isBlank()) {
            this.id = UUID.randomUUID().toString();
        }
        if (this.createdAt == null) {
            this.createdAt = LocalDateTime.now();
        }
        if (this.devise == null || this.devise.isBlank()) {
            this.devise = "TND";
        }
        if (this.methode == null) {
            this.methode = MethodePaiement.CARTE_SIMULEE;
        }
        if (this.statut == null) {
            this.statut = StatutPaiement.EN_ATTENTE;
        }
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getReservationId() {
        return reservationId;
    }

    public void setReservationId(String reservationId) {
        this.reservationId = reservationId;
    }

    public String getUtilisateurId() {
        return utilisateurId;
    }

    public void setUtilisateurId(String utilisateurId) {
        this.utilisateurId = utilisateurId;
    }

    public BigDecimal getMontant() {
        return montant;
    }

    public void setMontant(BigDecimal montant) {
        this.montant = montant;
    }

    public String getDevise() {
        return devise;
    }

    public void setDevise(String devise) {
        this.devise = devise;
    }

    public MethodePaiement getMethode() {
        return methode;
    }

    public void setMethode(MethodePaiement methode) {
        this.methode = methode;
    }

    public String getReferenceTransaction() {
        return referenceTransaction;
    }

    public void setReferenceTransaction(String referenceTransaction) {
        this.referenceTransaction = referenceTransaction;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public StatutPaiement getStatut() {
        return statut;
    }

    public void setStatut(StatutPaiement statut) {
        this.statut = statut;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public List<Remboursement> getRemboursements() {
        return remboursements;
    }

    public void setRemboursements(List<Remboursement> remboursements) {
        this.remboursements = remboursements;
    }

    public void addRemboursement(Remboursement remboursement) {
        remboursements.add(remboursement);
        remboursement.setPaiement(this);
    }
}

