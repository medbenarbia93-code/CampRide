package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional unit of work for hold expiration: one short transaction per trip. Lock order is always
 * trip first, then its eligible holds, so it composes safely with {@link BlocagePlacesServiceImpl}.
 */
@Service
@Transactional(readOnly = true)
public class BlocageExpirationService {

    private final TrajetRepository trajetRepository;
    private final BlocagePlacesRepository blocageRepository;
    private final Clock clock;

    public BlocageExpirationService(TrajetRepository trajetRepository, BlocagePlacesRepository blocageRepository,
                                    Clock clock) {
        this.trajetRepository = trajetRepository;
        this.blocageRepository = blocageRepository;
        this.clock = clock;
    }

    /** Next batch of trip ids (ascending, strictly after {@code after}) having ACTIF holds that are due. */
    public List<UUID> trajetsAvecBlocagesExpires(UUID after, int limit) {
        return blocageRepository.findTrajetIdsAvecBlocagesExpires(
                StatutBlocage.ACTIF, LocalDateTime.now(clock), after, PageRequest.of(0, limit));
    }

    /**
     * Expires the due ACTIF holds of one trip and restores their seats exactly once. Joins an enclosing
     * transaction when called from a seat request (trip already locked), otherwise runs in its own.
     *
     * @return number of holds expired (0 when nothing was due, which makes repeated runs idempotent)
     */
    @Transactional
    public int expirerPourTrajet(UUID trajetId) {
        LocalDateTime now = LocalDateTime.now(clock);
        Trajet trajet = trajetRepository.findByIdForUpdate(trajetId).orElse(null);
        if (trajet == null) {
            return 0;
        }
        // recheck state and expiration under lock: another worker may have handled them meanwhile
        List<BlocagePlaces> dus = blocageRepository.findExpiresForUpdate(trajetId, StatutBlocage.ACTIF, now)
                .stream()
                .filter(b -> b.getStatut() == StatutBlocage.ACTIF && !b.getExpireAt().isAfter(now))
                .toList();
        if (dus.isEmpty()) {
            return 0;
        }

        int aRestituer = dus.stream().mapToInt(BlocagePlaces::getNombrePlaces).sum();
        dus.forEach(b -> b.setStatut(StatutBlocage.EXPIRE));
        restituerPlaces(trajet, aRestituer, now);
        trajetRepository.saveAndFlush(trajet);
        blocageRepository.saveAllAndFlush(dus);
        return dus.size();
    }

    /**
     * Gives seats back to a locked trip, never above its capacity, and reopens a full trip that has not
     * departed yet (departure strictly after {@code now}). In-memory only: the caller owns the transaction,
     * the locks and the save. Shared by hold expiration and reservation cancellation.
     */
    static void restituerPlaces(Trajet trajet, int places, LocalDateTime now) {
        int disponibles = Math.min(trajet.getPlacesTotales(), trajet.getPlacesDisponibles() + places);
        trajet.setPlacesDisponibles(disponibles);
        if (trajet.getStatut() == StatutTrajet.COMPLET && disponibles > 0 && trajet.getDateDepart().isAfter(now)) {
            trajet.setStatut(StatutTrajet.PUBLIE);
        }
    }
}
