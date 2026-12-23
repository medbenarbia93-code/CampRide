package tn.esprit.campride.camping.client;

import feign.RequestInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;

/**
 * Adds this service's own token (client camping-user-reader); the caller's token is never forwarded. Deliberately not
 * a @Configuration: it applies to the User Service client only.
 */
public class UserServiceAuthentification {

    @Bean
    RequestInterceptor jetonDeService(OAuth2AuthorizedClientManager clients) {
        return requete -> {
            OAuth2AuthorizedClient client = clients.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId("camping-user-reader").principal("camping-service").build());
            if (client == null) {
                throw new IllegalStateException("No service token");
            }
            requete.header(HttpHeaders.AUTHORIZATION, "Bearer " + client.getAccessToken().getTokenValue());
        };
    }
}
