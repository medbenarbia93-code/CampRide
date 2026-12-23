package tn.esprit.campride.testsupport;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * A local token issuer: serves the discovery document and the public key that the PRODUCTION decoder fetches, and
 * signs test tokens. Lives outside the application's base package so it is never component-scanned.
 */
public final class EmetteurDeTest {

    public static final String FRONTEND = "campride-web";
    public static final String VERIFICATEUR = "carpooling-user-reader";
    public static final String SCOPE = "users.driver-verification.read";

    public static final String ISSUER;

    private static final RSAKey CLE = cle();

    static {
        try {
            HttpServer serveur = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ISSUER = "http://127.0.0.1:" + serveur.getAddress().getPort() + "/realms/campride";
            repondre(serveur, "/realms/campride/.well-known/openid-configuration",
                    "{\"issuer\":\"" + ISSUER + "\",\"jwks_uri\":\"" + ISSUER + "/certs\"}");
            repondre(serveur, "/realms/campride/certs", new JWKSet(CLE.toPublicJWK()).toString());
            serveur.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private EmetteurDeTest() {
    }

    private static void repondre(HttpServer serveur, String chemin, String json) {
        serveur.createContext(chemin, echange -> {
            byte[] corps = json.getBytes(StandardCharsets.UTF_8);
            echange.getResponseHeaders().add("Content-Type", "application/json");
            echange.sendResponseHeaders(200, corps.length);
            try (var sortie = echange.getResponseBody()) {
                sortie.write(corps);
            }
        });
    }

    public static RSAKey cle() {
        try {
            return new RSAKeyGenerator(2048).keyID("test").keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256)
                    .generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A token that is valid for this service, issued to {@code client}. */
    public static JWTClaimsSet.Builder revendications(String client, String subject) {
        Instant maintenant = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience("user-service")
                .subject(subject)
                .issueTime(Date.from(maintenant))
                .expirationTime(Date.from(maintenant.plusSeconds(300)))
                .claim("azp", client);
    }

    /** A person signed in through the frontend, holding these realm roles. */
    public static JWTClaimsSet.Builder personne(String subject, String... roles) {
        return revendications(FRONTEND, subject)
                .claim("realm_access", Map.of("roles", List.of(roles)))
                .claim("email", subject + "@campride.test")
                .claim("email_verified", true)
                .claim("given_name", "Test")
                .claim("family_name", "Utilisateur");
    }

    /** Carpooling's service account. */
    public static JWTClaimsSet.Builder verificateur(String subject) {
        return revendications(VERIFICATEUR, subject).claim("scope", SCOPE);
    }

    public static String signer(JWTClaimsSet.Builder revendications) {
        return signer(revendications, CLE);
    }

    public static String signer(JWTClaimsSet.Builder revendications, RSAKey cle) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(),
                    revendications.build());
            jwt.sign(new RSASSASigner(cle));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
