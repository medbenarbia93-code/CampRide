package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetSearchDTO;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.TrajetInvalideException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** "Now" comes only from the injected Clock: departure == now counts as departed, strictly later is upcoming. */
@DataJpaTest
@Import({TrajetServiceImpl.class, OutboxService.class, JacksonAutoConfiguration.class,
        ValidationAutoConfiguration.class})
class TrajetClockBoundaryTest {

    static final LocalDateTime NOW = LocalDateTime.of(2030, 6, 1, 12, 0);

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }
    }

    @MockBean DriverVerificationService driverVerificationService;
    @Autowired TrajetServiceImpl service;
    @Autowired TrajetRepository trajetRepository;
    @Autowired VehiculeRepository vehiculeRepository;
    @Autowired Clock clock;

    private Vehicule vehicule;

    @BeforeEach
    void setUp() {
        vehicule = new Vehicule();
        vehicule.setProprietaireId(UUID.randomUUID());
        vehicule.setMarque("Renault");
        vehicule.setModele("Clio");
        vehicule.setPlaque("123 TUN 4567");
        vehicule.setPlaces(4);
        vehicule = vehiculeRepository.save(vehicule);
    }

    private Trajet trip(LocalDateTime departure) {
        Trajet t = new Trajet();
        t.setConducteurId(vehicule.getProprietaireId());
        t.setVehicule(vehicule);
        t.setDepart("Tunis");
        t.setDestination("Tabarka");
        t.setDateDepart(departure);
        t.setPrixParPlace(new BigDecimal("10.00"));
        t.setPlacesTotales(4);
        t.setPlacesDisponibles(4);
        t.setStatut(StatutTrajet.PUBLIE);
        return trajetRepository.saveAndFlush(t);
    }

    private TrajetUpdateDTO price(String value) {
        TrajetUpdateDTO d = new TrajetUpdateDTO();
        d.setPrixParPlace(new BigDecimal(value));
        return d;
    }

    @Test
    void injectedClockIsTheDefaultZoneClock_soDateTimeColumnsKeepTheirMeaning() {
        assertThat(clock.getZone()).isEqualTo(ZoneId.systemDefault());
        assertThat(LocalDateTime.now(clock)).isEqualTo(NOW);
    }

    @Test
    void search_listsOnlyTripsDepartingStrictlyAfterNow() {
        trip(NOW.minusSeconds(1));
        trip(NOW);
        Trajet next = trip(NOW.plusNanos(1000));

        assertThat(service.rechercherTrajets(new TrajetSearchDTO())).singleElement()
                .satisfies(r -> assertThat(r.getId()).isEqualTo(next.getId()));
    }

    @Test
    void modification_andCancellation_treatDepartureAtNowAsDeparted() {
        UUID driver = vehicule.getProprietaireId();
        Trajet past = trip(NOW.minusSeconds(1));
        Trajet exactly = trip(NOW);
        Trajet future = trip(NOW.plusNanos(1000));

        for (Trajet departed : new Trajet[] {past, exactly}) {
            assertThatThrownBy(() -> service.modifierTrajet(departed.getId(), driver, price("11")))
                    .isInstanceOf(TrajetStatutInvalideException.class);
            assertThatThrownBy(() -> service.annulerTrajet(departed.getId(), driver))
                    .isInstanceOf(TrajetStatutInvalideException.class);
        }
        assertThat(service.modifierTrajet(future.getId(), driver, price("11")).getPrixParPlace())
                .isEqualByComparingTo("11");
        assertThat(service.annulerTrajet(future.getId(), driver).getStatut()).isEqualTo(StatutTrajet.ANNULE);
    }

    @Test
    void newDepartureMustBeStrictlyAfterNow() {
        UUID driver = vehicule.getProprietaireId();
        Trajet t = trip(NOW.plusDays(1));
        TrajetUpdateDTO atNow = new TrajetUpdateDTO();
        atNow.setDateDepart(NOW);

        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, atNow))
                .isInstanceOf(TrajetInvalideException.class);

        TrajetUpdateDTO later = new TrajetUpdateDTO();
        later.setDateDepart(NOW.plusNanos(1000));
        assertThat(service.modifierTrajet(t.getId(), driver, later).getDateDepart()).isEqualTo(NOW.plusNanos(1000));
    }

    @Test
    void publication_requiresDepartureStrictlyAfterNow() {
        UUID driver = vehicule.getProprietaireId();
        TrajetRequestDTO atNow = publication(NOW);
        assertThatThrownBy(() -> service.publierTrajet(driver, atNow)).isInstanceOf(TrajetInvalideException.class);
        assertThat(trajetRepository.count()).isZero();

        assertThat(service.publierTrajet(driver, publication(NOW.plusNanos(1000))).getStatut())
                .isEqualTo(StatutTrajet.PUBLIE);
    }

    private TrajetRequestDTO publication(LocalDateTime departure) {
        TrajetRequestDTO d = new TrajetRequestDTO();
        d.setVehiculeId(vehicule.getId());
        d.setDepart("Tunis");
        d.setDestination("Tabarka");
        d.setDateDepart(departure);
        d.setPrixParPlace(new BigDecimal("15.00"));
        d.setPlacesTotales(3);
        return d;
    }
}
