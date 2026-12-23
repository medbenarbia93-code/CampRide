package tn.esprit.campride.carpooling.security;

import tn.esprit.campride.carpooling.exception.IdentiteInvalideException;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/** Extracts the caller identity from the JWT subject; never from the request payload. */
public final class AuthenticatedUser {

    private AuthenticatedUser() {
    }

    public static UUID id(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null) {
            throw new IdentiteInvalideException("Authentification requise");
        }
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException e) {
            throw new IdentiteInvalideException("Identite invalide dans le jeton");
        }
    }
}
