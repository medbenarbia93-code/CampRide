package tn.esprit.campride.carpooling.mysql;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.exception.TrajetModificationBloqueeException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService;
import tn.esprit.campride.carpooling.service.ITrajetService;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A trip changes while its modification waits for the driver verification: on MySQL (REPEATABLE READ, real row locks)
 * the write phase must see the committed changes, and the waiting request must hold no lock.
 */
class MySqlTripModificationIT {

    private static ConcurrencyEnv env;

    @BeforeAll
    static void start() {
        env = new ConcurrencyEnv();
    }

    @AfterAll
    static void stop() {
        env.close();
    }

    @AfterEach
    void releaseHook() {
        StartupSupport.duringVerification = () -> { };
    }

    private static CompletableFuture<?> modifyWhile(Trajet trip, TrajetUpdateDTO change, Runnable meanwhile)
            throws InterruptedException {
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        StartupSupport.duringVerification = () -> {
            waiting.countDown();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        CompletableFuture<?> modification = CompletableFuture.supplyAsync(() -> env.bean(ITrajetService.class)
                .modifierTrajet(trip.getId(), trip.getConducteurId(), change));
        try {
            assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();
            meanwhile.run(); // would fail on the 5 s lock wait if the waiting request held the trip row
            assertThat(modification).isNotDone();
        } finally {
            release.countDown();
        }
        return modification;
    }

    private static void block(Trajet trip, int seats) {
        env.bean(IBlocagePlacesService.class)
                .bloquerPlaces(trip.getId(), ConcurrencyEnv.req(UUID.randomUUID(), seats));
    }

    private static TrajetUpdateDTO price(String value) {
        TrajetUpdateDTO dto = new TrajetUpdateDTO();
        dto.setPrixParPlace(new BigDecimal(value));
        return dto;
    }

    private static TrajetUpdateDTO seats(int total) {
        TrajetUpdateDTO dto = new TrajetUpdateDTO();
        dto.setPlacesTotales(total);
        return dto;
    }

    private static int count(String sql, Trajet trip) {
        return env.verify.queryForObject(sql, Integer.class, trip.getId().toString());
    }

    @Test
    void seatsBlockedDuringVerification_areSeenByTheWrite() throws Exception {
        Trajet priced = env.trajet(3);
        CompletableFuture<?> refused = modifyWhile(priced, price("20.00"), () -> block(priced, 2));
        assertThatThrownBy(() -> refused.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(TrajetModificationBloqueeException.class);
        assertThat(count("select prix_par_place = 10 from trajet where id = ?", priced)).isEqualTo(1);

        Trajet grown = env.trajet(3);
        modifyWhile(grown, seats(4), () -> block(grown, 2)).get(20, TimeUnit.SECONDS);
        assertThat(env.seats(grown.getId())).isEqualTo(2);
        assertThat(env.heldSeats(grown.getId())).isEqualTo(2);
    }

    @Test
    void cancellationDuringVerification_isSeenByTheWrite() throws Exception {
        Trajet trip = env.trajet(3);
        CompletableFuture<?> refused = modifyWhile(trip, price("20.00"), () ->
                env.bean(ITrajetService.class).annulerTrajet(trip.getId(), trip.getConducteurId()));

        assertThatThrownBy(() -> refused.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(TrajetStatutInvalideException.class);
        assertThat(env.statut(trip.getId())).isEqualTo("ANNULE");
        assertThat(count("select prix_par_place = 10 from trajet where id = ?", trip)).isEqualTo(1);
    }
}
