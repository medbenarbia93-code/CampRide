package tn.esprit.campride.user.controller;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.user.dto.InscriptionRequestDTO;
import tn.esprit.campride.user.dto.ProfilResponseDTO;
import tn.esprit.campride.user.security.IdentiteUtilisateur;
import tn.esprit.campride.user.service.InscriptionService;

import java.net.URI;

/** Who may call is decided in SecurityConfig; here the identity comes from the token only. */
@RestController
@RequestMapping("/api/utilisateurs")
public class UtilisateurController {

    private final InscriptionService inscriptions;

    public UtilisateurController(InscriptionService inscriptions) {
        this.inscriptions = inscriptions;
    }

    @PostMapping
    public ResponseEntity<ProfilResponseDTO> inscrire(@AuthenticationPrincipal Jwt jwt,
                                                     @Valid @RequestBody(required = false)
                                                     InscriptionRequestDTO requete) {
        ProfilResponseDTO profil = inscriptions.inscrire(IdentiteUtilisateur.depuis(jwt),
                requete == null ? null : requete.getTelephone());
        return ResponseEntity.created(URI.create("/api/utilisateurs/" + profil.keycloakSubject())).body(profil);
    }
}
