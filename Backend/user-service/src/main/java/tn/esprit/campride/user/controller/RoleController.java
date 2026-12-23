package tn.esprit.campride.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.user.dto.AttributionRoleRequestDTO;
import tn.esprit.campride.user.dto.ErrorResponseDTO;
import tn.esprit.campride.user.dto.RolesResponseDTO;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.exception.RoleInconnuException;
import tn.esprit.campride.user.exception.SujetInvalideException;
import tn.esprit.campride.user.security.IdentiteUtilisateur;
import tn.esprit.campride.user.security.Uuids;
import tn.esprit.campride.user.service.RoleService;

import java.net.URI;
import java.util.Arrays;
import java.util.UUID;

/** Who may call is decided in SecurityConfig, and decided again by the service for changes. */
@RestController
@RequestMapping("/api/utilisateurs/{subject}/roles")
@Tag(name = "Roles", description = "Roles metier de user_db. Keycloak n'est pas mis a jour : les jetons ne changent "
        + "qu'apres synchronisation puis renouvellement.")
@SecurityScheme(name = "bearer", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@SecurityRequirement(name = "bearer")
public class RoleController {

    private final RoleService roles;

    public RoleController(RoleService roles) {
        this.roles = roles;
    }

    @GetMapping
    @Operation(summary = "Consulter les roles", description = "Proprietaire (meme suspendu) ou administrateur actif.")
    @ApiResponse(responseCode = "200", description = "Roles de l'utilisateur", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Sujet qui n'est pas un UUID", content = @Content(
            schema = @Schema(implementation = ErrorResponseDTO.class)))
    @ApiResponse(responseCode = "401", description = "Jeton absent ou invalide")
    @ApiResponse(responseCode = "403", description = "Ni proprietaire ni administrateur actif")
    @ApiResponse(responseCode = "404", description = "Profil inconnu (USER_NOT_FOUND)")
    public RolesResponseDTO consulter(@PathVariable String subject) {
        return roles.consulter(sujet(subject));
    }

    @PostMapping
    @Operation(summary = "Attribuer un role", description = "Administrateur actif seulement.")
    @ApiResponse(responseCode = "201", description = "Role attribue", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Sujet, corps ou code de role invalide")
    @ApiResponse(responseCode = "401", description = "Jeton absent ou invalide")
    @ApiResponse(responseCode = "403", description = "Pas un administrateur actif")
    @ApiResponse(responseCode = "404", description = "Profil inconnu (USER_NOT_FOUND)")
    @ApiResponse(responseCode = "409", description = "Role deja attribue")
    public ResponseEntity<RolesResponseDTO> attribuer(@PathVariable String subject,
                                                      @AuthenticationPrincipal Jwt jwt,
                                                      @Valid @RequestBody AttributionRoleRequestDTO requete) {
        RolesResponseDTO resultat = roles.attribuer(appelant(jwt), sujet(subject), requete.role());
        return ResponseEntity.created(URI.create("/api/utilisateurs/" + resultat.keycloakSubject() + "/roles"))
                .body(resultat);
    }

    @DeleteMapping("/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Retirer un role", description = "Administrateur actif seulement.")
    @ApiResponse(responseCode = "204", description = "Role retire")
    @ApiResponse(responseCode = "400", description = "Sujet ou code de role invalide")
    @ApiResponse(responseCode = "401", description = "Jeton absent ou invalide")
    @ApiResponse(responseCode = "403", description = "Pas un administrateur actif")
    @ApiResponse(responseCode = "404", description = "Profil inconnu (USER_NOT_FOUND) ou role non attribue")
    @ApiResponse(responseCode = "409", description = "MEMBRE, ou dernier administrateur actif")
    public void retirer(@PathVariable String subject, @PathVariable String code, @AuthenticationPrincipal Jwt jwt) {
        roles.retirer(appelant(jwt), sujet(subject), role(code));
    }

    private static UUID appelant(Jwt jwt) {
        return IdentiteUtilisateur.depuis(jwt).subject();
    }

    private static UUID sujet(String subject) {
        return Uuids.parse(subject).orElseThrow(SujetInvalideException::new);
    }

    private static CodeRole role(String code) {
        return Arrays.stream(CodeRole.values()).filter(role -> role.name().equals(code)).findFirst()
                .orElseThrow(RoleInconnuException::new);
    }
}
