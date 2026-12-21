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
`user_db` fait foi ; **le service n'envoie rien à Keycloak** (pas d'API d'administration, pas de synchronisation automatique, aucun identifiant privilégié).
- Un rôle attribué ou retiré n'apparaît dans les jetons qu'après synchronisation (manuelle pour l'instant) **puis** renouvellement du jeton. L'outil `tools/role-sync` sait déjà **comparer** les deux côtés sans rien modifier (voir « Synchronisation des rôles vers Keycloak ») ; l'ajout (seulement) de `MEMBRE`, `CONDUCTEUR` et `ORGANISATEUR` peut être appliqué par `tools/role-sync` (commande `apply`, voir « Appliquer les ajouts ») ; retraits et administrateurs : étape ultérieure.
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

## Environnement de développement

> **Développement uniquement.** Comptes synthétiques, mots de passe générés sur votre poste, Keycloak jetable : rien de ceci ne doit servir en production, et le service ne contient aucun code de développement.

Il fournit, pour l'intégration avec Carpooling, un realm `campride` Keycloak 25 prêt à l'emploi et la graine `user_db` qui lui correspond. Tout vient d'**une seule définition** des comptes, `dev/DevEnvironment.java` ; le tableau ci-dessous en est la copie, vérifiée par un test.

| Fichier | Rôle |
|---|---|
| `dev/DevEnvironment.java` | outil (JDK 17 seul) : définition des comptes, génération du realm, de la graine et des identifiants |
| `dev/keycloak/campride-dev-realm.template.json` | modèle du realm : rôles, clients, scopes, audiences (sans compte ni secret) |
| `dev/.generated/` | **ignoré par Git**, créé par l'outil : `campride-dev-realm.json`, `dev-seed.sql`, `credentials.env`, `keycloak-admin.env` |

Rien de `dev/` n'est compilé, empaqueté ni exécuté par Maven ou par le service (le `Dockerfile` ne copie que le jar, et `.generated/` est ignoré par Git : un test le vérifie), et aucune migration Flyway ne contient de donnée de développement (V1 à V4 inchangées).

### Prérequis et variables d'environnement
JDK 17, Docker, et les ports libres 8180 (Keycloak), 3306 (MySQL de `docker-compose.yml`) et 8081. La base de développement s'appelle `user_db_dev` ; elle est distincte de `user_db`, qui n'est jamais touchée par ces étapes.

| Variable | Pour | Effet |
|---|---|---|
| `DEV_USER_PASSWORD` | l'outil | mot de passe commun des cinq comptes ; sinon généré |
| `DEV_READER_SECRET` | l'outil | secret du client `carpooling-user-reader` ; sinon généré |
| `DEV_KEYCLOAK_ADMIN_PASSWORD` | l'outil | mot de passe de la console Keycloak (`admin`) ; sinon généré |
| `USER_KEYCLOAK_ISSUER_URI` | le service | émetteur accepté, `http://localhost:8180/realms/campride` par défaut |
| `USER_BOOTSTRAP_ADMIN_SUBJECT` | le service | initialisation du premier administrateur (voir ci-dessus) |
| `SPRING_DATASOURCE_URL` | le service | **surcharge de développement** : vise `user_db_dev` au lieu de `user_db` (voir l'étape 3) |
| `MYSQL_USER`, `MYSQL_PASSWORD` | le service | accès MySQL (valeurs de `docker-compose.yml`) |
| `MYSQL_PWD` | le client `mysql` de la graine | mot de passe MySQL, à exporter dans votre shell |

Une valeur fournie à l'outil doit faire 12 à 128 caractères parmi les lettres, chiffres et `. _ ~ -`. Elle n'est écrite que dans le realm généré.

### Mise en place
Depuis `Backend/user-service` :

**1. Générer** le realm, la graine et les identifiants (relançable : les identifiants existants sont conservés) :
```bash
java dev/DevEnvironment.java init
```
Ajoutez `--with-role-sync` pour y inclure le client de lecture seule de la synchronisation (voir « Synchronisation des rôles vers Keycloak ») : sans l'option, le realm garde exactement ses quatre clients.

**2. Keycloak.** Le Keycloak du `docker-compose.yml` occupe déjà le port 8180 et n'a pas ce realm : l'arrêter (sans rien modifier), puis démarrer le Keycloak de développement, jetable :
```bash
docker stop campride-keycloak
docker run -d --name campride-dev-keycloak -p 8180:8180 \
  --env-file dev/.generated/keycloak-admin.env \
  -e KC_HTTP_PORT=8180 -e KC_HOSTNAME=http://localhost:8180 \
  -v "$PWD/dev/.generated/campride-dev-realm.json:/opt/keycloak/data/import/campride-dev-realm.json:ro" \
  quay.io/keycloak/keycloak:25.0 start-dev --import-realm
```
Attendre que `http://localhost:8180/realms/campride/.well-known/openid-configuration` réponde. Pour repartir de zéro : `docker rm -f campride-dev-keycloak`, puis relancer la commande.

**3. Base de développement `user_db_dev`.** La graine ne s'exécute que dans une base **nommée exactement `user_db_dev`**, jamais dans `user_db` (même vide). Cette base est créée à la main, puis le service la migre lui-même ; une surcharge explicite de la source de données la lui désigne, pour cette étape, la suivante et la 5. Le service reste configuré sur `user_db` partout ailleurs : rien n'est changé dans `application.yml`.
```bash
docker compose up -d mysql            # le MySQL partagé ; ne touche pas à user_db
docker exec campride-mysql mysql -uroot -proot -e "CREATE DATABASE IF NOT EXISTS user_db_dev"   # root/root : docker-compose.yml
export SPRING_DATASOURCE_URL='jdbc:mysql://localhost:3306/user_db_dev?serverTimezone=UTC'
mvn spring-boot:run                   # Flyway crée V1 à V4 dans user_db_dev, puis arrêter le service
```
- La base est neuve : **pas** de `USER_MIGRATION_LEGACY_BASELINE` (il ne concerne que les bases créées par `init.sql`). L'URL ci-dessus n'a volontairement pas `createDatabaseIfNotExist` : une faute de frappe dans le nom n'invente pas de base.
- Vérifier la cible avant d'aller plus loin : `docker exec campride-mysql mysql -uroot -proot -e "SELECT COUNT(*) FROM user_db_dev.flyway_schema_history"` doit donner 4. `user_db` ne doit pas avoir bougé.
- Ne gardez `SPRING_DATASOURCE_URL` que dans le shell où vous développez ; un terminal sans elle vise `user_db`.

**4. Graine.** Elle exige **deux** choses : la confirmation de session (`SET @campride_dev_seed`) **et** la base `user_db_dev` donnée en argument au client. Elle ne change jamais de base (aucun `USE`) :
```bash
export MYSQL_PWD='mot de passe de MYSQL_PASSWORD dans docker-compose.yml'
docker exec -i -e MYSQL_PWD campride-mysql mysql -u campride \
  --init-command="SET @campride_dev_seed='development-database'" user_db_dev < dev/.generated/dev-seed.sql
```
Elle affiche un tableau : `created` ou `already there` pour chaque compte.

**5. Administrateur.** La graine ne donne **pas** le rôle `ADMINISTRATEUR` : le service l'accorde lui-même, par son initialisation unique (marqueur, verrou, ligne dans le journal d'administration), **dans la même base** `user_db_dev` (donc avec la même `SPRING_DATASOURCE_URL`). Démarrer le service avec le sujet de `administrateur`, puis redémarrer sans la variable `USER_BOOTSTRAP_ADMIN_SUBJECT` :
```bash
USER_BOOTSTRAP_ADMIN_SUBJECT=00000000-0000-4000-8000-000000000005 mvn spring-boot:run   # SPRING_DATASOURCE_URL toujours exportée
```
Le journal doit afficher `ADMINISTRATEUR granted to the configured profile`. Le service lit toujours `user_db_dev` tant que la surcharge est exportée ; Carpooling, lui, appelle le service, pas la base.

**6. Vérifier.** Jeton machine de Carpooling, puis vérification d'un conducteur (le mot de passe ne s'affiche jamais) :
```bash
set -a; . dev/.generated/credentials.env; set +a
TOKEN=$(curl -s -u "carpooling-user-reader:$DEV_READER_SECRET" -d grant_type=client_credentials \
  -d scope=users.driver-verification.read \
  http://localhost:8180/realms/campride/protocol/openid-connect/token | jq -r .access_token)
curl -H "Authorization: Bearer $TOKEN" http://localhost:8081/api/utilisateurs/00000000-0000-4000-8000-000000000003
```
Les personnes se connectent par le code d'autorisation avec PKCE (`campride-web`, redirection `http://localhost:4200/*`) : ni mot de passe direct ni compte de service sur ce client.

### Comptes de développement
Mot de passe commun : `DEV_USER_PASSWORD`, dans `dev/.generated/credentials.env` (ou la valeur que vous avez fournie). Courriels en `@campride.test` (domaine réservé, jamais livrable), vérifiés ; prénom `Dev`.

| Compte | Sujet Keycloak (`sub`) | Rôles Keycloak | Rôles `user_db` après mise en place | Statut |
|---|---|---|---|---|
| `membre` | `00000000-0000-4000-8000-000000000001` | MEMBRE | MEMBRE | ACTIF |
| `conducteur` | `00000000-0000-4000-8000-000000000002` | MEMBRE, CONDUCTEUR | MEMBRE, CONDUCTEUR | ACTIF |
| `conducteur-suspendu` | `00000000-0000-4000-8000-000000000003` | MEMBRE, CONDUCTEUR | MEMBRE, CONDUCTEUR | SUSPENDU |
| `organisateur` | `00000000-0000-4000-8000-000000000004` | MEMBRE, ORGANISATEUR | MEMBRE, ORGANISATEUR | ACTIF |
| `administrateur` | `00000000-0000-4000-8000-000000000005` | MEMBRE, ADMINISTRATEUR | MEMBRE, ADMINISTRATEUR | ACTIF |

- Les sujets 1, 2, 4 et 5 sont ceux du realm de test de Carpooling ; le 3 est son second conducteur.
- Les rôles Keycloak et ceux de `user_db` sont les mêmes ; `ADMINISTRATEUR` n'arrive en base qu'à l'étape 5.
- `conducteur-suspendu` est suspendu **dans `user_db` seulement** : son compte Keycloak est actif et son jeton porte `CONDUCTEUR`, comme en production (la suspension ne touche pas Keycloak). La vérification de Carpooling répond `SUSPENDU`.
- Les identifiants internes (`utilisateur.id`) sont générés par la base et ne sont jamais les sujets Keycloak.
- Le client `carpooling-user-reader` n'a aucun rôle : ni `ADMINISTRATEUR`, ni rôle métier. Son scope `users.driver-verification.read` est optionnel, à demander explicitement (`scope=`), comme le fait Carpooling.

### Ce que fait la graine
- N'ajoute que les profils absents (par sujet) et leurs rôles ; **ne modifie, ne supprime ni ne remplace rien**. Un profil déjà présent et identique (sujet, courriel, prénom, nom) est laissé tel quel, même si son statut ou ses rôles ont changé.
- Relançable sans doublon : tout ou rien (une transaction), après des vérifications faites **avant** la première écriture.
- Refuse, sans rien écrire, et dit pourquoi (le nom de la contrainte est le motif) : base sélectionnée autre que `user_db_dev` ; session sans confirmation ; Flyway en dessous de V4 ou en échec ; rôle métier absent ; sujet déjà présent avec d'autres données ; courriel déjà pris par un autre sujet ; identifiant interne égal à un sujet de développement.
- Ne touche ni `journal_administration` ni `initialisation_admin` : aucune action d'administrateur n'est inventée.
- Vérifie **en premier** la base sélectionnée (`DATABASE()`), par une comparaison exacte, sensible à la casse et sans remplissage : `user_db`, `USER_DB_DEV`, `user_db_dev2`, etc. sont refusées, même migrées et vides. Sans aucune base sélectionnée, MySQL refuse la première instruction (`No database selected`). Rien ne dépend du domaine des courriels.
- Reste transactionnelle : une erreur après la première insertion laisse la transaction ouverte, le client `mysql` s'arrête et MySQL annule tout (aucun profil ni rôle partiel). Après correction, relancer suffit.

### Émetteur public et `KC_HOSTNAME`
Le service n'accepte que les jetons dont `iss` est **exactement** `USER_KEYCLOAK_ISSUER_URI`. Sans nom d'hôte configuré, Keycloak déduit `iss` de l'adresse par laquelle on l'appelle : un jeton obtenu par `127.0.0.1` est refusé par un service qui attend `localhost`. `KC_HOSTNAME=http://localhost:8180` fixe l'émetteur à `http://localhost:8180/realms/campride`, quelle que soit l'adresse d'appel, et c'est la valeur par défaut du service. Avec un autre port ou nom d'hôte, changez les deux ensemble (`KC_HOSTNAME` et `USER_KEYCLOAK_ISSUER_URI`). Le navigateur, le frontend, Carpooling et User Service doivent tous obtenir et vérifier des jetons de cet émetteur ; l'appel d'un conteneur à `http://keycloak:8180` en donnerait un autre. Le `docker-compose.yml` partagé ne définit pas `KC_HOSTNAME` : à traiter lors de l'intégration avec Carpooling.

### Gestion des identifiants
- Générés avec `SecureRandom` (256 bits) dans `dev/.generated/`, lisibles par vous seul (`rw-------` quand le système le permet), ignorés par Git. Ne jamais les committer, les coller dans un ticket ni les mettre dans un `.env` suivi.
- Le realm généré **contient** les mots de passe et le secret (Keycloak ne les accepte qu'ainsi). Les marqueurs `${VARIABLE}` ne conviennent pas : si la variable manque, Keycloak garde le texte tel quel comme mot de passe.
- Changer un identifiant : le fournir par l'environnement ou supprimer sa ligne dans `credentials.env`, relancer `init`, puis `docker rm -f campride-dev-keycloak` et recréer le conteneur. Carpooling reçoit le secret du client par l'environnement de son propre service, jamais par Git.
- Le service n'a aucun identifiant d'administration Keycloak, et n'en reçoit jamais.

### Dépannage
| Symptôme | Cause probable | Que faire |
|---|---|---|
| `Realm does not exist` | Keycloak n'a pas importé le fichier | `docker logs campride-dev-keycloak` ; sous Linux, le fichier `rw-------` doit appartenir à l'utilisateur du conteneur : `docker run --user "$(id -u):$(id -g)"` ou `chmod 644` le temps de l'import |
| 401 `invalid_token` avec un jeton valide | `iss` ≠ `USER_KEYCLOAK_ISSUER_URI` | décoder le jeton (`iss`), aligner `KC_HOSTNAME` et la variable |
| 503 au premier appel | Keycloak injoignable ou plus lent que `USER_JWT_READ_TIMEOUT` | attendre le démarrage de Keycloak ; voir les délais ci-dessus |
| 403 `insufficient_scope` pour Carpooling | le scope n'est pas demandé | ajouter `scope=users.driver-verification.read` |
| `refused_the_selected_database_is_not_user_db_dev` | la base passée au client n'est pas `user_db_dev` | la graine ne vise que `user_db_dev` : étape 3, puis relancer avec ce nom |
| `No database selected` | aucun nom de base en argument de `mysql` | ajouter `user_db_dev` avant le `<` |
| autre `refused_...` à la graine | une vérification a refusé (le nom dit laquelle) | lire le nom, corriger la base ; rien n'a été écrit |
| le service touche `user_db` au lieu de `user_db_dev` | `SPRING_DATASOURCE_URL` absente de ce shell | l'exporter (étape 3) avant `mvn spring-boot:run` |
| `Unknown database 'user_db_dev'` au démarrage | la base n'a pas été créée (l'URL n'a pas `createDatabaseIfNotExist`) | `CREATE DATABASE user_db_dev` (étape 3) |
| `flyway_schema_history doesn't exist` | le service n'a jamais migré `user_db_dev` | étape 3 (avec la surcharge) |
| `refused_the_session_did_not_opt_in...` | `--init-command` oublié | reprendre la commande de l'étape 4 |
| `administrateur` reçoit 403 | initialisation déjà consommée (la base avait un administrateur) ou étape 5 oubliée | « Reprise manuelle » ci-dessus, ou une base neuve |
| le service ne démarre pas, schéma refusé | il vise `user_db` (créée par `init.sql`) | utiliser `user_db_dev` (étape 3) ; l'adoption de `user_db` reste décrite plus haut et n'a rien à voir avec la graine |
| `init` : « must be 12 to 128 characters » | identifiant fourni trop faible ou avec un caractère interdit | en fournir un autre |

### Développement et production
- Ces comptes, leurs courriels et le mot de passe commun sont fictifs ; en production le realm est géré par l'équipe, avec de vrais comptes, `sslRequired` strict, un nom d'hôte public et des secrets gérés hors du dépôt.
- Keycloak de développement : `start-dev`, base interne au conteneur (perdue avec lui), HTTP, administrateur local. Pas de haute disponibilité ni de sauvegarde.
- La synchronisation des rôles entre `user_db` et Keycloak n'écrit pas encore : changer un rôle par l'API ne change pas le jeton ; `tools/role-sync` compare, et n'ajoute que sur ordre d'un opérateur (voir « Synchronisation des rôles vers Keycloak »).
- Les rôles et le statut des comptes de développement ne sont pas journalisés (état de départ) ; seule l'initialisation de l'administrateur l'est.
- Le realm de test des tests automatisés (`src/test/resources/keycloak`) est distinct : il garde des cas négatifs qu'il ne faut pas copier ici.

## Synchronisation des rôles vers Keycloak

> `tools/role-sync/` compare les rôles de `user_db` (qui fait foi) à ceux de Keycloak et écrit un **plan** (`plan`, lecture seule). La commande `apply` n'**ajoute** que `MEMBRE`, `CONDUCTEUR` et `ORGANISATEUR` ; elle ne retire rien, n'attribue jamais `ADMINISTRATEUR` et ne touche ni aux comptes, ni aux mots de passe, ni aux groupes (étape U7D). Elle utilise un client **séparé** de celui du plan, jamais présent dans le service. Le service lui-même n'appelle toujours jamais l'API d'administration de Keycloak.

C'est un outil d'exploitation autonome (JDK 17, un seul fichier `RoleSync.java`), hors du service : Maven ne le compile pas, le `Dockerfile` ne le copie pas, et il ajoute **aucune dépendance de production** (il réutilise Jackson et le pilote MySQL déjà présents dans le `pom.xml`).

### Commandes

| Commande | Effet |
|---|---|
| `check-access` | vérifie le client Keycloak (permissions exactes), le compte MySQL (privilèges exacts) et la cible (émetteur, realm, base) ; ne lit aucun compte réel |
| `plan` | compare tous les profils (ou `--subject`), écrit le plan JSON (droits `0600`, jamais écrasé sans `--overwrite`) et affiche un résumé (`--redact` raccourcit les identifiants affichés) |
| `print-db-account-sql` | affiche le SQL du compte MySQL de lecture seule (ne l'exécute pas) |

```bash
tools/role-sync/rolesync.sh plan \
  --keycloak-url http://localhost:8180 --realm campride \
  --expect-issuer http://localhost:8180/realms/campride --expect-database user_db_dev
```
`rolesync.sh` construit le chemin de classes (Jackson et pilote MySQL, via `mvn dependency:build-classpath`, mis en cache dans `tools/role-sync/.out/`) puis lance `java -cp … tools/role-sync/RoleSync.java`. `ROLESYNC_CLASSPATH` permet d'indiquer les jars soi-même. Options : `--max-removals` (5 par défaut), `--allow-missing-accounts`, `--out`, `--overwrite`, `--subject` (répétable, UUID canonique).

**Codes de sortie** : `0` convergé, `1` erreur (dont « l'état a changé pendant la construction du plan »), `2` différences à appliquer, `3` plan avec points bloquants, `4` refus (mauvaise cible, permissions ou privilèges inadaptés, transport non sûr, secret sur la ligne de commande).

### Permissions Keycloak : `view-users` + `view-realm`, rien de plus
Vérifié sur un Keycloak 25 jetable, en retirant les rôles un à un du compte de service :

| Appel de lecture | Rôle `realm-management` nécessaire |
|---|---|
| `GET /realms/{r}`, découverte, rôles, composites, détenteurs d'un rôle, rôle par défaut, `roles-by-id` d'un rôle de realm | `view-realm` |
| comptes, `role-mappings` (directs, effectifs), groupes d'un compte, groupes et leurs `role-mappings` | `view-users` (inclut `query-users`, `query-groups`) |
| composites d'un rôle de **client**, détenteurs d'un rôle de client | `view-clients` |

- Avec `query-users` seul, seule la lecture du realm répond ; sans rien, tout répond 403.
- **`view-clients` est interdit** : `GET /clients` renvoie alors le **secret en clair** de chaque client (celui de `carpooling-user-reader` y compris). Conséquence : les rôles de client composites ne peuvent pas être ouverts ; l'outil le détecte autrement (rôle effectif sans cause visible) et le **signale** au lieu de le deviner.
- `manage-users` permet d'écrire des affectations de rôles et de créer des comptes : jamais pour cet outil. Les identifiants capables d'écrire (étape ultérieure) seront distincts, et leurs permissions revues avant d'être utilisées.
- Les sondes de `check-access` couvrent aussi les rôles effectifs d'un groupe. L'outil refuse (code `4`) un client qui porte une autre permission `realm-management`, un rôle métier CampRide (`MEMBRE`, `CONDUCTEUR`, `ORGANISATEUR`, `ADMINISTRATEUR`), un jeton destiné à un autre service, ou un `azp` différent du client configuré. Les sondes de `check-access` utilisent l'UUID nul : 404 = autorisé, 403 = refusé.

**Créer le client** : `java dev/DevEnvironment.java init --with-role-sync` le fait pour le realm de développement (`campride-role-sync`, secret généré dans `credentials.env` sous `DEV_ROLESYNC_SECRET`). En production, créez un client confidentiel « compte de service » seul (ni flux navigateur ni mot de passe), avec le client scope `roles`, `fullScopeAllowed=false`, les **scope mappings** `view-users` et `view-realm` de `realm-management` (sans eux le jeton ne porte pas ces rôles et tout est refusé), ces deux rôles sur son compte de service, et `access.token.lifespan` à 60 s. Sans mapper d'audience vers un service CampRide : le User Service refuse ce jeton.

### Compte MySQL de lecture seule
Pas de `--allow-privileged-db-user`, et pas de modification de `init.sql` ni de Docker Compose : un administrateur de la base crée un compte dédié.
```bash
tools/role-sync/rolesync.sh print-db-account-sql --database user_db_dev --account campride_rolesync_ro --host localhost
```
Le SQL affiché crée le compte avec `IDENTIFIED BY RANDOM PASSWORD` (MySQL génère le mot de passe, montré une seule fois ; aucun fichier ne le contient) et n'accorde que des `SELECT` **par colonne** : `utilisateur(id, keycloak_subject, statut)`, `attribution_role`, `role(id, code)`, `initialisation_admin`, `journal_administration(id, date_action)` et `flyway_schema_history(version, success)`. Ni courriel, ni nom, ni téléphone. L'outil lit `SHOW GRANTS` et **refuse** tout autre privilège (`ALL`, `SELECT` sur la table entière, `INSERT`…, `GRANT OPTION`, une autre base) : le compte `campride` du service est donc refusé. La session est en lecture seule (`REPEATABLE READ`).

**Manipuler le mot de passe généré.** `print-db-account-sql` n'affiche **aucun** mot de passe et ne lit aucun identifiant de l'environnement : le mot de passe n'existe que dans le résultat de `CREATE USER … RANDOM PASSWORD`, affiché une seule fois par le client MySQL à la personne qui l'exécute.
- Exécutez le SQL **à la main**, dans un terminal, pas dans un script, une CI, un `tee` ni une redirection : la sortie du client contient le mot de passe, et tout ce qui la capture (journal de CI, historique du terminal, ticket, messagerie) le conserve.
- Copiez-le aussitôt dans un gestionnaire de mots de passe ou dans un fichier créé avec `umask 077` (`ROLESYNC_DB_PASSWORD_FILE`, droits `0600`), puis effacez l'écran. Ne le mettez ni dans la ligne de commande, ni dans un `ALTER USER … IDENTIFIED BY 'littéral'` (il finirait dans l'historique et le journal général de MySQL), ni dans un fichier du dépôt.
- Ne lancez jamais l'outil ni `rolesync.sh` avec `bash -x`/`set -x`, ni avec un débogueur ou un traceur d'environnement : l'outil n'affiche aucun secret, mais le shell d'appel pourrait le faire.
- Les messages d'erreur de l'outil ne contiennent ni mot de passe, ni secret client, ni jeton, ni nom de compte, ni texte d'erreur du pilote (seul le `SQLState` est affiché) : un test le vérifie pour chaque défaillance (mauvais mot de passe, base injoignable, URL mal formée, mot de passe dans l'URL…). Un rapport de plan n'en contient pas non plus.
- Pour changer le mot de passe : `ALTER USER … IDENTIFIED BY RANDOM PASSWORD` (même précautions), ou `DROP USER` puis recréation.

### Secrets
Jamais sur la ligne de commande (une option nommée `secret`, `password`, `token`… est refusée sans être affichée). Par variables d'environnement : `ROLESYNC_KC_CLIENT_ID`, `ROLESYNC_KC_CLIENT_SECRET` ou `ROLESYNC_KC_CLIENT_SECRET_FILE`, `ROLESYNC_DB_URL` (`jdbc:mysql://…`, sans identifiants), `ROLESYNC_DB_USER`, `ROLESYNC_DB_PASSWORD` ou `_FILE`. Un fichier lisible par le groupe ou les autres est refusé. HTTP n'est accepté que sur la boucle locale (`localhost`, `127.x.x.x`, `::1`), HTTPS ailleurs ; pas de redirection suivie. Le plan ne contient ni courriel, ni nom, ni jeton, ni secret : des identifiants de comptes, des noms de rôles et des codes.

### Règles de comparaison
- **Ajouter** : un rôle de `user_db` que Keycloak n'affecte pas directement (même si un héritage le donne déjà : avertissement). `ADMINISTRATEUR` est traité à part, **avant** les retraits.
- **Retirer** : une affectation directe absente de `user_db`. Jamais `MEMBRE` (bloqué `MEMBRE_NOT_IN_DATABASE`). Jamais d'`ADMINISTRATEUR` s'il n'existe aucun administrateur utilisable (compte Keycloak actif, rôle effectif, profil `ACTIF`), **calculé sur tous les profils** même avec `--subject`. Retrait de `CONDUCTEUR` : acquittement nommé requis et avertissement sur les trajets (voir « Effets hors de `user_db` »). Plus de `--max-removals` retraits : aucun n'est proposé.
- **Héritage** : un rôle effectif absent de `user_db` mais venu d'un groupe (y compris groupes imbriqués), d'un rôle composite (imbriqué), du rôle par défaut ou d'un composite de client est un **conflit bloquant** (`INHERITED_ONLY_NOT_IN_DATABASE`) avec ses sources ; l'outil ne modifiera jamais groupes ni composites. Un retrait rendu sans effet par l'héritage est bloqué (`REMOVAL_INEFFECTIVE_INHERITED`).
- **Un retrait n'est proposé que si l'on peut établir que le rôle n'est plus effectif ensuite** (`INHERITANCE_UNVERIFIABLE` sinon, bloquant). Les groupes sont lus par leurs rôles **effectifs** (Keycloak développe lui-même composites et composites de client) : ils ne sont jamais opaques. Sont opaques, sans `view-clients`, un rôle de client **composite** attribué au compte, ou placé sous un rôle composite de realm (imbriqué ou non) ; l'analyse absente ou incomplète bloque aussi. Le rôle par défaut contient presque toujours des composites de client (`account/manage-account`) : un rôle n'en est écarté que **par preuve** — un compte qui porte le rôle par défaut sans porter ce rôle montre que le rôle par défaut ne l'accorde pas (jusqu'à dix comptes supplémentaires sont consultés pour cela). Sans preuve (tous les comptes portent le rôle), les retraits de ce rôle sont bloqués. Un realm dont un rôle métier est composite d'un autre, ou dont le rôle par défaut en contient un, bloque tout le plan.
- Profil sans compte Keycloak : bloquant (`--allow-missing-accounts` le ramène à un avertissement) ; si **plus de la moitié** des profils n'ont pas de compte, la cible est refusée (`TARGET_MISMATCH_SUSPECTED`, code `4`) : mauvais realm ou mauvaise base. Compte Keycloak détenteur d'un rôle sans profil : signalé seulement (jamais retiré par ce plan).
- Un compte suspendu garde ses rôles des deux côtés ; un compte Keycloak désactivé est signalé.
- **Changements pendant la construction.** Le plan lit `user_db`, lit **tout** Keycloak, relit **tout** Keycloak (détenteurs, rôles effectifs, causes d'héritage, indicateurs des comptes), puis relit `user_db` ; la moindre différence entre les deux lectures (profils, statuts, rôles, marqueur d'initialisation, journal d'administration, détenteurs, rôles effectifs) fait **refuser** le plan : code `1`, aucun fichier écrit. La seconde lecture de `user_db` est un instantané neuf : chaque lecture commence et finit par une transaction (`REPEATABLE READ` garde son instantané tant que la transaction dure, il ne doit donc jamais être réutilisé). Un plan déjà présent au chemin demandé est **refusé** (`--overwrite` absent) ou **supprimé avant tout** (`--overwrite`) : un refus ne laisse jamais un ancien plan prendre la place du nouveau. Le fichier est écrit à côté puis déplacé (complet ou absent). Reste une fenêtre après la dernière lecture : un plan est un constat daté, il expire après 15 minutes et porte l'empreinte de l'état comparé ; l'étape d'application devra recontrôler.
- Le **journal d'administration** n'est repris qu'à titre informatif (nombre d'entrées, dernière date) : il ne prouve pas qu'une affectation précise était autorisée. Les représentations détaillées des événements d'administration de Keycloak restent désactivées.

### Limites
- Un rôle de client composite (attribué au compte, ou sous un composite de realm) n'est pas ouvert (il faudrait `view-clients`) : il **bloque les retraits** du compte concerné au lieu d'être deviné ; l'opérateur le vérifie à la main. Sur un realm dont le rôle par défaut cache un composite de client, un retrait n'est possible que s'il existe un compte qui prouve que le rôle n'est pas hérité par défaut.
- Le coût est d'au moins quatre requêtes par profil examiné (deux lectures complètes de Keycloak, davantage pour expliquer un rôle hérité).
- Le plan est un constat à un instant : `apply` le **recalcule** entièrement avant d'écrire (voir ci-dessous) et refuse un plan de plus de 10 minutes.

### Appliquer les ajouts (`apply`, U7C.2)

`apply` ne fait **qu'une chose** : `POST /admin/realms/{realm}/users/{id}/role-mappings/realm` avec **un** rôle parmi `MEMBRE`, `CONDUCTEUR`, `ORGANISATEUR` (identifiant **et** nom pris dans le plan). Il n'existe dans l'outil ni `DELETE`, ni `PUT`, ni autre route d'écriture (un test lit le source). Tout le reste du plan est **rapporté et laissé** : ajouts d'`ADMINISTRATEUR` (`DEFERRED_ADMINISTRATOR`), retraits de tout rôle (`DEFERRED_REMOVAL`), comptes, mots de passe, groupes, composites.

```bash
# 1. plan (client de lecture), puis relecture humaine du plan
tools/role-sync/rolesync.sh plan --keycloak-url http://localhost:8180 --realm campride \
  --expect-issuer http://localhost:8180/realms/campride --expect-database user_db_dev --out /chemin/plan.json
# 2. essai à blanc (par défaut) : recalcule tout, n'écrit rien, affiche l'empreinte à approuver
tools/role-sync/rolesync.sh apply --keycloak-url … --realm campride --expect-issuer … --expect-database user_db_dev --plan /chemin/plan.json
# 3. exécution : l'empreinte COMPLÈTE du plan relu, le client d'écriture activé par l'exploitant Keycloak
tools/role-sync/rolesync.sh apply … --plan /chemin/plan.json --execute --approve <empreinte-complète>
```
Options : `--execute`, `--approve` (empreinte complète, obligatoire avec `--execute`, refusée sans), `--acknowledge-suspended UUID` (répétable), `--lock-file`, `--audit-dir` (`tools/role-sync/.out/` par défaut). Variables d'écriture, lues **uniquement** avec `--execute` : `ROLESYNC_WRITER_CLIENT_ID`, `ROLESYNC_WRITER_CLIENT_SECRET[_FILE]` (mêmes règles que les autres secrets). Codes : `0` tout appliqué, `2` essai à blanc avec des ajouts en attente, ou exécution terminée mais avec des éléments laissés (suspendus, `DEFERRED_*`), `3` essai à blanc sans ajout mais avec des éléments laissés, `1` arrêt sur un état inattendu (rapport écrit), `4` refus.

**Avant la moindre écriture** (refus, code `4`, plan non consommé) : fichier de plan `0600`, schéma 2, empreinte du plan **recalculée** (`PLAN_MODIFIED` si le fichier a été touché), cible (realm, émetteur, base) identique à celle des options, plan daté de **10 minutes au plus** (`PLAN_EXPIRED`, `PLAN_FROM_THE_FUTURE`), `--approve` égal à l'empreinte complète (`APPROVAL_MISMATCH`), **50 ajouts au plus** (`TOO_MANY_OPERATIONS` : jamais tronqué, réduisez avec `--subject`), plan jamais exécuté (`PLAN_ALREADY_EXECUTED` : un enregistrement `apply-<planId>.started` est créé exclusivement avant la première écriture, à l'abri de toute concurrence), verrous obtenus (`LOCK_HELD`) : verrou de fichier local **et** verrou MySQL `GET_LOCK` (sans privilège ni écriture, session en lecture seule). Puis **recalcul indépendant** : le plan est reconstruit de zéro avec le client de lecture (portée du plan), et l'état, la cible (identifiant du realm, serveur MySQL, version Flyway, identifiants des trois rôles) et les opérations doivent être **identiques** (`PLAN_STALE`, `TARGET_CHANGED`, `ROLE_IDENTITY_CHANGED`). Le jeton du client d'écriture est contrôlé : aucun rôle de client (`WRITER_EXCESS_PRIVILEGES`), aucun rôle métier, aucune audience, durée ≤ 120 s, client différent du client de lecture (`WRITER_IS_READER`).

**Pour chaque ajout**, dans l'ordre du plan : propriété des deux verrous reconfirmée (`LOCK_LOST` : arrêt avant toute écriture suivante), plan non expiré, rôle relu par identifiant (même nom, même identifiant, **non composite** : `ROLE_IDENTITY_CHANGED`, `ROLE_IS_COMPOSITE`), profil relu dans `user_db` (toujours attribué, même statut : `STATE_CHANGED`), compte Keycloak relu (`ACCOUNT_GONE`) ; déjà affecté directement = `ALREADY_PRESENT` ; écriture ; puis **vérification** par le client de lecture : l'affectation directe porte l'identifiant attendu et l'ensemble des rôles métier directs est exactement l'ancien plus celui-là (`VERIFICATION_FAILED` sinon). Une réponse **incertaine** (délai, coupure, 5xx) n'est jamais supposée : l'état est relu ; présent = `ADDED_VERIFIED_AFTER_UNCERTAIN`, absent = une seule répétition (l'ajout est idempotent), puis `UNCERTAIN_RESPONSE`. `403` (`WRITE_FORBIDDEN`), `404`, tout autre statut : arrêt. Au premier arrêt, plus rien n'est tenté (`NOT_ATTEMPTED`) ; reprise = **nouveau plan** (tout est idempotent).

**Profils suspendus** : l'ajout est ignoré (`SKIPPED_SUSPENDED`) sauf `--acknowledge-suspended <UUID>` explicite par compte (un acquittement qui ne sert à rien est refusé). Aucun rôle n'est jamais retiré à cause d'une suspension.

**Rapport d'audit** `apply-<planId>.json` (`0600`, jamais écrasé) : identifiant et empreinte du plan, dates, issue (`COMPLETED`/`STOPPED`, code d'arrêt), et pour chaque opération l'identifiant du compte, le rôle, le résultat et le statut HTTP. Ni jeton, ni secret, ni courriel, ni nom. Les événements d'administration de Keycloak (sans détails) enregistrent chaque écriture avec l'identifiant du client d'écriture.

### Client d'écriture : permissions fines de Keycloak (aperçu), développement uniquement
Vérifié sur Keycloak 25.0.6 jetable. Les rôles standards ne permettent pas de limiter une écriture : `manage-users` peut attribuer **tout** rôle (`ADMINISTRATEUR` compris), réinitialiser n'importe quel mot de passe et créer ou supprimer des comptes. Il n'y a donc **aucun repli sur `manage-users`**. Le client `campride-role-sync-writer` n'a **aucun** rôle d'administration : sa seule puissance vient des *fine-grained admin permissions* (fonction **aperçu** `admin-fine-grained-authz`, version 1 : non supportée officiellement, et remplacée dans les versions ultérieures de Keycloak), accordées par une politique qui ne désigne que lui : `map-roles` sur les utilisateurs, et `map-role` sur `MEMBRE`, `CONDUCTEUR`, `ORGANISATEUR` uniquement.

> **Approuvé pour des conteneurs jetables et des environnements de développement isolés seulement.** `ProvisionWriter` refuse tout Keycloak qui n'est pas sur la boucle locale ; ne l'appliquez ni à un Keycloak partagé ni au Docker Compose partagé. Aucune autre configuration d'écriture n'est prévue.

| Opération du client d'écriture (vérifiée) | Résultat |
|---|---|
| ajouter `MEMBRE`, `CONDUCTEUR`, `ORGANISATEUR` à un compte | 204 |
| ajouter `ADMINISTRATEUR`, le rôle par défaut, un autre rôle de realm, un rôle de `realm-management` | **403** (refusé par Keycloak) |
| lire un compte, ses rôles, un rôle, les comptes, les clients, le realm | 403 |
| créer, modifier, supprimer un compte ; réinitialiser un mot de passe ; groupes ; rôles ; composites | 403 |
| **retirer** `MEMBRE`/`CONDUCTEUR`/`ORGANISATEUR` | **204** : Keycloak utilise la même permission pour ajouter et retirer ; seul l'outil l'interdit (il n'a aucun code de retrait) |

```bash
export PROVISION_KC_ADMIN_USER=admin PROVISION_KC_ADMIN_PASSWORD_FILE=…   # administrateur du Keycloak jetable (jamais donné à l'outil de synchronisation)
tools/role-sync/provision-writer.sh provision --keycloak-url http://localhost:8180 --realm campride \
  --accept-preview-feature --secret-out /chemin/writer-secret     # crée le client DÉSACTIVÉ ; secret en 0600, jamais affiché
tools/role-sync/provision-writer.sh verify  …                    # lit la configuration, n'écrit rien
tools/role-sync/provision-writer.sh enable  …                    # l'exploitant active le client pour UNE exécution approuvée
tools/role-sync/provision-writer.sh disable …                    # et le désactive aussitôt après
```
- Keycloak doit être démarré avec `--features=admin-fine-grained-authz` (variable `KC_FEATURES`) ; sans elle, `provision` s'arrête et les permissions **ne s'appliquent plus** (le client d'écriture reçoit 403 : échec fermé, vérifié par redémarrage du même realm).
- **Activation sous contrôle de l'exploitant.** Le client est créé désactivé. Désactiver le client est l'interrupteur d'arrêt : un jeton déjà émis cesse de fonctionner immédiatement (401), vérifié ; retirer un rôle, tourner le secret ou révoquer ne l'arrêtent pas. Jetons de 60 s.
- Le client de lecture `campride-role-sync` est inchangé et sert au plan, à la relecture avant écriture et à la vérification après chaque écriture.
- `provision` est rejouable (idempotent) et ne retire jamais la permission d'autres politiques ; si `ADMINISTRATEUR` porte la politique de l'écrivain, elle lui est retirée. Les essais d'attribution d'`ADMINISTRATEUR` n'existent que dans les tests, sur des comptes synthétiques d'un conteneur jetable : l'outil ne tente jamais une attribution privilégiée pour « tester » un environnement.

## Tests

```bash
mvn test                # H2 uniquement, sans Docker
mvn -Pmysql-it test     # ajoute les tests MySQL (conteneurs mysql:8.4 jetables, Docker requis)
mvn -Pkeycloak-it test  # ajoute les tests avec un vrai Keycloak 25 jetable (Docker requis)
mvn -Pmysql-it,keycloak-it test   # ajoute aussi les tests complets (Keycloak et MySQL réels ensemble), dont `KeycloakDevEnvironmentIT`, `KeycloakRoleSyncIT` (outil `tools/role-sync` contre Keycloak 25 et MySQL 8.4 jetables) et `KeycloakRoleSyncApplyIT` (`apply`, client d'écriture à permissions fines, pannes injectées, redémarrage ; Keycloak démarré avec la fonction aperçu)
```
Lancer `mvn clean` en changeant de profils.

### Tests Keycloak (`keycloak-it`)
`Keycloak*IT` démarre l'application avec son `application.yml` de production face à un Keycloak sur un port dynamique (H2 pour la base). `KeycloakResilienceIT` passe par un relais TCP pour couper ou figer le réseau et chronomètre les réponses (environ 2 min, dont l'expiration d'un jeton). `JwtDecoderHttpConfigTest` vérifie les mêmes délais sans Docker. Le dossier `fullstack` (Keycloak **et** MySQL, migrations Flyway) n'est compilé qu'avec les deux profils. Les tests utilisent un administrateur Keycloak jetable (rotation de clés, durée des jetons) que le service ne reçoit jamais. Le realm `src/test/resources/keycloak/campride-test-realm.json` est **réservé aux tests** : mots de passe et secret sont générés à chaque exécution, et il contient des cas négatifs (client `test-other-web`, compte machine avec un rôle administrateur) qu'un realm partagé ne doit pas reprendre.

À savoir pour le futur realm partagé :
- chaque access token destiné à ce service doit porter l'audience `user-service` (mapper d'audience, sur `campride-web` et `carpooling-user-reader`) ;
- importer un realm qui déclare **un seul** client scope supprime tous les scopes intégrés de Keycloak (`basic`, `roles`, `email`, `profile`…) : les déclarer aussi ;
- sans nom d'hôte configuré, Keycloak déduit `iss` de l'adresse appelée : navigateur et services doivent obtenir des jetons avec le même `iss` (`USER_KEYCLOAK_ISSUER_URI`).

> État : persistance, sécurité, inscription, consultation, modification, rôles, suspension, initialisation du premier administrateur et journal d’administration en place.
