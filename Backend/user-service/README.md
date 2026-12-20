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

## Base de données (Flyway)

Flyway gère le schéma de `user_db` (`src/main/resources/db/migration` : V1 = les trois tables d'origine de `init.sql`, V2 = codes de rôle manquants). Il s'exécute **avant** JPA ; Hibernate est en `ddl-auto=validate` (il vérifie, ne modifie jamais). `baseline-on-migrate=false` et `clean` est désactivé. Ne jamais modifier une migration déjà appliquée : en ajouter une nouvelle, en précisant moteur et collation de chaque nouvelle table.

- **Base vide** : V1 puis V2.
- **Base déjà gérée par Flyway** : migrations en attente uniquement.
- **Base non vide sans historique Flyway** (créée par `infra/mysql/init.sql`, donc **tout nouveau volume Docker**) : refusée par défaut, sans aucune modification.

### Première adoption d'un schéma créé par `init.sql`
1. Sauvegarder la base (`mysqldump --single-transaction user_db > user_db.sql`) et arrêter tout ce qui y écrit.
2. Démarrer **une fois** avec `USER_MIGRATION_LEGACY_BASELINE=true`.
3. Après le démarrage réussi, retirer la variable.

L'adoption est refusée, sans rien écrire, si le schéma diffère de celui d'`init.sql` (tables, colonnes, types, valeurs par défaut, collation, index, clés étrangères, moteur, contraintes, triggers) ou si les données sont illisibles par le service : sujet Keycloak ou identifiant qui n'est pas un UUID canonique en minuscules, valeur d'énumération invalide, identifiant de rôle réservé par V2 déjà pris, attribution de rôle qui référence un utilisateur ou un rôle inexistant. Rien n'est jamais supprimé ni réparé automatiquement.

## Sécurité (jetons Keycloak)

*Resource server* JWT sans session. Chaque jeton est vérifié : signature, émetteur, dates (tolérance d'horloge de 60 s, `exp` obligatoire) et audience. **Tout ce qui n'est pas listé est refusé.**

| Propriété | Variable d'environnement | Défaut |
|---|---|---|
| `spring.security.oauth2.resourceserver.jwt.issuer-uri` | `USER_KEYCLOAK_ISSUER_URI` | `http://localhost:8180/realms/campride` |
| `spring.security.oauth2.resourceserver.jwt.audiences` | `USER_JWT_AUDIENCE` | `user-service` |
| `user.security.frontend-client-id` | `USER_FRONTEND_CLIENT_ID` | `campride-web` |
| `user.security.driver-verification-client-id` | `USER_DRIVER_VERIFICATION_CLIENT_ID` | `carpooling-user-reader` |

Une valeur vide ou malformée, ou deux clients identiques, empêchent le démarrage.

Le type d'appelant vient du claim `azp` :
- **personne** (`campride-web`, `sub` UUID obligatoire) : scopes et rôles de realm CampRide ;
- **machine** (`carpooling-user-reader`) : scopes uniquement, **jamais de rôle** ni de droit de propriétaire ;
- **autre client** : aucun accès.

`{subject}` est le sujet Keycloak. « Admin » = rôle `ADMINISTRATEUR` dans le jeton **et** dans `user_db`, profil `ACTIF`.

| Requête | Autorisé |
|---|---|
| `POST /api/utilisateurs` | toute personne (profil pas encore nécessaire) |
| `GET /api/utilisateurs/{subject}` | propriétaire, admin, machine avec le scope `users.driver-verification.read` |
| `PATCH /api/utilisateurs/{subject}` | propriétaire avec un profil `ACTIF` |
| `GET /api/utilisateurs/{subject}/roles` | propriétaire, admin |
| `POST` / `DELETE` `.../roles[/{code}]` | admin |
| `PATCH /api/utilisateurs/{subject}/statut` | admin, sauf sur lui-même |
| `GET` santé (`/actuator/health`) et documentation OpenAPI | anonyme |

### Erreurs d'authentification

Corps JSON générique, défis `WWW-Authenticate` de la RFC 6750.

| Situation | Réponse | `WWW-Authenticate` |
|---|---|---|
| aucun jeton | 401 | `Bearer` |
| jeton invalide ou expiré (signature comprise) | 401 | `Bearer error="invalid_token"…` |
| client de vérification sans le scope requis, sur la consultation | 403 | `Bearer error="insufficient_scope"…` |
| propriétaire, suspension, rôle ou type de client | 403 | aucun |
| clés de signature de Keycloak impossibles à récupérer | 503 | aucun |

Les clés déjà en cache restent utilisées pendant une panne de Keycloak, le temps de leur durée de vie. Ce qui ne peut pas être vérifié (premier appel, cache expiré, clé inconnue) est refusé en 503, jamais accepté ni déclaré invalide.

**À garantir dans le realm** : `campride-web` est un client public sans compte de service ; les deux clients ajoutent `user-service` à `aud`.

## Inscription : `POST /api/utilisateurs`

À appeler après la connexion Keycloak, avec le jeton d'une personne (`campride-web`). Le sujet, l'email, `given_name` et `family_name` viennent **uniquement du jeton**. Le profil créé est `ACTIF` avec le seul rôle `MEMBRE`, quels que soient les rôles du jeton. Aucun mot de passe n'est stocké.

Corps facultatif, avec le seul champ accepté :
```json
{ "telephone": "+216 20 000 000" }
```
Une **chaîne** ou `null` (un nombre, un booléen, un tableau ou un objet est refusé en 400) : 50 caractères au maximum, chiffres, espaces, `. - ( )` et un `+` initial ; les zéros de tête sont conservés ; vide = absent. Tout autre champ (`id`, `email`, `roles`, `statut`…) est refusé en 400.

Réponse 201, avec `Location: /api/utilisateurs/{keycloakSubject}` :
```json
{ "keycloakSubject": "…", "prenom": "Amal", "nom": "Ben Salah", "email": "amal@example.tn",
  "telephone": "+216 20 000 000", "statut": "ACTIF", "roles": ["MEMBRE"] }
```
L'identifiant interne `utilisateur.id` n'est jamais exposé.

| Code | Cas |
|---|---|
| 201 | profil créé |
| 400 | corps invalide ou champ non accepté ; `email`, `given_name` ou `family_name` absent, vide ou trop long (255 / 100 / 100), cité dans `details` |
| 401 | jeton absent ou invalide |
| 403 | appelant machine ou autre client ; `email_verified` différent de `true` |
| 409 | un profil existe déjà pour ce sujet **ou** cet email (comparaison sans casse ni accents) |
| 415 | corps non JSON |
| 503 | conflit de verrou en base (réessayer) ou clés de Keycloak indisponibles |

Profil et rôle sont écrits dans une seule transaction. Les contraintes d'unicité de la base tranchent les inscriptions simultanées.

## Consultation : `GET /api/utilisateurs/{subject}`

`{subject}` est le `sub` Keycloak (UUID), **jamais** l'identifiant interne.

```bash
curl -H "Authorization: Bearer $TOKEN" http://localhost:8081/api/utilisateurs/$SUBJECT
```

Propriétaire (même suspendu) ou administrateur actif (rôle dans le jeton **et** dans `user_db`) :
```json
{ "keycloakSubject": "…", "prenom": "Amal", "nom": "Ben Salah", "email": "amal@example.tn",
  "telephone": null, "statut": "ACTIF", "roles": ["MEMBRE"] }
```

Compte de service de vérification des conducteurs (Carpooling), **exactement** ces trois champs, quels que soient les rôles de son jeton :
```json
{ "keycloakSubject": "…", "statut": "SUSPENDU", "roles": ["MEMBRE", "CONDUCTEUR"] }
```
`roles` est toujours une liste (vide s'il n'y en a aucun). Un profil suspendu répond 200 avec `SUSPENDU`.

| Code | Cas |
|---|---|
| 200 | profil trouvé |
| 400 | `{subject}` n'est pas un UUID (appelant autorisé à lire tous les profils) |
| 401 | jeton absent ou invalide |
| 403 | autre personne, que le profil existe ou non ; machine sans le scope |
| 404 | appelant autorisé, profil inconnu : `"code": "USER_NOT_FOUND"` |

## Modification : `PATCH /api/utilisateurs/{subject}`

Réservée au **propriétaire actif** (ni suspendu, ni administrateur pour le compte d'autrui). Seul `telephone` est modifiable : le nom et l'email viennent de Keycloak (et ne sont pas resynchronisés après l'inscription).

```bash
curl -X PATCH -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
     -d '{"telephone":"+216 55 000 000"}' http://localhost:8081/api/utilisateurs/$SUBJECT
```

| Corps | Effet |
|---|---|
| `{"telephone":"+216 55 000 000"}` | remplace (mêmes règles qu'à l'inscription, 50 caractères au maximum) |
| `{"telephone":null}` ou `{"telephone":""}` | supprime |
| `{}` | ne change rien |

Réponse 200 : le profil complet, comme en consultation. 400 : corps absent, invalide ou champ non accepté. 401 / 415 / 503 : comme à l'inscription (un nombre comme `20111222` est refusé, envoyer `"20111222"`). 403 : pas le propriétaire, profil suspendu ou inexistant ; l'éligibilité est revérifiée sur la ligne verrouillée dans la transaction d'écriture. Deux modifications simultanées réussissent toutes deux : la dernière l'emporte.

## Tests

```bash
mvn test                # H2 uniquement, sans Docker
mvn -Pmysql-it test     # ajoute les tests MySQL (conteneurs mysql:8.4 jetables, Docker requis)
```

> État : persistance, sécurité, inscription, consultation et modification en place. La gestion des rôles et du statut n’est pas encore écrite.
