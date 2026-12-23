package tn.esprit.campride.camping.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tn.esprit.campride.camping.dto.Dtos.ErrorResponse;

import java.time.Instant;
import java.util.List;

@RestControllerAdvice
public class GestionErreurs extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GestionErreurs.class);

    @ExceptionHandler
    ResponseEntity<Object> metier(ErreurMetier e, HttpServletRequest request) {
        return reponse(e.getStatut(), e.getMessage(), request.getRequestURI(), List.of());
    }

    @ExceptionHandler
    ResponseEntity<Object> integrite(DataIntegrityViolationException e, HttpServletRequest request) {
        return reponse(HttpStatus.CONFLICT, "Conflit avec des données existantes", request.getRequestURI(), List.of());
    }

    @ExceptionHandler
    ResponseEntity<Object> concurrence(ConcurrencyFailureException e, HttpServletRequest request) {
        return reponse(HttpStatus.SERVICE_UNAVAILABLE, "Opération momentanément impossible, réessayez",
                request.getRequestURI(), List.of());
    }

    @ExceptionHandler
    ResponseEntity<Object> inattendue(Exception e, HttpServletRequest request) {
        log.error("Request failed: {}", request.getMethod(), e);
        return reponse(HttpStatus.INTERNAL_SERVER_ERROR, "Erreur interne", request.getRequestURI(), List.of());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        List<String> details = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " : " + error.getDefaultMessage()).sorted().toList();
        return reponse(HttpStatus.BAD_REQUEST, "Requête invalide", chemin(request), details);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode statusCode, WebRequest request) {
        HttpStatus status = HttpStatus.valueOf(statusCode.value());
        return ResponseEntity.status(status).headers(headers).body(new ErrorResponse(Instant.now(), status.value(),
                status.getReasonPhrase(), status.is4xxClientError() ? "Requête invalide" : "Erreur interne",
                chemin(request), List.of()));
    }

    private static String chemin(WebRequest request) {
        return request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : "";
    }

    private static ResponseEntity<Object> reponse(HttpStatus status, String message, String path,
                                                  List<String> details) {
        return ResponseEntity.status(status).body(new ErrorResponse(Instant.now(), status.value(),
                status.getReasonPhrase(), message, path, details));
    }
}
