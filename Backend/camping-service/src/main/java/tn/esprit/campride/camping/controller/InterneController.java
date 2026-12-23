package tn.esprit.campride.camping.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.camping.dto.Dtos.MembreInterne;
import tn.esprit.campride.camping.dto.Dtos.OrganisateurInterne;
import tn.esprit.campride.camping.service.SortieService;

import java.util.UUID;

/** For Equipment and Communication only; never routed by the Gateway. */
@RestController
public class InterneController {

    private final SortieService sorties;

    public InterneController(SortieService sorties) {
        this.sorties = sorties;
    }

    @GetMapping("/internal/sorties/{outingId}/membres/{userId}")
    public MembreInterne membre(@PathVariable UUID outingId, @PathVariable UUID userId) {
        return sorties.membre(outingId, userId);
    }

    @GetMapping("/internal/sorties/{outingId}/organisateur")
    public OrganisateurInterne organisateur(@PathVariable UUID outingId) {
        return sorties.organisateur(outingId);
    }
}
