package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.exception.OperationNonAutoriseeException;
import tn.esprit.campride.carpooling.repository.EtapeRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tn.esprit.campride.carpooling.config.ClockConfig;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Runs without a surrounding test transaction, as in production, and cleans up what it commits. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({TrajetServiceImpl.class, OutboxService.class, ClockConfig.class, JacksonAutoConfiguration.class,
        ValidationAutoConfiguration.class})
class TrajetPublicationTransactionTest {

    @Autowired TrajetServiceImpl service;
    @Autowired TrajetRepository trajetRepository;
    @Autowired EtapeRepository etapeRepository;
    @Autowired VehiculeRepository vehiculeRepository;
    @MockBean DriverVerificationService verification;

    private Vehicule vehicule;
    private UUID driver;

    @BeforeEach
    void setUp() {
        driver = UUID.randomUUID();
        vehicule = new Vehicule();
        vehicule.setProprietaireId(driver);
        vehicule.setMarque("Renault");
        vehicule.setModele("Clio");
        vehicule.setPlaque("123 TUN 4567");
        vehicule.setPlaces(4);
        vehicule = vehiculeRepository.save(vehicule);
    }

    @AfterEach
    void cleanUp() {
        etapeRepository.deleteAll();
        trajetRepository.deleteAll();
        vehiculeRepository.deleteAll();
    }

    private TrajetRequestDTO request() {
        TrajetRequestDTO d = new TrajetRequestDTO();
        d.setVehiculeId(vehicule.getId());
        d.setDepart("Tunis");
        d.setDestination("Tabarka");
        d.setDateDepart(LocalDateTime.now().plusDays(2));
        d.setPrixParPlace(new BigDecimal("15.00"));
        d.setPlacesTotales(3);
        return d;
    }

    @Test
    void remoteVerificationRunsOutsideAnyTransactionAndPublicationIsStillPersisted() {
        AtomicBoolean transactionActive = new AtomicBoolean(true);
        AtomicBoolean called = new AtomicBoolean();
        doAnswer(inv -> {
            called.set(true);
            transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(verification).verifierConducteurActif(driver);

        var result = service.publierTrajet(driver, request());

        assertThat(called).isTrue();
        assertThat(transactionActive).isFalse();
        assertThat(trajetRepository.findById(result.getId())).isPresent();
    }

    @Test
    void localConditionsChangedDuringVerificationAreRecheckedInWriteTransaction() {
        doAnswer(inv -> { // vehicle changes hands while the remote call is in flight
            Vehicule v = vehiculeRepository.findById(vehicule.getId()).orElseThrow();
            v.setProprietaireId(UUID.randomUUID());
            vehiculeRepository.save(v);
            return null;
        }).when(verification).verifierConducteurActif(driver);

        assertThatThrownBy(() -> service.publierTrajet(driver, request()))
                .isInstanceOf(OperationNonAutoriseeException.class);
        assertThat(trajetRepository.count()).isZero();
    }
}
