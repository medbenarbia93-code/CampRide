package tn.esprit.campride.user.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.JwkSetUriJwtDecoderBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;
import tn.esprit.campride.user.security.RecuperationDesCles;

import java.time.Duration;

/**
 * The time-outs of the JWT decoder's calls to Keycloak. Spring Boot applies the customizer to the decoder it builds,
 * from the issuer's discovery document as from an explicit JWK set URI. Signature, issuer, audience and date checks,
 * the key cache and every other HTTP client are left as they are.
 */
@Configuration(proxyBeanMethods = false)
public class JwtDecoderHttpConfig {

    @Bean
    RecuperationDesCles recuperationDesCles(
            @Value("${user.security.jwt-connect-timeout:500ms}") Duration connexion,
            @Value("${user.security.jwt-read-timeout:1s}") Duration lecture) {
        return new RecuperationDesCles(
                valide("user.security.jwt-connect-timeout (USER_JWT_CONNECT_TIMEOUT)", connexion),
                valide("user.security.jwt-read-timeout (USER_JWT_READ_TIMEOUT)", lecture));
    }

    @Bean
    JwkSetUriJwtDecoderBuilderCustomizer delaisDuDecodeurJwt(RecuperationDesCles recuperation) {
        return builder -> builder.restOperations(recuperation.client());
    }

    /** Zero, and anything that rounds to it, would mean waiting for ever. */
    private static Duration valide(String nom, Duration delai) {
        Assert.state(delai != null && delai.compareTo(Duration.ofMillis(1)) >= 0
                        && delai.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) <= 0,
                nom + " must be a duration of at least 1 ms, such as 500ms or 1s");
        return delai;
    }
}
