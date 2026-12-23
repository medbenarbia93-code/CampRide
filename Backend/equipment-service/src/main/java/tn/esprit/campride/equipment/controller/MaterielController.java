package tn.esprit.campride.equipment.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.equipment.dto.Dtos.BesoinRequest;
import tn.esprit.campride.equipment.dto.Dtos.BesoinResponse;
import tn.esprit.campride.equipment.dto.Dtos.ContributionRequest;
import tn.esprit.campride.equipment.dto.Dtos.ContributionResponse;
import tn.esprit.campride.equipment.service.BesoinService;
import tn.esprit.campride.equipment.service.ContributionService;

import java.util.List;
import java.util.UUID;

@RestController
public class MaterielController {

    private final BesoinService besoins;
    private final ContributionService contributions;

    public MaterielController(BesoinService besoins, ContributionService contributions) {
        this.besoins = besoins;
        this.contributions = contributions;
    }

    @PostMapping("/api/sorties/{sortieId}/besoins-materiel")
    @ResponseStatus(HttpStatus.CREATED)
    public BesoinResponse ajouter(@PathVariable UUID sortieId, @Valid @RequestBody BesoinRequest requete,
                                  @AuthenticationPrincipal Jwt jwt) {
        return besoins.ajouter(sortieId, Appelant.id(jwt), requete);
    }

    @GetMapping("/api/sorties/{sortieId}/besoins-materiel")
    public List<BesoinResponse> lister(@PathVariable UUID sortieId, @AuthenticationPrincipal Jwt jwt) {
        return besoins.lister(sortieId, Appelant.id(jwt), false);
    }

    @GetMapping("/api/sorties/{sortieId}/besoins-materiel/restants")
    public List<BesoinResponse> restants(@PathVariable UUID sortieId, @AuthenticationPrincipal Jwt jwt) {
        return besoins.lister(sortieId, Appelant.id(jwt), true);
    }

    @DeleteMapping("/api/besoins-materiel/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void supprimer(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        besoins.supprimer(id, Appelant.id(jwt));
    }

    @PostMapping("/api/besoins-materiel/{id}/contributions")
    @ResponseStatus(HttpStatus.CREATED)
    public ContributionResponse contribuer(@PathVariable UUID id, @Valid @RequestBody ContributionRequest requete,
                                           @AuthenticationPrincipal Jwt jwt) {
        return contributions.declarer(id, Appelant.id(jwt), requete);
    }

    @PatchMapping("/api/contributions/{id}")
    public ContributionResponse modifier(@PathVariable UUID id, @Valid @RequestBody ContributionRequest requete,
                                         @AuthenticationPrincipal Jwt jwt) {
        return contributions.modifier(id, Appelant.id(jwt), requete);
    }

    @DeleteMapping("/api/contributions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retirer(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        contributions.retirer(id, Appelant.id(jwt));
    }
}
