package tn.esprit.campride.carpooling.controller;

import tn.esprit.campride.carpooling.dto.BlocageRequestDTO;
import tn.esprit.campride.carpooling.dto.BlocageResponseDTO;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Internal endpoint, reserved to Booking Service (see SecurityConfig). */
@RestController
public class BlocagePlacesController {

    private final IBlocagePlacesService blocageService;

    public BlocagePlacesController(IBlocagePlacesService blocageService) {
        this.blocageService = blocageService;
    }

    @PostMapping("/api/trajets/{id}/blocages")
    public ResponseEntity<BlocageResponseDTO> bloquer(@PathVariable UUID id,
                                                      @Valid @RequestBody BlocageRequestDTO dto) {
        IBlocagePlacesService.Resultat r = blocageService.bloquerPlaces(id, dto);
        return ResponseEntity.status(r.cree() ? HttpStatus.CREATED : HttpStatus.OK).body(r.blocage());
    }
}
