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
| GET | `/api/utilisateurs/{id}/roles` | Consulter les rôles | 200, 400, 401, 403, 404 |
| POST | `/api/utilisateurs/{id}/roles` | Attribuer un rôle (ADMIN) | 201, 400, 401, 403, 404, 409 |
| DELETE | `/api/utilisateurs/{id}/roles/{code}` | Retirer un rôle (ADMIN) | 204, 400, 401, 403, 404, 409 |
| PATCH | `/api/utilisateurs/{id}/statut` | Suspendre ou réactiver (ADMIN) | 200, 400, 401, 403, 404 |

## Interactions

- **Appelle** : aucun service.
- **Appelé par** : Carpooling et Camping (GET /api/utilisateurs/{id} : utilisateur actif ?).
- **Publie** : aucun événement.
- **Consomme** : aucun événement.
- **Si un service appelé est indisponible** : Si Keycloak est indisponible, les JWT déjà émis restent acceptés **au plus 15 minutes** après le dernier téléchargement des clés publiques, puis 503 (voir *Pannes de Keycloak et clés de signature*) ; les nouvelles connexions échouent. Aucune dépendance sortante vers un autre microservice.

## Base de données (Flyway)

Flyway gère le schéma de `user_db` (`src/main/resources/db/migration` : V1 = les trois tables d'origine de `init.sql`, V2 = codes de rôle manquants, V3 = marqueur `initialisation_admin`, V4 = `journal_administration`). Il s'exécute **avant** JPA ; Hibernate est en `ddl-auto=validate` (il vérifie, ne modifie jamais). `baseline-on-migrate=false` et `clean` est désactivé. Ne jamais modifier une migration déjà appliquée : en ajouter une nouvelle, en précisant moteur et collation de chaque nouvelle table.

- **Base vide** : V1 à V4, dans l'ordre.
- **Base déjà gérée par Flyway** : migrations en attente uniquement.
- **Base non vide sans historique Flyway** (créée par `infra/mysql/init.sql`, donc **tout nouveau volume Docker**) : refusée par défaut, sans aucune modification.

### Première adoption d'un schéma créé par `init.sql`
1. Sauvegarder la base (`mysqldump --single-transaction user_db > user_db.sql`) et arrêter tout ce qui y écrit.
2. Démarrer **une fois** avec `USER_MIGRATION_LEGACY_BASELINE=true`.
3. Après le démarrage réussi, retirer la variable.

L'adoption est refusée, sans rien écrire, si le schéma diffère de celui d'`init.sql` (tables, colonnes, types, valeurs par défaut, collation, index, clés étrangères, moteur, contraintes, triggers) ou si les données sont illisibles par le service : sujet Keycloak ou identifiant qui n'est pas un UUID canonique en minuscules, valeur d'énumération invalide, identifiant de rôle réservé par V2 déjà pris, attribution de rôle qui référence un utilisateur ou un rôle inexistant. Rien n'est jamais supprimé ni réparé automatiquement.

## Premier administrateur

Initialisation **volontaire, unique dans la vie de la base**, faite au démarrage après les migrations. Aucun endpoint, aucun identifiant en dur, aucun appel à l'API d'administration de Keycloak, aucun utilisateur créé.

### Procédure
1. La future personne administratrice se connecte et s'inscrit (`POST /api/utilisateurs`).
2. Relever son sujet Keycloak (`sub`, visible dans la console Keycloak), et vérifier qu'il s'agit bien d'elle.
3. Démarrer (ou redémarrer) le service avec :
   ```bash
   USER_BOOTSTRAP_ADMIN_SUBJECT=00000000-0000-4000-8000-000000000001
   ```
   UUID **canonique en minuscules** (toute autre valeur empêche le démarrage).
4. Vérifier le journal : `ADMINISTRATEUR granted to the configured profile`.
5. **Attribuer aussi le rôle de realm `ADMINISTRATEUR` dans Keycloak**, puis se reconnecter. Les droits d'administration exigent le rôle dans le jeton **et** dans `user_db` : l'initialisation n'écrit que dans `user_db`.
6. Retirer la variable.

Le rôle s'ajoute aux rôles existants.

### Comportement
| Situation au démarrage | Effet |
|---|---|
| variable absente ou vide | aucun rôle accordé ; si un administrateur existe, l'initialisation est **consommée** |
| une attribution `ADMINISTRATEUR` existe déjà, même sur un profil suspendu | aucun rôle accordé, initialisation **consommée** |
| sujet sans profil, ou profil non `ACTIF` | rien ; le service démarre, réessayer au prochain démarrage |
| sujet avec un profil `ACTIF` | rôle accordé, initialisation consommée |
| initialisation déjà consommée | rien, pour toujours, même si le rôle a été retiré ou les utilisateurs supprimés |
| erreur en base | tout est annulé et le démarrage échoue |

Le marqueur est la ligne unique `initialisation_admin` (`id = 1`, `initialise_le` NULL tant que rien n'est consommé). Elle est verrouillée avant toute vérification : plusieurs instances qui démarrent ensemble n'accordent le rôle qu'une fois.

Une attribution `ADMINISTRATEUR` existante ferme le marqueur dès qu'elle est **vue** : au démarrage (variable définie ou non) ou lors d'un changement de rôle par l'API, même refusé. Un administrateur ajouté puis retiré **à la main**, sans démarrage ni changement de rôle entre les deux, n'est pas vu.

### Reprise manuelle
À utiliser si plus personne ne peut administrer (compte Keycloak de l'unique administrateur perdu, rôle retiré ou profil suspendu en SQL). L'initialisation **n'est pas** un moyen de secours, et l'API ne permet pas d'en arriver là.

1. Sauvegarder la base et vérifier l'identité de la personne à rétablir. Si elle n'a plus de compte, elle en crée un et s'inscrit (`POST /api/utilisateurs`).
2. Exécuter en **une transaction**, en prenant d'abord le même verrou que le service :
```sql
START TRANSACTION;
SELECT * FROM initialisation_admin WHERE id = 1 FOR UPDATE;
-- si le profil est suspendu
UPDATE utilisateur SET statut = 'ACTIF' WHERE keycloak_subject = '<sub>';
-- s'il n'a pas le rôle
INSERT INTO attribution_role (utilisateur_id, role_id)
SELECT u.id, r.id FROM utilisateur u, role r
WHERE u.keycloak_subject = '<sub>' AND u.statut = 'ACTIF' AND r.code = 'ADMINISTRATEUR';
-- vérifier : ACTIF, avec une ligne ADMINISTRATEUR
SELECT u.statut, r.code FROM utilisateur u
JOIN attribution_role a ON a.utilisateur_id = u.id JOIN role r ON r.id = a.role_id
WHERE u.keycloak_subject = '<sub>';
COMMIT;  -- ROLLBACK si le résultat n'est pas celui attendu
```
3. Attribuer le rôle de realm `ADMINISTRATEUR` dans Keycloak, puis se reconnecter.
4. **Consigner l'intervention hors de la base** (qui, quand, pourquoi) : le SQL direct n'apparaît pas dans le journal d'administration, et il ne faut pas y ajouter de lignes à la main.

Ne pas remettre `initialise_le` à NULL. Si la ligne du marqueur a disparu, le service n'accorde rien et aucun rôle ni statut ne peut être changé par l'API (erreur dans le journal applicatif). La recréer **déjà consommée**, avant la transaction ci-dessus :
```sql
INSERT INTO initialisation_admin (id, initialise_le) VALUES (1, UTC_TIMESTAMP());
```

## Rôles : `/api/utilisateurs/{subject}/roles`

`{subject}` est le `sub` Keycloak. Rôles : `MEMBRE`, `CONDUCTEUR`, `ORGANISATEUR`, `ADMINISTRATEUR` (majuscules exactes).

| Requête | Qui | Succès |
|---|---|---|
| `GET .../roles` | propriétaire (même suspendu) ou administrateur actif | 200 `{"keycloakSubject":"…","roles":["MEMBRE"]}` |
| `POST .../roles` avec `{"code":"CONDUCTEUR"}` | administrateur actif | 201, même corps, `Location` |
| `DELETE .../roles/CONDUCTEUR` | administrateur actif | 204 |

```bash
curl -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
     -d '{"code":"CONDUCTEUR"}' http://localhost:8081/api/utilisateurs/$SUBJECT/roles
```

« Administrateur actif » = rôle `ADMINISTRATEUR` dans le jeton **et** dans `user_db`, profil `ACTIF`. Les machines sont refusées quels que soient les rôles de leur jeton. Pour les écritures, ce droit est **revérifié dans la transaction, après les verrous**.

| Code | Cas |
|---|---|
| 400 | sujet non UUID, code inconnu, corps absent ou avec un autre champ |
| 401 / 403 | jeton absent ou invalide / appelant non autorisé |
| 404 | profil inconnu (`USER_NOT_FOUND`), ou rôle à retirer non attribué (sans `code`) |
| 409 | rôle déjà attribué ; retrait de `MEMBRE` ; retrait du **dernier administrateur actif** |
| 503 | conflit de verrou : réessayer |

Les autres attributions ne sont jamais touchées. Un utilisateur suspendu peut recevoir ou perdre un rôle. Un administrateur peut retirer son propre rôle s'il en reste un autre actif.

### Concurrence (rôles et statut)
Tout ce qui change qui est administrateur passe par `VerrouAdministration` : la ligne `initialisation_admin` est verrouillée en premier, puis le profil de l'appelant, puis celui de la cible, puis l'écriture, en `READ COMMITTED`. Sans cette ligne, aucun rôle ni statut ne peut être changé (500). Les modifications faites directement en SQL échappent à ces protections.

### Effets hors de `user_db`
`user_db` fait foi ; **rien n'est envoyé à Keycloak** (pas d'API d'administration, pas de synchronisation automatique).
- Un rôle attribué ou retiré n'apparaît dans les jetons qu'après synchronisation (manuelle pour l'instant) **puis** renouvellement du jeton.
- Ici, le retrait d'`ADMINISTRATEUR` agit immédiatement (les droits sont vérifiés en base). Les services qui ne lisent que le jeton gardent l'ancien rôle jusqu'à son expiration après synchronisation.
- Retrait de `CONDUCTEUR` : Carpooling n'est **pas** appelé. Sa vérification à distance refuse dès lors la publication et la modification de trajets (403), mais les trajets déjà publiés restent en ligne. L'annulation d'un trajet n'exige que le rôle du jeton : une fois le rôle retiré de Keycloak, le conducteur ne peut plus annuler ses trajets. Annulez-les **avant** la synchronisation.

La documentation OpenAPI est sur `/swagger-ui/index.html` (`/v3/api-docs`).

## Statut : `PATCH /api/utilisateurs/{subject}/statut`

Administrateur actif (jeton **et** `user_db`), jamais sur son propre profil. Corps : `{"statut":"SUSPENDU"}` ou `{"statut":"ACTIF"}`, et aucun autre champ.

```bash
curl -X PATCH -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
     -d '{"statut":"SUSPENDU"}' http://localhost:8081/api/utilisateurs/$SUBJECT/statut
```

Réponse 200, sans donnée personnelle : `{"keycloakSubject":"…","statut":"SUSPENDU","roles":["MEMBRE","CONDUCTEUR"]}`. Répéter le statut actuel réussit sans rien changer.

| Code | Cas |
|---|---|
| 400 | `{subject}` non UUID (pour un administrateur ; 403 sinon), corps absent, statut inconnu (majuscules exactes) ou autre champ |
| 401 / 403 | jeton absent ou invalide / pas un administrateur actif, ou son propre profil |
| 404 | profil inconnu (`USER_NOT_FOUND`) |
| 503 | conflit de verrou : réessayer |

Il reste toujours un administrateur actif : l'appelant en est un, revérifié sous verrou, et ne peut pas se viser.

**Effet d'une suspension** (dans CampRide seulement) :
- les rôles sont conservés ; la réactivation rend les accès qu'ils donnent ;
- la personne consulte encore son profil et ses rôles, mais ne modifie plus son profil ;
- un administrateur suspendu perd ses droits d'administrateur ici, immédiatement ;
- la vérification de Carpooling répond 200 avec `SUSPENDU` ;
- le compte Keycloak n'est **pas** désactivé, les sessions et les jetons restent valides, et aucun service n'est appelé. Un service qui ne vérifie pas le statut auprès de User Service laisse donc agir la personne (chez Carpooling, seules la publication et la modification de trajets le vérifient ; l'annulation non).

## Journal d'administration

Table `journal_administration` (V4) : une ligne par changement **réussi**, écrite dans la même transaction que le changement. Si la ligne ne peut pas être écrite, le changement est annulé (500 par l'API ; au démarrage, l'initialisation échoue).

| Colonne | Contenu |
|---|---|
| `id` | UUID de la ligne |
| `date_action` | UTC, fixée par la base |
| `acteur_id` | `utilisateur.id` de l'administrateur, ou `SYSTEM` pour l'initialisation |
| `cible_id` | `utilisateur.id` du profil modifié |
| `action` | `INITIALISATION_ADMINISTRATEUR`, `ATTRIBUTION_ROLE`, `RETRAIT_ROLE`, `SUSPENSION`, `REACTIVATION` |
| `role_code` | rôle concerné (rôles et initialisation) |
| `ancien_statut`, `nouveau_statut` | suspension et réactivation |

Aucun jeton, mot de passe, nom, email, téléphone ni corps de requête. **Aucun endpoint** : un opérateur interroge la base.
```sql
SELECT date_action, acteur_id, action, role_code, ancien_statut, nouveau_statut
FROM journal_administration
WHERE cible_id = (SELECT id FROM utilisateur WHERE keycloak_subject = '<sub>')
ORDER BY date_action;
```

### Ce qui n'y figure pas
Les demandes refusées ; les demandes sans changement (statut déjà en vigueur) ; l'inscription et son rôle `MEMBRE` automatique ; la modification du profil ; la fermeture du marqueur sans attribution ; le SQL direct ; tout ce qui précède V4 (le passé n'est pas reconstitué).

### Limites et exploitation
- **Ajout seul au niveau applicatif uniquement** : l'application n'a aucune méthode pour modifier ou effacer une ligne, mais quiconque peut écrire dans `user_db` le peut. Aujourd'hui, le compte `campride` d'`infra/mysql/init.sql` a **tous les droits sur toutes les bases** (`GRANT ALL ON *.*`) : hors développement, donner au service un compte limité à `user_db`, sans `UPDATE` ni `DELETE` sur cette table (Flyway aurait alors besoin de son propre compte).
- **Aucune clé étrangère ni cascade** : les lignes restent si un utilisateur est supprimé ; son identifiant ne se résout alors plus.
- **Aucune purge** : la table grandit. Définir une durée de conservation ; ces identifiants restent des données personnelles tant que le profil existe.
- **Restauration d'une sauvegarde** : elle ramène les anciens rôles, statuts et marqueur, et perd les lignes postérieures. Revoir ensuite les administrateurs et les suspensions.
- **Retour à une version antérieure du service** : ses changements ne seraient pas journalisés.

## Sécurité (jetons Keycloak)

*Resource server* JWT sans session. Chaque jeton est vérifié : signature, émetteur, dates (tolérance d'horloge de 60 s, `exp` obligatoire) et audience. **Tout ce qui n'est pas listé est refusé.**

| Propriété | Variable d'environnement | Défaut |
|---|---|---|
| `spring.security.oauth2.resourceserver.jwt.issuer-uri` | `USER_KEYCLOAK_ISSUER_URI` | `http://localhost:8180/realms/campride` |
| `spring.security.oauth2.resourceserver.jwt.audiences` | `USER_JWT_AUDIENCE` | `user-service` |
| `user.security.frontend-client-id` | `USER_FRONTEND_CLIENT_ID` | `campride-web` |
| `user.security.driver-verification-client-id` | `USER_DRIVER_VERIFICATION_CLIENT_ID` | `carpooling-user-reader` |
| `user.security.jwt-connect-timeout` | `USER_JWT_CONNECT_TIMEOUT` | `500ms` |
| `user.security.jwt-read-timeout` | `USER_JWT_READ_TIMEOUT` | `1s` |

Une valeur vide ou malformée, un délai nul ou négatif, ou deux clients identiques, empêchent le démarrage.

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

### Pannes de Keycloak et clés de signature

Cache des clés : celui des versions installées (Spring Security 6.3.4, Nimbus JOSE+JWT 9.37.3), mesuré et non modifié. Le service ne fixe que les délais réseau du décodeur.

| Situation | Effet |
|---|---|
| clés téléchargées depuis moins de 5 min | utilisées sans contacter Keycloak |
| de 5 à 15 min | rafraîchissement tenté à chaque requête ; en cas d'échec, les clés en cache servent encore (Keycloak muet : environ 1 s de plus par requête) |
| plus de 15 min, ou aucune clé, ou `kid` inconnu, Keycloak injoignable | 503, jamais accepté ni déclaré invalide ; reprise sans redémarrage |
| rotation (nouveau `kid`) | un téléchargement ; les anciens jetons restent valides tant que Keycloak publie leur clé |
| clé retirée de Keycloak | encore acceptée jusqu'au prochain téléchargement (jusqu'à 5 min, 15 min si Keycloak est injoignable) |
| jeton expiré | accepté 60 s après `exp` (tolérance d'horloge), puis 401 |

#### Délais des appels à Keycloak

Ils concernent **le seul décodeur JWT** (document de découverte et clés), avec `issuer-uri` comme avec `jwk-set-uri` ; aucun autre client HTTP n'est modifié, et aucun appel n'est réessayé.

- Keycloak muet ou injoignable, sans clé utilisable en cache : **503** générique en 1 s environ (mesuré ; 2 s si la découverte répond lentement puis que les clés ne viennent pas), sous le délai de lecture de Carpooling (3 s).
- Le décodeur télécharge sous verrou. Une requête qui attendait pendant qu'un téléchargement échouait **prend cet échec pour le sien** au lieu de recommencer, sinon la N-ième attendrait N délais. La requête suivante réessaie : la reprise est immédiate, sans redémarrage. Contrepartie : un échec isolé donne 503 à toutes les requêtes qui l'attendaient.
- Le délai de lecture vaut entre deux octets reçus, pas pour la réponse entière : un Keycloak qui répond au compte-gouttes, ou lentement mais sous le délai à chaque étape, peut dépasser ces durées.
- Un Keycloak qui répond normalement en plus de 1 s donne des 503 : augmenter alors `USER_JWT_READ_TIMEOUT`, en gardant le total sous le délai des appelants.

**Risque** : chaque `kid` inconnu provoque un téléchargement, sans limitation ; un appelant non authentifié peut ainsi solliciter Keycloak à son rythme (à limiter à la Gateway ou dans le service).

### De quoi dépend une autorisation

| Action | Jeton seul | `user_db` |
|---|---|---|
| inscription | personne, email vérifié, noms | pas de profil existant |
| consulter son profil et ses rôles | propriétaire | — (même suspendu) |
| modifier son profil | propriétaire | profil `ACTIF` |
| lire autrui, rôles, statut | rôle `ADMINISTRATEUR` | rôle `ADMINISTRATEUR` **et** profil `ACTIF` |
| vérification Carpooling | client machine, scope, audience | (la réponse vient de `user_db`) |

`CONDUCTEUR` et `ORGANISATEUR` n'ouvrent aucun droit ici. Carpooling exige les **deux** pour publier : le rôle `CONDUCTEUR` dans le jeton **et** `ACTIF` + `CONDUCTEUR` dans `user_db`. Rétrograder ou suspendre agit ici dès la requête suivante, avec le même jeton.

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
mvn -Pkeycloak-it test  # ajoute les tests avec un vrai Keycloak 25 jetable (Docker requis)
mvn -Pmysql-it,keycloak-it test   # ajoute aussi les tests complets (Keycloak et MySQL réels ensemble)
```
Lancer `mvn clean` en changeant de profils.

### Tests Keycloak (`keycloak-it`)
`Keycloak*IT` démarre l'application avec son `application.yml` de production face à un Keycloak sur un port dynamique (H2 pour la base). `KeycloakResilienceIT` passe par un relais TCP pour couper ou figer le réseau et chronomètre les réponses (environ 2 min, dont l'expiration d'un jeton). `JwtDecoderHttpConfigTest` vérifie les mêmes délais sans Docker. Le dossier `fullstack` (Keycloak **et** MySQL, migrations Flyway) n'est compilé qu'avec les deux profils. Les tests utilisent un administrateur Keycloak jetable (rotation de clés, durée des jetons) que le service ne reçoit jamais. Le realm `src/test/resources/keycloak/campride-test-realm.json` est **réservé aux tests** : mots de passe et secret sont générés à chaque exécution, et il contient des cas négatifs (client `test-other-web`, compte machine avec un rôle administrateur) qu'un realm partagé ne doit pas reprendre.

À savoir pour le futur realm partagé :
- chaque access token destiné à ce service doit porter l'audience `user-service` (mapper d'audience, sur `campride-web` et `carpooling-user-reader`) ;
- importer un realm qui déclare **un seul** client scope supprime tous les scopes intégrés de Keycloak (`basic`, `roles`, `email`, `profile`…) : les déclarer aussi ;
- sans nom d'hôte configuré, Keycloak déduit `iss` de l'adresse appelée : navigateur et services doivent obtenir des jetons avec le même `iss` (`USER_KEYCLOAK_ISSUER_URI`).

> État : persistance, sécurité, inscription, consultation, modification, rôles, suspension, initialisation du premier administrateur et journal d’administration en place.
