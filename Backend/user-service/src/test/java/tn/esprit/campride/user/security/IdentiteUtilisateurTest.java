package tn.esprit.campride.user.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class IdentiteUtilisateurTest {

    private static final String SUBJECT = "00000000-0000-4000-8000-00000000000a";

    private static Jwt.Builder jwt() {
        return Jwt.withTokenValue("token").header("alg", "RS256").subject(SUBJECT.toUpperCase());
    }

    @Test
    void readsTheIdentityClaims() {
        IdentiteUtilisateur identite = IdentiteUtilisateur.depuis(jwt()
                .claim("email", "amal@campride.test").claim("email_verified", true)
                .claim("given_name", "Amal").claim("family_name", "Test").build());

        assertThat(identite).isEqualTo(new IdentiteUtilisateur(UUID.fromString(SUBJECT), "amal@campride.test",
                true, "Amal", "Test"));
        assertThat(identite.toString()).doesNotContain("Amal", "campride.test");
    }

    @Test
    void onlyTheBooleanTrueIsAVerifiedEmailAndOnlyTextIsText() {
        assertThat(IdentiteUtilisateur.depuis(jwt().claim("email_verified", "true").build()).emailVerifie())
                .isFalse();
        IdentiteUtilisateur identite = IdentiteUtilisateur.depuis(jwt().claim("email", 12).build());
        assertThat(identite.emailVerifie()).isFalse();
        assertThat(identite.email()).isNull();
    }
}
