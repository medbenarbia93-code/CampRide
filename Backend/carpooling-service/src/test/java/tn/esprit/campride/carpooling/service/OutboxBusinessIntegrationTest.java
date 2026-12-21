package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import tn.esprit.campride.carpooling.config.ClockConfig;
import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
import tn.esprit.campride.carpooling.entity.OutboxEvent;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutOutbox;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.OperationNonAutoriseeException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.repository.EtapeRepository;
import tn.esprit.campride.carpooling.repository.OutboxEventRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Outbox rows are created in the same committed transaction as the trip change, or not at all. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({TrajetServiceImpl.class, OutboxService.class, ClockConfig.class, JacksonAutoConfiguration.class,
        ValidationAutoConfiguration.class})
class OutboxBusinessIntegrationTest {

    @Autowired TrajetServiceImpl service;
    @Autowired TrajetRepository trajetRepository;
    @Autowired EtapeRepository etapeRepository;
    @Autowired VehiculeRepository vehiculeRepository;
    @Autowired ObjectMapper mapper;
    @SpyBean OutboxEventRepository outboxRepository;
    @MockBean DriverVerificationService verification;

    private UUID driver;
    private Vehicule vehicule;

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
        reset(outboxRepository);
        outboxRepository.deleteAll();
        etapeRepository.deleteAll();
        trajetRepository.deleteAll();
        vehiculeRepository.deleteAll();
    }

    private TrajetRequestDTO request(UUID sortieId) {
        TrajetRequestDTO d = new TrajetRequestDTO();
        d.setVehiculeId(vehicule.getId());
        d.setSortieId(sortieId);
        d.setDepart("Tunis");
        d.setDestination("Tabarka");
        d.setDateDepart(LocalDateTime.now().plusDays(2));
        d.setPrixParPlace(new BigDecimal("15.00"));
        d.setPlacesTotales(3);
        return d;
    }

    @Test
    void publication_createsExactlyOneRidePublishedWithTheContractPayload() throws Exception {
        UUID outing = UUID.randomUUID();

        UUID tripId = service.publierTrajet(driver, request(outing)).getId();

        List<OutboxEvent> events = outboxRepository.findAll();
        assertThat(events).hasSize(1);
        OutboxEvent e = events.get(0);
        assertThat(e.getEventType()).isEqualTo("RidePublished");
        assertThat(e.getRoutingKey()).isEqualTo("ride.published");
        assertThat(e.getStatut()).isEqualTo(StatutOutbox.EN_ATTENTE);
        assertThat(e.getAttempts()).isZero();
        assertThat(e.getAggregateId()).isEqualTo(tripId);
        JsonNode json = mapper.readTree(e.getPayload());
        assertThat(json.get("eventId").asText()).isEqualTo(e.getEventId().toString());
        assertThat(json.get("tripId").asText()).isEqualTo(tripId.toString());
        assertThat(json.get("driverId").asText()).isEqualTo(driver.toString());
        assertThat(json.get("outingId").asText()).isEqualTo(outing.toString());
        assertThat(json.get("occurredAt").asText()).endsWith("Z");
    }

    @Test
    void publicationWithoutOuting_omitsOutingId() throws Exception {
        service.publierTrajet(driver, request(null));

        JsonNode json = mapper.readTree(outboxRepository.findAll().get(0).getPayload());
        assertThat(json.has("outingId")).isFalse();
    }

    @Test
    void cancellation_createsRideCancelled_andRepeatedCancellationAddsNothing() {
        UUID tripId = service.publierTrajet(driver, request(null)).getId();

        service.annulerTrajet(tripId, driver);
        assertThatThrownBy(() -> service.annulerTrajet(tripId, driver))
                .isInstanceOf(TrajetStatutInvalideException.class);

        List<OutboxEvent> events = outboxRepository.findAll();
        assertThat(events).extracting(OutboxEvent::getEventType).containsExactlyInAnyOrder("RidePublished", "RideCancelled");
        assertThat(events).filteredOn(o -> o.getEventType().equals("RideCancelled")).singleElement()
                .satisfies(o -> assertThat(o.getRoutingKey()).isEqualTo("ride.cancelled"));
    }

    @Test
    void seatChanges_neverEmitRidePublished() {
        UUID tripId = service.publierTrajet(driver, request(null)).getId();
        TrajetUpdateDTO update = new TrajetUpdateDTO();
        update.setPlacesTotales(4);

        service.modifierTrajet(tripId, driver, update);

        assertThat(outboxRepository.count()).isEqualTo(1);
    }

    @Test
    void failedBusinessTransactions_createNoEvent() {
        UUID other = UUID.randomUUID();
        assertThatThrownBy(() -> service.publierTrajet(other, request(null)))
                .isInstanceOf(OperationNonAutoriseeException.class); // vehicle belongs to someone else
        UUID tripId = service.publierTrajet(driver, request(null)).getId();
        assertThatThrownBy(() -> service.annulerTrajet(tripId, other))
                .isInstanceOf(OperationNonAutoriseeException.class);

        assertThat(outboxRepository.findAll()).extracting(OutboxEvent::getEventType).containsExactly("RidePublished");
    }

    @Test
    void outboxFailureOnPublication_rollsBackTheTrip() {
        doThrow(new DataIntegrityViolationException("outbox down")).when(outboxRepository)
                .saveAndFlush(any(OutboxEvent.class));

        assertThatThrownBy(() -> service.publierTrajet(driver, request(null)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(trajetRepository.count()).isZero();
        assertThat(etapeRepository.count()).isZero();
    }

    @Test
    void outboxFailureOnCancellation_leavesTheTripPublished() {
        UUID tripId = service.publierTrajet(driver, request(null)).getId();
        doThrow(new DataIntegrityViolationException("outbox down")).when(outboxRepository)
                .saveAndFlush(any(OutboxEvent.class));

        assertThatThrownBy(() -> service.annulerTrajet(tripId, driver))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(trajetRepository.findById(tripId).orElseThrow().getStatut()).isEqualTo(StatutTrajet.PUBLIE);
        assertThat(outboxRepository.count()).isEqualTo(1);
    }
}
