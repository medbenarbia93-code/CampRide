package tn.esprit.campride.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.user.dto.ModificationStatutRequestDTO;
import tn.esprit.campride.user.dto.StatutResponseDTO;
import tn.esprit.campride.user.exception.SujetInvalideException;
import tn.esprit.campride.user.security.IdentiteUtilisateur;
import tn.esprit.campride.user.security.Uuids;
import tn.esprit.campride.user.service.StatutService;

/** Who may call is decided in SecurityConfig, and decided again by the service. */
@RestController
@RequestMapping("/api/utilisateurs/{subject}/statut")
@Tag(name = "Statut", description = "Suspension et reactivation dans user_db. Le compte Keycloak, ses sessions et les "
        + "roles ne sont pas modifies.")
@SecurityRequirement(name = "bearer") // the scheme is declared on RoleController
public class StatutController {

    private final StatutService statuts;

    public StatutController(StatutService statuts) {
        this.statuts = statuts;
    }

    @PatchMapping
    @Operation(summary = "Suspendre ou reactiver", description = "Administrateur actif seulement, jamais sur son "
            + "propre profil. Repeter le statut actuel reussit sans rien changer.")
    @ApiResponse(responseCode = "200", description = "Statut en vigueur", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Sujet qui n'est pas un UUID, corps absent, statut inconnu ou champ "
            + "non accepte")
    @ApiResponse(responseCode = "401", description = "Jeton absent ou invalide")
    @ApiResponse(responseCode = "403", description = "Pas un administrateur actif, ou son propre profil")
    @ApiResponse(responseCode = "404", description = "Profil inconnu (USER_NOT_FOUND)")
    public StatutResponseDTO changer(@PathVariable String subject, @AuthenticationPrincipal Jwt jwt,
                                     @Valid @RequestBody ModificationStatutRequestDTO requete) {
        return statuts.changer(IdentiteUtilisateur.depuis(jwt).subject(),
                Uuids.parse(subject).orElseThrow(SujetInvalideException::new), requete.valeur());
    }
}
