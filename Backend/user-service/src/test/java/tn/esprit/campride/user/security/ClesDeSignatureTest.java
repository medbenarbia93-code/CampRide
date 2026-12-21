package tn.esprit.campride.user.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static tn.esprit.campride.testsupport.EmetteurDeTest.personne;
import static tn.esprit.campride.testsupport.EmetteurDeTest.signer;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tn.esprit.campride.testsupport.EmetteurDeTest;

/** An issuer that can be taken down and brought back, to tell an outage from a bad token. */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class ClesDeSignatureTest {

    private static final String SUBJECT = "00000000-0000-4000-8000-0000000000b1";

    private static final AtomicBoolean DECOUVERTE_EN_PANNE = new AtomicBoolean();
    private static final AtomicBoolean CLES_EN_PANNE = new AtomicBoolean();
    private static final RSAKey CLE = EmetteurDeTest.cle();
    private static final String ISSUER = demarrer();

    private static String demarrer() {
        try {
            HttpServer serveur = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            String issuer = "http://127.0.0.1:" + serveur.getAddress().getPort() + "/realms/campride";
            repondre(serveur, "/realms/campride/.well-known/openid-configuration", DECOUVERTE_EN_PANNE,
                    () -> "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer + "/certs\"}");
            repondre(serveur, "/realms/campride/certs", CLES_EN_PANNE,
                    () -> new JWKSet(CLE.toPublicJWK()).toString());
            serveur.start();
            return issuer;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void repondre(HttpServer serveur, String chemin, AtomicBoolean panne, Supplier<String> json) {
        serveur.createContext(chemin, echange -> {
            byte[] corps = json.get().getBytes(StandardCharsets.UTF_8);
            echange.getResponseHeaders().add("Content-Type", "application/json");
            echange.sendResponseHeaders(panne.get() ? 503 : 200, corps.length);
            try (var sortie = echange.getResponseBody()) {
                sortie.write(corps);
            }
        });
    }

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
    }

    @Autowired
    private MockMvc mvc;

    private MockHttpServletResponse lire(String token) throws Exception {
        return mvc.perform(get("/api/utilisateurs/" + SUBJECT).header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
    }

    private static String valide() {
        return signer(personne(SUBJECT).issuer(ISSUER), CLE);
    }

    private static String cleInconnue() throws JOSEException {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("autre").build(),
                personne(SUBJECT).issuer(ISSUER).build());
        jwt.sign(new RSASSASigner(EmetteurDeTest.cle()));
        return jwt.serialize();
    }

    /** Accepted: the request reaches the service, which has no profile for this person. */
    private void accepte(String token) throws Exception {
        assertThat(lire(token).getStatus()).isEqualTo(404);
    }

    private void refuse(String token) throws Exception {
        MockHttpServletResponse reponse = lire(token);
        assertThat(reponse.getStatus()).isEqualTo(401);
        assertThat(reponse.getHeader("WWW-Authenticate")).startsWith("Bearer error=\"invalid_token\"")
                .doesNotContain("127.0.0.1");
    }

    private void indisponible(String token) throws Exception {
        MockHttpServletResponse reponse = lire(token);
        assertThat(reponse.getStatus()).isEqualTo(503);
        assertThat(reponse.getHeader("WWW-Authenticate")).isNull();
        assertThat(reponse.getContentAsString()).contains("\"message\":\"Service momentanement indisponible\"")
                .doesNotContain("127.0.0.1", "Exception", token);
    }

    /** One scenario, in order: the decoder and its key cache are the application's own and keep their state. */
    @Test
    void tellsAnOutageFromABadTokenAndKeepsUsingCachedKeys(CapturedOutput sortie) throws Exception {
        DECOUVERTE_EN_PANNE.set(true);
        indisponible(valide());

        DECOUVERTE_EN_PANNE.set(false);
        CLES_EN_PANNE.set(true);
        indisponible(valide()); // no key yet: nothing is accepted

        CLES_EN_PANNE.set(false);
        accepte(valide());      // recovers without a restart

        DECOUVERTE_EN_PANNE.set(true);
        CLES_EN_PANNE.set(true);
        accepte(valide());      // cached key
        refuse(signer(personne(SUBJECT).issuer(ISSUER), EmetteurDeTest.cle()));
        refuse(signer(personne(SUBJECT).issuer(ISSUER).expirationTime(Date.from(Instant.now().minusSeconds(120))),
                CLE));
        refuse("not-a-jwt");
        indisponible(cleInconnue()); // may be a rotated key: cannot be judged
        accepte(valide());

        CLES_EN_PANNE.set(false);
        refuse(cleInconnue());

        assertThat(sortie.getAll()).contains("Signing keys cannot be retrieved")
                .doesNotContain(ISSUER, "/certs");
    }

    @Test
    void anyOtherValidationFailureIsNotCalledAnOutage() {
        var filtre = new FiltreClesIndisponibles(new ReponsesErreurSecurite(null),
                new RecuperationDesCles(Duration.ofMillis(500), Duration.ofSeconds(1)));
        var panne = new AuthenticationServiceException("x", new JwtException("x", new JOSEException("x")));
        var reponse = new MockHttpServletResponse();

        assertThatThrownBy(() -> filtre.doFilter(new MockHttpServletRequest(), reponse, (req, res) -> {
            throw panne;
        })).isSameAs(panne);
        assertThat(reponse.getStatus()).isEqualTo(200);
    }
}
