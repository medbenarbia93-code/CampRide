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
- **Consomme** : PaymentSucceeded, PaymentFailed, RideCancelled.
- **Si un service appelé est indisponible** : Si Carpooling est indisponible : circuit breaker Resilience4j puis 503, aucune réservation créée, aucun paiement lancé. Si Booking est arrêté, les événements PaymentSucceeded, PaymentFailed et RideCancelled attendent dans sa file durable et sont traités au redémarrage.

> État : projet Spring Boot initialisé (pas de logique métier à ce stade).
