package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.dto.EtapeResponseDTO;
import tn.esprit.campride.carpooling.dto.EtapeRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.dto.TrajetResponseDTO;
import tn.esprit.campride.carpooling.dto.TrajetSearchDTO;
import tn.esprit.campride.carpooling.dto.TrajetUpdateDTO;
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
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.annotation.Validated;

@Service
@Validated
@Transactional(readOnly = true)
public class TrajetServiceImpl implements ITrajetService {

    private final TrajetRepository trajetRepository;
    private final EtapeRepository etapeRepository;
    private final VehiculeRepository vehiculeRepository;
    private final DriverVerificationService driverVerificationService;
    private final OutboxService outboxService;
    private final BlocagePlacesRepository blocageRepository;
    private final Clock clock;
    private final TransactionTemplate readTx;
    private final TransactionTemplate writeTx;

    public TrajetServiceImpl(TrajetRepository trajetRepository, EtapeRepository etapeRepository,
                             VehiculeRepository vehiculeRepository,
                             DriverVerificationService driverVerificationService, OutboxService outboxService,
                             BlocagePlacesRepository blocageRepository, Clock clock,
                             PlatformTransactionManager transactionManager) {
        this.blocageRepository = blocageRepository;
        this.clock = clock;
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.writeTx = new TransactionTemplate(transactionManager);
        this.driverVerificationService = driverVerificationService;
        this.outboxService = outboxService;
        this.trajetRepository = trajetRepository;
        this.etapeRepository = etapeRepository;
        this.vehiculeRepository = vehiculeRepository;
    }

    @Override
    public List<TrajetResponseDTO> rechercherTrajets(TrajetSearchDTO filters) {
        TrajetSearchDTO f = filters != null ? filters : new TrajetSearchDTO();
        LocalDateTime now = LocalDateTime.now(clock);

        Specification<Trajet> spec = (root, query, cb) -> cb.and(
                cb.equal(root.get("statut"), StatutTrajet.PUBLIE),
                cb.greaterThan(root.get("dateDepart"), now));

        if (hasText(f.getDepart())) {
            String v = f.getDepart().trim().toLowerCase(Locale.ROOT);
            spec = spec.and((root, query, cb) -> cb.equal(cb.lower(root.get("depart")), v));
        }
        if (hasText(f.getDestination())) {
            String v = f.getDestination().trim().toLowerCase(Locale.ROOT);
            spec = spec.and((root, query, cb) -> cb.equal(cb.lower(root.get("destination")), v));
        }
        if (f.getDate() != null) {
            LocalDateTime start = f.getDate().atStartOfDay();
            LocalDateTime end = start.plusDays(1);
            spec = spec.and((root, query, cb) -> cb.and(
                    cb.greaterThanOrEqualTo(root.get("dateDepart"), start),
                    cb.lessThan(root.get("dateDepart"), end)));
        }
        if (f.getPlaces() != null) {
            int min = f.getPlaces();
            spec = spec.and((root, query, cb) -> cb.greaterThanOrEqualTo(root.get("placesDisponibles"), min));
        }
        if (f.getSortieId() != null) {
            UUID sortieId = f.getSortieId();
            spec = spec.and((root, query, cb) -> cb.equal(root.get("sortieId"), sortieId));
        }

        return trajetRepository.findAll(spec, Sort.by(Sort.Direction.ASC, "dateDepart"))
                .stream()
                .map(this::toDto)
                .toList();
    }

    @Override
    public TrajetResponseDTO consulterTrajet(UUID id) {
        Trajet trajet = trajetRepository.findWithVehiculeById(id)
                .orElseThrow(() -> new TrajetNotFoundException(id));
        return toDetailDto(trajet);
    }

    /**
     * Not transactional itself (SUPPORTS: no transaction is opened, an outer one is joined): the remote
     * driver check must not hold a database connection. Local rules are validated before the call (fail
     * fast, no useless remote call) and re-validated inside the short write transaction.
     */
    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public TrajetResponseDTO publierTrajet(UUID conducteurId, TrajetRequestDTO dto) {
        readTx.executeWithoutResult(status -> prepare(conducteurId, dto));
        driverVerificationService.verifierConducteurActif(conducteurId);
        return writeTx.execute(status -> persist(conducteurId, dto));
    }

    private record Publication(Vehicule vehicule, String depart, String destination, List<EtapeRequestDTO> etapes) {
    }

    private Publication prepare(UUID conducteurId, TrajetRequestDTO dto) {
        Vehicule vehicule = vehiculeRepository.findById(dto.getVehiculeId())
                .orElseThrow(() -> new VehiculeNotFoundException(dto.getVehiculeId()));
        requireVehiculeOwner(vehicule, conducteurId);

        String depart = dto.getDepart().trim();
        String destination = dto.getDestination().trim();
        requireFutureDeparture(dto.getDateDepart());
        requireDistinctCities(depart, destination);
        requireCapacity(dto.getPlacesTotales(), vehicule);
        return new Publication(vehicule, depart, destination, validatedStops(dto.getEtapes(), dto.getDateDepart()));
    }

    private TrajetResponseDTO persist(UUID conducteurId, TrajetRequestDTO dto) {
        Publication p = prepare(conducteurId, dto); // recheck mutable local state inside the write transaction
        Vehicule vehicule = p.vehicule();
        String depart = p.depart();
        String destination = p.destination();
        List<EtapeRequestDTO> etapes = p.etapes();

        Trajet t = new Trajet();
        t.setConducteurId(conducteurId);
        t.setSortieId(dto.getSortieId());
        t.setVehicule(vehicule);
        t.setDepart(depart);
        t.setDestination(destination);
        t.setDateDepart(dto.getDateDepart());
        t.setPrixParPlace(dto.getPrixParPlace());
        t.setPlacesTotales(dto.getPlacesTotales());
        t.setPlacesDisponibles(dto.getPlacesTotales());
        t.setStatut(StatutTrajet.PUBLIE);
        t = trajetRepository.save(t);

        for (EtapeRequestDTO e : etapes) {
            Etape etape = new Etape();
            etape.setTrajet(t);
            etape.setOrdre(e.getOrdre());
            etape.setVille(e.getVille().trim());
            etape.setHeurePassage(e.getHeurePassage());
            etapeRepository.save(etape);
        }
        outboxService.enregistrerRidePublished(t); // same transaction: stored only if the trip is
        return toDetailDto(t);
    }

    /**
     * Same shape as publication: local rules are checked without any lock (ownership before any remote call), the
     * driver's eligibility is verified while no transaction, connection or row lock is held, then everything local is
     * checked again on the freshly locked trip, which may have changed meanwhile. Cancellation needs no verification.
     */
    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public TrajetResponseDTO modifierTrajet(UUID id, UUID conducteurId, TrajetUpdateDTO dto) {
        readTx.executeWithoutResult(status -> preparerModification(
                trajetRepository.findById(id).orElseThrow(() -> new TrajetNotFoundException(id)), conducteurId, dto));
        driverVerificationService.verifierConducteurActif(conducteurId);
        return writeTx.execute(status -> appliquerModification(id, conducteurId, dto));
    }

    private record Modification(Vehicule vehicule, String depart, String destination, int total, int disponibles) {
    }

    /** Every local rule of a modification, without changing anything. */
    private Modification preparerModification(Trajet t, UUID conducteurId, TrajetUpdateDTO dto) {
        requireModifiable(t, conducteurId);

        Vehicule vehicule = t.getVehicule();
        if (dto.getVehiculeId() != null && !dto.getVehiculeId().equals(vehicule.getId())) {
            vehicule = vehiculeRepository.findById(dto.getVehiculeId())
                    .orElseThrow(() -> new VehiculeNotFoundException(dto.getVehiculeId()));
            requireVehiculeOwner(vehicule, conducteurId);
        }
        String depart = dto.getDepart() != null ? dto.getDepart().trim() : t.getDepart();
        String destination = dto.getDestination() != null ? dto.getDestination().trim() : t.getDestination();
        requireDistinctCities(depart, destination);
        if (dto.getDateDepart() != null) {
            requireFutureDeparture(dto.getDateDepart());
            requireStopsAfterDeparture(t.getId(), dto.getDateDepart());
        }

        int occupees = t.getPlacesTotales() - t.getPlacesDisponibles();
        int total = dto.getPlacesTotales() != null ? dto.getPlacesTotales() : t.getPlacesTotales();
        requireCapacity(total, vehicule);
        if (total < occupees) {
            throw new TrajetInvalideException(
                    "Capacite (" + total + ") inferieure aux places deja reservees (" + occupees + ")");
        }

        requireModificationAutorisee(t, vehicule, depart, destination, dto);
        return new Modification(vehicule, depart, destination, total, total - occupees);
    }

    private TrajetResponseDTO appliquerModification(UUID id, UUID conducteurId, TrajetUpdateDTO dto) {
        Trajet t = trajetRepository.findByIdForUpdate(id).orElseThrow(() -> new TrajetNotFoundException(id));
        // the trip row is now locked: no hold can appear or change state between these checks and the update
        Modification m = preparerModification(t, conducteurId, dto);

        t.setVehicule(m.vehicule());
        t.setDepart(m.depart());
        t.setDestination(m.destination());
        if (dto.getSortieId() != null) {
            t.setSortieId(dto.getSortieId());
        }
        if (dto.getDateDepart() != null) {
            t.setDateDepart(dto.getDateDepart());
        }
        if (dto.getPrixParPlace() != null) {
            t.setPrixParPlace(dto.getPrixParPlace());
        }
        t.setPlacesTotales(m.total());
        t.setPlacesDisponibles(m.disponibles());
        t.setStatut(m.disponibles() == 0 ? StatutTrajet.COMPLET : StatutTrajet.PUBLIE);
        return toDetailDto(trajetRepository.save(t));
    }

    @Override
    @Transactional
    public TrajetResponseDTO annulerTrajet(UUID id, UUID conducteurId) {
        Trajet t = loadModifiable(id, conducteurId);
        t.setStatut(StatutTrajet.ANNULE);
        t = trajetRepository.save(t);
        outboxService.enregistrerRideCancelled(t); // loadModifiable already refuses a second cancellation
        return toDetailDto(t);
    }

    /**
     * With a confirmed or unexpired held seat, route, schedule, vehicle and price are frozen. Only actual
     * changes count (PATCH may repeat current values; prices are compared by value). Seats and the exit link
     * stay editable, and the hold query is skipped when no frozen field changes.
     */
    private void requireModificationAutorisee(Trajet t, Vehicule vehicule, String depart, String destination,
                                              TrajetUpdateDTO dto) {
        boolean sensible = !depart.equals(t.getDepart())
                || !destination.equals(t.getDestination())
                || (dto.getDateDepart() != null && !dto.getDateDepart().equals(t.getDateDepart()))
                || !vehicule.getId().equals(t.getVehicule().getId())
                || (dto.getPrixParPlace() != null && dto.getPrixParPlace().compareTo(t.getPrixParPlace()) != 0);
        if (sensible && blocageRepository.existsBlocageProtecteur(t.getId(), StatutBlocage.CONFIRME,
                StatutBlocage.ACTIF, LocalDateTime.now(clock))) {
            throw new TrajetModificationBloqueeException("Trajet " + t.getId() + " : depart, destination, date, "
                    + "vehicule et prix ne peuvent plus changer (places reservees ou en cours de reservation)");
        }
    }

    private Trajet loadModifiable(UUID id, UUID conducteurId) {
        Trajet t = trajetRepository.findByIdForUpdate(id).orElseThrow(() -> new TrajetNotFoundException(id));
        requireModifiable(t, conducteurId);
        return t;
    }

    private void requireModifiable(Trajet t, UUID conducteurId) {
        if (!t.getConducteurId().equals(conducteurId)) {
            throw new OperationNonAutoriseeException("Seul le conducteur du trajet peut effectuer cette operation");
        }
        if (t.getStatut() == StatutTrajet.ANNULE || t.getStatut() == StatutTrajet.TERMINE) {
            throw new TrajetStatutInvalideException("Trajet " + t.getStatut() + " : operation impossible");
        }
        if (!t.getDateDepart().isAfter(LocalDateTime.now(clock))) { // in the write phase: read after the row lock
            throw new TrajetStatutInvalideException("Trajet deja parti : operation impossible");
        }
    }

    private static void requireVehiculeOwner(Vehicule v, UUID conducteurId) {
        if (!v.getProprietaireId().equals(conducteurId)) {
            throw new OperationNonAutoriseeException("Le vehicule n'appartient pas au conducteur");
        }
    }

    private void requireFutureDeparture(LocalDateTime dateDepart) {
        if (!dateDepart.isAfter(LocalDateTime.now(clock))) {
            throw new TrajetInvalideException("La date de depart doit etre dans le futur");
        }
    }

    /** Existing stops are immutable, so a new departure must precede every one of them. */
    private void requireStopsAfterDeparture(UUID trajetId, LocalDateTime dateDepart) {
        boolean invalide = etapeRepository.findByTrajetIdOrderByOrdreAsc(trajetId).stream()
                .anyMatch(e -> !e.getHeurePassage().isAfter(dateDepart));
        if (invalide) {
            throw new TrajetInvalideException(
                    "La nouvelle date de depart doit preceder l'heure de passage de toutes les etapes");
        }
    }

    private static void requireDistinctCities(String depart, String destination) {
        if (depart.equalsIgnoreCase(destination)) {
            throw new TrajetInvalideException("Le depart et la destination doivent etre differents");
        }
    }

    private static void requireCapacity(int placesTotales, Vehicule v) {
        if (placesTotales > v.getPlaces()) {
            throw new TrajetInvalideException(
                    "Places totales (" + placesTotales + ") superieures a la capacite du vehicule (" + v.getPlaces() + ")");
        }
    }

    /** Stops must have unique orders and strictly increasing times, all after departure. */
    private static List<EtapeRequestDTO> validatedStops(List<EtapeRequestDTO> etapes, LocalDateTime dateDepart) {
        if (etapes == null || etapes.isEmpty()) {
            return List.of();
        }
        List<EtapeRequestDTO> sorted = etapes.stream()
                .sorted(Comparator.comparingInt(EtapeRequestDTO::getOrdre))
                .toList();
        LocalDateTime previous = dateDepart;
        int previousOrdre = 0;
        for (EtapeRequestDTO e : sorted) {
            if (e.getOrdre() == previousOrdre) {
                throw new TrajetInvalideException("Ordre d'etape duplique : " + e.getOrdre());
            }
            if (!e.getHeurePassage().isAfter(previous)) {
                throw new TrajetInvalideException(
                        "L'heure de passage de l'etape " + e.getOrdre() + " doit suivre la precedente / le depart");
            }
            previous = e.getHeurePassage();
            previousOrdre = e.getOrdre();
        }
        return sorted;
    }

    private TrajetResponseDTO toDetailDto(Trajet trajet) {
        TrajetResponseDTO dto = toDto(trajet);
        List<EtapeResponseDTO> etapes = new ArrayList<>();
        etapeRepository.findByTrajetIdOrderByOrdreAsc(trajet.getId()).forEach(e ->
                etapes.add(new EtapeResponseDTO(e.getId(), e.getOrdre(), e.getVille(), e.getHeurePassage())));
        dto.setEtapes(etapes);
        return dto;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private TrajetResponseDTO toDto(Trajet t) {
        TrajetResponseDTO dto = new TrajetResponseDTO();
        dto.setId(t.getId());
        dto.setConducteurId(t.getConducteurId());
        dto.setSortieId(t.getSortieId());
        dto.setVehiculeId(t.getVehicule().getId());
        dto.setVehiculeMarque(t.getVehicule().getMarque());
        dto.setVehiculeModele(t.getVehicule().getModele());
        dto.setDepart(t.getDepart());
        dto.setDestination(t.getDestination());
        dto.setDateDepart(t.getDateDepart());
        dto.setPrixParPlace(t.getPrixParPlace());
        dto.setPlacesTotales(t.getPlacesTotales());
        dto.setPlacesDisponibles(t.getPlacesDisponibles());
        dto.setStatut(t.getStatut());
        return dto;
    }
}
