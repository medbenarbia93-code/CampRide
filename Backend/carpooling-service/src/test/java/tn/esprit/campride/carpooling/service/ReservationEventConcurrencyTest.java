package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.EvenementTraite;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.EvenementReservationRejeteException;
import tn.esprit.campride.carpooling.messaging.ReservationCancelledEvent;
import tn.esprit.campride.carpooling.messaging.ReservationConfirmedEvent;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.EvenementTraiteRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import tn.esprit.campride.carpooling.service.ReservationEventService.Resultat;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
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
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Committed fixtures, independent transactions, latch-synchronized threads, fixed Clock, no sleeps. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({ReservationEventService.class, BlocageExpirationService.class, OutboxService.class, JacksonAutoConfiguration.class})
class ReservationEventConcurrencyTest {

    static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 1, 10, 0);

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }
    }

    @Autowired ReservationEventService service;
    @Autowired BlocageExpirationService expiration;
    @Autowired TrajetRepository trajetRepository;
    @Autowired BlocagePlacesRepository blocageRepository;
    @Autowired VehiculeRepository vehiculeRepository;
    @SpyBean EvenementTraiteRepository evenementRepository;
    @Autowired PlatformTransactionManager txManager;
    @PersistenceContext EntityManager entityManager;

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
        evenementRepository.deleteAll();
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

    private ReservationCancelledEvent cancelled(UUID eventId, BlocagePlaces b, UUID tripId) {
        return new ReservationCancelledEvent(eventId, Instant.now(), b.getReservationId(), tripId,
                b.getNombrePlaces(), null);
    }

    private int dispo(Trajet t) {
        return trajetRepository.findById(t.getId()).orElseThrow().getPlacesDisponibles();
    }

    private StatutBlocage statut(BlocagePlaces b) {
        return blocageRepository.findById(b.getId()).orElseThrow().getStatut();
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
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentDuplicateDeliveries_restoreSeatsExactlyOnce() throws Exception {
        for (int round = 0; round < 3; round++) {
            Trajet t = trajet(2);
            BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
            UUID eventId = UUID.randomUUID();
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                tasks.add(() -> service.annuler(cancelled(eventId, b, t.getId())));
            }

            List<Object> results = race(tasks);

            assertThat(results).allSatisfy(r -> assertThat(r)
                    .satisfiesAnyOf(x -> assertThat(x).isIn(Resultat.LIBERE, Resultat.DOUBLON),
                            x -> assertThat(x).isInstanceOf(DataIntegrityViolationException.class)));
            assertThat(results).filteredOn(r -> r == Resultat.LIBERE).hasSize(1);
            assertThat(dispo(t)).isEqualTo(4);
            assertThat(statut(b)).isEqualTo(StatutBlocage.LIBERE);
            assertThat(evenementRepository.existsByEventId(eventId)).isTrue();
        }
    }

    @Test
    void differentEventIdsForTheSameCancellation_restoreSeatsOnce() throws Exception {
        Trajet t = trajet(2);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> service.annuler(cancelled(UUID.randomUUID(), b, t.getId())));
        }

        List<Object> results = race(tasks);

        assertThat(results).filteredOn(r -> r == Resultat.LIBERE).hasSize(1);
        assertThat(results).filteredOn(r -> r == Resultat.IGNORE).hasSize(3);
        assertThat(dispo(t)).isEqualTo(4);
    }

    @Test
    void cancellationRacingExpiration_restoresSeatsOnce() throws Exception {
        for (int round = 0; round < 3; round++) {
            Trajet t = trajet(2);
            BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.minusSeconds(1)); // due for expiration
            List<Callable<Object>> tasks = List.of(
                    () -> service.annuler(cancelled(UUID.randomUUID(), b, t.getId())),
                    () -> expiration.expirerPourTrajet(t.getId()));

            race(tasks);

            assertThat(dispo(t)).isEqualTo(4);
            assertThat(statut(b)).isIn(StatutBlocage.LIBERE, StatutBlocage.EXPIRE);
        }
    }

    @Test
    void confirmationRacingExpiration_neverConfirmsAnExpiredHold() throws Exception {
        Trajet t = trajet(2);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.minusSeconds(1));
        List<Callable<Object>> tasks = List.of(
                () -> service.confirmer(new ReservationConfirmedEvent(UUID.randomUUID(), Instant.now(),
                        b.getReservationId(), t.getId())),
                () -> expiration.expirerPourTrajet(t.getId()));

        List<Object> results = race(tasks);

        assertThat(results.get(0)).isEqualTo(Resultat.REJETE_TARDIF);
        assertThat(statut(b)).isEqualTo(StatutBlocage.EXPIRE);
        assertThat(dispo(t)).isEqualTo(4);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** What the driver's cancellation does: trip row locked first, status changed, committed. */
    private void cancelTripInTransaction(Trajet t, Runnable whileLocked) {
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            Trajet locked = trajetRepository.findByIdForUpdate(t.getId()).orElseThrow();
            whileLocked.run();
            locked.setStatut(StatutTrajet.ANNULE);
            trajetRepository.saveAndFlush(locked);
        });
    }

    private Object attempt(Callable<Object> task) {
        try {
            return task.call();
        } catch (Throwable e) {
            return e;
        }
    }

    @Test
    void tripCancellationCommittingFirst_rejectsTheConfirmation_andKeepsSeatsConsistent() throws Exception {
        Trajet t = trajet(2);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        ReservationConfirmedEvent e = new ReservationConfirmedEvent(UUID.randomUUID(), Instant.now(),
                b.getReservationId(), t.getId());
        CountDownLatch tripLocked = new CountDownLatch(1);
        CountDownLatch confirmStarted = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> cancel = pool.submit(() -> attempt(() -> {
                cancelTripInTransaction(t, () -> {
                    tripLocked.countDown();
                    await(confirmStarted); // the confirmation is in flight while the trip lock is held
                });
                return "cancelled";
            }));
            Future<Object> confirm = pool.submit(() -> attempt(() -> {
                await(tripLocked);
                confirmStarted.countDown();
                return service.confirmer(e);
            }));

            assertThat(cancel.get(30, TimeUnit.SECONDS)).isEqualTo("cancelled");
            assertThat(confirm.get(30, TimeUnit.SECONDS)).isInstanceOf(EvenementReservationRejeteException.class);
        } finally {
            pool.shutdownNow();
        }

        Trajet r = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.ANNULE);
        assertThat(r.getPlacesDisponibles()).isEqualTo(2);
        assertThat(statut(b)).isEqualTo(StatutBlocage.ACTIF);
        assertThat(evenementRepository.existsByEventId(e.eventId())).isFalse();
    }

    @Test
    void confirmationCommittingFirst_thenTripCancellation_keepsSeatsConsistent() throws Exception {
        Trajet t = trajet(2);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        ReservationConfirmedEvent e = new ReservationConfirmedEvent(UUID.randomUUID(), Instant.now(),
                b.getReservationId(), t.getId());
        CountDownLatch confirmHoldsTripLock = new CountDownLatch(1);
        CountDownLatch cancelStarted = new CountDownLatch(1);
        // the ledger write is the confirmation's last step, still inside its transaction and under the trip lock
        doAnswer(inv -> {
            confirmHoldsTripLock.countDown();
            await(cancelStarted);
            EvenementTraite entry = inv.getArgument(0); // interface method: persist through the same transaction
            entityManager.persist(entry);
            entityManager.flush();
            return entry;
        }).when(evenementRepository).saveAndFlush(any(EvenementTraite.class));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> confirm = pool.submit(() -> attempt(() -> service.confirmer(e)));
            Future<Object> cancel = pool.submit(() -> attempt(() -> {
                await(confirmHoldsTripLock);
                cancelStarted.countDown();
                cancelTripInTransaction(t, () -> { });
                return "cancelled";
            }));

            assertThat(confirm.get(30, TimeUnit.SECONDS)).isEqualTo(Resultat.CONFIRME);
            assertThat(cancel.get(30, TimeUnit.SECONDS)).isEqualTo("cancelled");
        } finally {
            pool.shutdownNow();
            reset(evenementRepository);
        }

        Trajet r = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.ANNULE);
        assertThat(r.getPlacesDisponibles()).isEqualTo(2); // nothing decremented or restored by either side
        assertThat(statut(b)).isEqualTo(StatutBlocage.CONFIRME);
        assertThat(evenementRepository.existsByEventId(e.eventId())).isTrue();
    }

    @Test
    void failedLedgerWrite_rollsBackBusinessChange_andRetrySucceeds() {
        Trajet t = trajet(2);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        UUID eventId = UUID.randomUUID();
        ReservationCancelledEvent e = cancelled(eventId, b, t.getId());
        doThrow(new DataIntegrityViolationException("ledger down")).when(evenementRepository)
                .saveAndFlush(any(EvenementTraite.class));

        assertThatThrownBy(() -> service.annuler(e)).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(dispo(t)).isEqualTo(2);
        assertThat(statut(b)).isEqualTo(StatutBlocage.ACTIF);
        assertThat(evenementRepository.existsByEventId(eventId)).isFalse();

        reset(evenementRepository); // spy delegates to the real repository again
        assertThat(service.annuler(e)).isEqualTo(Resultat.LIBERE); // redelivery
        assertThat(dispo(t)).isEqualTo(4);
        assertThat(service.annuler(e)).isEqualTo(Resultat.DOUBLON);
        assertThat(dispo(t)).isEqualTo(4);
    }
}
