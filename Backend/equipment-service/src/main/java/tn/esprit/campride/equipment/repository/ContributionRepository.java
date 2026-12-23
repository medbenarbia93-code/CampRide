package tn.esprit.campride.equipment.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tn.esprit.campride.equipment.entity.ContributionMateriel;
import tn.esprit.campride.equipment.enums.StatutContribution;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ContributionRepository extends JpaRepository<ContributionMateriel, UUID> {

    List<ContributionMateriel> findByBesoinIdInOrderByCreatedAt(Collection<UUID> besoinIds);

    boolean existsByBesoinIdAndStatut(UUID besoinId, StatutContribution statut);

    List<ContributionMateriel> findByBesoinSortieIdAndUtilisateurIdAndStatut(UUID sortieId, UUID utilisateurId,
                                                                             StatutContribution statut);

    @Query("""
            select coalesce(sum(c.quantiteProposee), 0) from ContributionMateriel c
            where c.besoin.id = :besoin and c.statut = :statut
            """)
    long total(@Param("besoin") UUID besoinId, @Param("statut") StatutContribution statut);

    /** Read without loading the entity, so that the need can be locked before the contribution is read. */
    @Query("select c.besoin.id from ContributionMateriel c where c.id = :id")
    java.util.Optional<UUID> besoinDe(@Param("id") UUID contributionId);
}
