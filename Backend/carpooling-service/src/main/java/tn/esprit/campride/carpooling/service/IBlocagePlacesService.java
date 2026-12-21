package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.dto.BlocageRequestDTO;
import tn.esprit.campride.carpooling.dto.BlocageResponseDTO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public interface IBlocagePlacesService {

    /** {@code cree} is false when an identical active hold already existed (idempotent retry). */
    record Resultat(BlocageResponseDTO blocage, boolean cree) {
    }

    Resultat bloquerPlaces(@NotNull UUID trajetId, @NotNull @Valid BlocageRequestDTO dto);
}
