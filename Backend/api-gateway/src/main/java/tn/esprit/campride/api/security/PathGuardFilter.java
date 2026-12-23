package tn.esprit.campride.api.security;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

/**
 * Runs before authentication and authorization, for every method and whatever the caller's identity.
 *
 * <ol>
 *   <li>Refuses (400) ambiguous paths: dot segments, empty segments, backslashes, matrix parameters and encoded
 *       separators. The Gateway matches the decoded path but forwards the raw one; a servlet container downstream
 *       normalizes it, so {@code /api/vehicules/../trajets/1/blocages} would otherwise reach a path the Gateway never
 *       evaluated.</li>
 *   <li>Refuses (403) the endpoints that are internal to the platform and must never be reachable from outside:
 *       Carpooling's seat blocking (called by Booking Service directly, with its own service token) and Payment's
 *       database diagnostic.</li>
 * </ol>
 */
public final class PathGuardFilter implements WebFilter {

    /** Internal endpoints: reachable service to service only. */
    public static final List<String> INTERNAL_PATTERNS = List.of(
            "/api/trajets/*/blocages", "/api/trajets/*/blocages/**",
            "/api/paiements/health", "/api/paiements/health/**");

    private static final Pattern AMBIGUOUS_RAW_PATH = Pattern.compile(
            "(^|/)(\\.|%2e)(\\.|%2e)?(/|$)|//|\\\\|;|%2f|%5c|%00|%25|%3b|%2e%2e", Pattern.CASE_INSENSITIVE);

    private final List<PathPattern> internal = INTERNAL_PATTERNS.stream()
            .map(PathPatternParser.defaultInstance::parse).toList();
    private final JsonSecurityErrors errors;

    public PathGuardFilter(JsonSecurityErrors errors) {
        this.errors = errors;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String raw = exchange.getRequest().getURI().getRawPath();
        if (raw != null && AMBIGUOUS_RAW_PATH.matcher(raw.toLowerCase(Locale.ROOT)).find()) {
            return errors.write(exchange, HttpStatus.BAD_REQUEST, JsonSecurityErrors.BAD_PATH, null);
        }
        var path = exchange.getRequest().getPath().pathWithinApplication();
        if (internal.stream().anyMatch(p -> p.matches(path))) {
            return errors.write(exchange, HttpStatus.FORBIDDEN, JsonSecurityErrors.INTERNAL, null);
        }
        return chain.filter(exchange);
    }
}
