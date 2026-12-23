package tn.esprit.campride.equipment.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tn.esprit.campride.equipment.entity.BesoinMateriel;
import tn.esprit.campride.equipment.entity.ContributionMateriel;
import tn.esprit.campride.equipment.enums.StatutBesoin;
import tn.esprit.campride.equipment.enums.StatutContribution;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public final class Dtos {

    private Dtos() {
    }

    public record BesoinRequest(
            @NotBlank @Size(max = 255) String nom,
            @Size(max = 2000) String description,
            @NotNull @Min(1) @Max(10000) Integer quantiteRequise,
            @NotBlank @Size(max = 50) String unite) {
    }

    public record ContributionRequest(
            @NotNull @Min(1) @Max(10000) Integer quantiteProposee,
            @Size(max = 500) String commentaire) {
    }

    public record ContributionResponse(UUID id, UUID besoinId, UUID utilisateurId, int quantiteProposee,
                                       String commentaire, StatutContribution statut, LocalDateTime createdAt) {
        public static ContributionResponse de(ContributionMateriel c) {
            return new ContributionResponse(c.getId(), c.getBesoin().getId(), c.getUtilisateurId(),
                    c.getQuantiteProposee(), c.getCommentaire(), c.getStatut(), c.getCreatedAt());
        }
    }

    /** contributions: all of them for the organiser, otherwise only the caller's. */
    public record BesoinResponse(UUID id, UUID sortieId, String nom, String description, int quantiteRequise,
                                 String unite, StatutBesoin statut, long quantiteCouverte, long quantiteRestante,
                                 List<ContributionResponse> contributions) {
        public static BesoinResponse de(BesoinMateriel b, long couverte, List<ContributionResponse> contributions) {
            return new BesoinResponse(b.getId(), b.getSortieId(), b.getNom(), b.getDescription(),
                    b.getQuantiteRequise(), b.getUnite(), b.getStatut(), couverte,
                    Math.max(0, b.getQuantiteRequise() - couverte), contributions);
        }
    }

    /** Error format of the shared contracts for new services. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record ErrorResponse(String code, String message, List<String> details) {
    }
}
