package tn.esprit.campride.user.security;

import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/**
 * The authenticated person, read from the validated token only, never from the request. For human callers: the
 * converter has already refused their tokens without a UUID subject.
 */
public record IdentiteUtilisateur(UUID subject, String email, boolean emailVerifie, String prenom, String nom) {

    public static IdentiteUtilisateur depuis(Jwt jwt) {
        UUID subject = Uuids.parse(jwt.getSubject())
                .orElseThrow(() -> new IllegalStateException("Not a human token: the subject is not a UUID"));
        return new IdentiteUtilisateur(subject, texte(jwt, "email"),
                Boolean.TRUE.equals(jwt.getClaims().get("email_verified")),
                texte(jwt, "given_name"), texte(jwt, "family_name"));
    }

    private static String texte(Jwt jwt, String claim) {
        return jwt.getClaims().get(claim) instanceof String value ? value : null;
    }

    /** Personal data: never let it reach a log through toString(). */
    @Override
    public String toString() {
        return "IdentiteUtilisateur[subject=" + subject + "]";
    }
}
