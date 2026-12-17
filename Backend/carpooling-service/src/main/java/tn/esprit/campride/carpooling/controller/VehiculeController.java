package tn.esprit.campride.carpooling.controller;

import tn.esprit.campride.carpooling.dto.VehiculeRequestDTO;
import tn.esprit.campride.carpooling.dto.VehiculeResponseDTO;
import tn.esprit.campride.carpooling.exception.OperationNonAutoriseeException;
import tn.esprit.campride.carpooling.security.AuthenticatedUser;
import tn.esprit.campride.carpooling.service.IVehiculeService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
public class VehiculeController {

    private final IVehiculeService vehiculeService;

    public VehiculeController(IVehiculeService vehiculeService) {
        this.vehiculeService = vehiculeService;
    }

    @PostMapping("/api/vehicules")
    public ResponseEntity<VehiculeResponseDTO> ajouter(@AuthenticationPrincipal Jwt jwt,
                                                       @Valid @RequestBody VehiculeRequestDTO dto) {
        VehiculeResponseDTO created = vehiculeService.ajouterVehicule(AuthenticatedUser.id(jwt), dto);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(created.getId()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @GetMapping("/api/utilisateurs/{id}/vehicules")
    public ResponseEntity<List<VehiculeResponseDTO>> lister(@AuthenticationPrincipal Jwt jwt,
                                                            @PathVariable UUID id) {
        if (!AuthenticatedUser.id(jwt).equals(id)) {
            throw new OperationNonAutoriseeException("Acces reserve au proprietaire des vehicules");
        }
        return ResponseEntity.ok(vehiculeService.listerVehicules(id));
    }
}
