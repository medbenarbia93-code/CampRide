# CampRide F2 v1 • agreed targets based on bd726df

These contracts describe target behavior. Check CODEX_STATUS.md and CLAUDE_STATUS.md for delivery.

## Identity and HTTP
Use UUID Keycloak sub for every user reference. Validate issuer, expiration, service-name audience and realm_access.roles. Browser azp campride-web, code + PKCE, scopes openid profile email, audiences user-service, carpooling-service, booking-service, payment-service, camping-service, equipment-service, communication-service. Roles MEMBRE, CONDUCTEUR, ORGANISATEUR, ADMINISTRATEUR. No browser client secret. Supply runtime /config.json with gatewayUrl http://localhost:18080, keycloakUrl http://localhost:18180, realm campride and clientId campride-web. Use Bearer fetch for SSE. Default internal issuer configuration must match the public issuer, with separate internal JWK URL.

Machine calls use client credentials directly via discovery. Require exact azp, audience and scope. No forwarded human token.
- carpooling-user-reader → user-service users.driver-verification.read GET /api/utilisateurs/{sub} unchanged.
- camping-user-reader → user-service users.organizer-verification.read same GET returning {keycloakSubject,statut,roles}. Require matching sub, ACTIF, ORGANISATEUR.
- equipment-camping-reader → camping-service camping.participations.read GET /internal/sorties/{outingId}/membres/{sub} returns {outingId,userId,organizerId,confirmed,active}. Check organizerId for need writes, confirmed for contributions and active for both.
- communication-camping-reader → camping-service camping.ownership.read GET /internal/sorties/{outingId}/organisateur returns {outingId,organizerId,active}. Validate active and creator ownership before any manual group creation. Membership comes from authoritative Camping events.
- booking-service → carpooling-service carpooling.blocages.write POST /api/trajets/{tripId}/blocages {reservationId,nombrePlaces} → {blocageId,expireAt,prixTotal}; expireAt is UTC without suffix. Keep internal routes off Gateway.
- Fail closed on unavailable authorization dependencies (503). Never expose full profiles to list members. For v1 use pseudonyms until a membership-scoped display projection is available.

## Browser REST
Use service README paths unless overridden here. Anonymous GET /api/lieux, /api/sorties and /api/sorties/{id}, /api/trajets and /api/trajets/{id}. Join confirmed automatically under a capacity lock. Auto-accept contributions within remaining quantity. DELETE /api/besoins-materiel/{id} owner only, 409 with active contributions. New paged endpoints accept page=0&size=20 (max 100), return {content,page,size,totalElements,totalPages}. Existing arrays unchanged. New errors {code,message} with optional details, preserve legacy errors. UTC, ISO dates and timestamps. Money in TND decimal two places.
- POST /api/reservations with Idempotency-Key UUID and {trajetId,nombrePlaces}. Derive member from JWT. 201 or 200 replay, 409 conflict, 503 unavailable. Returns {id,utilisateurId,trajetId,blocageId,nombrePlaces,montantTotal,statut,expirationPaiementAt,createdAt}, both dates UTC without suffix. Use same key across retries.
- GET /api/reservations/{id} same shape. GET /api/utilisateurs/{sub}/reservations array. GET /api/reservations/{id}/historique array of {ancienStatut,nouveauStatut,motif,dateChangement}. DELETE /api/reservations/{id} 204, repeat safe. Owner only.
- Confirm price intent in UI before reserving. Simulation starts automatically on Booking request. Poll GET /api/reservations/{id}/paiement (404 while pending) for one payment {id,reservationId,utilisateurId,montant,devise,statut,createdAt,remboursements}. Legacy /api/paiements/reservation/{id} remains an array. GET /api/paiements/{id} and /api/paiements/{id}/remboursements owner or administrator. POST refunds administrator only {montant,motif}. Never collect real card details.
- EN_ATTENTE_PAIEMENT → CONFIRMEE only on timely success. Failure or cancellation → ANNULEE. Timeout at provider expiry → EXPIREE. Never resurrect terminal reservations. Cancel after success or late success requires compensation. Deduplicate by reservation and event. Refund outstanding balance once, never over-refund.

## RabbitMQ
Durable topic campride.events, persistent JSON UTF-8. Every new event has eventId UUID, eventType PascalCase inferred from dotted key, occurredAt UTC instant, userId UUID (actor or beneficiary), recipients UUID array (deduplicated), data object. IDs below at top level. Support old ride payloads without eventType, mapping driverId to userId and tripId/outingId to legacy trajetId/sortieId. Preserve driverId. Never broadcast when targets are missing.
- Carpooling ride.published, ride.cancelled include tripId, outingId (nullable), driverId. Notify driver, Booking cancels affected reservations and targets passengers.
- Carpooling seat.rejected includes eventType, reservationId, tripId. Published with the refusal of a reservation.confirmed whose seat hold has expired or been released. Booking cancels the reservation (motif PLACE_NON_CONFIRMEE), and the resulting reservation.cancelled refunds the payment.
- Camping outing.created, outing.changed include outingId, organizerId, userId organizer, data {titre,statut}, ANNULEE signals cancellation. Notify organizer on creation and participants on changes.
- Camping participant.joined, participant.left include outingId, organizerId, userId participant, data {titre}. Update group membership.
- Equipment contribution.updated includes outingId, contributionId, needId, userId contributor, data {quantite,statut}. Target organizer and contributor.
- Booking payment.requested includes reservationId, tripId, userId passenger, data {montant,devise,expireAt}. Payment payment.succeeded, payment.failed include same identifiers, paymentId and data {montant,devise}. Target passenger.
- Booking reservation.confirmed and reservation.cancelled include reservationId, tripId, nombrePlaces (positive integer), motif (nonblank on cancellation), userId passenger. Target passenger, add driver when known.
- Payment refund.completed includes reservationId, paymentId, userId, data {montant,devise}. Notify passenger.

Each consumer owns a durable queue. carpooling.reservations unchanged. communication.events keeps campride.events.dlx and consumes all notification events except payment.requested. booking.events consumes payment results, ride.cancelled and seat.rejected. payment.events consumes payment.requested and reservation.cancelled. equipment.events consumes outing.created, outing.changed and participant.left. New queues use direct campride.dlx with <queue>.dead to <queue>.dlq. Persist outbox atomically, deduplicate and apply in one consumer transaction. Dead-letter malformed events. Bound transient retries.

## Data and deployment
Service-owned Flyway migrations. Preserve legacy data, validate existing schema before adoption. Never read another service's DB. Demo databases use service stem + _db_dev. Standard Spring datasource, RabbitMQ, OAuth resource server and Eureka environment overrides. Expose health only, no secrets. Codex owns shared deployment. Claude provides required env names and build commands via INTEGRATION_REQUESTS.md.
