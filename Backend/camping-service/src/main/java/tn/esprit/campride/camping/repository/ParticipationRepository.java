package tn.esprit.campride.camping.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tn.esprit.campride.camping.entity.Participation;
import tn.esprit.campride.camping.enums.StatutParticipation;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ParticipationRepository extends JpaRepository<Participation, UUID> {

    Optional<Participation> findBySortieIdAndUtilisateurId(UUID sortieId, UUID utilisateurId);

    boolean existsBySortieIdAndUtilisateurIdAndStatut(UUID sortieId, UUID utilisateurId, StatutParticipation statut);

    List<Participation> findBySortieIdAndStatutOrderByDateInscription(UUID sortieId, StatutParticipation statut);

    long countBySortieIdAndStatut(UUID sortieId, StatutParticipation statut);

    interface Effectif {
        UUID getSortieId();
        long getNombre();
    }

    @Query("""
            select p.sortie.id as sortieId, count(p) as nombre from Participation p
            where p.sortie.id in :sorties and p.statut = :statut group by p.sortie.id
            """)
    List<Effectif> effectifs(@Param("sorties") Collection<UUID> sorties, @Param("statut") StatutParticipation statut);
}
