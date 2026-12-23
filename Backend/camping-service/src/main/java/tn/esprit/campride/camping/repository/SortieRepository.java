package tn.esprit.campride.camping.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tn.esprit.campride.camping.entity.SortieCamping;
import tn.esprit.campride.camping.enums.StatutSortie;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SortieRepository extends JpaRepository<SortieCamping, UUID> {

    /** Row lock serialising everything that depends on the capacity or the status of one outing. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SortieCamping s where s.id = :id")
    Optional<SortieCamping> verrouiller(@Param("id") UUID id);

    @Query("""
            select s from SortieCamping s join fetch s.lieu l
            where s.statut <> :annulee and s.dateFin >= :aujourdhui and s.dateDebut >= :dateDebut
              and (:lieu = '' or lower(l.nom) like concat('%', :lieu, '%') escape '!'
                   or lower(l.region) like concat('%', :lieu, '%') escape '!')
            order by s.dateDebut, s.titre
            """)
    List<SortieCamping> rechercher(@Param("lieu") String lieu, @Param("dateDebut") LocalDate dateDebut,
                                   @Param("aujourdhui") LocalDate aujourdhui,
                                   @Param("annulee") StatutSortie annulee);
}
