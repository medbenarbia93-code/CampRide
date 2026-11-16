# CampRide

Covoiturage et camping : organiser une sortie de groupe, du trajet au matériel (module AWD, 2026-2027).

## Sujet

Les groupes qui organisent une sortie camping jonglent entre plusieurs outils (covoiturage, messages, tableur de matériel). CampRide les réunit : sorties, trajets, réservation de place avec paiement simulé, liste de matériel partagée, conversation de groupe et notifications.

## Équipe

| Membre | Microservice |
|---|---|
| Membre 1 : ________ | Carpooling |
| Membre 2 : ________ | Booking |
| Membre 3 : ________ | Camping |
| Membre 4 : ________ | Equipment |
| Membre 5 : ________ | Payment |
| Membre 6 : ________ | Communication |
| Toute l'équipe | User (commun) |

Classe : ____ · Groupe : ____

## Microservices

| Service | Port | Base | Responsable | Rôle |
|---|---|---|---|---|
| User Service (commun) | 8081 | MySQL `user_db` | Toute l'équipe (microservice commun) | Profils, rôles métier, statut |
| Carpooling Service | 8082 | MySQL `carpooling_db` | Membre 1 | Trajets, véhicules, places |
| Booking Service | 8083 | MySQL `booking_db` | Membre 2 | Réservations, historique |
| Camping Service | 8084 | MySQL `camping_db` | Membre 3 | Sorties, lieux, participations |
| Equipment Service | 8085 | MySQL `equipment_db` | Membre 4 | Besoins et contributions de matériel |
| Payment Service | 8086 | MySQL `payment_db` | Membre 5 | Paiement simulé, remboursement |
| Communication Service | 8087 | MySQL `communication_db` | Membre 6 | Conversations, messages, notifications |

Infrastructure : api-gateway (8080), eureka-server (8761), config-server (8888), Keycloak (8180), RabbitMQ (5672 / 15672), MySQL (3306).

## Architecture

![Architecture](Documentation/Diagrams/architecture.png)

Le frontend Angular appelle l'API Gateway avec un JWT Keycloak. Les services se découvrent via Eureka, lisent leur configuration au Config Server, ont chacun leur schéma MySQL et communiquent en synchrone (OpenFeign) ou en asynchrone (RabbitMQ). Détails : `Documentation/Dossier_Technique_CampRide.docx`.

## Structure du dépôt

```
Backend/        projets Spring Boot (7 microservices + gateway, eureka, config-server, config-repo)
Frontend/       application Angular
Documentation/  Presentation/ (séance 4), Diagrams/, dossier technique
docker-compose.yml, infra/mysql/init.sql
```

## Lancement (développement)

```bash
docker compose up -d                       # MySQL, Keycloak, RabbitMQ
cd Backend/eureka-server && mvn spring-boot:run
cd Backend/config-server && mvn spring-boot:run
cd Backend/user-service  && mvn spring-boot:run   # idem pour les autres services
cd Backend/api-gateway   && mvn spring-boot:run
```

Prérequis : Java 17, Maven 3.9+, Docker, Node.js (Angular).

## Gestion de projet et règles

Tableau GitHub Projects (À faire, En cours, Relecture, Terminé). Branches `main`, `develop`, `feature/<service>-<fonction>` ; pull request relue par un autre membre ; commits de chacun dans le dossier de son service.
