package tn.esprit.campride.testsupport;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only handlers behind the real filter chain, for the routes that have no production controller yet: reaching
 * one means the request was authorized. Imported by the security tests only; it is outside the application's base
 * package.
 */
@RestController
public class RoutesSonde {

    @PatchMapping("/api/utilisateurs/{subject}/statut")
    public void statut() {
    }

    // handlers that no rule lists: they must stay unreachable
    @PutMapping("/api/utilisateurs/{subject}")
    public void nonListeePut() {
    }

    @GetMapping({"/api/utilisateurs", "/api/interne"})
    public void nonListeeGet() {
    }
}
