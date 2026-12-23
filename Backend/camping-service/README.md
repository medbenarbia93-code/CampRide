# Camping Service

- Port : **8084** · Base : **MySQL `camping_db`** · Responsable : Membre 3
- Responsabilités : Organisation des sorties de groupe : création, lieu et dates, inscriptions et statut des participants.
- Entités : SortieCamping, LieuCamping, Participation

## Contrat d'API

| Méthode | URI | Description | Codes |
|---|---|---|---|
| POST | `/api/lieux` | Ajouter un lieu de camping | 201, 400, 403 |
| GET | `/api/lieux` | Lister les lieux | 200 |
| POST | `/api/sorties` | Créer une sortie (ORGANISATEUR) | 201, 400, 401, 403, 503 |
| GET | `/api/sorties?lieu=&dateDebut=` | Rechercher des sorties | 200 |
| GET | `/api/sorties/{id}` | Consulter une sortie | 200, 404 |
| PATCH | `/api/sorties/{id}` | Modifier une sortie | 200, 400, 403, 404 |
| DELETE | `/api/sorties/{id}` | Annuler une sortie | 204, 403, 404, 409 |
| GET | `/api/sorties/{id}/participations` | Lister les participants | 200, 403, 404 |
| POST | `/api/sorties/{id}/participations` | Rejoindre une sortie | 201, 404, 409 |
| DELETE | `/api/sorties/{id}/participations/{userId}` | Quitter une sortie | 204, 403, 404 |

## Interactions

- **Appelle** : User Service : GET /api/utilisateurs/{id} (OpenFeign) pour vérifier l'organisateur.
- **Appelé par** : Equipment Service : GET /api/sorties/{id}/participations.
- **Publie** : OutingCreated, OutingChanged, ParticipantJoined, ParticipantLeft.
- **Consomme** : aucun événement.
- **Si un service appelé est indisponible** : Si User Service est indisponible, la création d'une sortie répond 503 ; consultation, recherche et inscription restent disponibles. Si RabbitMQ est indisponible, les événements sont conservés (table outbox) puis republiés.

## Règles appliquées

- L'organisateur est inscrit à la création de sa sortie et occupe une place ; il ne peut pas la quitter, seulement l'annuler.
- Une inscription est confirmée automatiquement tant qu'il reste des places (verrou sur la sortie : pas de surréservation).
- `GET /api/sorties` et `GET /api/sorties/{id}` sont publics ; la liste des participants est réservée à l'organisateur et aux participants.
- Les statuts `EN_COURS` et `TERMINEE` se déduisent des dates (UTC).
- La modification (`PATCH`) et l'annulation répondent aussi **409** quand l'état de la sortie ou la capacité s'y opposent.

## Configuration

| Variable | Défaut | Rôle |
|---|---|---|
| `CAMPING_KEYCLOAK_ISSUER_URI` | `http://localhost:8180/realms/campride` | Claim `iss` attendu |
| `CAMPING_JWT_AUDIENCE` | `camping-service` | Claim `aud` exigé : le realm doit ajouter cette audience aux jetons de `campride-web` |
| `CAMPING_ORGANIZER_VERIFICATION` | `user-service` | `user-service` : la création répond **503** tant que l'appel à User Service n'est pas spécifié. `jeton` : provisoire, se fie au rôle du jeton et **ne vérifie pas la suspension du compte** |
| `SPRING_FLYWAY_BASELINE_ON_MIGRATE` | `false` | `true` une seule fois pour adopter une base créée par `infra/mysql/init.sql` |

## Tests

`mvn test` (H2 : migration Flyway réelle et validation Hibernate). `mvn -Pmysql-it test` ajoute la vérification sur MySQL 8.4 avec `infra/mysql/init.sql` (nécessite Docker).

## Restant à faire

Appel à User Service et publication des événements (`OutingCreated`, `OutingChanged`, `ParticipantJoined`, `ParticipantLeft`), en attente des contrats partagés.
