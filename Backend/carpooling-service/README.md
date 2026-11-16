# Carpooling Service

- Port : **8082** · Base : **MySQL `carpooling_db`** · Responsable : Membre 1
- Responsabilités : Publication, recherche et gestion des trajets, véhicules, étapes ; disponibilité des places et blocage temporaire des places.
- Entités : Trajet, Vehicule, Etape, BlocagePlaces

## Contrat d'API

| Méthode | URI | Description | Codes |
|---|---|---|---|
| POST | `/api/trajets` | Publier un trajet (CONDUCTEUR) | 201, 400, 401, 403, 503 |
| GET | `/api/trajets?depart=&destination=&date=&places=&sortieId=` | Rechercher des trajets | 200 |
| GET | `/api/trajets/{id}` | Consulter un trajet | 200, 404 |
| PATCH | `/api/trajets/{id}` | Modifier son trajet | 200, 400, 403, 404, 409 |
| DELETE | `/api/trajets/{id}` | Annuler son trajet | 204, 403, 404, 409 |
| POST | `/api/vehicules` | Ajouter un véhicule | 201, 400, 401 |
| GET | `/api/utilisateurs/{id}/vehicules` | Lister les véhicules d'un conducteur | 200, 404 |
| POST | `/api/trajets/{id}/blocages` | Bloquer des places (appel interne) | 201, 404, 409, 503 |

## Interactions

- **Appelle** : User Service : GET /api/utilisateurs/{id} (OpenFeign) pour vérifier le conducteur.
- **Appelé par** : Booking Service : POST /api/trajets/{id}/blocages.
- **Publie** : RidePublished, RideCancelled.
- **Consomme** : ReservationConfirmed (confirme le blocage), ReservationCancelled (libère les places).
- **Si un service appelé est indisponible** : Si User Service est indisponible, la publication d'un trajet répond 503 (circuit breaker) ; la recherche et la consultation restent disponibles car elles ne dépendent d'aucun autre service.

> État : projet Spring Boot initialisé (pas de logique métier à ce stade).
