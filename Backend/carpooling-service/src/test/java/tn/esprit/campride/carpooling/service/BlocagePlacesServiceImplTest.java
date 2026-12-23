package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.dto.BlocageRequestDTO;
import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.BlocageConflitException;
import tn.esprit.campride.carpooling.exception.PlacesInsuffisantesException;
import tn.esprit.campride.carpooling.exception.TrajetInvalideException;
import tn.esprit.campride.carpooling.exception.TrajetNotFoundException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import jakarta.validation.ConstraintViolationException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@DataJpaTest
@Import({BlocagePlacesServiceImpl.class, BlocageExpirationService.class, ValidationAutoConfiguration.class})
class BlocagePlacesServiceImplTest {

    private static final ZoneId TUNIS = ZoneId.of("Africa/Tunis"); // UTC+1 all year
    static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 1, 10, 0);

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW.atZone(TUNIS).toInstant(), TUNIS);
        }
    }

    @Autowired BlocagePlacesServiceImpl service;
    @Autowired TrajetRepository trajetRepository;
    @Autowired BlocagePlacesRepository blocageRepository;
    @Autowired VehiculeRepository vehiculeRepository;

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

    private Trajet trajet(int dispo, StatutTrajet statut, LocalDateTime depart) {
        Trajet t = new Trajet();
        t.setConducteurId(vehicule.getProprietaireId());
        t.setVehicule(vehicule);
        t.setDepart("Tunis");
        t.setDestination("Tabarka");
        t.setDateDepart(depart);
        t.setPrixParPlace(new BigDecimal("12.50"));
        t.setPlacesTotales(4);
        t.setPlacesDisponibles(dispo);
        t.setStatut(statut);
        return trajetRepository.saveAndFlush(t);
    }

    private Trajet open(int dispo) {
        return trajet(dispo, StatutTrajet.PUBLIE, NOW.plusDays(1));
    }

    private BlocageRequestDTO req(UUID reservation, Integer places) {
        BlocageRequestDTO d = new BlocageRequestDTO();
        d.setReservationId(reservation);
        d.setNombrePlaces(places);
        return d;
    }

    @Test
    void blocksSeatsWithServerSidePriceAndFifteenMinuteExpiry() {
        Trajet t = open(4);
        UUID reservation = UUID.randomUUID();

        var r = service.bloquerPlaces(t.getId(), req(reservation, 3));

        assertThat(r.cree()).isTrue();
        assertThat(r.blocage().getPrixTotal()).isEqualByComparingTo("37.50");
        assertThat(r.blocage().getExpireAt()).as("answered in UTC").isEqualTo(NOW.minusHours(1).plusMinutes(15));
        BlocagePlaces saved = blocageRepository.findById(r.blocage().getBlocageId()).orElseThrow();
        assertThat(saved.getStatut()).isEqualTo(StatutBlocage.ACTIF);
        assertThat(saved.getPrixTotal()).isEqualByComparingTo("37.50");
        assertThat(saved.getNombrePlaces()).isEqualTo(3);
        Trajet reloaded = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(reloaded.getPlacesDisponibles()).isEqualTo(1);
        assertThat(reloaded.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
    }

    @Test
    void takingTheLastSeatsMarksTripComplet() {
        Trajet t = open(2);
        service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 2));

        Trajet reloaded = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(reloaded.getPlacesDisponibles()).isZero();
        assertThat(reloaded.getStatut()).isEqualTo(StatutTrajet.COMPLET);
    }

    @Test
    void insufficientSeatsAreRejectedWithoutSideEffects() {
        Trajet t = open(2);

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 3)))
                .isInstanceOf(PlacesInsuffisantesException.class);

        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(2);
        assertThat(blocageRepository.count()).isZero();
    }

    @Test
    void invalidInputIsRejected() {
        Trajet t = open(4);
        for (Integer bad : new Integer[]{0, -1, null}) {
            assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), bad)))
                    .isInstanceOf(ConstraintViolationException.class);
        }
        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(null, 1)))
                .isInstanceOf(ConstraintViolationException.class);
        assertThatThrownBy(() -> service.bloquerPlaces(UUID.randomUUID(), req(UUID.randomUUID(), 1)))
                .isInstanceOf(TrajetNotFoundException.class);
        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(4);
    }

    @Test
    void cancelledCompletedAndDepartedTripsRejectNewHolds() {
        Trajet annule = trajet(4, StatutTrajet.ANNULE, NOW.plusDays(1));
        Trajet termine = trajet(4, StatutTrajet.TERMINE, NOW.plusDays(1));
        Trajet parti = trajet(4, StatutTrajet.PUBLIE, NOW.minusMinutes(1));
        Trajet departMaintenant = trajet(4, StatutTrajet.PUBLIE, NOW);
        Trajet complet = trajet(0, StatutTrajet.COMPLET, NOW.plusDays(1));

        for (Trajet t : new Trajet[]{annule, termine, parti, departMaintenant}) {
            assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 1)))
                    .isInstanceOf(TrajetStatutInvalideException.class);
        }
        assertThatThrownBy(() -> service.bloquerPlaces(complet.getId(), req(UUID.randomUUID(), 1)))
                .isInstanceOf(PlacesInsuffisantesException.class);
        assertThat(blocageRepository.count()).isZero();
    }

    @Test
    void identicalActiveRetryReturnsOriginalHoldWithoutConsumingSeatsAgain() {
        Trajet t = open(4);
        UUID reservation = UUID.randomUUID();
        var first = service.bloquerPlaces(t.getId(), req(reservation, 2));

        var retry = service.bloquerPlaces(t.getId(), req(reservation, 2));

        assertThat(retry.cree()).isFalse();
        assertThat(retry.blocage().getBlocageId()).isEqualTo(first.blocage().getBlocageId());
        assertThat(retry.blocage().getExpireAt()).isEqualTo(first.blocage().getExpireAt());
        assertThat(retry.blocage().getPrixTotal()).isEqualByComparingTo(first.blocage().getPrixTotal());
        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(2);
        assertThat(blocageRepository.count()).isEqualTo(1);
    }

    @Test
    void retryIsIdempotentEvenWhenThatHoldFilledTheTrip() {
        Trajet t = open(2);
        UUID reservation = UUID.randomUUID();
        var first = service.bloquerPlaces(t.getId(), req(reservation, 2));
        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getStatut()).isEqualTo(StatutTrajet.COMPLET);

        var retry = service.bloquerPlaces(t.getId(), req(reservation, 2));

        assertThat(retry.cree()).isFalse();
        assertThat(retry.blocage().getBlocageId()).isEqualTo(first.blocage().getBlocageId());
    }

    @Test
    void conflictingReservationReuseIsRejected() {
        Trajet t = open(4);
        Trajet other = open(4);
        UUID reservation = UUID.randomUUID();
        service.bloquerPlaces(t.getId(), req(reservation, 2));

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(reservation, 1)))   // other quantity
                .isInstanceOf(BlocageConflitException.class);
        assertThatThrownBy(() -> service.bloquerPlaces(other.getId(), req(reservation, 2))) // other trip
                .isInstanceOf(BlocageConflitException.class);

        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(2);
        assertThat(trajetRepository.findById(other.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(4);
    }

    @Test
    void expiredOrInactiveHoldsCannotBeReusedByReservationId() {
        Trajet t = open(4);
        UUID expired = UUID.randomUUID();
        UUID released = UUID.randomUUID();
        hold(t, expired, StatutBlocage.ACTIF, NOW.minusSeconds(1));   // ACTIF but past expiry
        hold(t, released, StatutBlocage.LIBERE, NOW.plusMinutes(5));

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(expired, 1)))
                .isInstanceOf(BlocageConflitException.class);
        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(released, 1)))
                .isInstanceOf(BlocageConflitException.class);
        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(4);
    }

    @Test
    void retryOnCancelledTripIsRejected() {
        Trajet t = open(4);
        UUID reservation = UUID.randomUUID();
        service.bloquerPlaces(t.getId(), req(reservation, 1));
        Trajet reloaded = trajetRepository.findById(t.getId()).orElseThrow();
        reloaded.setStatut(StatutTrajet.ANNULE);
        trajetRepository.saveAndFlush(reloaded);

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(reservation, 1)))
                .isInstanceOf(TrajetStatutInvalideException.class);
    }

    private void hold(Trajet t, UUID reservation, StatutBlocage statut, LocalDateTime expireAt) {
        BlocagePlaces b = new BlocagePlaces();
        b.setTrajet(t);
        b.setReservationId(reservation);
        b.setNombrePlaces(1);
        b.setPrixTotal(new BigDecimal("12.50"));
        b.setExpireAt(expireAt);
        b.setStatut(statut);
        blocageRepository.saveAndFlush(b);
    }

    // ---------- Phase 8C.1B: prix_total is DECIMAL(12,2), maximum 9999999999.99 ----------

    private Trajet largeTrip(int seats, String price) {
        vehicule.setPlaces(200); // capacity fixtures large enough for the quantities under test
        vehiculeRepository.saveAndFlush(vehicule);
        Trajet t = open(seats);
        t.setPlacesTotales(seats);
        t.setPrixParPlace(new BigDecimal(price));
        return trajetRepository.saveAndFlush(t);
    }

    @Test
    void total_atTheLimitWithMaximumPrice_100SeatsSucceeds() {
        Trajet t = largeTrip(120, "99999999.99");

        var r = service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 100));

        assertThat(r.blocage().getPrixTotal()).isEqualByComparingTo("9999999999.00");
        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(20);
    }

    @Test
    void total_overTheLimit_101SeatsAtMaximumPriceIsRejected() {
        Trajet t = largeTrip(120, "99999999.99");

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 101)))
                .isInstanceOf(TrajetInvalideException.class).hasMessageContaining("10099999998.99");
    }

    @Test
    void total_exactlyTheMaximum_111SeatsSucceeds() {
        Trajet t = largeTrip(111, "90090090.09"); // 111 x 90090090.09 = 9999999999.99

        var r = service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 111));

        assertThat(r.blocage().getPrixTotal()).isEqualByComparingTo("9999999999.99");
        Trajet reloaded = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(reloaded.getPlacesDisponibles()).isZero();
        assertThat(reloaded.getStatut()).isEqualTo(StatutTrajet.COMPLET);
    }

    @Test
    void total_oneCentOverTheMaximum_125SeatsIsRejected() {
        Trajet t = largeTrip(125, "80000000.00"); // 125 x 80000000.00 = 10000000000.00

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 125)))
                .isInstanceOf(TrajetInvalideException.class);
    }

    @Test
    void overflow_leavesSeatsStatusAndHoldsUnchanged_andIdempotencyStillWorks() {
        Trajet t = largeTrip(126, "80000000.00");
        UUID ok = UUID.randomUUID();
        service.bloquerPlaces(t.getId(), req(ok, 1)); // a valid hold already exists

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 125))) // 10000000000.00
                .isInstanceOf(TrajetInvalideException.class);

        Trajet r = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(r.getPlacesDisponibles()).isEqualTo(125);
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
        assertThat(blocageRepository.count()).isEqualTo(1);
        assertThat(service.bloquerPlaces(t.getId(), req(ok, 1)).cree()).isFalse(); // identical retry unaffected
    }

    @Test
    void insufficientSeats_keepPrecedenceOverTheOverflowCheck() {
        Trajet t = largeTrip(100, "99999999.99");

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 101)))
                .isInstanceOf(PlacesInsuffisantesException.class);
    }
}
