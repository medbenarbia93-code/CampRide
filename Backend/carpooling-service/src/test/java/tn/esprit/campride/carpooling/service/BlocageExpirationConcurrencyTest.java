package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Committed fixtures, independent transactions, latch-synchronized threads, fixed Clock, no sleeps. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({BlocagePlacesServiceImpl.class, BlocageExpirationService.class, ValidationAutoConfiguration.class})
class BlocageExpirationConcurrencyTest {

    static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 1, 10, 0);

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }
    }

    @Autowired BlocagePlacesServiceImpl blocageService;
    @Autowired BlocageExpirationService expiration;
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

    private BlocagePlaces hold(Trajet t, int places, StatutBlocage statut, LocalDateTime expireAt) {
        BlocagePlaces b = new BlocagePlaces();
        b.setTrajet(t);
        b.setReservationId(UUID.randomUUID());
        b.setNombrePlaces(places);
        b.setPrixTotal(new BigDecimal("10.00").multiply(BigDecimal.valueOf(places)));
        b.setExpireAt(expireAt);
        b.setStatut(statut);
        return blocageRepository.save(b);
    }

    private BlocageRequestDTO req(int places) {
        BlocageRequestDTO d = new BlocageRequestDTO();
        d.setReservationId(UUID.randomUUID());
        d.setNombrePlaces(places);
        return d;
    }

    private long count(UUID trajetId, StatutBlocage statut) {
        return blocageRepository.findAll().stream()
                .filter(b -> b.getTrajet().getId().equals(trajetId) && b.getStatut() == statut).count();
    }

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

    @Test
    void concurrentExpirationWorkersRestoreSeatsExactlyOnce() throws Exception {
        for (int round = 0; round < 3; round++) {
            Trajet t = trajet(1);
            hold(t, 1, StatutBlocage.ACTIF, NOW.minusMinutes(2));
            hold(t, 2, StatutBlocage.ACTIF, NOW.minusMinutes(1));
            List<Callable<Object>> workers = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                workers.add(() -> expiration.expirerPourTrajet(t.getId()));
            }

            List<Object> outcomes = race(workers);

            assertThat(outcomes).allSatisfy(o -> assertThat(o).isInstanceOf(Integer.class));
            assertThat(outcomes.stream().mapToInt(o -> (Integer) o).sum()).isEqualTo(2);
            assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(4);
            assertThat(count(t.getId(), StatutBlocage.EXPIRE)).isEqualTo(2);
        }
    }

    @Test
    void concurrentSchedulerRunsRestoreSeatsExactlyOnce() throws Exception {
        Trajet t = trajet(0);
        hold(t, 4, StatutBlocage.ACTIF, NOW.minusMinutes(1));
        BlocageExpirationScheduler scheduler = new BlocageExpirationScheduler(expiration, 10);

        List<Object> outcomes = race(List.of(scheduler::executer, scheduler::executer, scheduler::executer));

        assertThat(outcomes).allSatisfy(o -> assertThat(o).isInstanceOf(BlocageExpirationScheduler.Bilan.class));
        assertThat(outcomes.stream().mapToInt(o -> ((BlocageExpirationScheduler.Bilan) o).blocages()).sum())
                .isEqualTo(1);
        Trajet reloaded = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(reloaded.getPlacesDisponibles()).isEqualTo(4);
        assertThat(reloaded.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
    }

    @Test
    void concurrentExpirationAndNewSeatRequestsNeverDoubleRestoreOrOversell() throws Exception {
        for (int round = 0; round < 3; round++) {
            Trajet t = trajet(0);                                           // full, held by a stale hold
            BlocagePlaces stale = hold(t, 4, StatutBlocage.ACTIF, NOW.minusMinutes(1));

            List<Object> outcomes = race(List.of(
                    () -> expiration.expirerPourTrajet(t.getId()),
                    () -> expiration.expirerPourTrajet(t.getId()),
                    () -> blocageService.bloquerPlaces(t.getId(), req(3)),
                    () -> blocageService.bloquerPlaces(t.getId(), req(3))));

            List<Object> requests = outcomes.subList(2, 4);
            assertThat(requests.stream().filter(o -> !(o instanceof Throwable)).count()).isEqualTo(1);
            assertThat(requests.stream().filter(o -> o instanceof Throwable).findFirst().orElseThrow())
                    .isInstanceOf(PlacesInsuffisantesException.class);
            Trajet reloaded = trajetRepository.findById(t.getId()).orElseThrow();
            assertThat(reloaded.getPlacesDisponibles()).isEqualTo(1);     // 4 restored once, 3 re-held
            assertThat(reloaded.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
            assertThat(blocageRepository.findById(stale.getId()).orElseThrow().getStatut())
                    .isEqualTo(StatutBlocage.EXPIRE);
            assertThat(count(t.getId(), StatutBlocage.ACTIF)).isEqualTo(1);
        }
    }

    @Test
    void failureRollsBackSeatRestorationAndHoldStateCompletely() {
        Trajet t = trajet(1);
        BlocagePlaces b = hold(t, 3, StatutBlocage.ACTIF, NOW.minusMinutes(1));
        doThrow(new IllegalStateException("panne")).when(blocageRepository).saveAllAndFlush(any());

        assertThatThrownBy(() -> expiration.expirerPourTrajet(t.getId())).isInstanceOf(IllegalStateException.class);

        assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(1);
        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.ACTIF);
    }

    @Test
    void schedulerProcessesAllTripsInBatchesAndSkipsFailingOnes() {
        List<Trajet> trips = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Trajet t = trajet(2);
            hold(t, 2, StatutBlocage.ACTIF, NOW.minusMinutes(1));
            trips.add(t);
        }
        Trajet bad = trips.get(2);
        doThrow(new IllegalStateException("panne ciblee")).when(blocageRepository)
                .findExpiresForUpdate(eq(bad.getId()), any(), any());
        BlocageExpirationScheduler scheduler = new BlocageExpirationScheduler(expiration, 2); // 3 batches

        BlocageExpirationScheduler.Bilan bilan = scheduler.executer();

        assertThat(bilan.echecs()).isEqualTo(1);
        assertThat(bilan.trajets()).isEqualTo(4);
        assertThat(bilan.blocages()).isEqualTo(4);
        for (Trajet t : trips) {
            int expected = t.getId().equals(bad.getId()) ? 2 : 4;
            assertThat(trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(expected);
        }

        // a second pass after the fault clears is idempotent for the healthy trips and fixes the failed one
        org.mockito.Mockito.reset(blocageRepository);
        BlocageExpirationScheduler.Bilan second = scheduler.executer();
        assertThat(second.blocages()).isEqualTo(1);
        assertThat(trajetRepository.findById(bad.getId()).orElseThrow().getPlacesDisponibles()).isEqualTo(4);
    }
}
