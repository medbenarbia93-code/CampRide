package tn.esprit.campride.api.security;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

/**
 * Spring Security does not send an {@link AuthenticationServiceException} to the entry point: it re-throws it, because
 * it signals an infrastructure failure rather than bad credentials. Here it means the token could not be verified
 * (Keycloak's key set unreachable): the honest answer is a JSON 503, not an HTML/500 error, and never an acceptance.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AuthenticationUnavailableHandler implements WebExceptionHandler {

    private final JsonSecurityErrors errors;

    public AuthenticationUnavailableHandler(JsonSecurityErrors errors) {
        this.errors = errors;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (ex instanceof AuthenticationServiceException) {
            return errors.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, JsonSecurityErrors.AUTH_UNAVAILABLE, null);
        }
        return Mono.error(ex);
    }
}
