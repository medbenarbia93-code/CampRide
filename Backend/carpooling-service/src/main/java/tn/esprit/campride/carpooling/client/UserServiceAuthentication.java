package tn.esprit.campride.carpooling.client;

import feign.RequestInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.DefaultClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.util.List;

/**
 * Feign configuration of {@link UserServiceClient} ONLY: adds a Bearer token obtained with this service's own
 * client-credentials account. Deliberately not a {@code @Configuration}: a component-scanned interceptor would apply to
 * every Feign client. The caller's token is never read, so it cannot be forwarded.
 *
 * <p>Spring's authorized-client management keeps the token and renews it 60 s before it expires. When no token can be
 * obtained the interceptor throws, so the request is never sent unauthenticated.
 */
public class UserServiceAuthentication {

    static final String REGISTRATION_ID = "user-service";

    private static final Logger log = LoggerFactory.getLogger(UserServiceAuthentication.class);

    @Bean
    RequestInterceptor userServiceBearerToken(
            ObjectProvider<ClientRegistrationRepository> registrations,
            ObjectProvider<OAuth2AuthorizedClientService> authorizedClients,
            @Value("${carpooling.user-service.token.connect-timeout:PT1S}") String connectTimeout,
            @Value("${carpooling.user-service.token.read-timeout:PT2S}") String readTimeout) {
        ClientRegistrationRepository repository = registrations.getIfAvailable();
        if (repository == null) {
            return request -> {
                throw notConfigured();
            };
        }
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(DurationStyle.detectAndParse(connectTimeout));
        requestFactory.setReadTimeout(DurationStyle.detectAndParse(readTimeout));
        var restTemplate = new RestTemplate(List.of(
                new FormHttpMessageConverter(), new OAuth2AccessTokenResponseHttpMessageConverter()));
        restTemplate.setRequestFactory(requestFactory);
        restTemplate.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        var tokenClient = new DefaultClientCredentialsTokenResponseClient();
        tokenClient.setRestOperations(restTemplate);

        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                repository, authorizedClients.getObject());
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(c -> c.accessTokenResponseClient(tokenClient))
                .build());

        return request -> request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token(repository, manager));
    }

    private static String token(ClientRegistrationRepository repository,
                                AuthorizedClientServiceOAuth2AuthorizedClientManager manager) {
        ClientRegistration registration = repository.findByRegistrationId(REGISTRATION_ID);
        if (registration == null || !StringUtils.hasText(registration.getClientSecret())) {
            throw notConfigured();
        }
        try {
            // a fixed principal: the token belongs to this service, whoever is calling us
            OAuth2AuthorizedClient client = manager.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId(REGISTRATION_ID)
                    .principal(registration.getClientId())
                    .build());
            if (client == null) {
                throw notConfigured();
            }
            return client.getAccessToken().getTokenValue();
        } catch (OAuth2AuthorizationException e) {
            log.warn("Aucun jeton de service pour User Service : {}", e.getError().getErrorCode());
            throw e;
        }
    }

    private static IllegalStateException notConfigured() {
        log.warn("Aucun jeton de service pour User Service : identifiants client non configures");
        return new IllegalStateException("No client credentials configured for user-service");
    }
}
