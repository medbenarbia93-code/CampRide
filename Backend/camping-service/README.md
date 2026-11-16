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

> État : projet Spring Boot initialisé (pas de logique métier à ce stade).
