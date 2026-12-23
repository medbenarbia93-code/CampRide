package tn.esprit.campride.carpooling.repository;

import tn.esprit.campride.carpooling.entity.OutboxEvent;
import tn.esprit.campride.carpooling.enums.StatutOutbox;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * Ids ready to dispatch: due, not validly claimed, and the oldest unsent event of their trip (an earlier
     * unsent event of the same trip blocks later ones, which preserves per-trip ordering).
     */
    @Query("select o.id from OutboxEvent o where o.statut = :statut and o.nextAttemptAt <= :now "
            + "and (o.claimedAt is null or o.claimedAt < :claimExpiry) "
            + "and not exists (select 1 from OutboxEvent p where p.aggregateId = o.aggregateId "
            + "and p.statut = :statut and p.id < o.id) order by o.id")
    List<Long> findClaimable(@Param("statut") StatutOutbox statut, @Param("now") LocalDateTime now,
                             @Param("claimExpiry") LocalDateTime claimExpiry, Pageable pageable);

    /** Atomic compare-and-set claim; the token is unique per attempt. Exactly one caller gets 1. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update OutboxEvent o set o.claimedBy = :jeton, o.claimedAt = :now, o.attempts = o.attempts + 1 "
            + "where o.id = :id and o.statut = :statut and (o.claimedAt is null or o.claimedAt < :claimExpiry)")
    int claim(@Param("id") Long id, @Param("jeton") String jeton, @Param("now") LocalDateTime now,
              @Param("claimExpiry") LocalDateTime claimExpiry, @Param("statut") StatutOutbox statut);

    /** Ownership check: same token, still pending and the claim not older than the timeout. */
    @Query("select count(o) > 0 from OutboxEvent o where o.id = :id and o.claimedBy = :jeton "
            + "and o.statut = :pending and o.claimedAt >= :claimExpiry")
    boolean isClaimValid(@Param("id") Long id, @Param("jeton") String jeton,
                         @Param("pending") StatutOutbox pending, @Param("claimExpiry") LocalDateTime claimExpiry);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update OutboxEvent o set o.statut = :sent, o.publishedAt = :now, o.lastError = null, "
            + "o.claimedBy = null, o.claimedAt = null "
            + "where o.id = :id and o.claimedBy = :jeton and o.statut = :pending")
    int markSent(@Param("id") Long id, @Param("jeton") String jeton, @Param("now") LocalDateTime now,
                 @Param("sent") StatutOutbox sent, @Param("pending") StatutOutbox pending);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update OutboxEvent o set o.nextAttemptAt = :next, o.lastError = :error, "
            + "o.claimedBy = null, o.claimedAt = null "
            + "where o.id = :id and o.claimedBy = :jeton and o.statut = :pending")
    int markFailed(@Param("id") Long id, @Param("jeton") String jeton, @Param("next") LocalDateTime next,
                   @Param("error") String error, @Param("pending") StatutOutbox pending);
}
