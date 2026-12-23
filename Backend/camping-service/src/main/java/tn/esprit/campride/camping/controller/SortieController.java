package tn.esprit.campride.camping.controller;

import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.camping.dto.Dtos.ParticipationResponse;
import tn.esprit.campride.camping.dto.Dtos.SortieModification;
import tn.esprit.campride.camping.dto.Dtos.SortieRequest;
import tn.esprit.campride.camping.dto.Dtos.SortieResponse;
import tn.esprit.campride.camping.service.ParticipationService;
import tn.esprit.campride.camping.service.SortieService;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/sorties")
public class SortieController {

    private final SortieService sorties;
    private final ParticipationService participations;

    public SortieController(SortieService sorties, ParticipationService participations) {
        this.sorties = sorties;
        this.participations = participations;
    }

    @PostMapping
    public ResponseEntity<SortieResponse> creer(@Valid @RequestBody SortieRequest requete,
                                                @AuthenticationPrincipal Jwt jwt) {
        SortieResponse sortie = sorties.creer(Appelant.id(jwt), requete);
        return ResponseEntity.created(URI.create("/api/sorties/" + sortie.id())).body(sortie);
    }

    @GetMapping
    public List<SortieResponse> rechercher(
            @RequestParam(required = false) String lieu,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateDebut) {
        return sorties.rechercher(lieu, dateDebut);
    }

    @GetMapping("/{id}")
    public SortieResponse consulter(@PathVariable UUID id) {
        return sorties.consulter(id);
    }

    @PatchMapping("/{id}")
    public SortieResponse modifier(@PathVariable UUID id, @Valid @RequestBody SortieModification modification,
                                   @AuthenticationPrincipal Jwt jwt) {
        return sorties.modifier(id, Appelant.id(jwt), modification);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void annuler(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        sorties.annuler(id, Appelant.id(jwt));
    }

    @GetMapping("/{id}/participations")
    public List<ParticipationResponse> participants(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return participations.lister(id, Appelant.id(jwt));
    }

    @PostMapping("/{id}/participations")
    @ResponseStatus(HttpStatus.CREATED)
    public ParticipationResponse rejoindre(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return participations.rejoindre(id, Appelant.id(jwt));
    }

    @DeleteMapping("/{id}/participations/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void quitter(@PathVariable UUID id, @PathVariable UUID userId, @AuthenticationPrincipal Jwt jwt) {
        participations.quitter(id, userId, Appelant.id(jwt));
    }
}
