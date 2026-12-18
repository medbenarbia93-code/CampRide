# Communication Service

- Port : **8087** · Base : **MySQL `communication_db`** · Responsable : Membre 6
- Responsabilités : Conversations de groupe par sortie, messages, notifications générées à partir des événements des autres services, diffusion en temps réel.
- Entités : Conversation, ConversationMember, Message, Notification, ProcessedEvent (idempotence des événements)

Stack : Spring Boot 3.3 · Spring Data JPA · Spring AMQP (RabbitMQ) · Spring Security (Resource Server Keycloak) · Eureka client · Config client · springdoc (Swagger) · SSE.

## Contrat d'API

Tous les appels exigent un JWT Bearer, sauf Swagger et `/actuator/health`. L'identité de l'appelant est le `sub` du JWT (UUID) ; les rôles viennent de `realm_access.roles`.

| Méthode | URI | Description | Codes | Remarques |
|---|---|---|---|---|
| POST | `/api/conversations` | Créer une conversation | 201, 400, 401, 403, 409 | rôle `organisateur` ou `administrateur` ; 409 si la sortie a déjà une conversation |
| GET | `/api/conversations` | Lister mes conversations | 200, 401 | conversations dont je suis membre |
| GET | `/api/conversations/{id}/messages?page=&size=` | Consulter les messages | 200, 401, 403, 404 | plus récents d'abord |
| POST | `/api/conversations/{id}/messages` | Envoyer un message | 201, 400, 401, 403, 404 | corps `{"contenu": "..."}` ; membre uniquement |
| GET | `/api/notifications?nonLues=&page=&size=` | Consulter mes notifications | 200, 401 | |
| PATCH | `/api/notifications/{id}` | Marquer comme lue | 200, 400, 401, 403, 404 | corps `{"lue": true}` |
| GET | `/api/notifications/flux` | Flux temps réel SSE | 200, 401 | événements `connected`, `notification`, commentaires `keepalive` |

Swagger : http://localhost:8087/swagger-ui.html · Santé : http://localhost:8087/actuator/health

## Interactions

- **Appelle** : aucun service.
- **Appelé par** : la Gateway uniquement (le frontend consulte le service via l'API Gateway).
- **Publie** : aucun événement.
- **Consomme** : OutingCreated, OutingChanged, ParticipantJoined, ParticipantLeft, RidePublished, RideCancelled, ReservationConfirmed, ReservationCancelled, PaymentSucceeded, PaymentFailed, ContributionUpdated.
- **Si un service appelé est indisponible** : Entièrement asynchrone : si le service est arrêté, les événements s'accumulent dans sa file durable et sont traités au redémarrage ; après trois échecs, le message part en dead-letter queue. Aucune réservation ni sortie n'est jamais bloquée par une notification.

## Lancer

```bash
# prérequis : MySQL, RabbitMQ (ou docker-compose.communication.yml), Keycloak realm "campride"
mvn spring-boot:run
```

Variables utiles (valeurs par défaut entre parenthèses) : `DB_HOST` (localhost), `DB_USER` (root), `DB_PASSWORD` (vide), `RABBIT_HOST` (localhost), `KEYCLOAK_ISSUER` (http://localhost:8080/realms/campride), `EUREKA_URL`, `CONFIG_SERVER_URL`.

Tests : `mvn verify` (H2, sans MySQL / RabbitMQ / Keycloak).

## Événements consommés

Exchange topic durable **`campride.events`**. File durable `communication.events` liée aux 11 clés de routage ci-dessous. Après 3 tentatives échouées, le message part dans `communication.events.dlq` (via `campride.events.dlx`).

| Clé de routage | Type | Émis par | Effet dans Communication |
|---|---|---|---|
| ride.published | RidePublished | Carpooling | notifie `userId` (conducteur) |
| ride.cancelled | RideCancelled | Carpooling | notifie `recipients` (sinon `userId`) |
| reservation.confirmed | ReservationConfirmed | Booking | notifie `recipients` / `userId` |
| reservation.cancelled | ReservationCancelled | Booking | notifie `recipients` / `userId` |
| payment.succeeded | PaymentSucceeded | Payment | notifie `recipients` / `userId` |
| payment.failed | PaymentFailed | Payment | notifie `recipients` / `userId` |
| outing.created | OutingCreated | Camping | crée la conversation de la sortie, ajoute l'organisateur, le notifie |
| outing.changed | OutingChanged | Camping | notifie les membres de la conversation |
| participant.joined | ParticipantJoined | Camping | ajoute `userId` à la conversation, notifie le participant et les autres membres |
| participant.left | ParticipantLeft | Camping | retire `userId`, notifie le participant et les membres restants |
| contribution.updated | ContributionUpdated | Equipment | notifie les membres de la sortie (sauf `userId`) |

Format JSON attendu (seul `eventId` est obligatoire ; `content-type: application/json`) :

```json
{
  "eventId": "7c1f0c52-3b5e-4a43-9a52-0d3f4d1f3a10",
  "eventType": "PaymentSucceeded",
  "occurredAt": "2026-12-14T10:15:30Z",
  "userId": "…uuid du passager…",
  "recipients": ["…uuid…"],
  "sortieId": "…uuid…",
  "reservationId": "…uuid…",
  "trajetId": "…uuid…",
  "data": { "titre": "Week-end Tabarka" }
}
```

- `eventType` est facultatif : s'il manque, le type est déduit de la clé de routage (`payment.succeeded` → `PaymentSucceeded`).
- Un événement reçu deux fois (même `eventId`) n'est traité qu'une fois (table `processed_event`).
- Un événement sans `eventId` est rejeté directement vers la DLQ ; un type inconnu est ignoré (loggé).

### Tester sans les autres services

Console RabbitMQ (http://localhost:15672, guest/guest) → Exchanges → `campride.events` → Publish message, routing key `outing.created`, header `content_type=application/json`, payload :

```json
{"eventId":"11111111-1111-1111-1111-111111111111","eventType":"OutingCreated",
 "userId":"22222222-2222-2222-2222-222222222222","sortieId":"33333333-3333-3333-3333-333333333333",
 "data":{"titre":"Week-end Tabarka"}}
```

## Intégration avec le reste du projet

- **Gateway** : la route `communication-service` existe déjà (`/api/conversations/**` et `/api/notifications/**` vers `lb://communication-service`). Pour le flux SSE, désactiver toute mise en cache / compression sur cette route.
- **Docker Compose commun** : le service n'y figure pas encore. À ajouter : un service `communication-service` (build `./Backend/communication-service`, port 8087, `DB_HOST`, `RABBIT_HOST`, `KEYCLOAK_ISSUER`, `EUREKA_URL`) et la base `communication_db` (déjà créée par `infra/mysql/init.sql`). Exemple dans `docker-compose.communication.yml`.
- **Keycloak** : les rôles du realm doivent s'appeler `organisateur` et `administrateur` (insensible à la casse), sinon adapter `@PreAuthorize` dans `ConversationController`.
- **Angular et SSE** : `EventSource` ne permet pas d'envoyer l'en-tête `Authorization`. Utiliser `@microsoft/fetch-event-source` (ou `fetch` en streaming) avec `Authorization: Bearer <token>`.

## Jenkins

`Jenkinsfile` fourni (checkout → `mvn verify` + rapport JUnit → package → image Docker → push optionnel). Job « Pipeline script from SCM », Script Path : `Backend/communication-service/Jenkinsfile`. Le noeud Jenkins doit avoir JDK 17, Maven 3.9 et Docker.

## Limites assumées (périmètre première version)

Chat de groupe uniquement (pas de messages privés), pas d'envoi de message en temps réel (les messages se rechargent par l'API ; seul le flux de notifications est en SSE), `ddl-auto=update` au lieu de migrations Flyway.