package tn.esprit.campride.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpMethod;

/** Which service owns which path, through the real route table and real Eureka-style load balancing (lb://). */
class RouteTableTest extends AbstractGatewayTest {

    @Autowired
    RouteLocator routes;

    @Test
    void onlyTheDeclaredRoutesExistNoGeneratedDiscoveryRoute() {
        List<Route> all = routes.getRoutes().collectList().block();
        assertThat(all).extracting(Route::getId).containsExactlyInAnyOrder(
                "carpooling-user-vehicles", "booking-user-reservations", "payment-reservation-payment",
                "equipment-outing-needs", "user-service", "carpooling-service", "booking-service", "camping-service",
                "equipment-service", "payment-service", "communication-service");
        assertThat(all).allSatisfy(r -> assertThat(r.getUri().getScheme()).isEqualTo("lb"));
        assertThat(all).noneMatch(r -> r.getId().startsWith("ReactiveCompositeDiscoveryClient_"));
    }

    @Test
    void nestedRoutesAreEvaluatedBeforeTheGenericRouteOfTheirParent() {
        List<Route> all = routes.getRoutes().collectList().block();
        assertThat(indexOf(all, "carpooling-user-vehicles")).isLessThan(indexOf(all, "user-service"));
        assertThat(indexOf(all, "booking-user-reservations")).isLessThan(indexOf(all, "user-service"));
        assertThat(indexOf(all, "payment-reservation-payment")).isLessThan(indexOf(all, "booking-service"));
        assertThat(indexOf(all, "equipment-outing-needs")).isLessThan(indexOf(all, "camping-service"));
    }

    private static int indexOf(List<Route> all, String id) {
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).getId().equals(id)) {
                return i;
            }
        }
        throw new AssertionError(id);
    }

    /** Valid administrator token everywhere: the question here is only "who receives it". */
    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource({
            // the nested conflicts
            "GET,/api/utilisateurs/00000000-0000-4000-8000-000000000002/vehicules,carpooling-service",
            "GET,/api/utilisateurs/00000000-0000-4000-8000-000000000002/reservations,booking-service",
            "GET,/api/reservations/42/paiement,payment-service",
            "GET,/api/sorties/7/besoins-materiel,equipment-service",
            "POST,/api/sorties/7/besoins-materiel,equipment-service",
            "GET,/api/sorties/7/besoins-materiel/restants,equipment-service",
            // User Service keeps everything else under /api/utilisateurs
            "POST,/api/utilisateurs,user-service",
            "GET,/api/utilisateurs/abc,user-service",
            "PATCH,/api/utilisateurs/abc,user-service",
            "GET,/api/utilisateurs/abc/roles,user-service",
            "POST,/api/utilisateurs/abc/roles,user-service",
            "DELETE,/api/utilisateurs/abc/roles/MEMBRE,user-service",
            "PATCH,/api/utilisateurs/abc/statut,user-service",
            // Carpooling
            "POST,/api/trajets,carpooling-service",
            "GET,/api/trajets?depart=Tunis,carpooling-service",
            "GET,/api/trajets/abc,carpooling-service",
            "PATCH,/api/trajets/abc,carpooling-service",
            "DELETE,/api/trajets/abc,carpooling-service",
            "POST,/api/vehicules,carpooling-service",
            // Booking
            "POST,/api/reservations,booking-service",
            "GET,/api/reservations/42,booking-service",
            "GET,/api/reservations/42/historique,booking-service",
            "DELETE,/api/reservations/42,booking-service",
            // Payment
            "POST,/api/paiements,payment-service",
            "GET,/api/paiements/9,payment-service",
            "POST,/api/paiements/9/remboursements,payment-service",
            "GET,/api/paiements/reservation/42,payment-service",
            // Camping (the participations stay with Camping)
            "GET,/api/lieux,camping-service",
            "POST,/api/lieux,camping-service",
            "POST,/api/sorties,camping-service",
            "GET,/api/sorties/7,camping-service",
            "GET,/api/sorties/7/participations,camping-service",
            "POST,/api/sorties/7/participations,camping-service",
            "DELETE,/api/sorties/7/participations/abc,camping-service",
            // Equipment
            "POST,/api/besoins-materiel/3/contributions,equipment-service",
            "PATCH,/api/contributions/5,equipment-service",
            "DELETE,/api/contributions/5,equipment-service",
            // Communication (including the SSE stream)
            "GET,/api/conversations,communication-service",
            "POST,/api/conversations/1/messages,communication-service",
            "GET,/api/notifications,communication-service",
            "PATCH,/api/notifications/1,communication-service",
            "GET,/api/notifications/flux,communication-service"})
    void routeOwnership(String method, String path, String expectedService) {
        web.method(HttpMethod.valueOf(method)).uri(path)
                .headers(h -> h.setBearerAuth(Tokens.withRealmRoles("MEMBRE", "ADMINISTRATEUR"))) // refunds need the admin role
                .exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.service").isEqualTo(expectedService);
        assertThat(servedBy()).isEqualTo(expectedService);
        assertThat(STUBS.get(expectedService).last().uri()).isEqualTo(path); // path and query forwarded unchanged
    }
}
