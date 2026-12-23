package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import tn.esprit.campride.carpooling.config.ClockConfig;
import tn.esprit.campride.carpooling.dto.BlocageRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.TrajetModificationBloqueeException;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.time.LocalDateTime;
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
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Trip edit versus seat blocking, both serialized by the trip row lock. Each execution order is forced with
 * latches placed at the last step of the transaction that must win the lock: no sleeps.
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({TrajetServiceImpl.class, BlocagePlacesServiceImpl.class, BlocageExpirationService.class, OutboxService.class,
        ClockConfig.class, JacksonAutoConfiguration.class, ValidationAutoConfiguration.class})
class TrajetModificationConcurrencyTest {

    @MockBean DriverVerificationService driverVerificationService;
    @Autowired TrajetServiceImpl trajetService;
    @Autowired BlocagePlacesServiceImpl blocageService;
    @SpyBean TrajetRepository trajetRepository;
    @SpyBean BlocagePlacesRepository blocageRepository;
    @Autowired VehiculeRepository vehiculeRepository;
    @PersistenceContext EntityManager entityManager;

    private Vehicule vehicule;
    private Trajet trajet;

    @BeforeEach
    void setUp() {
        vehicule = new Vehicule();
        vehicule.setProprietaireId(UUID.randomUUID());
        vehicule.setMarque("Renault");
        vehicule.setModele("Clio");
        vehicule.setPlaque("123 TUN 4567");
        vehicule.setPlaces(4);
        vehicule = vehiculeRepository.save(vehicule);
        trajet = new Trajet();
        trajet.setConducteurId(vehicule.getProprietaireId());
        trajet.setVehicule(vehicule);
        trajet.setDepart("Tunis");
        trajet.setDestination("Tabarka");
        trajet.setDateDepart(LocalDateTime.now().plusDays(3));
        trajet.setPrixParPlace(new BigDecimal("10.00"));
        trajet.setPlacesTotales(4);
        trajet.setPlacesDisponibles(4);
        trajet.setStatut(StatutTrajet.PUBLIE);
        trajet = trajetRepository.save(trajet);
    }

    @AfterEach
    void cleanUp() {
        reset(trajetRepository, blocageRepository);
        blocageRepository.deleteAll();
        trajetRepository.deleteAll();
        vehiculeRepository.deleteAll();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Object attempt(Callable<Object> task) {
        try {
            return task.call();
        } catch (Throwable e) {
            return e;
        }
    }

    private BlocageRequestDTO request(int places) {
        BlocageRequestDTO dto = new BlocageRequestDTO();
        dto.setReservationId(UUID.randomUUID());
        dto.setNombrePlaces(places);
        return dto;
    }

    private TrajetUpdateDTO newPrice() {
        TrajetUpdateDTO dto = new TrajetUpdateDTO();
        dto.setPrixParPlace(new BigDecimal("20.00"));
        return dto;
    }

    @Test
    void seatBlockingCommittingFirst_rejectsTheEdit() throws Exception {
        CountDownLatch holdsTripLock = new CountDownLatch(1);
        CountDownLatch editStarted = new CountDownLatch(1);
        // the hold insert is the blocking transaction's last step, still under the trip lock
        doAnswer(inv -> {
            holdsTripLock.countDown();
            await(editStarted);
            BlocagePlaces hold = inv.getArgument(0);
            entityManager.persist(hold);
            entityManager.flush();
            return hold;
        }).when(blocageRepository).saveAndFlush(any(BlocagePlaces.class));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> block = pool.submit(() -> attempt(() -> blocageService.bloquerPlaces(trajet.getId(), request(2))));
            Future<Object> edit = pool.submit(() -> attempt(() -> {
                await(holdsTripLock);
                editStarted.countDown();
                return trajetService.modifierTrajet(trajet.getId(), vehicule.getProprietaireId(), newPrice());
            }));

            assertThat(block.get(30, TimeUnit.SECONDS)).isInstanceOf(IBlocagePlacesService.Resultat.class);
            assertThat(edit.get(30, TimeUnit.SECONDS)).isInstanceOf(TrajetModificationBloqueeException.class);
        } finally {
            pool.shutdownNow();
        }

        Trajet r = trajetRepository.findById(trajet.getId()).orElseThrow();
        assertThat(r.getPrixParPlace()).isEqualByComparingTo("10.00");
        assertThat(r.getPlacesDisponibles()).isEqualTo(2);
        List<BlocagePlaces> holds = blocageRepository.findAll();
        assertThat(holds).singleElement().satisfies(h -> {
            assertThat(h.getStatut()).isEqualTo(StatutBlocage.ACTIF);
            assertThat(h.getPrixTotal()).isEqualByComparingTo("20.00"); // 2 seats at the price in force
        });
    }

    @Test
    void editCommittingFirst_thenSeatBlockingUsesTheNewPrice_andSeatsStayConsistent() throws Exception {
        CountDownLatch editHoldsTripLock = new CountDownLatch(1);
        CountDownLatch blockStarted = new CountDownLatch(1);
        doAnswer(inv -> {
            editHoldsTripLock.countDown();
            await(blockStarted);
            return entityManager.merge(inv.getArgument(0)); // what save() does for a managed trip
        }).when(trajetRepository).save(any(Trajet.class));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> edit = pool.submit(() -> attempt(() ->
                    trajetService.modifierTrajet(trajet.getId(), vehicule.getProprietaireId(), newPrice())));
            Future<Object> block = pool.submit(() -> attempt(() -> {
                await(editHoldsTripLock);
                blockStarted.countDown();
                return blocageService.bloquerPlaces(trajet.getId(), request(3));
            }));

            assertThat(edit.get(30, TimeUnit.SECONDS)).isNotInstanceOf(Throwable.class);
            assertThat(block.get(30, TimeUnit.SECONDS)).isInstanceOf(IBlocagePlacesService.Resultat.class);
        } finally {
            pool.shutdownNow();
        }

        Trajet r = trajetRepository.findById(trajet.getId()).orElseThrow();
        assertThat(r.getPrixParPlace()).isEqualByComparingTo("20.00");
        assertThat(r.getPlacesDisponibles()).isEqualTo(1);
        assertThat(blocageRepository.findAll()).singleElement().satisfies(h ->
                assertThat(h.getPrixTotal()).isEqualByComparingTo("60.00")); // 3 seats at the new price, never the old
    }
}
