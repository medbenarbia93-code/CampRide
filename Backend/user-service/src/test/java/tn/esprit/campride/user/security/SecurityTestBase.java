package tn.esprit.campride.user.security;

import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.testsupport.EmetteurDeTest;
import tn.esprit.campride.testsupport.ObservationAppelant;
import tn.esprit.campride.testsupport.RoutesSonde;

/**
 * The real application context and filter chain, with the production decoder pointed at a local issuer. Tokens are
 * really signed and sent in the Authorization header: nothing of Spring Security is mocked.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({RoutesSonde.class, ObservationAppelant.class})
@Transactional
abstract class SecurityTestBase {

    @Autowired
    protected MockMvc mvc;

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> EmetteurDeTest.ISSUER);
    }

    /** @param token null for an anonymous request */
    protected ResultActions envoyer(MockHttpServletRequestBuilder requete, String token) throws Exception {
        if (token != null) {
            requete.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(requete);
    }

    /** The authorities of the caller that reached the handler. */
    protected static List<String> autorites(MvcResult resultat) {
        return List.of(resultat.getResponse().getHeader(ObservationAppelant.AUTORITES).split(","));
    }
}
