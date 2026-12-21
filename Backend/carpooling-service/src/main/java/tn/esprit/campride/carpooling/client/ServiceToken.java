package tn.esprit.campride.carpooling.client;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.DefaultClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import tn.esprit.campride.carpooling.client.UserServiceException.Reason;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

/**
 * The service account's access token for User Service. Spring's authorized-client management keeps it and renews it
 * 60 s before it expires; {@link #evict} drops it once User Service has rejected it. No request is retried here.
 */
class ServiceToken {

    static final String REGISTRATION_ID = "user-service";

    private final ClientRegistrationRepository registrations; // null: no OAuth client configured
    private final OAuth2AuthorizedClientService store;
    private final OAuth2AuthorizedClientManager manager;
    private final Object storeLock = new Object(); // makes "evict only the rejected token" atomic

    ServiceToken(ClientRegistrationRepository registrations, OAuth2AuthorizedClientService store,
                 Duration connectTimeout, Duration readTimeout) {
        this.registrations = registrations;
        this.store = store;
        this.manager = registrations == null ? null : manager(connectTimeout, readTimeout);
    }

    private OAuth2AuthorizedClientManager manager(Duration connectTimeout, Duration readTimeout) {
        // the JDK client, unlike HttpURLConnection, still reports the status of a 401 to a POST
        var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build());
        requestFactory.setReadTimeout(readTimeout);
        var restTemplate = new RestTemplate(List.of(
                new FormHttpMessageConverter(), new OAuth2AccessTokenResponseHttpMessageConverter()));
        restTemplate.setRequestFactory(requestFactory);
        restTemplate.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        var tokenClient = new DefaultClientCredentialsTokenResponseClient();
        tokenClient.setRestOperations(restTemplate);

        var clientManager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, store);
        clientManager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(c -> c.accessTokenResponseClient(tokenClient))
                .build());
        clientManager.setAuthorizationSuccessHandler((client, principal, attributes) -> {
            synchronized (storeLock) {
                store.saveAuthorizedClient(client, principal);
            }
        });
        return clientManager;
    }

    /** @throws UserServiceException when no token can be obtained: the request must then not be sent. */
    String value() {
        ClientRegistration registration = registration();
        if (registration == null || !StringUtils.hasText(registration.getClientSecret())) {
            throw new UserServiceRejectionException(Reason.TOKEN_NOT_CONFIGURED);
        }
        try {
            // a fixed principal: the token belongs to this service, whoever is calling us
            OAuth2AuthorizedClient client = manager.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId(REGISTRATION_ID)
                    .principal(registration.getClientId())
                    .build());
            if (client == null) {
                throw new UserServiceRejectionException(Reason.TOKEN_NOT_CONFIGURED);
            }
            return client.getAccessToken().getTokenValue();
        } catch (OAuth2AuthorizationException e) {
            throw classify(e);
        }
    }

    /** Forgets the cached token if it still is the rejected one; a newer token obtained meanwhile is kept. */
    void evict(String rejected) {
        ClientRegistration registration = registration();
        if (registration == null) {
            return;
        }
        synchronized (storeLock) {
            OAuth2AuthorizedClient cached = store.loadAuthorizedClient(REGISTRATION_ID, registration.getClientId());
            if (cached != null && cached.getAccessToken().getTokenValue().equals(rejected)) {
                store.removeAuthorizedClient(REGISTRATION_ID, registration.getClientId());
            }
        }
    }

    private ClientRegistration registration() {
        return registrations == null ? null : registrations.findByRegistrationId(REGISTRATION_ID);
    }

    private static UserServiceException classify(OAuth2AuthorizationException failure) {
        switch (failure.getError().getErrorCode()) {
            case "invalid_client", "unauthorized_client" -> {
                return new UserServiceRejectionException(Reason.INVALID_CLIENT_CREDENTIALS);
            }
            case "invalid_scope" -> {
                return new UserServiceRejectionException(Reason.INVALID_SCOPE);
            }
            case "invalid_request", "invalid_grant", "unsupported_grant_type" -> {
                return new UserServiceRejectionException(Reason.TOKEN_REQUEST_REJECTED);
            }
            default -> {
                // "invalid_token_response" covers every other failure: the cause tells them apart
            }
        }
        // timeouts first: the request factory may wrap one in a plain IOException
        for (Throwable t = failure.getCause(); t != null; t = t.getCause()) {
            if (t instanceof HttpTimeoutException || t instanceof TimeoutException) {
                return new UserServiceException(Reason.TOKEN_ENDPOINT_TIMEOUT);
            }
        }
        for (Throwable t = failure.getCause(); t != null; t = t.getCause()) {
            if (t instanceof HttpStatusCodeException http) {
                int status = http.getStatusCode().value();
                return status == 401 || status == 403
                        ? new UserServiceRejectionException(Reason.INVALID_CLIENT_CREDENTIALS)
                        : new UserServiceException(Reason.TOKEN_ENDPOINT_UNAVAILABLE);
            }
            if (t instanceof HttpMessageConversionException) {
                return new UserServiceException(Reason.INVALID_TOKEN_RESPONSE);
            }
            if (t instanceof IOException) {
                return new UserServiceException(Reason.TOKEN_ENDPOINT_UNAVAILABLE);
            }
        }
        return new UserServiceException(Reason.INVALID_TOKEN_RESPONSE);
    }
}
