package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.dto.BlocageRequestDTO;
import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.PlacesInsuffisantesException;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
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
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@DataJpaTest
@Import({BlocagePlacesServiceImpl.class, BlocageExpirationService.class, ValidationAutoConfiguration.class})
class BlocageExpirationServiceTest {

    static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 1, 10, 0);

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }
    }

    @Autowired BlocageExpirationService expiration;
    @Autowired BlocagePlacesServiceImpl blocageService;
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
        t.setPrixParPlace(new BigDecimal("10.00"));
        t.setPlacesTotales(4);
        t.setPlacesDisponibles(dispo);
        t.setStatut(statut);
        return trajetRepository.saveAndFlush(t);
    }

    private BlocagePlaces hold(Trajet t, int places, StatutBlocage statut, LocalDateTime expireAt) {
        BlocagePlaces b = new BlocagePlaces();
        b.setTrajet(t);
        b.setReservationId(UUID.randomUUID());
        b.setNombrePlaces(places);
        b.setPrixTotal(new BigDecimal("10.00").multiply(BigDecimal.valueOf(places)));
        b.setExpireAt(expireAt);
        b.setStatut(statut);
        return blocageRepository.saveAndFlush(b);
    }

    private Trajet reload(Trajet t) {
        return trajetRepository.findById(t.getId()).orElseThrow();
    }

    private StatutBlocage statut(BlocagePlaces b) {
        return blocageRepository.findById(b.getId()).orElseThrow().getStatut();
    }

    @Test
    void expiredHoldRestoresSeatsAndIsKeptForTraceability() {
        Trajet t = trajet(1, StatutTrajet.PUBLIE, NOW.plusDays(1));
        BlocagePlaces b = hold(t, 3, StatutBlocage.ACTIF, NOW.minusMinutes(1));

        assertThat(expiration.expirerPourTrajet(t.getId())).isEqualTo(1);

        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(4);
        assertThat(statut(b)).isEqualTo(StatutBlocage.EXPIRE);
        assertThat(blocageRepository.count()).isEqualTo(1);
    }

    @Test
    void nonExpiredHoldIsUntouchedAndBoundaryIsInclusive() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE, NOW.plusDays(1));
        BlocagePlaces future = hold(t, 1, StatutBlocage.ACTIF, NOW.plusSeconds(1));
        BlocagePlaces exact = hold(t, 1, StatutBlocage.ACTIF, NOW);   // expireAt == now -> expired

        assertThat(expiration.expirerPourTrajet(t.getId())).isEqualTo(1);

        assertThat(statut(future)).isEqualTo(StatutBlocage.ACTIF);
        assertThat(statut(exact)).isEqualTo(StatutBlocage.EXPIRE);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(3);
    }

    @Test
    void confirmedReleasedAndAlreadyExpiredHoldsAreNeverReleased() {
        Trajet t = trajet(1, StatutTrajet.PUBLIE, NOW.plusDays(1));
        BlocagePlaces confirme = hold(t, 1, StatutBlocage.CONFIRME, NOW.minusHours(1));
        BlocagePlaces libere = hold(t, 1, StatutBlocage.LIBERE, NOW.minusHours(1));
        BlocagePlaces expire = hold(t, 1, StatutBlocage.EXPIRE, NOW.minusHours(1));

        assertThat(expiration.expirerPourTrajet(t.getId())).isZero();

        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(1);
        assertThat(statut(confirme)).isEqualTo(StatutBlocage.CONFIRME);
        assertThat(statut(libere)).isEqualTo(StatutBlocage.LIBERE);
        assertThat(statut(expire)).isEqualTo(StatutBlocage.EXPIRE);
    }

    @Test
    void repeatedExecutionRestoresSeatsOnlyOnce() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE, NOW.plusDays(1));
        hold(t, 2, StatutBlocage.ACTIF, NOW.minusMinutes(1));

        assertThat(expiration.expirerPourTrajet(t.getId())).isEqualTo(1);
        assertThat(expiration.expirerPourTrajet(t.getId())).isZero();
        assertThat(expiration.expirerPourTrajet(t.getId())).isZero();

        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(4);
    }

    @Test
    void multipleExpiredHoldsOnOneTripAreAllReleasedAndTotalsAreCapped() {
        Trajet t = trajet(0, StatutTrajet.COMPLET, NOW.plusDays(1));
        hold(t, 1, StatutBlocage.ACTIF, NOW.minusMinutes(3));
        hold(t, 1, StatutBlocage.ACTIF, NOW.minusMinutes(2));
        hold(t, 2, StatutBlocage.ACTIF, NOW.minusMinutes(1));

        assertThat(expiration.expirerPourTrajet(t.getId())).isEqualTo(3);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(4);

        // inconsistent data must never push availability above placesTotales
        Trajet over = trajet(3, StatutTrajet.PUBLIE, NOW.plusDays(1));
        hold(over, 3, StatutBlocage.ACTIF, NOW.minusMinutes(1));
        expiration.expirerPourTrajet(over.getId());
        assertThat(reload(over).getPlacesDisponibles()).isEqualTo(4);
    }

    @Test
    void completTripReopensOnlyWhenSeatsFreeAndDepartureIsFuture() {
        Trajet complet = trajet(0, StatutTrajet.COMPLET, NOW.plusDays(1));
        hold(complet, 4, StatutBlocage.ACTIF, NOW.minusMinutes(1));
        Trajet stillFull = trajet(0, StatutTrajet.COMPLET, NOW.plusDays(1));
        hold(stillFull, 1, StatutBlocage.ACTIF, NOW.minusMinutes(1));
        hold(stillFull, 3, StatutBlocage.CONFIRME, NOW.minusMinutes(1));
        Trajet departed = trajet(0, StatutTrajet.COMPLET, NOW.minusMinutes(5));
        hold(departed, 2, StatutBlocage.ACTIF, NOW.minusMinutes(10));

        expiration.expirerPourTrajet(complet.getId());
        expiration.expirerPourTrajet(stillFull.getId());
        expiration.expirerPourTrajet(departed.getId());

        assertThat(reload(complet).getStatut()).isEqualTo(StatutTrajet.PUBLIE);
        assertThat(reload(stillFull).getStatut()).isEqualTo(StatutTrajet.PUBLIE); // 1 seat came back
        assertThat(reload(stillFull).getPlacesDisponibles()).isEqualTo(1);
        assertThat(reload(departed).getStatut()).isEqualTo(StatutTrajet.COMPLET);  // departed: not reopened
    }

    @Test
    void cancelledAndCompletedTripsStayClosed() {
        Trajet annule = trajet(0, StatutTrajet.ANNULE, NOW.plusDays(1));
        BlocagePlaces h1 = hold(annule, 2, StatutBlocage.ACTIF, NOW.minusMinutes(1));
        Trajet termine = trajet(0, StatutTrajet.TERMINE, NOW.plusDays(1));
        BlocagePlaces h2 = hold(termine, 2, StatutBlocage.ACTIF, NOW.minusMinutes(1));

        expiration.expirerPourTrajet(annule.getId());
        expiration.expirerPourTrajet(termine.getId());

        assertThat(reload(annule).getStatut()).isEqualTo(StatutTrajet.ANNULE);
        assertThat(reload(termine).getStatut()).isEqualTo(StatutTrajet.TERMINE);
        assertThat(statut(h1)).isEqualTo(StatutBlocage.EXPIRE);
        assertThat(statut(h2)).isEqualTo(StatutBlocage.EXPIRE);
    }

    @Test
    void unknownTripIsIgnored() {
        assertThat(expiration.expirerPourTrajet(UUID.randomUUID())).isZero();
    }

    @Test
    void newSeatRequestReconcilesExpiredHoldsBeforeRejectingForCapacity() {
        Trajet t = trajet(0, StatutTrajet.COMPLET, NOW.plusDays(1));
        BlocagePlaces stale = hold(t, 3, StatutBlocage.ACTIF, NOW.minusMinutes(1));

        BlocageRequestDTO dto = new BlocageRequestDTO();
        dto.setReservationId(UUID.randomUUID());
        dto.setNombrePlaces(2);
        var r = blocageService.bloquerPlaces(t.getId(), dto);

        assertThat(r.cree()).isTrue();
        assertThat(statut(stale)).isEqualTo(StatutBlocage.EXPIRE);
        Trajet reloaded = reload(t);
        assertThat(reloaded.getPlacesDisponibles()).isEqualTo(1); // 0 + 3 restored - 2 held
        assertThat(reloaded.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
    }

    @Test
    void stillInsufficientAfterReconciliationIsRejected() {
        Trajet t = trajet(0, StatutTrajet.COMPLET, NOW.plusDays(1));
        hold(t, 1, StatutBlocage.ACTIF, NOW.minusMinutes(1));   // frees 1
        hold(t, 3, StatutBlocage.ACTIF, NOW.plusMinutes(5));    // still valid

        BlocageRequestDTO dto = new BlocageRequestDTO();
        dto.setReservationId(UUID.randomUUID());
        dto.setNombrePlaces(2);

        assertThatThrownBy(() -> blocageService.bloquerPlaces(t.getId(), dto))
                .isInstanceOf(PlacesInsuffisantesException.class);
    }

    @Test
    void sharedSeatRestoration_capsAtCapacityAndReopensOnlyStrictlyBeforeDeparture() {
        Trajet departingNow = trajet(0, StatutTrajet.COMPLET, NOW);
        BlocageExpirationService.restituerPlaces(departingNow, 2, NOW);
        assertThat(departingNow.getPlacesDisponibles()).isEqualTo(2);
        assertThat(departingNow.getStatut()).isEqualTo(StatutTrajet.COMPLET); // departure == now: already departed

        Trajet departingSoon = trajet(0, StatutTrajet.COMPLET, NOW.plusNanos(1));
        BlocageExpirationService.restituerPlaces(departingSoon, 1, NOW);
        assertThat(departingSoon.getStatut()).isEqualTo(StatutTrajet.PUBLIE);

        Trajet capped = trajet(3, StatutTrajet.PUBLIE, NOW.plusDays(1));
        BlocageExpirationService.restituerPlaces(capped, 10, NOW);
        assertThat(capped.getPlacesDisponibles()).isEqualTo(4);

        Trajet stillFull = trajet(0, StatutTrajet.COMPLET, NOW.plusDays(1));
        BlocageExpirationService.restituerPlaces(stillFull, 0, NOW);
        assertThat(stillFull.getStatut()).isEqualTo(StatutTrajet.COMPLET); // nothing restored: stays full

        Trajet cancelled = trajet(0, StatutTrajet.ANNULE, NOW.plusDays(1));
        BlocageExpirationService.restituerPlaces(cancelled, 2, NOW);
        assertThat(cancelled.getStatut()).isEqualTo(StatutTrajet.ANNULE); // never reopened
    }

    @Test
    void holdExpiringExactlyNow_isExpired_oneNanoLaterIsNot() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE, NOW.plusDays(1));
        BlocagePlaces due = hold(t, 1, StatutBlocage.ACTIF, NOW);
        BlocagePlaces live = hold(t, 1, StatutBlocage.ACTIF, NOW.plusNanos(1));

        assertThat(expiration.expirerPourTrajet(t.getId())).isEqualTo(1);

        assertThat(statut(due)).isEqualTo(StatutBlocage.EXPIRE);
        assertThat(statut(live)).isEqualTo(StatutBlocage.ACTIF);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(3);
    }

    @Test
    void blockingExactlyAtDeparture_isRefused_oneNanoBeforeIsAllowed() {
        Trajet departing = trajet(2, StatutTrajet.PUBLIE, NOW);
        assertThatThrownBy(() -> blocageService.bloquerPlaces(departing.getId(), request(1)))
                .isInstanceOf(TrajetStatutInvalideException.class);
        Trajet upcoming = trajet(2, StatutTrajet.PUBLIE, NOW.plusNanos(1));
        assertThat(blocageService.bloquerPlaces(upcoming.getId(), request(1)).cree()).isTrue();
    }

    private BlocageRequestDTO request(int places) {
        BlocageRequestDTO d = new BlocageRequestDTO();
        d.setReservationId(UUID.randomUUID());
        d.setNombrePlaces(places);
        return d;
    }
}
