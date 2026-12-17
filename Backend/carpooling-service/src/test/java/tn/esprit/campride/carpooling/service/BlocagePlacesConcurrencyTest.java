package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import tn.esprit.campride.carpooling.dto.BlocageRequestDTO;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.BlocageConflitException;
import tn.esprit.campride.carpooling.exception.PlacesInsuffisantesException;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * No surrounding test transaction: fixtures are committed and every service call runs in its own
 * transaction, from separate threads released together by a latch (no sleeps).
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({BlocagePlacesServiceImpl.class, BlocageExpirationService.class, ValidationAutoConfiguration.class})
class BlocagePlacesConcurrencyTest {

    static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 1, 10, 0);

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }
    }

    @Autowired BlocagePlacesServiceImpl service;
    @Autowired TrajetRepository trajetRepository;
    @SpyBean BlocagePlacesRepository blocageRepository;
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

    @AfterEach
    void cleanUp() {
        blocageRepository.deleteAll();
        trajetRepository.deleteAll();
        vehiculeRepository.deleteAll();
    }

    private Trajet trajet(int dispo) {
        Trajet t = new Trajet();
        t.setConducteurId(vehicule.getProprietaireId());
        t.setVehicule(vehicule);
        t.setDepart("Tunis");
        t.setDestination("Tabarka");
        t.setDateDepart(NOW.plusDays(1));
        t.setPrixParPlace(new BigDecimal("10.00"));
        t.setPlacesTotales(4);
        t.setPlacesDisponibles(dispo);
        t.setStatut(dispo == 0 ? StatutTrajet.COMPLET : StatutTrajet.PUBLIE);
        return trajetRepository.save(t);
    }

    private BlocageRequestDTO req(UUID reservation, int places) {
        BlocageRequestDTO d = new BlocageRequestDTO();
        d.setReservationId(reservation);
        d.setNombrePlaces(places);
        return d;
    }

    /** Runs all tasks on separate threads, released simultaneously; returns each result or Throwable. */
    private List<Object> race(List<Callable<Object>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        return task.call();
                    } catch (Throwable t) {
                        return t;
                    }
                }));
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> f : futures) {
                outcomes.add(f.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private static long successes(List<Object> outcomes) {
        return outcomes.stream().filter(o -> !(o instanceof Throwable)).count();
    }

    @Test
    void twoSimultaneousRequestsForTheLastSeat_exactlyOneSucceeds() throws Exception {
        for (int round = 0; round < 5; round++) {
            Trajet t = trajet(1);
            List<Object> outcomes = race(List.of(
                    () -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 1)),
                    () -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 1))));

            assertThat(successes(outcomes)).isEqualTo(1);
            assertThat(outcomes).filteredOn(o -> o instanceof Throwable)
                    .singleElement().isInstanceOf(PlacesInsuffisantesException.class);
            Trajet reloaded = trajetRepository.findById(t.getId()).orElseThrow();
            assertThat(reloaded.getPlacesDisponibles()).isZero();
            assertThat(reloaded.getStatut()).isEqualTo(StatutTrajet.COMPLET);
        }
        assertThat(blocageRepository.count()).isEqualTo(5);
    }

    @Test
    void manyRequestsNeverOversellSeats() throws Exception {
        Trajet t = trajet(3);
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            tasks.add(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 1)));
        }

        List<Object> outcomes = race(tasks);

        assertThat(successes(outcomes)).isEqualTo(3);
        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isZero();
        assertThat(blocageRepository.count()).isEqualTo(3);
    }

    @Test
    void concurrentIdenticalRetriesConsumeSeatsOnce() throws Exception {
        Trajet t = trajet(4);
        UUID reservation = UUID.randomUUID();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            tasks.add(() -> service.bloquerPlaces(t.getId(), req(reservation, 2)));
        }

        List<Object> outcomes = race(tasks);

        assertThat(outcomes).allSatisfy(o -> assertThat(o).isNotInstanceOf(Throwable.class));
        List<IBlocagePlacesService.Resultat> results = outcomes.stream()
                .map(o -> (IBlocagePlacesService.Resultat) o).toList();
        assertThat(results).filteredOn(IBlocagePlacesService.Resultat::cree).hasSize(1);
        assertThat(results).extracting(r -> r.blocage().getBlocageId()).containsOnly(results.get(0).blocage().getBlocageId());
        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(2);
        assertThat(blocageRepository.count()).isEqualTo(1);
    }

    @Test
    void sameReservationOnDifferentTripsIsRejectedByTheDatabaseConstraint() throws Exception {
        Trajet a = trajet(4);
        Trajet b = trajet(4);
        UUID reservation = UUID.randomUUID();

        List<Object> outcomes = race(List.of(
                () -> service.bloquerPlaces(a.getId(), req(reservation, 1)),
                () -> service.bloquerPlaces(b.getId(), req(reservation, 1))));

        assertThat(successes(outcomes)).isEqualTo(1);
        assertThat(outcomes).filteredOn(o -> o instanceof Throwable).singleElement()
                .isInstanceOfAny(DataIntegrityViolationException.class, BlocageConflitException.class);
        assertThat(blocageRepository.count()).isEqualTo(1);
        int consumed = (4 - trajetRepository.findById(a.getId()).orElseThrow().getPlacesDisponibles())
                + (4 - trajetRepository.findById(b.getId()).orElseThrow().getPlacesDisponibles());
        assertThat(consumed).isEqualTo(1); // the loser's decrement was rolled back
    }

    @Test
    void failureAfterSeatDecrementRollsBackCompletely() {
        Trajet t = trajet(2);
        doThrow(new IllegalStateException("panne apres decrementation"))
                .when(blocageRepository).saveAndFlush(any());

        assertThatThrownBy(() -> service.bloquerPlaces(t.getId(), req(UUID.randomUUID(), 2)))
                .isInstanceOf(IllegalStateException.class);

        Trajet reloaded = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(reloaded.getPlacesDisponibles()).isEqualTo(2);
        assertThat(reloaded.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
        assertThat(blocageRepository.count()).isZero();
    }
}
