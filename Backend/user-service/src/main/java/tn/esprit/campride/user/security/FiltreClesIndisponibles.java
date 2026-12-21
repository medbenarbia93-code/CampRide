package tn.esprit.campride.user.security;

import com.nimbusds.jose.RemoteKeySourceException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.oauth2.jwt.JwtDecoderInitializationException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Answers 503 when a token could not be validated because Keycloak's signing keys could not be retrieved: the token
 * is then neither accepted nor declared invalid. A token that fails validation never gets here (401 by the bearer
 * filter), and any other failure is left as it is. Not a bean: it belongs to the security chain only.
 */
public class FiltreClesIndisponibles extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(FiltreClesIndisponibles.class);

    private final ReponsesErreurSecurite erreurs;
    private final RecuperationDesCles recuperation;

    public FiltreClesIndisponibles(ReponsesErreurSecurite erreurs, RecuperationDesCles recuperation) {
        this.erreurs = erreurs;
        this.recuperation = recuperation;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        recuperation.debutDeRequete(); // the token is validated further down the chain
        try {
            chain.doFilter(request, response);
        } catch (AuthenticationServiceException | JwtDecoderInitializationException e) {
            if (!clesInaccessibles(e) || response.isCommitted()) {
                throw e;
            }
            // no exception message or trace: they carry Keycloak's internal URL
            log.warn("Signing keys cannot be retrieved: tokens cannot be validated");
            erreurs.indisponible(request, response);
        } finally {
            recuperation.finDeRequete();
        }
    }

    /** The key download failed, or the issuer's configuration that says where the keys are could not be fetched. */
    private static boolean clesInaccessibles(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 10; depth++, cause = cause.getCause()) {
            if (cause instanceof RemoteKeySourceException || cause instanceof RestClientException) {
                return true;
            }
        }
        return false;
    }
}
