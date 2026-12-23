# CampRide

Covoiturage et camping : organiser une sortie de groupe, du trajet au matériel (module AWD, 2026-2027).

Les groupes qui organisent une sortie camping jonglent entre plusieurs outils (covoiturage, messages, tableur de matériel). CampRide les réunit : sorties, trajets, réservation de place avec paiement simulé, liste de matériel partagée, conversation de groupe et notifications.

## Démarrer l'application complète

Il faut Docker (au moins 4 Go de mémoire), Bash, Python 3, curl et openssl. JDK, Maven et Node ne sont pas nécessaires : à défaut de JDK 17 et Maven, tout est compilé dans Docker.

```bash
git clone <dépôt> && cd CampRide
./deploy/demo/build.sh    # identifiants générés localement, compilation, images
./deploy/demo/up.sh       # démarrage dans l'ordre, données de démonstration
./deploy/demo/status.sh
./deploy/demo/stop.sh     # arrêt ; les volumes sont conservés
```

| Adresse | Contenu |
|---|---|
| http://localhost:4200 | application |
| http://localhost:18025 | messagerie de test : les courriels de vérification y arrivent |
| http://localhost:18080 | API Gateway |

Comptes de démonstration, ports, scénario de soutenance et dépannage : [deploy/demo/README.md](deploy/demo/README.md).

## Architecture

![Architecture](Documentation/Diagrams/architecture.png)

L'application Angular n'appelle que la Gateway, avec un jeton Keycloak (code d'autorisation + PKCE). La Gateway et chaque service vérifient le jeton. Les services se découvrent par Eureka, lisent leur configuration partagée au Config Server, et possèdent chacun leur base : aucun ne lit celle d'un autre.

| Service | Port | Base | Rôle | Appels synchrones |
|---|---|---|---|---|
| [User](Backend/user-service/README.md) | 8081 | `user_db` | profils, rôles métier, suspension | – |
| [Carpooling](Backend/carpooling-service/README.md) | 8082 | `carpooling_db` | trajets, véhicules, blocage de places | User |
| [Booking](Backend/booking-service/README.md) | 8083 | `booking_db` | réservations, historique | Carpooling |
| [Camping](Backend/camping-service/README.md) | 8084 | `camping_db` | lieux, sorties, participations | User |
| [Equipment](Backend/equipment-service/README.md) | 8085 | `equipment_db` | besoins et contributions en matériel | Camping |
| [Payment](Backend/payment-service/README.md) | 8086 | `payment_db` | paiement simulé, remboursements | – |
| [Communication](Backend/communication-service/README.md) | 8087 | `communication_db` | conversations, messages, notifications (SSE) | Camping |

Infrastructure : [api-gateway](Backend/api-gateway/README.md) (8080), eureka-server (8761), config-server (8888, fichiers de `Backend/config-repo`), Keycloak 25, RabbitMQ 3.13, MySQL 8.4. Dans le déploiement Docker, les bases s'appellent `<service>_db_dev`.

### Événements

Exchange `campride.events`. Chaque service écrit ses événements dans la même transaction que ses données (outbox), les publie avec confirmation, et chaque consommateur ignore les doublons. Un message impossible à traiter va dans `<file>.dlq`.

| Émetteur | Événements | Consommateurs |
|---|---|---|
| Carpooling | `ride.published`, `ride.cancelled` | Booking (annulation), Communication |
| Carpooling | `seat.rejected` | Booking |
| Booking | `payment.requested` | Payment |
| Booking | `reservation.confirmed`, `reservation.cancelled` | Carpooling, Payment (annulation), Communication |
| Payment | `payment.succeeded`, `payment.failed` | Booking, Communication |
| Payment | `refund.completed` | Communication |
| Camping | `outing.created`, `outing.changed`, `participant.joined`, `participant.left` | Equipment (sauf `participant.joined`), Communication |
| Equipment | `contribution.updated` | Communication |

Contrats détaillés (API, événements, erreurs, clients de service) : [contracts/CONTRACTS.md](contracts/CONTRACTS.md).

### Réserver et payer

1. Booking demande à Carpooling de bloquer les places (15 minutes), enregistre la réservation et demande le paiement.
2. Payment encaisse (simulation) ; Booking confirme ; Carpooling rend le blocage définitif.
3. Une annulation, par le membre, par le conducteur ou par expiration, rend les places et rembourse le solde restant, une seule fois.
4. Si la confirmation arrive à Carpooling après la fin du blocage, il la refuse et publie `seat.rejected` : la réservation est annulée et remboursée. L'historique garde le paiement, l'annulation et le motif.

## Configuration

Toutes ces variables ont une valeur par défaut pour le développement local, sauf les secrets. `deploy/demo` les renseigne et génère les secrets hors de Git.

| Variable | Services | Rôle |
|---|---|---|
| `SPRING_DATASOURCE_URL`, `MYSQL_USER`, `MYSQL_PASSWORD` (Communication : aussi `DB_*`) | métier | base du service |
| `RABBITMQ_HOST`, `SPRING_RABBITMQ_USERNAME`, `SPRING_RABBITMQ_PASSWORD` | métier | courtier |
| `EUREKA_CLIENT_SERVICEURL_DEFAULTZONE` (Gateway : `EUREKA_URI`) | tous | registre |
| `CONFIG_SERVER_URI` (Communication : `CONFIG_SERVER_URL`) | métier | Config Server, facultatif au démarrage |
| `USER_`, `CARPOOLING_`, `BOOKING_`, `CAMPING_`, `EQUIPMENT_`, `COMMUNICATION_`, `GATEWAY_KEYCLOAK_ISSUER_URI` (Payment : `KEYCLOAK_ISSUER_URI`) | tous | émetteur public des jetons, comparé exactement |
| `CARPOOLING_USER_SERVICE_CLIENT_SECRET`, `BOOKING_CLIENT_SECRET`, `CAMPING_USER_SERVICE_CLIENT_SECRET`, `EQUIPMENT_CAMPING_CLIENT_SECRET`, `COMMUNICATION_CAMPING_CLIENT_SECRET` | appelants | **secrets** des clients de service |
| `GATEWAY_CORS_ALLOWED_ORIGINS` | Gateway | origines autorisées, `http://localhost:4200` par défaut |
| `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=4`, `SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=1` | métier | connexions réduites : MySQL en accepte 60 |

Le navigateur lit ses adresses dans `/config.json`, produit au démarrage par le conteneur web.

## Tests

| Quoi | Commande |
|---|---|
| Un service | `mvn -f Backend/<service>/pom.xml test` |
| Migrations et concurrence sur un vrai MySQL (Docker) | `mvn -f Backend/<carpooling, camping, equipment ou communication>-service/pom.xml -Pmysql-it test` |
| Angular | `cd Frontend/campride-frontend && npm ci && npm test -- --watch=false` |
| Parcours complet dans un navigateur, vrais services | `cd e2e && npm ci && npx playwright install chromium && npx playwright test` |
| Même parcours par l'API | `python3 deploy/demo/journey.py` |
| Argent, places, pannes et droits d'accès | `./deploy/demo/demo-fiabilite.sh` |

Intégration continue : `Jenkinsfile` (Payment) et `Backend/communication-service/Jenkinsfile` sont ceux de leurs équipes ; `deploy/demo/Jenkinsfile.integration` construit, teste et déploie l'application entière.

## Limites connues

- Déploiement de démonstration : HTTP, Keycloak en mode développement, aucune sauvegarde ni haute disponibilité.
- Les rôles CONDUCTEUR, ORGANISATEUR et ADMINISTRATEUR ne s'obtiennent pas dans l'interface : un administrateur les attribue par l'API de User, puis `Backend/user-service/tools/role-sync` les ajoute dans Keycloak.
- Suspendre un membre bloque la publication de trajets et la création de sorties, pas la réservation : les autres services se fient au jeton.
- L'API d'administration de Payment permet encore de modifier ou supprimer un paiement ; l'application ne s'en sert jamais.
- Les bases créées avant Flyway ne sont pas adoptées automatiquement par Booking, Payment, Camping, Equipment et Communication : garder l'ancienne base et en créer une nouvelle.
