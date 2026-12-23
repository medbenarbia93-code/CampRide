package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.dto.VehiculeRequestDTO;
import tn.esprit.campride.carpooling.dto.VehiculeResponseDTO;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

@DataJpaTest
@Import({VehiculeServiceImpl.class, ValidationAutoConfiguration.class})
class VehiculeServiceImplTest {

    @Autowired VehiculeServiceImpl service;
    @Autowired VehiculeRepository repository;

    private final UUID owner = UUID.randomUUID();

    @Test
    void ajouterVehiculePersistsTrimmedVehicleWithGeneratedIdAndOwner() {
        VehiculeResponseDTO r = service.ajouterVehicule(owner, request("  Renault ", " Clio", "123 TUN 1 ", 4));

        assertThat(r.getId()).isNotNull();
        assertThat(r.getProprietaireId()).isEqualTo(owner);
        assertThat(r.getMarque()).isEqualTo("Renault");
        assertThat(r.getModele()).isEqualTo("Clio");
        assertThat(r.getPlaque()).isEqualTo("123 TUN 1");
        assertThat(r.getPlaces()).isEqualTo(4);

        Vehicule saved = repository.findById(r.getId()).orElseThrow();
        assertThat(saved.getProprietaireId()).isEqualTo(owner);
        assertThat(saved.getMarque()).isEqualTo("Renault");
    }

    @Test
    void ajouterVehiculeRejectsInvalidData() {
        assertThatThrownBy(() -> service.ajouterVehicule(owner, request(" ", "Clio", "P1", 4)))
                .isInstanceOf(ConstraintViolationException.class);
        assertThatThrownBy(() -> service.ajouterVehicule(owner, request("Renault", "", "P1", 4)))
                .isInstanceOf(ConstraintViolationException.class);
        assertThatThrownBy(() -> service.ajouterVehicule(owner, request("Renault", "Clio", null, 4)))
                .isInstanceOf(ConstraintViolationException.class);
        assertThatThrownBy(() -> service.ajouterVehicule(owner, request("Renault", "Clio", "P1", 0)))
                .isInstanceOf(ConstraintViolationException.class);
        assertThatThrownBy(() -> service.ajouterVehicule(owner, request("Renault", "Clio", "P1", -2)))
                .isInstanceOf(ConstraintViolationException.class);
        assertThat(repository.count()).isZero();
    }

    @Test
    void listerVehiculesReturnsOnlyRequestedOwnersVehicles() {
        UUID other = UUID.randomUUID();
        service.ajouterVehicule(owner, request("Renault", "Clio", "P1", 4));
        service.ajouterVehicule(owner, request("Kia", "Rio", "P2", 5));
        service.ajouterVehicule(other, request("Fiat", "Panda", "P3", 4));

        List<VehiculeResponseDTO> result = service.listerVehicules(owner);

        assertThat(result).hasSize(2);
        assertThat(result).allMatch(v -> v.getProprietaireId().equals(owner));
        assertThat(result).extracting(VehiculeResponseDTO::getPlaque).containsExactlyInAnyOrder("P1", "P2");
    }

    @Test
    void listerVehiculesReturnsEmptyListForOwnerWithoutVehicles() {
        assertThat(service.listerVehicules(UUID.randomUUID())).isEmpty();
    }

    private static VehiculeRequestDTO request(String marque, String modele, String plaque, int places) {
        VehiculeRequestDTO d = new VehiculeRequestDTO();
        d.setMarque(marque);
        d.setModele(modele);
        d.setPlaque(plaque);
        d.setPlaces(places);
        return d;
    }
}
