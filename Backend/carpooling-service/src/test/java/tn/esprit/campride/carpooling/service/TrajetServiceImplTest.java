package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.dto.EtapeRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetResponseDTO;
import tn.esprit.campride.carpooling.dto.TrajetSearchDTO;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Etape;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.OperationNonAutoriseeException;
import tn.esprit.campride.carpooling.exception.TrajetInvalideException;
import tn.esprit.campride.carpooling.exception.TrajetModificationBloqueeException;
import tn.esprit.campride.carpooling.exception.TrajetNotFoundException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.exception.VehiculeNotFoundException;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.EtapeRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;

import tn.esprit.campride.carpooling.exception.ConducteurNonEligibleException;
import tn.esprit.campride.carpooling.exception.ServiceUtilisateurIndisponibleException;
import jakarta.validation.ConstraintViolationException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tn.esprit.campride.carpooling.config.ClockConfig;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;

@DataJpaTest
@Import({TrajetServiceImpl.class, OutboxService.class, ClockConfig.class, JacksonAutoConfiguration.class,
        ValidationAutoConfiguration.class})
class TrajetServiceImplTest {

    @MockBean DriverVerificationService driverVerificationService;
    @Autowired TrajetServiceImpl service;
    @Autowired TrajetRepository trajetRepository;
    @Autowired EtapeRepository etapeRepository;
    @Autowired VehiculeRepository vehiculeRepository;
    @Autowired BlocagePlacesRepository blocageRepository;

    private final UUID sortie = UUID.randomUUID();
    private final LocalDate day = LocalDate.now().plusDays(5);
    private Vehicule vehicule;
    private Trajet match;

    @BeforeEach
    void setUp() {
        vehicule = new Vehicule();
        vehicule.setProprietaireId(UUID.randomUUID());
        vehicule.setMarque("Renault");
        vehicule.setModele("Clio");
        vehicule.setPlaque("123 TUN 4567");
        vehicule.setPlaces(4);
        vehicule = vehiculeRepository.save(vehicule);

        match = trajet("Tunis", "Tabarka", day.atTime(10, 0), 3, StatutTrajet.PUBLIE, sortie);
        trajet("Tunis", "Tabarka", day.atTime(8, 0), 1, StatutTrajet.PUBLIE, sortie);       // too few seats
        trajet("Tunis", "Tabarka", day.atTime(9, 0), 3, StatutTrajet.ANNULE, sortie);       // not PUBLIE
        trajet("Tunis", "Tabarka", LocalDateTime.now().minusDays(1), 3, StatutTrajet.PUBLIE, sortie); // past
        trajet("Sfax", "Tabarka", day.atTime(11, 0), 3, StatutTrajet.PUBLIE, null);         // other city
        trajet("Tunis", "Tabarka", day.plusDays(1).atTime(10, 0), 3, StatutTrajet.PUBLIE, sortie); // other day
    }

    @Test
    void combinedFiltersReturnOnlyMatchingUpcomingPublishedTrip() {
        TrajetSearchDTO f = new TrajetSearchDTO();
        f.setDepart("TUNIS");
        f.setDestination("tabarka");
        f.setDate(day);
        f.setPlaces(2);
        f.setSortieId(sortie);

        List<TrajetResponseDTO> result = service.rechercherTrajets(f);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getId()).isEqualTo(match.getId());
        assertThat(result.get(0).getVehiculeMarque()).isEqualTo("Renault");
    }

    @Test
    void insufficientSeatsYieldsNoResult() {
        TrajetSearchDTO f = new TrajetSearchDTO();
        f.setDate(day);
        f.setPlaces(4);

        assertThat(service.rechercherTrajets(f)).isEmpty();
    }

    @Test
    void noFiltersReturnsUpcomingPublishedOrderedByDate() {
        List<TrajetResponseDTO> result = service.rechercherTrajets(new TrajetSearchDTO());

        assertThat(result).hasSize(4);
        assertThat(result).extracting(TrajetResponseDTO::getDateDepart).isSorted();
        assertThat(result).allMatch(t -> t.getStatut() == StatutTrajet.PUBLIE);
    }

    @Test
    void consulterTrajetReturnsStopsOrderedByOrdre() {
        etape(match, 3, "Beja");
        etape(match, 1, "Bizerte");
        etape(match, 2, "Mateur");

        TrajetResponseDTO dto = service.consulterTrajet(match.getId());

        assertThat(dto.getEtapes()).extracting("ordre").containsExactly(1, 2, 3);
        assertThat(dto.getEtapes()).extracting("ville").containsExactly("Bizerte", "Mateur", "Beja");
    }

    @Test
    void consulterTrajetThrowsWhenMissing() {
        UUID missing = UUID.randomUUID();
        assertThatThrownBy(() -> service.consulterTrajet(missing))
                .isInstanceOf(TrajetNotFoundException.class);
    }

    // ---------- Phase 3C ----------

    @Test
    void publierTrajetCreatesPublishedTripWithOrderedStops() {
        UUID driver = vehicule.getProprietaireId();
        TrajetRequestDTO req = publication(vehicule.getId(), 3);
        req.setSortieId(sortie);
        req.getEtapes().add(stop(2, "Beja", 2));
        req.getEtapes().add(stop(1, "Bizerte", 1));

        TrajetResponseDTO r = service.publierTrajet(driver, req);

        assertThat(r.getId()).isNotNull();
        assertThat(r.getConducteurId()).isEqualTo(driver);
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
        assertThat(r.getPlacesTotales()).isEqualTo(3);
        assertThat(r.getPlacesDisponibles()).isEqualTo(3);
        assertThat(r.getSortieId()).isEqualTo(sortie);
        assertThat(r.getEtapes()).extracting("ville").containsExactly("Bizerte", "Beja");
        assertThat(trajetRepository.findById(r.getId())).isPresent();
        assertThat(etapeRepository.findByTrajetIdOrderByOrdreAsc(r.getId())).hasSize(2);
    }

    @Test
    void publierTrajetVerifiesDriverAndNeverPersistsWhenVerificationFails() {
        UUID driver = vehicule.getProprietaireId();
        long before = trajetRepository.count();

        doThrow(new ConducteurNonEligibleException("suspendu"))
                .when(driverVerificationService).verifierConducteurActif(driver);
        assertThatThrownBy(() -> service.publierTrajet(driver, publication(vehicule.getId(), 3)))
                .isInstanceOf(ConducteurNonEligibleException.class);

        doThrow(new ServiceUtilisateurIndisponibleException("panne", null))
                .when(driverVerificationService).verifierConducteurActif(driver);
        assertThatThrownBy(() -> service.publierTrajet(driver, publication(vehicule.getId(), 3)))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);

        assertThat(trajetRepository.count()).isEqualTo(before);

        doNothing().when(driverVerificationService).verifierConducteurActif(driver);
        service.publierTrajet(driver, publication(vehicule.getId(), 3));
        assertThat(trajetRepository.count()).isEqualTo(before + 1);
    }

    @Test
    void searchAndConsultationDoNotCallUserService() {
        service.rechercherTrajets(new TrajetSearchDTO());
        service.consulterTrajet(match.getId());
        verifyNoInteractions(driverVerificationService);
    }

    @Test
    void publierTrajetRejectsInvalidInput() {
        UUID driver = vehicule.getProprietaireId();

        assertThatThrownBy(() -> service.publierTrajet(UUID.randomUUID(), publication(vehicule.getId(), 2)))
                .isInstanceOf(OperationNonAutoriseeException.class);
        assertThatThrownBy(() -> service.publierTrajet(driver, publication(UUID.randomUUID(), 2)))
                .isInstanceOf(VehiculeNotFoundException.class);
        assertThatThrownBy(() -> service.publierTrajet(driver, publication(vehicule.getId(), 5)))
                .isInstanceOf(TrajetInvalideException.class);

        TrajetRequestDTO sameCity = publication(vehicule.getId(), 2);
        sameCity.setDestination(" tunis ");
        assertThatThrownBy(() -> service.publierTrajet(driver, sameCity)).isInstanceOf(TrajetInvalideException.class);

        TrajetRequestDTO past = publication(vehicule.getId(), 2);
        past.setDateDepart(LocalDateTime.now().minusHours(1));
        assertThatThrownBy(() -> service.publierTrajet(driver, past)).isInstanceOf(ConstraintViolationException.class);

        TrajetRequestDTO negative = publication(vehicule.getId(), 2);
        negative.setPrixParPlace(new BigDecimal("-1"));
        assertThatThrownBy(() -> service.publierTrajet(driver, negative)).isInstanceOf(ConstraintViolationException.class);

        TrajetRequestDTO noSeats = publication(vehicule.getId(), 0);
        assertThatThrownBy(() -> service.publierTrajet(driver, noSeats)).isInstanceOf(ConstraintViolationException.class);

        TrajetRequestDTO badStops = publication(vehicule.getId(), 2);
        badStops.getEtapes().add(stop(1, "Bizerte", 3));
        badStops.getEtapes().add(stop(2, "Beja", 2)); // earlier than stop 1
        assertThatThrownBy(() -> service.publierTrajet(driver, badStops)).isInstanceOf(TrajetInvalideException.class);

        TrajetRequestDTO dupStops = publication(vehicule.getId(), 2);
        dupStops.getEtapes().add(stop(1, "Bizerte", 1));
        dupStops.getEtapes().add(stop(1, "Beja", 2));
        assertThatThrownBy(() -> service.publierTrajet(driver, dupStops)).isInstanceOf(TrajetInvalideException.class);
    }

    @Test
    void methodValidation_rejectsExcessivePriceAndTextBeforeAnyPersistence() {
        UUID driver = vehicule.getProprietaireId();
        long trips = trajetRepository.count();

        TrajetRequestDTO price = publication(vehicule.getId(), 2);
        price.setPrixParPlace(new BigDecimal("12.501"));
        TrajetRequestDTO text = publication(vehicule.getId(), 2);
        text.setDepart("a".repeat(256));
        for (TrajetRequestDTO bad : List.of(price, text)) {
            assertThatThrownBy(() -> service.publierTrajet(driver, bad)).isInstanceOf(ConstraintViolationException.class);
        }
        TrajetRequestDTO trailing = publication(vehicule.getId(), 2);
        trailing.setPrixParPlace(new BigDecimal("15.5000"));
        assertThat(service.publierTrajet(driver, trailing).getPrixParPlace()).isEqualByComparingTo("15.50");
        assertThat(trajetRepository.count()).isEqualTo(trips + 1);

        Trajet t = owned(4, 4, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        TrajetUpdateDTO badUpdate = new TrajetUpdateDTO();
        badUpdate.setPrixParPlace(new BigDecimal("100000000.00"));
        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, badUpdate))
                .isInstanceOf(ConstraintViolationException.class);
        TrajetUpdateDTO partial = new TrajetUpdateDTO();
        partial.setPrixParPlace(new BigDecimal("20.0000"));
        assertThat(service.modifierTrajet(t.getId(), driver, partial).getPrixParPlace()).isEqualByComparingTo("20");
    }

    @Test
    void modifierTrajetPartialUpdatePreservesOmittedFields() {
        Trajet t = owned(4, 4, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        TrajetUpdateDTO upd = new TrajetUpdateDTO();
        upd.setPrixParPlace(new BigDecimal("20.00"));

        TrajetResponseDTO r = service.modifierTrajet(t.getId(), vehicule.getProprietaireId(), upd);

        assertThat(r.getPrixParPlace()).isEqualByComparingTo("20.00");
        assertThat(r.getDepart()).isEqualTo("Tunis");
        assertThat(r.getDestination()).isEqualTo("Tabarka");
        assertThat(r.getDateDepart()).isEqualTo(t.getDateDepart());
        assertThat(r.getPlacesTotales()).isEqualTo(4);
        assertThat(r.getPlacesDisponibles()).isEqualTo(4);
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
    }

    @Test
    void modifierTrajetRejectsDepartureThatInvalidatesExistingStops() {
        Trajet t = owned(4, 4, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        etape(t, 1, "Beja");   // +1h
        etape(t, 2, "Jendouba"); // +2h
        UUID driver = vehicule.getProprietaireId();

        TrajetUpdateDTO later = new TrajetUpdateDTO();
        later.setDateDepart(t.getDateDepart().plusMinutes(90));
        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, later))
                .isInstanceOf(TrajetInvalideException.class);

        TrajetUpdateDTO earlier = new TrajetUpdateDTO();
        LocalDateTime expected = t.getDateDepart().minusHours(1);
        earlier.setDateDepart(expected);
        assertThat(service.modifierTrajet(t.getId(), driver, earlier).getDateDepart()).isEqualTo(expected);
    }

    @Test
    void modifierTrajetPreservesOccupiedSeatsAndRecalculatesStatus() {
        Trajet t = owned(4, 1, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3)); // 3 occupied
        UUID driver = vehicule.getProprietaireId();

        TrajetUpdateDTO shrink = new TrajetUpdateDTO();
        shrink.setPlacesTotales(3);
        TrajetResponseDTO full = service.modifierTrajet(t.getId(), driver, shrink);
        assertThat(full.getPlacesDisponibles()).isZero();
        assertThat(full.getStatut()).isEqualTo(StatutTrajet.COMPLET);

        TrajetUpdateDTO grow = new TrajetUpdateDTO();
        grow.setPlacesTotales(4);
        TrajetResponseDTO open = service.modifierTrajet(t.getId(), driver, grow);
        assertThat(open.getPlacesDisponibles()).isEqualTo(1);
        assertThat(open.getStatut()).isEqualTo(StatutTrajet.PUBLIE);

        TrajetUpdateDTO tooSmall = new TrajetUpdateDTO();
        tooSmall.setPlacesTotales(2);
        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, tooSmall))
                .isInstanceOf(TrajetInvalideException.class);

        TrajetUpdateDTO tooBig = new TrajetUpdateDTO();
        tooBig.setPlacesTotales(5);
        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, tooBig))
                .isInstanceOf(TrajetInvalideException.class);
    }

    @Test
    void modifierTrajetRejectsForeignDriverVehicleAndNonModifiableTrips() {
        UUID driver = vehicule.getProprietaireId();
        Trajet t = owned(4, 4, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        TrajetUpdateDTO upd = new TrajetUpdateDTO();
        upd.setPrixParPlace(BigDecimal.TEN);

        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), UUID.randomUUID(), upd))
                .isInstanceOf(OperationNonAutoriseeException.class);
        assertThatThrownBy(() -> service.modifierTrajet(UUID.randomUUID(), driver, upd))
                .isInstanceOf(TrajetNotFoundException.class);

        Vehicule foreign = new Vehicule();
        foreign.setProprietaireId(UUID.randomUUID());
        foreign.setMarque("Kia");
        foreign.setModele("Rio");
        foreign.setPlaque("X");
        foreign.setPlaces(5);
        foreign = vehiculeRepository.save(foreign);
        TrajetUpdateDTO swap = new TrajetUpdateDTO();
        swap.setVehiculeId(foreign.getId());
        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, swap))
                .isInstanceOf(OperationNonAutoriseeException.class);

        Trajet cancelled = owned(4, 4, StatutTrajet.ANNULE, LocalDateTime.now().plusDays(3));
        Trajet done = owned(4, 4, StatutTrajet.TERMINE, LocalDateTime.now().plusDays(3));
        Trajet departed = owned(4, 4, StatutTrajet.PUBLIE, LocalDateTime.now().minusHours(1));
        for (Trajet bad : List.of(cancelled, done, departed)) {
            assertThatThrownBy(() -> service.modifierTrajet(bad.getId(), driver, upd))
                    .isInstanceOf(TrajetStatutInvalideException.class);
        }
    }

    @Test
    void annulerTrajetSetsStatusWithoutDeletingAndRejectsInvalidCases() {
        UUID driver = vehicule.getProprietaireId();
        Trajet t = owned(4, 2, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));

        assertThatThrownBy(() -> service.annulerTrajet(t.getId(), UUID.randomUUID()))
                .isInstanceOf(OperationNonAutoriseeException.class);

        TrajetResponseDTO r = service.annulerTrajet(t.getId(), driver);
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.ANNULE);
        assertThat(trajetRepository.findById(t.getId())).get()
                .extracting(Trajet::getStatut).isEqualTo(StatutTrajet.ANNULE);

        assertThatThrownBy(() -> service.annulerTrajet(t.getId(), driver))
                .isInstanceOf(TrajetStatutInvalideException.class);

        Trajet done = owned(4, 4, StatutTrajet.TERMINE, LocalDateTime.now().plusDays(3));
        Trajet departed = owned(4, 4, StatutTrajet.PUBLIE, LocalDateTime.now().minusHours(1));
        assertThatThrownBy(() -> service.annulerTrajet(done.getId(), driver))
                .isInstanceOf(TrajetStatutInvalideException.class);
        assertThatThrownBy(() -> service.annulerTrajet(departed.getId(), driver))
                .isInstanceOf(TrajetStatutInvalideException.class);
    }

    // ---------- Phase 8B.3: frozen fields while seats are held or confirmed ----------

    private Vehicule secondVehicule() {
        Vehicule v = new Vehicule();
        v.setProprietaireId(vehicule.getProprietaireId());
        v.setMarque("Peugeot");
        v.setModele("208");
        v.setPlaque("456 TUN 7890");
        v.setPlaces(4);
        return vehiculeRepository.save(v);
    }

    private BlocagePlaces hold(Trajet t, int places, StatutBlocage statut, LocalDateTime expireAt) {
        BlocagePlaces b = new BlocagePlaces();
        b.setTrajet(t);
        b.setReservationId(UUID.randomUUID());
        b.setNombrePlaces(places);
        b.setPrixTotal(new BigDecimal("12.50").multiply(BigDecimal.valueOf(places)));
        b.setExpireAt(expireAt);
        b.setStatut(statut);
        return blocageRepository.saveAndFlush(b);
    }

    private List<TrajetUpdateDTO> frozenChanges(Trajet t) {
        TrajetUpdateDTO depart = new TrajetUpdateDTO();
        depart.setDepart("Sfax");
        TrajetUpdateDTO destination = new TrajetUpdateDTO();
        destination.setDestination("Bizerte");
        TrajetUpdateDTO date = new TrajetUpdateDTO();
        date.setDateDepart(t.getDateDepart().plusHours(2));
        TrajetUpdateDTO car = new TrajetUpdateDTO();
        car.setVehiculeId(secondVehicule().getId());
        TrajetUpdateDTO price = new TrajetUpdateDTO();
        price.setPrixParPlace(new BigDecimal("13.00"));
        return List.of(depart, destination, date, car, price);
    }

    private void assertAllFrozenChangesRejected(Trajet t) {
        UUID driver = vehicule.getProprietaireId();
        for (TrajetUpdateDTO change : frozenChanges(t)) {
            assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, change))
                    .isInstanceOf(TrajetModificationBloqueeException.class);
        }
        Trajet r = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(r.getDepart()).isEqualTo("Tunis");
        assertThat(r.getDestination()).isEqualTo("Tabarka");
        assertThat(r.getDateDepart()).isEqualTo(t.getDateDepart());
        assertThat(r.getVehicule().getId()).isEqualTo(vehicule.getId());
        assertThat(r.getPrixParPlace()).isEqualByComparingTo("12.50");
    }

    @Test
    void modification_withoutReservations_changesEveryField() {
        Trajet t = owned(4, 4, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        UUID driver = vehicule.getProprietaireId();
        LocalDateTime originalDeparture = t.getDateDepart(); // the managed entity is mutated by the service

        for (TrajetUpdateDTO change : frozenChanges(t)) {
            service.modifierTrajet(t.getId(), driver, change);
        }

        Trajet r = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(r.getDepart()).isEqualTo("Sfax");
        assertThat(r.getDestination()).isEqualTo("Bizerte");
        assertThat(r.getDateDepart()).isEqualTo(originalDeparture.plusHours(2));
        assertThat(r.getVehicule().getId()).isNotEqualTo(vehicule.getId());
        assertThat(r.getPrixParPlace()).isEqualByComparingTo("13.00");
    }

    @Test
    void modification_withUnexpiredActiveHold_isRejected() {
        Trajet t = owned(4, 2, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        hold(t, 2, StatutBlocage.ACTIF, LocalDateTime.now().plusMinutes(10));

        assertAllFrozenChangesRejected(t);
    }

    @Test
    void modification_withConfirmedHold_isRejectedEvenWhenItsExpireAtIsPast() {
        Trajet t = owned(4, 2, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        hold(t, 2, StatutBlocage.CONFIRME, LocalDateTime.now().minusDays(1));

        assertAllFrozenChangesRejected(t);
    }

    @Test
    void modification_isAllowedAgain_whenHoldsExpiredReleasedOrDue() {
        UUID driver = vehicule.getProprietaireId();
        Trajet t = owned(4, 4, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        hold(t, 1, StatutBlocage.EXPIRE, LocalDateTime.now().minusMinutes(5));
        hold(t, 1, StatutBlocage.LIBERE, LocalDateTime.now().plusMinutes(5));
        hold(t, 1, StatutBlocage.ACTIF, LocalDateTime.now().minusSeconds(1)); // due, not yet reaped

        TrajetUpdateDTO price = new TrajetUpdateDTO();
        price.setPrixParPlace(new BigDecimal("30.00"));
        TrajetUpdateDTO depart = new TrajetUpdateDTO();
        depart.setDepart("Sousse");

        assertThat(service.modifierTrajet(t.getId(), driver, price).getPrixParPlace()).isEqualByComparingTo("30.00");
        assertThat(service.modifierTrajet(t.getId(), driver, depart).getDepart()).isEqualTo("Sousse");
    }

    @Test
    void unchangedValuesAndNonFrozenFields_areAllowedWithAConfirmedHold() {
        UUID driver = vehicule.getProprietaireId();
        Trajet t = owned(4, 2, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        hold(t, 2, StatutBlocage.CONFIRME, LocalDateTime.now().plusMinutes(5));

        TrajetUpdateDTO same = new TrajetUpdateDTO();
        same.setDepart("  Tunis ");
        same.setDestination("Tabarka");
        same.setDateDepart(t.getDateDepart());
        same.setVehiculeId(vehicule.getId());
        same.setPrixParPlace(new BigDecimal("12.5000")); // same value, different scale
        TrajetResponseDTO r = service.modifierTrajet(t.getId(), driver, same);
        assertThat(r.getPrixParPlace()).isEqualByComparingTo("12.50");
        assertThat(r.getDepart()).isEqualTo("Tunis");

        UUID newSortie = UUID.randomUUID();
        TrajetUpdateDTO partial = new TrajetUpdateDTO();
        partial.setSortieId(newSortie);
        partial.setPlacesTotales(3); // 2 seats are reserved, capacity 3 is still valid
        TrajetResponseDTO p = service.modifierTrajet(t.getId(), driver, partial);
        assertThat(p.getSortieId()).isEqualTo(newSortie);
        assertThat(p.getPlacesTotales()).isEqualTo(3);
        assertThat(p.getPlacesDisponibles()).isEqualTo(1);
        assertThat(service.modifierTrajet(t.getId(), driver, new TrajetUpdateDTO()).getDepart()).isEqualTo("Tunis");
    }

    @Test
    void capacityRulesStillProtectReservedSeats_whenHoldsExist() {
        UUID driver = vehicule.getProprietaireId();
        Trajet t = owned(4, 1, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3)); // 3 seats held
        BlocagePlaces h = hold(t, 3, StatutBlocage.ACTIF, LocalDateTime.now().plusMinutes(10));

        TrajetUpdateDTO tooSmall = new TrajetUpdateDTO();
        tooSmall.setPlacesTotales(2);
        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, tooSmall))
                .isInstanceOf(TrajetInvalideException.class);
        TrajetUpdateDTO exact = new TrajetUpdateDTO();
        exact.setPlacesTotales(3);
        TrajetResponseDTO full = service.modifierTrajet(t.getId(), driver, exact);
        assertThat(full.getPlacesDisponibles()).isZero();
        assertThat(full.getStatut()).isEqualTo(StatutTrajet.COMPLET);

        TrajetUpdateDTO priceAndSeats = new TrajetUpdateDTO(); // frozen field rejected, seats left untouched
        priceAndSeats.setPrixParPlace(BigDecimal.ONE);
        priceAndSeats.setPlacesTotales(4);
        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, priceAndSeats))
                .isInstanceOf(TrajetModificationBloqueeException.class);
        Trajet r = trajetRepository.findById(t.getId()).orElseThrow();
        assertThat(r.getPlacesTotales()).isEqualTo(3);
        assertThat(r.getPlacesDisponibles()).isZero();
        assertThat(blocageRepository.findById(h.getId()).orElseThrow().getNombrePlaces()).isEqualTo(3);
    }

    @Test
    void existingRulesKeepPrecedenceOverTheHoldCheck() {
        UUID driver = vehicule.getProprietaireId();
        Trajet t = owned(4, 2, StatutTrajet.PUBLIE, LocalDateTime.now().plusDays(3));
        hold(t, 2, StatutBlocage.CONFIRME, LocalDateTime.now().plusMinutes(5));
        TrajetUpdateDTO sameCities = new TrajetUpdateDTO();
        sameCities.setDepart("Tabarka"); // invalid (same as destination) and frozen: validation answers first
        TrajetUpdateDTO price = new TrajetUpdateDTO();
        price.setPrixParPlace(BigDecimal.TEN);

        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), driver, sameCities))
                .isInstanceOf(TrajetInvalideException.class);
        assertThatThrownBy(() -> service.modifierTrajet(t.getId(), UUID.randomUUID(), price))
                .isInstanceOf(OperationNonAutoriseeException.class);
    }

    private Trajet owned(int total, int dispo, StatutTrajet statut, LocalDateTime date) {
        Trajet t = trajet("Tunis", "Tabarka", date, dispo, statut, null);
        t.setConducteurId(vehicule.getProprietaireId());
        t.setPlacesTotales(total);
        return trajetRepository.save(t);
    }

    private TrajetRequestDTO publication(UUID vehiculeId, int places) {
        TrajetRequestDTO d = new TrajetRequestDTO();
        d.setVehiculeId(vehiculeId);
        d.setDepart(" Tunis ");
        d.setDestination("Tabarka");
        d.setDateDepart(LocalDateTime.now().plusDays(2));
        d.setPrixParPlace(new BigDecimal("15.00"));
        d.setPlacesTotales(places);
        return d;
    }

    private EtapeRequestDTO stop(int ordre, String ville, int hoursAfterDeparture) {
        EtapeRequestDTO e = new EtapeRequestDTO();
        e.setOrdre(ordre);
        e.setVille(ville);
        e.setHeurePassage(LocalDateTime.now().plusDays(2).plusHours(hoursAfterDeparture));
        return e;
    }

    private Trajet trajet(String depart, String dest, LocalDateTime date, int dispo, StatutTrajet statut, UUID sortieId) {
        Trajet t = new Trajet();
        t.setConducteurId(UUID.randomUUID());
        t.setSortieId(sortieId);
        t.setVehicule(vehicule);
        t.setDepart(depart);
        t.setDestination(dest);
        t.setDateDepart(date);
        t.setPrixParPlace(new BigDecimal("12.50"));
        t.setPlacesTotales(4);
        t.setPlacesDisponibles(dispo);
        t.setStatut(statut);
        return trajetRepository.save(t);
    }

    private void etape(Trajet t, int ordre, String ville) {
        Etape e = new Etape();
        e.setTrajet(t);
        e.setOrdre(ordre);
        e.setVille(ville);
        e.setHeurePassage(t.getDateDepart().plusHours(ordre));
        etapeRepository.save(e);
    }
}
