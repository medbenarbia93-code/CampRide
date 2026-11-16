# User Service (commun)

- Port : **8081** · Base : **MySQL `user_db`** · Responsable : Toute l'équipe (microservice commun)
- Responsabilités : Profils applicatifs, rôles métier (membre, conducteur, organisateur, administrateur), suspension de compte, lien avec le sujet Keycloak.
- Entités : Utilisateur, Role, AttributionRole

## Contrat d'API

| Méthode | URI | Description | Codes |
|---|---|---|---|
| POST | `/api/utilisateurs` | Créer le profil après inscription Keycloak | 201, 400, 409 |
| GET | `/api/utilisateurs/{id}` | Consulter un profil | 200, 401, 404 |
| PATCH | `/api/utilisateurs/{id}` | Modifier ses informations | 200, 400, 401, 403, 404 |
| GET | `/api/utilisateurs/{id}/roles` | Consulter les rôles | 200, 401, 403, 404 |
| POST | `/api/utilisateurs/{id}/roles` | Attribuer un rôle (ADMIN) | 201, 403, 404, 409 |
| PATCH | `/api/utilisateurs/{id}/statut` | Suspendre ou réactiver (ADMIN) | 200, 403, 404 |

## Interactions

- **Appelle** : aucun service.
- **Appelé par** : Carpooling et Camping (GET /api/utilisateurs/{id} : utilisateur actif ?).
- **Publie** : aucun événement.
- **Consomme** : aucun événement.
- **Si un service appelé est indisponible** : Si Keycloak est indisponible, les JWT déjà émis restent valides (clé publique en cache) ; seules les nouvelles connexions échouent. Aucune dépendance sortante vers un autre microservice.

> État : projet Spring Boot initialisé (pas de logique métier à ce stade).
