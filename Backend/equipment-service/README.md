# Equipment Service

- Port : **8085** · Base : **MySQL `equipment_db`** (schéma géré par Flyway) · Responsable : Membre 4
- Responsabilités : besoins en matériel d'une sortie, contributions des participants, calcul de ce qu'il reste à couvrir, liste de base proposée à la création d'une sortie.
- Entités : BesoinMateriel, ContributionMateriel

## Contrat d'API

Toutes les routes exigent un jeton utilisateur (`azp=campride-web`, audience `equipment-service`).

| Méthode | URI | Qui | Codes |
|---|---|---|---|
| POST | `/api/sorties/{sortieId}/besoins-materiel` `{nom, description?, quantiteRequise, unite}` | organisateur de la sortie | 201, 400, 403, 404, 409, 503 |
| GET | `/api/sorties/{sortieId}/besoins-materiel` | authentifié | 200 |
| GET | `/api/sorties/{sortieId}/besoins-materiel/restants` | authentifié | 200 |
| DELETE | `/api/besoins-materiel/{id}` | organisateur | 204, 403, 404, 409 (contributions actives), 503 |
| POST | `/api/besoins-materiel/{id}/contributions` `{quantiteProposee, commentaire?}` | participant confirmé | 201, 400, 403, 404, 409, 503 |
| PATCH | `/api/contributions/{id}` (même corps) | son auteur | 200, 400, 403, 404, 409, 503 |
| DELETE | `/api/contributions/{id}` | son auteur | 204, 403, 404, 409, 503 |

Règles :
- une contribution qui tient dans le restant est **acceptée aussitôt** (`ACCEPTEE`), sinon 409 ; un verrou par besoin empêche de dépasser la quantité ;
- la réponse d'un besoin donne `quantiteCouverte` et `quantiteRestante` ; `contributions` contient tout pour l'organisateur, seulement les siennes pour les autres ;
- sortie annulée ou terminée : plus de modification (409) ;
- erreurs `{code, message, details?}`.

## Interactions

- **Appelle** : Camping Service, `GET /internal/sorties/{outingId}/membres/{userId}` avec son propre jeton (client `equipment-camping-reader`, scope `camping.participations.read`). Sans réponse fiable : **503** sur les écritures ; la lecture reste disponible.
- **Publie** : `contribution.updated` (outbox transactionnelle, confirmations RabbitMQ), destinataires : organisateur et contributeur.
- **Consomme** (file `equipment.events`, rejets `equipment.events.dlq` via `campride.dlx`) : `outing.created` (liste de base), `outing.changed` avec `statut=ANNULEE` (besoins annulés), `participant.left` (contributions retirées). Un événement reçu deux fois n'est appliqué qu'une fois.

## Configuration

| Variable | Rôle |
|---|---|
| `MYSQL_USER`, `MYSQL_PASSWORD` (campride), `SPRING_DATASOURCE_URL` | Base |
| `RABBITMQ_HOST` (localhost) | RabbitMQ |
| `EQUIPMENT_KEYCLOAK_ISSUER_URI` (`http://localhost:8180/realms/campride`) | Claim `iss` attendu |
| `EQUIPMENT_JWT_AUDIENCE` (`equipment-service`) | Claim `aud` exigé |
| `EQUIPMENT_CAMPING_CLIENT_SECRET` (aucun) | Sans lui, les écritures répondent 503 |
| `EQUIPMENT_TOKEN_URI` | Point de terminaison des jetons, si différent de l'émetteur |
| `SPRING_FLYWAY_BASELINE_ON_MIGRATE` (false) | `true` une seule fois pour adopter une base créée par `infra/mysql/init.sql` |

## Tests

`mvn test` (H2 en mode MySQL avec les vraies migrations ; ni MySQL, ni RabbitMQ, ni Keycloak). `mvn -Pmysql-it test` vérifie le schéma sur MySQL 8.4 avec `infra/mysql/init.sql` (nécessite Docker).
