package tn.esprit.campride.carpooling.client;

import feign.RequestInterceptor;
import feign.codec.Decoder;
import feign.codec.ErrorDecoder;
import feign.optionals.OptionalDecoder;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.http.HttpMessageConverters;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.cloud.openfeign.support.HttpMessageConverterCustomizer;
import org.springframework.cloud.openfeign.support.ResponseEntityDecoder;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import tn.esprit.campride.carpooling.client.UserServiceException.Reason;
import tn.esprit.campride.carpooling.dto.UserResponseDTO;

/**
 * Feign configuration of {@link UserServiceClient} ONLY: adds a Bearer token obtained with this service's own
 * client-credentials account, classifies error responses and refuses incomplete ones. Deliberately not a {@code @Configuration}: a
 * component-scanned interceptor would apply to every Feign client. The caller's token is never read, so it cannot be
 * forwarded. When no token can be obtained the interceptor throws, so the request is never sent unauthenticated.
 */
public class UserServiceAuthentication {

    @Bean
    ServiceToken userServiceToken(
            ObjectProvider<ClientRegistrationRepository> registrations,
            ObjectProvider<OAuth2AuthorizedClientService> authorizedClients,
            @Value("${carpooling.user-service.token.connect-timeout:PT1S}") String connectTimeout,
            @Value("${carpooling.user-service.token.read-timeout:PT2S}") String readTimeout) {
        ClientRegistrationRepository repository = registrations.getIfAvailable();
        return new ServiceToken(repository, repository == null ? null : authorizedClients.getObject(),
                DurationStyle.detectAndParse(connectTimeout), DurationStyle.detectAndParse(readTimeout));
    }

    @Bean
    RequestInterceptor userServiceBearerToken(ServiceToken token) {
        return request -> request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.value());
    }

    /**
     * The default decoder, plus a completeness check made here, inside the circuit breaker, so that a readable but
     * unusable 200 counts as a failure.
     */
    @Bean
    Decoder userServiceDecoder(ObjectFactory<HttpMessageConverters> converters,
                               ObjectProvider<HttpMessageConverterCustomizer> customizers) {
        Decoder standard = new OptionalDecoder(new ResponseEntityDecoder(new SpringDecoder(converters, customizers)));
        return (response, type) -> {
            Object decoded = standard.decode(response, type);
            if (type == UserResponseDTO.class && !(decoded instanceof UserResponseDTO user && user.estComplet())) {
                throw new UserServiceException(Reason.INVALID_USER_SERVICE_RESPONSE);
            }
            return decoded;
        };
    }

    @Bean
    ErrorDecoder userServiceErrorDecoder(ServiceToken token) {
        return new UserServiceErrorDecoder(token);
    }
}
