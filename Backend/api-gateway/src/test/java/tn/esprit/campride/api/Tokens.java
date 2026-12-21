package tn.esprit.campride.api;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/** Signs test tokens like Keycloak would (RS256, "iss", "sub", "exp"); the public half is trusted by the test decoder. */
final class Tokens {

    static final String ISSUER = "http://localhost:8180/realms/campride";
    static final RSAKey KEY = generate();
    private static final RSAKey OTHER_KEY = generate();

    private Tokens() {
    }

    private static RSAKey generate() {
        try {
            return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A valid token of a member: audience of ANOTHER service and no role, to prove the Gateway judges neither. */
    static String valid() {
        return sign(KEY, ISSUER, Instant.now().plusSeconds(300), Instant.now().minusSeconds(10), List.of("some-other-service"));
    }

    static String validForAudience(String audience) {
        return sign(KEY, ISSUER, Instant.now().plusSeconds(300), Instant.now().minusSeconds(10), List.of(audience));
    }

    /** A valid token carrying these Keycloak realm roles ({@code realm_access.roles}). */
    static String withRealmRoles(String... roles) {
        return sign(KEY, ISSUER, Instant.now().plusSeconds(300), Instant.now().minusSeconds(10), List.of("payment-service"),
                java.util.Map.of("realm_access", java.util.Map.of("roles", List.of(roles))));
    }

    /** Same names in places that are NOT the realm roles: must not count. */
    static String withRoleLookalikes() {
        return sign(KEY, ISSUER, Instant.now().plusSeconds(300), Instant.now().minusSeconds(10), List.of("payment-service"),
                java.util.Map.of("roles", List.of("ADMINISTRATEUR"), "scope", "ADMINISTRATEUR ROLE_ADMINISTRATEUR",
                        "resource_access", java.util.Map.of("campride-web", java.util.Map.of("roles", List.of("ADMINISTRATEUR")))));
    }

    static String expired() {
        return sign(KEY, ISSUER, Instant.now().minusSeconds(60), Instant.now().minusSeconds(600), List.of());
    }

    static String notYetValid() {
        return sign(KEY, ISSUER, Instant.now().plusSeconds(900), Instant.now().plusSeconds(600), List.of());
    }

    static String wrongIssuer() {
        return sign(KEY, "http://evil.example/realms/campride", Instant.now().plusSeconds(300), Instant.now(), List.of());
    }

    static String signedByAnotherKey() {
        return sign(OTHER_KEY, ISSUER, Instant.now().plusSeconds(300), Instant.now(), List.of());
    }

    /** Unsigned token ("alg":"none"), the classic downgrade. */
    static String unsigned() {
        String header = b64("{\"alg\":\"none\",\"typ\":\"JWT\"}");
        String body = b64("{\"iss\":\"" + ISSUER + "\",\"sub\":\"x\",\"exp\":" + (Instant.now().getEpochSecond() + 300) + "}");
        return header + "." + body + ".";
    }

    private static String b64(String s) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String sign(RSAKey key, String issuer, Instant exp, Instant nbf, List<String> audience) {
        return sign(key, issuer, exp, nbf, audience, java.util.Map.of());
    }

    private static String sign(RSAKey key, String issuer, Instant exp, Instant nbf, List<String> audience,
                               java.util.Map<String, Object> extraClaims) {
        try {
            JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(issuer).subject(UUID.randomUUID().toString())
                    .audience(audience).expirationTime(Date.from(exp)).notBeforeTime(Date.from(nbf)).issueTime(new Date())
                    .claim("azp", "campride-web");
            extraClaims.forEach(claims::claim);
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT)
                    .keyID(key.getKeyID()).build(), claims.build());
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
