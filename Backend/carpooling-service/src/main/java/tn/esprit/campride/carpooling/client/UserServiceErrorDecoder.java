package tn.esprit.campride.carpooling.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.Response;
import feign.codec.ErrorDecoder;
import org.springframework.http.HttpHeaders;
import tn.esprit.campride.carpooling.client.UserServiceException.Reason;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Error responses of User Service (provisional contract). Only an explicit {@code 404 USER_NOT_FOUND} is a business
 * answer; any other 404 (missing route, proxy page, unknown body) is an unavailable dependency.
 */
class UserServiceErrorDecoder implements ErrorDecoder {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_ERROR_BODY = 4096;
    private static final Pattern INVALID_TOKEN = bearerError("invalid_token");
    private static final Pattern INSUFFICIENT_SCOPE = bearerError("insufficient_scope");

    private final ServiceToken token;

    UserServiceErrorDecoder(ServiceToken token) {
        this.token = token;
    }

    private static Pattern bearerError(String code) {
        return Pattern.compile("^Bearer\\b.*\\berror\\s*=\\s*\"?" + code + "\\b", Pattern.CASE_INSENSITIVE);
    }

    @Override
    public Exception decode(String methodKey, Response response) {
        int status = response.status();
        if (status == 404 && "USER_NOT_FOUND".equals(errorCode(response))) {
            return new UserServiceRejectionException(Reason.USER_NOT_FOUND);
        }
        if (status == 401 && challenged(response, INVALID_TOKEN)) {
            // the next call obtains a new token; this one is not replayed
            header(response.request().headers().get(HttpHeaders.AUTHORIZATION))
                    .forEach(sent -> token.evict(sent.substring("Bearer ".length())));
            return new UserServiceException(Reason.SERVICE_TOKEN_REJECTED);
        }
        if (status == 403 && challenged(response, INSUFFICIENT_SCOPE)) {
            return new UserServiceRejectionException(Reason.INSUFFICIENT_SCOPE); // a new token would not help
        }
        if (status == 401 || status == 403) {
            return new UserServiceException(Reason.ACCESS_DENIED);
        }
        return new UserServiceException(Reason.USER_SERVICE_UNAVAILABLE);
    }

    private static boolean challenged(Response response, Pattern error) {
        return header(response.headers().get(HttpHeaders.WWW_AUTHENTICATE)).stream()
                .anyMatch(value -> error.matcher(value).find());
    }

    private static Collection<String> header(Collection<String> values) {
        return values == null ? List.of() : values;
    }

    private static String errorCode(Response response) {
        if (response.body() == null) {
            return null;
        }
        try (InputStream body = response.body().asInputStream()) {
            JsonNode json = JSON.readTree(body.readNBytes(MAX_ERROR_BODY));
            return json == null ? null : json.path("code").asText(null);
        } catch (IOException e) {
            return null; // unreadable or not JSON: unrecognised
        }
    }
}
