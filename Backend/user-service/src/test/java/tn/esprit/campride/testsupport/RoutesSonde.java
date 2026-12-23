package tn.esprit.campride.testsupport;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only handlers on routes that no rule lists, so that their 403 comes from the security rules and not from a
 * missing handler. Imported by the security tests only; it is outside the application's base package.
 */
@RestController
public class RoutesSonde {

    @PutMapping("/api/utilisateurs/{subject}")
    public void nonListeePut() {
    }

    @GetMapping({"/api/utilisateurs", "/api/interne"})
    public void nonListeeGet() {
    }
}
