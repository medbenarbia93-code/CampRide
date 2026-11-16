# Communication Service

- Port : **8087** · Base : **MySQL `communication_db`** · Responsable : Membre 6
- Responsabilités : Conversations de groupe par sortie, messages, notifications générées à partir des événements des autres services, diffusion en temps réel.
- Entités : Conversation, Message, Notification

## Contrat d'API

| Méthode | URI | Description | Codes |
|---|---|---|---|
| POST | `/api/conversations` | Créer une conversation | 201, 400, 401, 403 |
| GET | `/api/conversations` | Lister mes conversations | 200, 401 |
| GET | `/api/conversations/{id}/messages` | Consulter les messages | 200, 403, 404 |
| POST | `/api/conversations/{id}/messages` | Envoyer un message | 201, 400, 403, 404 |
| GET | `/api/notifications` | Consulter mes notifications | 200, 401 |
| PATCH | `/api/notifications/{id}` | Marquer comme lue | 200, 403, 404 |
| GET | `/api/notifications/flux` | Flux temps réel SSE | 200, 401 |

## Interactions

- **Appelle** : aucun service.
- **Appelé par** : la Gateway uniquement (le frontend consulte le service via l'API Gateway).
- **Publie** : aucun événement.
- **Consomme** : OutingCreated, OutingChanged, ParticipantJoined, ParticipantLeft, RidePublished, RideCancelled, ReservationConfirmed, ReservationCancelled, PaymentSucceeded, PaymentFailed, ContributionUpdated.
- **Si un service appelé est indisponible** : Entièrement asynchrone : si le service est arrêté, les événements s'accumulent dans sa file durable et sont traités au redémarrage ; après trois échecs, le message part en dead-letter queue. Aucune réservation ni sortie n'est jamais bloquée par une notification.

> État : projet Spring Boot initialisé (pas de logique métier à ce stade).
