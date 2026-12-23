package tn.esprit.campride.communication.camping;

import feign.RequestInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;

/**
 * Adds this service's own token (client communication-camping-reader); the caller's token is never forwarded.
 * Deliberately not a @Configuration: it applies to the Camping client only.
 */
public class CampingAuthentification {

    @Bean
    RequestInterceptor jetonDeService(OAuth2AuthorizedClientManager clients) {
        return requete -> {
            OAuth2AuthorizedClient client = clients.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId("communication-camping-reader").principal("communication-service")
                    .build());
            if (client == null) {
                throw new IllegalStateException("No service token");
            }
            requete.header(HttpHeaders.AUTHORIZATION, "Bearer " + client.getAccessToken().getTokenValue());
        };
    }
}
