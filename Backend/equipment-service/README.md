# Equipment Service

- Port : **8085** · Base : **MySQL `equipment_db`** · Responsable : Membre 4
- Responsabilités : Besoins en matériel d'une sortie, contributions des participants, calcul de ce qu'il reste à couvrir, liste de base proposée à la création d'une sortie.
- Entités : BesoinMateriel, ContributionMateriel

## Contrat d'API

| Méthode | URI | Description | Codes |
|---|---|---|---|
| POST | `/api/sorties/{sortieId}/besoins-materiel` | Ajouter un besoin (organisateur) | 201, 400, 403, 404 |
| GET | `/api/sorties/{sortieId}/besoins-materiel` | Lister les besoins d'une sortie | 200, 404 |
| GET | `/api/sorties/{sortieId}/besoins-materiel/restants` | Besoins restant à couvrir | 200, 404 |
| POST | `/api/besoins-materiel/{id}/contributions` | Déclarer une contribution | 201, 400, 403, 404, 409, 503 |
| PATCH | `/api/contributions/{id}` | Modifier sa contribution | 200, 400, 403, 404 |
| DELETE | `/api/contributions/{id}` | Retirer sa contribution | 204, 403, 404 |

## Interactions

- **Appelle** : Camping Service : GET /api/sorties/{id}/participations (OpenFeign) pour vérifier que le contributeur participe.
- **Appelé par** : la Gateway uniquement.
- **Publie** : ContributionUpdated.
- **Consomme** : OutingCreated (propose une liste de base), OutingChanged (sortie annulée : besoins annulés), ParticipantLeft (contributions du participant retirées).
- **Si un service appelé est indisponible** : Si Camping est indisponible, une contribution répond 503 ; la lecture des besoins reste disponible. Les événements reçus plusieurs fois sont ignorés (consommateur idempotent).

> État : projet Spring Boot initialisé (pas de logique métier à ce stade).
