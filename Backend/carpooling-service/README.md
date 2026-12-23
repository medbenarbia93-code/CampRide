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

- **Appelle** : User Service : GET /api/utilisateurs/{id} (OpenFeign) pour vérifier le conducteur, à la **publication** et à la **modification** d'un trajet.
- **Règle métier** : un conducteur suspendu (ou inconnu, ou sans le rôle CONDUCTEUR) ne peut **ni publier ni modifier** un trajet (403) ; il peut toujours **annuler** ses propres trajets (mêmes règles qu'avant, sans appel à User Service). La consultation publique ne change pas. Lors d'une modification, la propriété et les règles locales sont contrôlées avant l'appel (sans verrou), puis recontrôlées après, trajet verrouillé : aucune transaction, connexion ni verrou n'est tenu pendant l'appel.
- **Appelé par** : Booking Service : POST /api/trajets/{id}/blocages.
- **Dates** : `dateDepart` et `heurePassage` sont des heures locales tunisiennes, comparées à l'horloge de la machine : lancer le service avec le fuseau `Africa/Tunis` (déjà fait dans `deploy/demo`). `expireAt` est renvoyé en UTC.
- **Publie** : RidePublished, RideCancelled, SeatRejected (`seat.rejected` : confirmation arrivée après la fin du blocage ; Booking annule et Payment rembourse).
- **Consomme** : ReservationConfirmed (confirme le blocage), ReservationCancelled (libère les places).
- **Si un service appelé est indisponible** : Si User Service est indisponible, la publication et la modification d'un trajet répondent 503 (circuit breaker) ; la recherche et la consultation restent disponibles car elles ne dépendent d'aucun autre service.

## Sécurité (jetons Keycloak)

Le service est un *resource server* JWT. Chaque jeton présenté est vérifié : signature, émetteur (`issuer-uri`), dates (tolérance d'horloge de 60 s) et **audience**. La recherche et la consultation des trajets restent accessibles **sans** jeton, mais un jeton invalide (expiré, mauvaise audience…) y est aussi refusé en **401**.

| Propriété | Variable d'environnement | Défaut | Rôle |
|---|---|---|---|
| `spring.security.oauth2.resourceserver.jwt.issuer-uri` | `CARPOOLING_KEYCLOAK_ISSUER_URI` | `http://localhost:8180/realms/campride` | Valeur **exacte** du claim `iss` : l'adresse **publique** de Keycloak. Sert aussi à dériver le point de terminaison des jetons de service |
| `spring.security.oauth2.resourceserver.jwt.audiences` | `CARPOOLING_JWT_AUDIENCE` | `carpooling-service` | Valeur exigée dans `aud` (le jeton peut en contenir d'autres). Absente ou différente : **401** |
| `carpooling.security.booking-service-authority` | — | `SCOPE_carpooling.blocages.write` | Autorité exigée pour bloquer des places |
| `carpooling.security.booking-client-id` | `CARPOOLING_BOOKING_CLIENT_ID` | `booking-service` | Valeur exacte de `azp` exigée pour bloquer des places |

`POST /api/trajets/{id}/blocages` exige **à la fois** le scope **et** `azp` ; sinon **403**. Une audience ou un client vide empêche le démarrage.

### Adresses Keycloak : local, Docker, production
Deux adresses à ne pas confondre : l'**émetteur** (public, écrit dans les jetons, comparé caractère par caractère) et l'**adresse réseau** par laquelle ce service joint Keycloak (peut être interne).

**Développement local** : aucune variable à définir ; Keycloak sur `http://localhost:8180`, service lancé sur la machine.

**Autre adresse, joignable par le navigateur comme par le service** : une seule variable, le point de terminaison des jetons suit.
```bash
CARPOOLING_KEYCLOAK_ISSUER_URI=https://auth.exemple.tn/realms/campride
```

**Docker** (service en conteneur, `localhost` n'y désigne pas Keycloak) :
```bash
CARPOOLING_KEYCLOAK_ISSUER_URI=http://localhost:8180/realms/campride
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI=http://keycloak:8180/realms/campride/protocol/openid-connect/certs
CARPOOLING_USER_SERVICE_TOKEN_URI=http://keycloak:8180/realms/campride/protocol/openid-connect/token
```
- La deuxième variable (propriété standard de Spring) fait lire les clés de signature à l'adresse interne ; sans elle, le service les cherche à l'adresse publique. L'émetteur reste exigé exactement.
- Keycloak doit avoir un **nom d'hôte fixe** : `KC_HOSTNAME=http://localhost:8180`. Sans lui, `iss` reprend l'adresse utilisée pour demander le jeton : le jeton de service obtenu par `keycloak:8180` porterait un émetteur interne, que User Service (qui attend l'émetteur public) refuserait. Le `docker-compose.yml` actuel ne le définit pas.

**Production** : émetteur, clés et jetons en **HTTPS** (le secret du compte de service et les jetons circulent sur ces adresses). Le service ne l'impose pas, puisque le développement local est en HTTP.

Au démarrage, une adresse vide ou malformée est refusée, sans que sa valeur soit répétée : URL absolue `http(s)`, sans identifiants ni fragment, hôte sans `_` ; l'émetteur sans `/` final ni paramètres.

### Configuration Keycloak attendue (à mettre en place dans le realm partagé)
- **Tous** les clients qui appellent ce service (frontend, Booking) ajoutent `carpooling-service` à `aud` (*audience mapper*, scope client **par défaut**) ; sans cela, tous leurs appels reçoivent 401.
- Client `booking-service` : confidentiel, **comptes de service uniquement** (*standard flow*, *direct access grants*, *implicit flow* et *device flow* désactivés).
- Scope `carpooling.blocages.write` (inclus dans le claim `scope`) attribué **à ce seul client**.
- Le scope `basic` (claim `sub`) sur tous les clients utilisateurs ; rôles de realm en majuscules (`CONDUCTEUR`…).

Tests avec un Keycloak réel jetable (Docker, realm réservé aux tests dans `src/test/resources/keycloak`) :

```bash
mvn -Pkeycloak-it test
```

## Appel vers User Service (identité de service)

La vérification du conducteur (`GET /api/utilisateurs/{sub du conducteur}`) est authentifiée par un **jeton propre au service** (OAuth2 `client_credentials`). Le jeton du conducteur n'est **jamais** transmis, et seul ce client Feign reçoit le jeton. Il est mis en cache puis renouvelé 60 s avant son expiration (une durée de vie ≤ 60 s impose donc un nouveau jeton à chaque appel).

| Variable d'environnement | Défaut | Rôle |
|---|---|---|
| `CARPOOLING_USER_SERVICE_CLIENT_SECRET` | **aucun** | Secret du compte de service. Sans lui : la publication et la modification répondent 503, la recherche et la consultation restent disponibles |
| `CARPOOLING_USER_SERVICE_CLIENT_ID` | `carpooling-user-reader` | Ne pas définir à vide (le démarrage échouerait) |
| `CARPOOLING_USER_SERVICE_TOKEN_URI` | `<issuer>/protocol/openid-connect/token` | Point de terminaison des jetons. À définir seulement si ce service joint Keycloak par une autre adresse que l'émetteur ; ne pas définir à vide (le démarrage échouerait) |
| `CARPOOLING_USER_SERVICE_SCOPE` | `users.driver-verification.read` | Scope demandé |

L'obtention du jeton est bornée par `carpooling.user-service.token.connect-timeout` (1 s) et `read-timeout` (2 s). Jeton impossible à obtenir ou refusé : **503**, aucune écriture (trajet ou outbox), et aucun appel sans authentification. Ne pas activer la journalisation Feign `HEADERS`/`FULL` pour `user-service` : elle écrirait le jeton dans les journaux.

### Erreurs et disjoncteur

| Situation | Réponse | Disjoncteur | Motif journalisé |
|---|---|---|---|
| `404` avec `{"code":"USER_NOT_FOUND"}` | **403** | ignoré | (aucun) |
| Suspendu, rôle manquant, sujet différent | **403** | succès (réponse valide) | (aucun) |
| Autre `404` (route absente, corps inconnu), `5xx`, réseau | 503 | échec | `USER_SERVICE_UNAVAILABLE` |
| `200` illisible, vide ou sans `keycloakSubject`, `statut` ou `roles` | 503 | échec | `INVALID_USER_SERVICE_RESPONSE` |
| Appel au-delà de 5 s ; circuit ouvert | 503 | échec ; — | `CALL_TIMEOUT`, `CIRCUIT_OPEN` |
| Secret absent ou refusé, scope refusé, demande de jeton refusée | 503 | ignoré | `TOKEN_NOT_CONFIGURED`, `INVALID_CLIENT_CREDENTIALS`, `INVALID_SCOPE`, `TOKEN_REQUEST_REJECTED` |
| Point de terminaison des jetons lent, injoignable, `5xx` ou réponse illisible | 503 | échec | `TOKEN_ENDPOINT_TIMEOUT`, `TOKEN_ENDPOINT_UNAVAILABLE`, `INVALID_TOKEN_RESPONSE` |
| `401` avec `WWW-Authenticate: Bearer error="invalid_token"` | 503, jeton évincé | échec | `SERVICE_TOKEN_REJECTED` |
| `403` avec `error="insufficient_scope"` | 503, jeton conservé | ignoré | `INSUFFICIENT_SCOPE` |
| Autre `401`/`403` | 503, jeton conservé | échec | `ACCESS_DENIED` |

Les motifs apparaissent dans un avertissement `Service utilisateur indisponible : <MOTIF>`, sans message d'exception, en-tête ni jeton ; la réponse HTTP reste générique. Ce service ne relance pas, et la relance du load balancer est désactivée pour `user-service` seulement (`spring.cloud.loadbalancer.clients.user-service.retry.max-retries-on-next-service-instance: 0` ; ne pas la remplacer par `retry.enabled: false`, qui fait échouer tous les appels avec OpenFeign 4.1.3), une consultation qui dépasse le délai émet une seule requête, sans bascule vers une autre instance. Après une éviction, c'est la requête suivante qui obtient un nouveau jeton, et le rejet tardif d'un ancien jeton n'évince pas le nouveau. « Ignoré » = ni succès ni échec (`ignore-exceptions` dans `application.yml`). Une erreur de configuration OAuth n'ouvre donc jamais le circuit : chaque publication ou modification retente l'obtention du jeton jusqu'à correction.

### Contrat **provisoire** (à confirmer avec User Service et le realm partagé)
- Realm : client `carpooling-user-reader` confidentiel, comptes de service uniquement ; scope `users.driver-verification.read` qui lui est réservé ; *audience mapper* ajoutant `user-service` à `aud`.
- User Service : accepte sur `GET /api/utilisateurs/{id}` un jeton dont `aud` contient `user-service`, `azp` est `carpooling-user-reader` et `scope` contient `users.driver-verification.read` ; `{id}` est le **sujet Keycloak** ; la réponse contient `keycloakSubject`, `statut` (`ACTIF`) et `roles` (`CONDUCTEUR`).
- User Service : un sujet inconnu est signalé par `404` et un corps JSON `{"code":"USER_NOT_FOUND"}` ; les refus de jeton suivent la RFC 6750 (`WWW-Authenticate` avec `error="invalid_token"` ou `"insufficient_scope"`). Sans ces marqueurs exacts, la réponse est traitée comme une panne (503) et aucun jeton n'est évincé.

## Migrations de base de données (Flyway)

Flyway gère le schéma de `carpooling_db` (`src/main/resources/db/migration`, V1 = tables d'origine de `init.sql`, V2 = schéma complet). Il s'exécute **avant** JPA ; Hibernate est en `ddl-auto=validate` (il vérifie, ne modifie jamais). `baseline-on-migrate=false` et `clean` est désactivé. Ne jamais modifier V1/V2 une fois appliquées : ajouter une migration V3.

### Démarrage normal
- **Base vide** : V1 puis V2 sont appliquées automatiquement.
- **Base déjà gérée par Flyway** : seules les migrations en attente sont appliquées, puis le service démarre (les blocages existants ne gênent pas un redémarrage). Une migration appliquée puis modifiée, ou échouée, arrête le démarrage ; rien n'est réparé automatiquement.

### Premier démarrage sur un schéma créé par `infra/mysql/init.sql`
Une base non vide **sans historique Flyway** est refusée par défaut (aucune modification). Pour l'adopter, une seule fois :
1. **Sauvegarder la base** (`mysqldump --single-transaction carpooling_db > carpooling_db.sql`), et arrêter toute autre instance du service.
2. Démarrer avec `CARPOOLING_MIGRATION_LEGACY_BASELINE=true` (ou `carpooling.migration.legacy-baseline=true`).
3. Le service vérifie que le schéma est exactement celui de `init.sql` (tables, colonnes, types, clés étrangères, InnoDB ; tout UUID `BINARY(16)` ou table inconnue est refusé), puis que les données permettent V2, et seulement alors écrit la ligne de baseline (version 1) et applique V2.
4. Après le premier démarrage réussi, **retirer** l'option (elle est ignorée sur une base déjà gérée, mais ne doit pas rester activée).

### Blocages historiques refusés
V2 ajoute `blocage_places.prix_total NOT NULL`. Aucun prix historique fiable n'existe dans cette base : le service **n'invente jamais de prix et ne supprime jamais de ligne**. Si `blocage_places` contient des lignes, ou des `reservation_id` en double, le démarrage échoue avant toute modification (aucune ligne de baseline n'est écrite) et la base reste inchangée.

Ces blocages historiques ne doivent **pas** être supprimés pour « débloquer » la migration : ils représentent des places réservées ou en cours de réservation. Ils doivent d'abord être **réconciliés avec le Booking Service** (source de vérité des réservations et des montants), puis traités par une **migration de données dédiée** (revue et validée à part, avec sauvegarde préalable), qui renseigne un prix réel et vérifié pour chaque blocage conservé. La migration de schéma ne reprend qu'après cette réconciliation. Le contrôle préalable de V2 rejette donc aujourd'hui **tout** blocage existant, sans exception ; les données historiques exigent une procédure de migration distincte, qui n'existe pas encore dans ce module. En attendant, l'ancien schéma et ses données restent intacts et la version précédente du service peut continuer à tourner.

Seule une base de **développement jetable**, dont les données sont inutiles, peut être simplement recréée (supprimer la base puis démarrer sur une base vide : V1 puis V2). Ne jamais le faire sur une base partagée, de test d'intégration durable ou de production.

### Tests d'intégration MySQL
Nécessitent Docker (conteneurs `mysql:8.4` jetables, jamais une base existante). Les tests H2 par défaut n'utilisent pas Flyway.

```bash
mvn test                # tests H2 uniquement
mvn -Pmysql-it test     # tests H2 + tests MySQL (MySql*IT : audit du schéma, migrations, démarrage Spring Boot réel)
```

## Verrous de ligne MySQL (attente maximale)

Les opérations sur un trajet (blocage de places, modification, annulation, expiration) prennent un verrou de ligne pessimiste (`SELECT ... FOR UPDATE`). MySQL ignore l'indice JPA `jakarta.persistence.lock.timeout` : sans configuration, une requête bloquée attendrait **50 s** (`innodb_lock_wait_timeout`) en monopolisant une connexion du pool.

- `spring.datasource.hikari.connection-init-sql` exécute `SET SESSION innodb_lock_wait_timeout = <n>` sur **chaque connexion physique** du pool. Seule la session est modifiée : le réglage global de MySQL n'est jamais touché.
- `<n>` vient de la variable d'environnement **`CARPOOLING_LOCK_WAIT_SECONDS`** (entier, défaut **5**).
- Une requête qui dépasse l'attente échoue (transaction annulée, aucune écriture partielle) et l'API répond **HTTP 503** avec l'en-tête `Retry-After: 1` et le corps d'erreur habituel, sans détail SQL. Il n'y a aucune relance automatique : c'est au client de réessayer. Les conflits métier restent des 409.
- Les tests H2 utilisent leur propre configuration de datasource et n'exécutent pas cette instruction.

> État : projet Spring Boot initialisé (pas de logique métier à ce stade).
