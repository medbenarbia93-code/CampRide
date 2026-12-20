package tn.esprit.campride.user.repository;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.enums.CodeRole;

public interface RoleRepository extends JpaRepository<Role, UUID> {

    Optional<Role> findByCode(CodeRole code);
}
