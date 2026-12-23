package tn.esprit.campride.user.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tn.esprit.campride.user.dto.ErrorResponseDTO;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/**
 * Generic JSON bodies for the security failures: nothing from the token or the failure is repeated in them. A 401
 * carries the standard RFC 6750 challenge ({@code error="invalid_token"} for a refused token). A 403 carries
 * {@code error="insufficient_scope"} only when a missing OAuth scope is really the reason
 * ({@link #SCOPE_MANQUANT}); ownership, suspension and client refusals have no challenge. Carpooling relies on both
 * error codes.
 */
public class ReponsesErreurSecurite implements AuthenticationEntryPoint, AccessDeniedHandler {

    /** Request attribute set by the authorization rule that found a scope to be the only thing missing. */
    public static final String SCOPE_MANQUANT = ReponsesErreurSecurite.class.getName() + ".scopeManquant";

    private final AuthenticationEntryPoint bearerEntryPoint = new BearerTokenAuthenticationEntryPoint();
    private final AccessDeniedHandler bearerAccessDenied = new BearerTokenAccessDeniedHandler();
    private final ObjectMapper mapper;

    public ReponsesErreurSecurite(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException exception) throws IOException, ServletException {
        bearerEntryPoint.commence(request, response, exception);
        write(request, response, "Authentification requise ou invalide");
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException exception) throws IOException, ServletException {
        if (Boolean.TRUE.equals(request.getAttribute(SCOPE_MANQUANT))) {
            bearerAccessDenied.handle(request, response, exception);
        } else {
            response.setStatus(HttpStatus.FORBIDDEN.value());
        }
        write(request, response, "Acces refuse");
    }

    /** The token could not be validated: no challenge, it has not been judged. */
    void indisponible(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
        write(request, response, "Service momentanement indisponible");
    }

    private void write(HttpServletRequest request, HttpServletResponse response, String message) throws IOException {
        HttpStatus status = HttpStatus.valueOf(response.getStatus());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), new ErrorResponseDTO(Instant.now(), status.value(),
                status.getReasonPhrase(), message, request.getRequestURI(), List.of()));
    }
}
