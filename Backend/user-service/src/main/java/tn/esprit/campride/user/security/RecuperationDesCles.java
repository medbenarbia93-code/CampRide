package tn.esprit.campride.user.security;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestOperations;
import org.springframework.web.client.RestTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;

/**
 * The HTTP client with which the JWT decoder, and nothing else, reads Keycloak's discovery document and signing keys.
 * Every call has a connect and a read time-out.
 *
 * <p>The decoder makes these calls one at a time, under a lock, and remembers no failure: time-outs alone would make
 * the N-th request queued behind a silent Keycloak wait N of them. So a request does not call Keycloak once a
 * retrieval has failed while it was waiting: it takes that failure for its own. A request arriving afterwards calls
 * again, so the recovery is not delayed, and nothing is retried.
 */
public final class RecuperationDesCles implements ClientHttpRequestInterceptor {

    private final SimpleClientHttpRequestFactory fabrique = new SimpleClientHttpRequestFactory();
    private final RestTemplate client = new RestTemplate(fabrique);
    private final ThreadLocal<Long> debutDeRequete = new ThreadLocal<>();
    private volatile Long dernierEchec; // System.nanoTime() of the last retrieval that failed

    public RecuperationDesCles(Duration connexion, Duration lecture) {
        fabrique.setConnectTimeout(connexion);
        fabrique.setReadTimeout(lecture);
        client.getInterceptors().add(this);
    }

    public RestOperations client() {
        return client;
    }

    /** The current thread starts handling a request; {@link #finDeRequete()} must follow. */
    public void debutDeRequete() {
        debutDeRequete.set(System.nanoTime());
    }

    public void finDeRequete() {
        debutDeRequete.remove();
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        Long debut = debutDeRequete.get();
        Long echec = dernierEchec;
        if (debut != null && echec != null && echec - debut > 0) {
            throw new IOException("A key retrieval failed while this request was waiting");
        }
        try {
            ClientHttpResponse reponse = execution.execute(request, body);
            HttpStatusCode statut = reponse.getStatusCode();
            if (statut.is5xxServerError()) {
                dernierEchec = System.nanoTime();
            }
            // read here, so that a server that stops after its headers counts as a failure too
            return statut.is2xxSuccessful() ? enMemoire(reponse) : reponse;
        } catch (IOException e) {
            dernierEchec = System.nanoTime();
            throw e;
        }
    }

    private static ClientHttpResponse enMemoire(ClientHttpResponse reponse) throws IOException {
        byte[] corps;
        try {
            corps = reponse.getBody().readAllBytes();
        } catch (IOException e) {
            reponse.close();
            throw e;
        }
        return new ClientHttpResponse() {
            @Override
            public HttpStatusCode getStatusCode() throws IOException {
                return reponse.getStatusCode();
            }

            @Override
            public String getStatusText() throws IOException {
                return reponse.getStatusText();
            }

            @Override
            public HttpHeaders getHeaders() {
                return reponse.getHeaders();
            }

            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(corps);
            }

            @Override
            public void close() {
                reponse.close();
            }
        };
    }
}
