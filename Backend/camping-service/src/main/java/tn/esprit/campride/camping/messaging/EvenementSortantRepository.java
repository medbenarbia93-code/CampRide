package tn.esprit.campride.camping.messaging;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EvenementSortantRepository extends JpaRepository<EvenementSortant, Long> {

    List<EvenementSortant> findTop100ByPublishedAtIsNullOrderById();
}
