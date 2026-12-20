package tn.esprit.campride.testsupport;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.user.security.Autorisations;
import tn.esprit.campride.user.security.IdentiteUtilisateur;

import java.util.Map;

/**
 * Test-only handlers behind the real filter chain: reaching one means the request was authorized. Imported by the
 * security tests only; it is outside the application's base package.
 */
@RestController
public class RoutesSonde {

    private final Autorisations acces;

    public RoutesSonde(Autorisations acces) {
        this.acces = acces;
    }

    @PostMapping("/api/utilisateurs")
    public IdentiteUtilisateur inscription(JwtAuthenticationToken authentication) {
        return IdentiteUtilisateur.depuis(authentication.getToken());
    }

    @GetMapping("/api/utilisateurs/{subject}")
    public Map<String, Object> consultation(@PathVariable String subject, Authentication authentication) {
        return Map.of("demande", subject,
                "appelant", String.valueOf(authentication.getName()),
                "verificateur", acces.estVerificateurDeConducteur(authentication),
                "autorites", authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList());
    }

    @PatchMapping("/api/utilisateurs/{subject}")
    public void modification() {
    }

    @GetMapping("/api/utilisateurs/{subject}/roles")
    public void roles() {
    }

    @PostMapping("/api/utilisateurs/{subject}/roles")
    public void attribution() {
    }

    @DeleteMapping("/api/utilisateurs/{subject}/roles/{code}")
    public void retrait() {
    }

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
