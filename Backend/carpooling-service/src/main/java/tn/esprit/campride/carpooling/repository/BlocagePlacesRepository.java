package tn.esprit.campride.carpooling.repository;

import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

public interface BlocagePlacesRepository extends JpaRepository<BlocagePlaces, UUID> {

    Optional<BlocagePlaces> findByReservationId(UUID reservationId);

    /**
     * Whether the trip has a hold that protects it from edits: any CONFIRME hold, or an ACTIF one not yet due.
     * ACTIF holds with expireAt <= now are ignored even when the scheduler has not reaped them yet.
     */
    @Query("select count(b) > 0 from BlocagePlaces b where b.trajet.id = :trajetId and "
            + "(b.statut = :confirme or (b.statut = :actif and b.expireAt > :now))")
    boolean existsBlocageProtecteur(@Param("trajetId") UUID trajetId, @Param("confirme") StatutBlocage confirme,
                                    @Param("actif") StatutBlocage actif, @Param("now") LocalDateTime now);

    /** Locking read (sees the latest committed state); the trip row must already be locked. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "5000"))
    @Query("select b from BlocagePlaces b where b.reservationId = :reservationId")
    Optional<BlocagePlaces> findByReservationIdForUpdate(@Param("reservationId") UUID reservationId);

    /** Candidate trips (keyset-paginated, ascending id) with due holds; read without locks. */
    @Query("select distinct b.trajet.id from BlocagePlaces b where b.statut = :statut and b.expireAt <= :now "
            + "and b.trajet.id > :after order by b.trajet.id")
    List<UUID> findTrajetIdsAvecBlocagesExpires(@Param("statut") StatutBlocage statut,
                                                @Param("now") LocalDateTime now,
                                                @Param("after") UUID after, Pageable pageable);

    /** Due holds of one trip, locked in a stable (id) order; the trip row must already be locked. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "5000"))
    @Query("select b from BlocagePlaces b where b.trajet.id = :trajetId and b.statut = :statut "
            + "and b.expireAt <= :now order by b.id")
    List<BlocagePlaces> findExpiresForUpdate(@Param("trajetId") UUID trajetId,
                                             @Param("statut") StatutBlocage statut,
                                             @Param("now") LocalDateTime now);
}
