package tn.esprit.campride.api.security;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

/**
 * Runs just before the CORS check: a forged {@code Origin} such as {@code http://host:4200.evil} makes Spring's CORS
 * code throw (500). A malformed origin is refused with the Gateway's JSON 403 instead. Well-formed origins, allowed
 * or not, are judged by the CORS configuration itself.
 */
public final class OriginGuardFilter implements WebFilter {

    private final JsonSecurityErrors errors;

    public OriginGuardFilter(JsonSecurityErrors errors) {
        this.errors = errors;
    }

    static boolean wellFormed(String origin) {
        if ("null".equals(origin)) {
            return true; // an opaque origin: refused later by the CORS check, like any other unknown one
        }
        try {
            UriComponentsBuilder.fromOriginHeader(origin).build().getPort();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String origin = exchange.getRequest().getHeaders().getOrigin();
        if (origin != null && !wellFormed(origin)) {
            return errors.write(exchange, HttpStatus.FORBIDDEN, JsonSecurityErrors.BAD_ORIGIN, null);
        }
        return chain.filter(exchange);
    }
}
