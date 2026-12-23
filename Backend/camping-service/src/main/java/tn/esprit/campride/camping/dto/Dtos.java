package tn.esprit.campride.camping.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tn.esprit.campride.camping.entity.LieuCamping;
import tn.esprit.campride.camping.entity.Participation;
import tn.esprit.campride.camping.entity.SortieCamping;
import tn.esprit.campride.camping.enums.StatutParticipation;
import tn.esprit.campride.camping.enums.StatutSortie;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** REST payloads of the Camping API. */
public final class Dtos {

    private Dtos() {
    }

    public record LieuRequest(
            @NotBlank @Size(max = 255) String nom,
            @NotBlank @Size(max = 255) String region,
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude,
            @Size(max = 5000) String informations) {
    }

    public record LieuResponse(UUID id, String nom, String region, double latitude, double longitude,
                               String informations) {
        public static LieuResponse de(LieuCamping l) {
            return new LieuResponse(l.getId(), l.getNom(), l.getRegion(), l.getLatitude(), l.getLongitude(),
                    l.getInformations());
        }
    }

    public record SortieRequest(
            @NotNull UUID lieuId,
            @NotBlank @Size(max = 255) String titre,
            @Size(max = 5000) String description,
            @NotNull LocalDate dateDebut,
            @NotNull LocalDate dateFin,
            @NotNull @Min(1) @Max(10000) Integer capaciteMax) {
    }

    /** Partial update: an absent field keeps its value. */
    public record SortieModification(
            UUID lieuId,
            @Pattern(regexp = "(?s).*\\S.*", message = "ne doit pas être vide") @Size(max = 255) String titre,
            @Size(max = 5000) String description,
            LocalDate dateDebut,
            LocalDate dateFin,
            @Min(1) @Max(10000) Integer capaciteMax) {
    }

    public record SortieResponse(UUID id, UUID organisateurId, LieuResponse lieu, String titre, String description,
                                 LocalDate dateDebut, LocalDate dateFin, int capaciteMax, long placesRestantes,
                                 StatutSortie statut) {
        public static SortieResponse de(SortieCamping s, long confirmees, LocalDate aujourdhui) {
            return new SortieResponse(s.getId(), s.getOrganisateurId(), LieuResponse.de(s.getLieu()), s.getTitre(),
                    s.getDescription(), s.getDateDebut(), s.getDateFin(), s.getCapaciteMax(),
                    Math.max(0, s.getCapaciteMax() - confirmees), s.statutAu(aujourdhui));
        }
    }

    public record ParticipationResponse(UUID id, UUID utilisateurId, StatutParticipation statut,
                                        LocalDateTime dateInscription) {
        public static ParticipationResponse de(Participation p) {
            return new ParticipationResponse(p.getId(), p.getUtilisateurId(), p.getStatut(), p.getDateInscription());
        }
    }

    /** Error format of the shared contracts for new services. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record ErrorResponse(String code, String message, List<String> details) {
    }

    public record MembreInterne(UUID outingId, UUID userId, UUID organizerId, boolean confirmed, boolean active) {
    }

    public record OrganisateurInterne(UUID outingId, UUID organizerId, boolean active) {
    }
}
