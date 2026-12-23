# Communication Service

- Port : **8087** · Base : **MySQL `communication_db`** · Responsable : Membre 6
- Responsabilités : Conversations de groupe par sortie, messages, notifications générées à partir des événements des autres services, diffusion en temps réel.
- Entités : Conversation, ConversationMember, Message, Notification, ProcessedEvent (idempotence des événements)

Stack : Spring Boot 3.3 · Spring Data JPA · Spring AMQP (RabbitMQ) · Spring Security (Resource Server Keycloak) · Eureka client · Config client · springdoc (Swagger) · SSE.

## Contrat d'API

Tous les appels exigent un JWT Bearer, sauf Swagger et `/actuator/health`. L'identité de l'appelant est le `sub` du JWT (UUID) ; les rôles viennent de `realm_access.roles`.

| Méthode | URI | Description | Codes | Remarques |
|---|---|---|---|---|
| POST | `/api/conversations` | Créer une conversation | 201, 400, 401, 403, 409 | **organisateur de la sortie uniquement** (vérifié auprès de Camping) ; 403, 404, 409 si annulée/terminée ou déjà créée, 503 si Camping ne répond pas |
| GET | `/api/conversations` | Lister mes conversations | 200, 401 | conversations dont je suis membre |
| GET | `/api/conversations/{id}/messages?page=&size=` | Consulter les messages | 200, 401, 403, 404 | plus récents d'abord |
| POST | `/api/conversations/{id}/messages` | Envoyer un message | 201, 400, 401, 403, 404 | corps `{"contenu": "..."}` ; membre uniquement |
| GET | `/api/notifications?nonLues=&page=&size=` | Consulter mes notifications | 200, 401 | |
| PATCH | `/api/notifications/{id}` | Marquer comme lue | 200, 400, 401, 403, 404 | corps `{"lue": true}` |
| GET | `/api/notifications/flux` | Flux temps réel SSE | 200, 401 | événements `connected`, `notification`, commentaires `keepalive` |

Swagger : http://localhost:8087/swagger-ui.html · Santé : http://localhost:8087/actuator/health

## Interactions

- **Appelle** : Camping Service (`GET /internal/sorties/{outingId}/organisateur`, client `communication-camping-reader`), seulement avant une création manuelle de conversation.
- **Appelé par** : la Gateway uniquement (le frontend consulte le service via l'API Gateway).
- **Publie** : aucun événement.
- **Consomme** : OutingCreated, OutingChanged, ParticipantJoined, ParticipantLeft, RidePublished, RideCancelled, ReservationConfirmed, ReservationCancelled, PaymentSucceeded, PaymentFailed, ContributionUpdated.
- **Si un service appelé est indisponible** : Entièrement asynchrone : si le service est arrêté, les événements s'accumulent dans sa file durable et sont traités au redémarrage ; après trois échecs, le message part en dead-letter queue. Aucune réservation ni sortie n'est jamais bloquée par une notification.

## Lancer

```bash
# prérequis : MySQL, RabbitMQ (ou docker-compose.communication.yml), Keycloak realm "campride"
mvn spring-boot:run
```

Variables utiles (valeurs par défaut entre parenthèses) :

| Variable | Rôle |
|---|---|
| `DB_HOST` (localhost), `DB_USER`/`MYSQL_USER` (campride), `DB_PASSWORD`/`MYSQL_PASSWORD` | Base |
| `RABBITMQ_HOST` ou `RABBIT_HOST` (localhost) | RabbitMQ |
| `COMMUNICATION_KEYCLOAK_ISSUER_URI` (`http://localhost:8180/realms/campride`) | Claim `iss` attendu |
| `COMMUNICATION_JWT_AUDIENCE` (`communication-service`) | Claim `aud` exigé ; seuls les jetons `azp=campride-web` sont acceptés |
| `COMMUNICATION_CAMPING_CLIENT_SECRET` (aucun) | Sans lui, la création manuelle répond 503 |
| `COMMUNICATION_TOKEN_URI` | Point de terminaison des jetons, si différent de l'émetteur |
| `SPRING_FLYWAY_BASELINE_ON_MIGRATE` (false) | `true` une seule fois pour adopter une base créée par `infra/mysql/init.sql` |

Le schéma appartient à Flyway. Une base créée auparavant par Hibernate (`ddl-auto=update`) **n'est pas prise en charge** par ces migrations : ne pas l'adopter avec l'option ci-dessus, la conserver telle quelle et démarrer le service sur une base neuve.

Tests : `mvn verify` (H2, sans MySQL / RabbitMQ / Keycloak). `mvn -Pmysql-it test` vérifie les migrations sur MySQL 8.4 avec `infra/mysql/init.sql` (nécessite Docker).

## Événements consommés

Exchange topic durable **`campride.events`**. File durable `communication.events` liée aux 12 clés de routage ci-dessous. Après 3 tentatives échouées, le message part dans `communication.events.dlq` (via `campride.events.dlx`).

| Clé de routage | Émis par | Effet dans Communication |
|---|---|---|
| ride.published | Carpooling | notifie le conducteur (`userId`, sinon `driverId`) |
| ride.cancelled | Carpooling | notifie le conducteur et les `recipients` |
| reservation.confirmed / cancelled | Booking | notifie `userId` et les `recipients` |
| payment.succeeded / failed | Payment | notifie `userId` et les `recipients` |
| refund.completed | Payment | notifie `userId` |
| outing.created | Camping | crée la conversation, ajoute l'organisateur, le notifie |
| outing.changed | Camping | notifie les membres (annulation si `data.statut = ANNULEE`) |
| participant.joined / left | Camping | ajoute / retire `userId`, notifie |
| contribution.updated | Equipment | notifie `userId` et les `recipients` |

Enveloppe (`contracts/CONTRACTS.md`) : `eventId` obligatoire, `eventType`, `occurredAt`, `userId`, `recipients`, `outingId` (ou `sortieId`), `tripId` (ou `trajetId`), `reservationId`, `driverId`, `data`.

- `eventType` absent : déduit de la clé de routage (`payment.succeeded` → `PaymentSucceeded`).
- Un événement reçu deux fois (même `eventId`) n'est traité qu'une fois.
- Sans `eventId` : DLQ. Sans destinataire : personne n'est notifié (jamais de diffusion par défaut).

## Intégration avec le reste du projet

- **Gateway** : la route `communication-service` existe déjà (`/api/conversations/**` et `/api/notifications/**` vers `lb://communication-service`). Pour le flux SSE, désactiver toute mise en cache / compression sur cette route.
- **Docker Compose commun** : le service n'y figure pas encore. À ajouter : un service `communication-service` (build `./Backend/communication-service`, port 8087, `DB_HOST`, `RABBIT_HOST`, `KEYCLOAK_ISSUER`, `EUREKA_URL`) et la base `communication_db` (déjà créée par `infra/mysql/init.sql`). Exemple dans `docker-compose.communication.yml`.
- **Keycloak** : audience `communication-service` dans les jetons de `campride-web` ; client confidentiel `communication-camping-reader` (scope `camping.ownership.read`, audience `camping-service`).
- **Angular et SSE** : `EventSource` ne permet pas d'envoyer l'en-tête `Authorization`. Utiliser `@microsoft/fetch-event-source` (ou `fetch` en streaming) avec `Authorization: Bearer <token>`.

## Jenkins

`Jenkinsfile` fourni (checkout → `mvn verify` + rapport JUnit → package → image Docker → push optionnel). Job « Pipeline script from SCM », Script Path : `Backend/communication-service/Jenkinsfile`. Le noeud Jenkins doit avoir JDK 17, Maven 3.9 et Docker.

## Limites assumées (périmètre première version)

Chat de groupe uniquement (pas de messages privés), pas d'envoi de message en temps réel (les messages se rechargent par l'API ; seul le flux de notifications est en SSE).