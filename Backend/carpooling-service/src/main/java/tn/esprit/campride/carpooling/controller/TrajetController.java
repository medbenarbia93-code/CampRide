package tn.esprit.campride.carpooling.controller;

import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetResponseDTO;
import tn.esprit.campride.carpooling.dto.TrajetSearchDTO;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
import tn.esprit.campride.carpooling.security.AuthenticatedUser;
import tn.esprit.campride.carpooling.service.ITrajetService;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/trajets")
public class TrajetController {

    private final ITrajetService trajetService;

    public TrajetController(ITrajetService trajetService) {
        this.trajetService = trajetService;
    }

    @PostMapping
    public ResponseEntity<TrajetResponseDTO> publier(@AuthenticationPrincipal Jwt jwt,
                                                     @Valid @RequestBody TrajetRequestDTO dto) {
        TrajetResponseDTO created = trajetService.publierTrajet(AuthenticatedUser.id(jwt), dto);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(created.getId()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @GetMapping
    public ResponseEntity<List<TrajetResponseDTO>> rechercher(
            @RequestParam(required = false) String depart,
            @RequestParam(required = false) String destination,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Integer places,
            @RequestParam(required = false) UUID sortieId) {
        TrajetSearchDTO filters = new TrajetSearchDTO();
        filters.setDepart(depart);
        filters.setDestination(destination);
        filters.setDate(date);
        filters.setPlaces(places);
        filters.setSortieId(sortieId);
        return ResponseEntity.ok(trajetService.rechercherTrajets(filters));
    }

    @GetMapping("/{id}")
    public ResponseEntity<TrajetResponseDTO> consulter(@PathVariable UUID id) {
        return ResponseEntity.ok(trajetService.consulterTrajet(id));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<TrajetResponseDTO> modifier(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                                      @Valid @RequestBody TrajetUpdateDTO dto) {
        return ResponseEntity.ok(trajetService.modifierTrajet(id, AuthenticatedUser.id(jwt), dto));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> annuler(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        trajetService.annulerTrajet(id, AuthenticatedUser.id(jwt));
        return ResponseEntity.noContent().build();
    }
}
