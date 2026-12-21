package tn.esprit.campride.user.repository;

import org.springframework.data.repository.Repository;
import tn.esprit.campride.user.entity.JournalAdministration;

import java.util.UUID;

/**
 * Append only: a plain {@link Repository}, so that the application has no method that could change or delete an entry.
 * No endpoint reads the journal either; operators query the table.
 */
public interface JournalAdministrationRepository extends Repository<JournalAdministration, UUID> {

    JournalAdministration saveAndFlush(JournalAdministration entree);
}
