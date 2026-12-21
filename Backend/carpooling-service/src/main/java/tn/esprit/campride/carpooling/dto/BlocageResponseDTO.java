package tn.esprit.campride.carpooling.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public class BlocageResponseDTO {

    private UUID blocageId;
    private LocalDateTime expireAt;
    private BigDecimal prixTotal;

    public BlocageResponseDTO() {
    }

    public BlocageResponseDTO(UUID blocageId, LocalDateTime expireAt, BigDecimal prixTotal) {
        this.blocageId = blocageId;
        this.expireAt = expireAt;
        this.prixTotal = prixTotal;
    }

    public UUID getBlocageId() { return blocageId; }
    public void setBlocageId(UUID blocageId) { this.blocageId = blocageId; }
    public LocalDateTime getExpireAt() { return expireAt; }
    public void setExpireAt(LocalDateTime expireAt) { this.expireAt = expireAt; }
    public BigDecimal getPrixTotal() { return prixTotal; }
    public void setPrixTotal(BigDecimal prixTotal) { this.prixTotal = prixTotal; }
}
