package tn.esprit.campride.user.controller;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.user.dto.InscriptionRequestDTO;
import tn.esprit.campride.user.dto.ModificationProfilRequestDTO;
import tn.esprit.campride.user.dto.ProfilResponseDTO;
import tn.esprit.campride.user.exception.SujetInvalideException;
import tn.esprit.campride.user.security.Autorisations;
import tn.esprit.campride.user.security.IdentiteUtilisateur;
import tn.esprit.campride.user.security.Uuids;
import tn.esprit.campride.user.service.InscriptionService;
import tn.esprit.campride.user.service.ProfilService;

import java.net.URI;
import java.util.UUID;

/** Who may call is decided in SecurityConfig; here the identity comes from the token only. */
@RestController
@RequestMapping("/api/utilisateurs")
public class UtilisateurController {

    private final InscriptionService inscriptions;
    private final ProfilService profils;
    private final Autorisations acces;

    public UtilisateurController(InscriptionService inscriptions, ProfilService profils, Autorisations acces) {
        this.inscriptions = inscriptions;
        this.profils = profils;
        this.acces = acces;
    }

    /**
     * A person (the owner or an administrator) gets the profile; any other authorized caller, i.e. a machine, only
     * the verification fields, whatever roles its token carries.
     */
    @GetMapping("/{subject}")
    public Object consulter(@PathVariable String subject, Authentication authentication) {
        UUID cible = Uuids.parse(subject).orElseThrow(SujetInvalideException::new);
        return acces.estHumain(authentication) ? profils.consulter(cible) : profils.verifier(cible);
    }

    /** Only the owner gets here: the profile written is the one of the token's subject. */
    @PatchMapping("/{subject}")
    public ProfilResponseDTO modifier(@AuthenticationPrincipal Jwt jwt,
                                      @Valid @RequestBody ModificationProfilRequestDTO requete) {
        return profils.modifier(IdentiteUtilisateur.depuis(jwt).subject(), requete);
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
