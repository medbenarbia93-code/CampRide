package tn.esprit.campride.api.security;

import java.net.ConnectException;
import java.net.UnknownHostException;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

/**
 * A service that is stopped, restarting or not registered: a JSON 503 rather than a 500. The connection was never
 * opened, so the request was not processed and can be sent again.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ServiceUnavailableHandler implements WebExceptionHandler {

    private final JsonSecurityErrors errors;

    public ServiceUnavailableHandler(JsonSecurityErrors errors) {
        this.errors = errors;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (ex instanceof ConnectException || ex instanceof UnknownHostException || ex instanceof NotFoundException) {
            return errors.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, JsonSecurityErrors.SERVICE_UNAVAILABLE, null);
        }
        return Mono.error(ex);
    }
}
