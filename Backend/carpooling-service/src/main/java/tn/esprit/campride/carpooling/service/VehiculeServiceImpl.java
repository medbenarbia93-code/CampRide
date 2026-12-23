package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.dto.VehiculeRequestDTO;
import tn.esprit.campride.carpooling.dto.VehiculeResponseDTO;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

@Service
@Validated
@Transactional(readOnly = true)
public class VehiculeServiceImpl implements IVehiculeService {

    private final VehiculeRepository vehiculeRepository;

    public VehiculeServiceImpl(VehiculeRepository vehiculeRepository) {
        this.vehiculeRepository = vehiculeRepository;
    }

    @Override
    @Transactional
    public VehiculeResponseDTO ajouterVehicule(UUID proprietaireId, VehiculeRequestDTO dto) {
        Vehicule v = new Vehicule();
        v.setProprietaireId(proprietaireId);
        v.setMarque(dto.getMarque().trim());
        v.setModele(dto.getModele().trim());
        v.setPlaque(dto.getPlaque().trim());
        v.setPlaces(dto.getPlaces());
        return toDto(vehiculeRepository.save(v));
    }

    @Override
    public List<VehiculeResponseDTO> listerVehicules(UUID proprietaireId) {
        return vehiculeRepository.findByProprietaireId(proprietaireId).stream().map(this::toDto).toList();
    }

    private VehiculeResponseDTO toDto(Vehicule v) {
        VehiculeResponseDTO dto = new VehiculeResponseDTO();
        dto.setId(v.getId());
        dto.setProprietaireId(v.getProprietaireId());
        dto.setMarque(v.getMarque());
        dto.setModele(v.getModele());
        dto.setPlaque(v.getPlaque());
        dto.setPlaces(v.getPlaces());
        return dto;
    }
}
