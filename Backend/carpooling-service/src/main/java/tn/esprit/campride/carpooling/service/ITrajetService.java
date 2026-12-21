package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetResponseDTO;
import tn.esprit.campride.carpooling.dto.TrajetSearchDTO;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public interface ITrajetService {

    List<TrajetResponseDTO> rechercherTrajets(TrajetSearchDTO filters);

    TrajetResponseDTO consulterTrajet(UUID id);

    TrajetResponseDTO publierTrajet(@NotNull UUID conducteurId, @NotNull @Valid TrajetRequestDTO dto);

    TrajetResponseDTO modifierTrajet(@NotNull UUID id, @NotNull UUID conducteurId, @NotNull @Valid TrajetUpdateDTO dto);

    TrajetResponseDTO annulerTrajet(@NotNull UUID id, @NotNull UUID conducteurId);
}
