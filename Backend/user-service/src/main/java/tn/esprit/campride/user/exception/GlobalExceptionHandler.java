package tn.esprit.campride.user.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tn.esprit.campride.user.dto.ErrorResponseDTO;

import java.time.Instant;
import java.util.List;

/**
 * JSON errors in the shared CampRide shape. Messages are fixed: no exception text, SQL or submitted value is ever
 * returned or logged, since they can carry personal data.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler
    public ResponseEntity<Object> emailNonVerifie(EmailNonVerifieException e, HttpServletRequest request) {
        return reponse(HttpStatus.FORBIDDEN, "L'adresse email doit etre verifiee", request.getRequestURI(),
                List.of());
    }

    @ExceptionHandler
    public ResponseEntity<Object> revendicationsInvalides(RevendicationsInvalidesException e,
                                                          HttpServletRequest request) {
        return reponse(HttpStatus.BAD_REQUEST, "Informations du compte manquantes ou invalides",
                request.getRequestURI(), e.getRevendications());
    }

    @ExceptionHandler
    public ResponseEntity<Object> profilExistant(ProfilDejaExistantException e, HttpServletRequest request) {
        return reponse(HttpStatus.CONFLICT, "Un profil existe deja pour ce compte ou cet email",
                request.getRequestURI(), List.of());
    }

    /** Carpooling recognises an unknown user by this code, and by nothing else. */
    @ExceptionHandler
    public ResponseEntity<Object> profilIntrouvable(ProfilIntrouvableException e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponseDTO(Instant.now(), 404,
                HttpStatus.NOT_FOUND.getReasonPhrase(), "Profil introuvable", request.getRequestURI(), List.of(),
                "USER_NOT_FOUND"));
    }

    @ExceptionHandler
    public ResponseEntity<Object> sujetInvalide(SujetInvalideException e, HttpServletRequest request) {
        return reponse(HttpStatus.BAD_REQUEST, "Identifiant invalide", request.getRequestURI(), List.of());
    }

    @ExceptionHandler
    public ResponseEntity<Object> roleInconnu(RoleInconnuException e, HttpServletRequest request) {
        return reponse(HttpStatus.BAD_REQUEST, "Role inconnu", request.getRequestURI(), List.of());
    }

    @ExceptionHandler
    public ResponseEntity<Object> attributionIntrouvable(AttributionIntrouvableException e,
                                                         HttpServletRequest request) {
        return reponse(HttpStatus.NOT_FOUND, "Role non attribue", request.getRequestURI(), List.of());
    }

    @ExceptionHandler
    public ResponseEntity<Object> attributionExistante(AttributionDejaExistanteException e,
                                                       HttpServletRequest request) {
        return reponse(HttpStatus.CONFLICT, "Role deja attribue", request.getRequestURI(), List.of());
    }

    @ExceptionHandler
    public ResponseEntity<Object> regleDeRole(RegleDeRoleException e, HttpServletRequest request) {
        return reponse(HttpStatus.CONFLICT, e.getMessage(), request.getRequestURI(), List.of());
    }

    /** A refusal decided inside a transaction, after the filter chain let the request through. */
    @ExceptionHandler
    public ResponseEntity<Object> accesRefuse(AccessDeniedException e, HttpServletRequest request) {
        return reponse(HttpStatus.FORBIDDEN, "Acces refuse", request.getRequestURI(), List.of());
    }

    /** Deadlock or lock wait timeout: nothing was written, the request can be sent again. */
    @ExceptionHandler
    public ResponseEntity<Object> accesConcurrent(ConcurrencyFailureException e, HttpServletRequest request) {
        return reponse(HttpStatus.SERVICE_UNAVAILABLE, "Operation momentanement impossible, reessayez",
                request.getRequestURI(), List.of());
    }

    @ExceptionHandler
    public ResponseEntity<Object> inattendue(Exception e, HttpServletRequest request) {
        // the route pattern, not the URI, which carries the user's subject
        log.error("Request failed: {} {}{}", request.getMethod(),
                request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE), traceSansMessages(e));
        return reponse(HttpStatus.INTERNAL_SERVER_ERROR, "Erreur interne", request.getRequestURI(), List.of());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        List<String> details = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " : " + error.getDefaultMessage())
                .sorted().toList();
        return reponse(HttpStatus.BAD_REQUEST, "Requete invalide", chemin(request), details);
    }

    /** Every other error Spring MVC detects (unreadable body, media type, method...). */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode statusCode, WebRequest request) {
        HttpStatus status = HttpStatus.valueOf(statusCode.value());
        return ResponseEntity.status(status).headers(headers).body(corps(status,
                status.is4xxClientError() ? "Requete invalide" : "Erreur interne", chemin(request), List.of()));
    }

    private static String chemin(WebRequest request) {
        return request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : "";
    }

    private static ResponseEntity<Object> reponse(HttpStatus status, String message, String path,
                                                  List<String> details) {
        return ResponseEntity.status(status).body(corps(status, message, path, details));
    }

    private static ErrorResponseDTO corps(HttpStatus status, String message, String path, List<String> details) {
        return new ErrorResponseDTO(Instant.now(), status.value(), status.getReasonPhrase(), message, path, details);
    }

    /** Exception types and frames, without any message. */
    private static String traceSansMessages(Throwable failure) {
        StringBuilder trace = new StringBuilder();
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 10; depth++, current = current.getCause()) {
            trace.append(depth == 0 ? "\n" : "\nCaused by: ").append(current.getClass().getName());
            StackTraceElement[] frames = current.getStackTrace();
            for (int i = 0; i < Math.min(frames.length, 15); i++) {
                trace.append("\n\tat ").append(frames[i]);
            }
        }
        return trace.toString();
    }
}
