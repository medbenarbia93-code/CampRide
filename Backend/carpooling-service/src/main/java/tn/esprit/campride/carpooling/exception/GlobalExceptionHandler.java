package tn.esprit.campride.carpooling.exception;

import tn.esprit.campride.carpooling.dto.ErrorResponseDTO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponseDTO> handleInvalidBody(MethodArgumentNotValidException ex,
                                                              HttpServletRequest req) {
        List<String> details = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + " : " + e.getDefaultMessage())
                .sorted()
                .toList();
        return build(HttpStatus.BAD_REQUEST, "Donnees invalides", req, details);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponseDTO> handleConstraintViolation(ConstraintViolationException ex,
                                                                      HttpServletRequest req) {
        List<String> details = ex.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + " : " + v.getMessage())
                .sorted()
                .toList();
        return build(HttpStatus.BAD_REQUEST, "Donnees invalides", req, details);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class, TrajetInvalideException.class})
    public ResponseEntity<ErrorResponseDTO> handleBadRequest(Exception ex, HttpServletRequest req) {
        String message = ex instanceof TrajetInvalideException ? ex.getMessage() : "Requete invalide";
        return build(HttpStatus.BAD_REQUEST, message, req, List.of());
    }

    @ExceptionHandler({IdentiteInvalideException.class, AuthenticationException.class})
    public ResponseEntity<ErrorResponseDTO> handleUnauthorized(Exception ex, HttpServletRequest req) {
        return build(HttpStatus.UNAUTHORIZED, "Authentification requise ou invalide", req, List.of());
    }

    @ExceptionHandler({OperationNonAutoriseeException.class, AccessDeniedException.class})
    public ResponseEntity<ErrorResponseDTO> handleForbidden(Exception ex, HttpServletRequest req) {
        String message = ex instanceof OperationNonAutoriseeException ? ex.getMessage() : "Acces refuse";
        return build(HttpStatus.FORBIDDEN, message, req, List.of());
    }

    @ExceptionHandler({TrajetNotFoundException.class, VehiculeNotFoundException.class,
            NoResourceFoundException.class})
    public ResponseEntity<ErrorResponseDTO> handleNotFound(Exception ex, HttpServletRequest req) {
        String message = ex instanceof NoResourceFoundException ? "Ressource introuvable" : ex.getMessage();
        return build(HttpStatus.NOT_FOUND, message, req, List.of());
    }

    @ExceptionHandler({TrajetStatutInvalideException.class, PlacesInsuffisantesException.class,
            BlocageConflitException.class, TrajetModificationBloqueeException.class,
            DataIntegrityViolationException.class})
    public ResponseEntity<ErrorResponseDTO> handleConflict(Exception ex, HttpServletRequest req) {
        String message = ex instanceof DataIntegrityViolationException
                ? "Conflit avec une ressource existante" : ex.getMessage();
        return build(HttpStatus.CONFLICT, message, req, List.of());
    }

    /**
     * Row-lock wait timeout (innodb_lock_wait_timeout) or deadlock loser: the transaction was rolled back, nothing was
     * written, and the same request may be retried shortly. Never retried here; no database detail is exposed.
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponseDTO> handleLockFailure(PessimisticLockingFailureException ex,
                                                              HttpServletRequest req) {
        log.warn("Verrou de ligne indisponible sur {} : {}", req.getRequestURI(), ex.getClass().getSimpleName());
        ResponseEntity<ErrorResponseDTO> base = build(HttpStatus.SERVICE_UNAVAILABLE,
                "Ressource temporairement verrouillee, veuillez reessayer", req, List.of());
        return ResponseEntity.status(base.getStatusCode()).header(HttpHeaders.RETRY_AFTER, "1").body(base.getBody());
    }

    /** Transient database errors and unavailable connections: safe to retry later. */
    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class})
    public ResponseEntity<ErrorResponseDTO> handleInfrastructure(Exception ex, HttpServletRequest req) {
        log.warn("Indisponibilite temporaire de l'infrastructure : {}", ex.getClass().getSimpleName());
        return build(HttpStatus.SERVICE_UNAVAILABLE, "Service temporairement indisponible", req, List.of());
    }

    @ExceptionHandler(ServiceUtilisateurIndisponibleException.class)
    public ResponseEntity<ErrorResponseDTO> handleUserServiceUnavailable(ServiceUtilisateurIndisponibleException ex,
                                                                         HttpServletRequest req) {
        log.warn("Verification du conducteur impossible : {}", ex.getMessage());
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "Service utilisateur indisponible, veuillez reessayer plus tard", req, List.of());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponseDTO> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex,
                                                                   HttpServletRequest req) {
        return build(HttpStatus.METHOD_NOT_ALLOWED, "Methode non supportee", req, List.of());
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponseDTO> handleMediaType(HttpMediaTypeNotSupportedException ex,
                                                            HttpServletRequest req) {
        return build(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Type de contenu non supporte", req, List.of());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponseDTO> handleUnexpected(Exception ex, HttpServletRequest req) {
        log.error("Erreur inattendue sur {}", req.getRequestURI(), ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "Erreur interne", req, List.of());
    }

    private static ResponseEntity<ErrorResponseDTO> build(HttpStatus status, String message,
                                                          HttpServletRequest req, List<String> details) {
        return ResponseEntity.status(status).body(new ErrorResponseDTO(
                Instant.now(), status.value(), status.getReasonPhrase(), message, req.getRequestURI(), details));
    }
}
