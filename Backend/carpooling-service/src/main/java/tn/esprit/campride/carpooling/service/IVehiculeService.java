package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.dto.VehiculeRequestDTO;
import tn.esprit.campride.carpooling.dto.VehiculeResponseDTO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public interface IVehiculeService {

    VehiculeResponseDTO ajouterVehicule(@NotNull UUID proprietaireId, @NotNull @Valid VehiculeRequestDTO dto);

    List<VehiculeResponseDTO> listerVehicules(@NotNull UUID proprietaireId);
}
