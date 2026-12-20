package tn.esprit.campride.user.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import tn.esprit.campride.user.entity.InitialisationAdmin;

import java.util.Optional;

public interface InitialisationAdminRepository extends JpaRepository<InitialisationAdmin, Integer> {

    /** Locks the marker until the end of the transaction: instances initialize one after the other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<InitialisationAdmin> findWithLockById(Integer id);
}
