# Booking Service

- Port : **8083** · Base : **MySQL `booking_db`** · Responsable : Membre 2
- Responsabilités : Cycle de vie des réservations de places (demande, confirmation, annulation, expiration), historique des statuts et orchestration du parcours de réservation.
- Entités : Reservation, HistoriqueReservation

## Contrat d'API

| Méthode | URI | Description | Codes |
|---|---|---|---|
| POST | `/api/reservations` | Créer une demande de réservation | 201, 400, 401, 404, 409, 503 |
| GET | `/api/reservations/{id}` | Consulter une réservation | 200, 403, 404 |
| GET | `/api/utilisateurs/{id}/reservations` | Consulter ses réservations | 200, 401, 403 |
| GET | `/api/reservations/{id}/historique` | Consulter les changements de statut | 200, 403, 404 |
| DELETE | `/api/reservations/{id}` | Annuler une réservation | 204, 403, 404, 409 |

## Interactions

- **Appelle** : Carpooling Service : POST /api/trajets/{id}/blocages (OpenFeign).
- **Appelé par** : la Gateway uniquement.
- **Publie** : PaymentRequested, ReservationConfirmed, ReservationCancelled.
- **Consomme** : PaymentSucceeded, PaymentFailed, RideCancelled, SeatRejected.
- **Si un service appelé est indisponible** : Si Carpooling est indisponible : délais Feign bornés puis 503, aucune réservation créée, aucun paiement lancé. Si Booking est arrêté, les événements PaymentSucceeded, PaymentFailed et RideCancelled attendent dans sa file durable et sont traités au redémarrage.

## Intégration F3

Le service enregistre les réservations et leur historique dans MySQL avec Flyway et JDBC. Un appel OpenFeign authentifié demande le blocage des places avant la transaction locale. Le client doit fournir un en-tête Idempotency-Key (UUID) et un corps JSON contenant trajetId (UUID) et nombrePlaces (entier positif). Une répétition identique retourne 200. Une réutilisation de la clé avec un autre trajet ou une autre quantité retourne 409. Le propriétaire est le sujet du jeton campride-web, rôle MEMBRE, audience booking-service.

Configurer BOOKING_CLIENT_SECRET, BOOKING_TOKEN_URI, BOOKING_KEYCLOAK_ISSUER_URI et les paramètres Spring de la base, de RabbitMQ et d’Eureka. L’identité booking-service demande carpooling.blocages.write. Les horaires de blocage sont interprétés en UTC.

Les changements sont enregistrés avec leurs événements sortants. La file booking.events reçoit payment.succeeded, payment.failed, ride.cancelled et seat.rejected. La table booking_outbox conserve les messages sans confirmation. Le traitement périodique expire les réservations en attente. Si Carpooling refuse la confirmation parce que le blocage a expiré entre-temps, il publie seat.rejected : la réservation payée passe à ANNULEE (motif PLACE_NON_CONFIRMEE) et l’événement reservation.cancelled déclenche le remboursement, une seule fois.

Les tests Maven ordinaires utilisent H2. Le scénario optionnel FinanceJourneyIT est lancé par deploy/demo/test-finance.py dans un assemblage des branches. Les migrations supposent une base vide ou déjà suivie par Flyway. Ne pas réinitialiser une ancienne base pour les appliquer.
