package tn.esprit.campride.api.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * The only JSON error body written by the Gateway itself, with the shape of the downstream services
 * ({@code timestamp, status, error, message, path, details}). Messages are fixed texts: neither the token nor the
 * decoder's explanation (which can quote claims) is ever echoed or logged.
 */
public final class JsonSecurityErrors implements ServerAuthenticationEntryPoint, ServerAccessDeniedHandler {

    public static final String UNAUTHENTICATED = "Authentification requise ou invalide";
    public static final String FORBIDDEN = "Acces refuse";
    public static final String INTERNAL = "Endpoint interne: non accessible par la passerelle";
    public static final String BAD_ORIGIN = "Origine refusee";
    public static final String BAD_PATH = "Chemin de requete refuse";
    public static final String AUTH_UNAVAILABLE = "Service d'authentification indisponible";
    public static final String SERVICE_UNAVAILABLE = "Service momentanément indisponible, réessayez";

    private final ObjectMapper mapper;

    public JsonSecurityErrors(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** 401 (or 503 when the token could not be checked because Keycloak is unreachable). */
    @Override
    public Mono<Void> commence(ServerWebExchange exchange, AuthenticationException ex) {
        if (ex instanceof AuthenticationServiceException) { // not "bad credentials": the verification itself failed
            return write(exchange, HttpStatus.SERVICE_UNAVAILABLE, AUTH_UNAVAILABLE, null);
        }
        String challenge = ex instanceof OAuth2AuthenticationException ? "Bearer error=\"invalid_token\"" : "Bearer";
        return write(exchange, HttpStatus.UNAUTHORIZED, UNAUTHENTICATED, challenge);
    }

    /** 403, an authenticated caller on a path that nobody may reach through the Gateway. */
    @Override
    public Mono<Void> handle(ServerWebExchange exchange, org.springframework.security.access.AccessDeniedException denied) {
        return write(exchange, HttpStatus.FORBIDDEN, FORBIDDEN, null);
    }

    public Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String message, String challenge) {
        var response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.empty();
        }
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (challenge != null) {
            response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, challenge);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status.value());
        body.put("error", status.getReasonPhrase());
        body.put("message", message);
        body.put("path", exchange.getRequest().getPath().value());
        body.put("details", List.of());
        byte[] bytes;
        try {
            bytes = mapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            bytes = ("{\"status\":" + status.value() + "}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }
}
