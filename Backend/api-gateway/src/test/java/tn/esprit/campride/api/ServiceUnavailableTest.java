package tn.esprit.campride.api;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A service that refuses connections, one whose host does not exist and one that is not registered. */
class ServiceUnavailableTest extends AbstractGatewayTest {

    @DynamicPropertySource
    static void unavailable(DynamicPropertyRegistry registry) {
        String instances = "spring.cloud.discovery.client.simple.instances.";
        registry.add(instances + "stopped-service[0].uri", () -> "http://localhost:1");
        registry.add(instances + "unresolved-service[0].uri", () -> "http://absent.invalid:8086");
        route(registry, 0, "stopped-service", "/api/sorties/**");
        route(registry, 1, "unresolved-service", "/api/paiements/**");
        route(registry, 2, "unregistered-service", "/api/contributions/**");
    }

    private static void route(DynamicPropertyRegistry registry, int index, String service, String path) {
        String route = "spring.cloud.gateway.routes[" + index + "].";
        registry.add(route + "id", () -> service);
        registry.add(route + "uri", () -> "lb://" + service);
        registry.add(route + "predicates[0]", () -> "Path=" + path);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/sorties/1", "/api/paiements/1", "/api/contributions/1"})
    void anUnreachableServiceIsAJson503(String path) {
        web.get().uri(path).headers(h -> h.setBearerAuth(Tokens.valid())).exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.path").isEqualTo(path)
                .jsonPath("$.message").isEqualTo("Service momentanément indisponible, réessayez");
    }
}
