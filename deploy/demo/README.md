# CampRide — environnement d'intégration conteneurisé (`deploy/demo`)

Déploiement **de développement et de démonstration** de nos services implémentés : MySQL 8.4, RabbitMQ 3.13, Keycloak 25,
Eureka, User Service, Carpooling Service et API Gateway, avec les migrations Flyway, la graine de développement,
l'initialisation unique de l'administrateur, l'authentification PKCE et le simulateur du Booking Service.
Tout se construit depuis **ce dépôt** (chemins relatifs, aucune autre copie de travail) ; rien n'est lu en dehors de lui.

```bash
./deploy/demo/up.sh           # depuis un clone neuf : compile, génère les identifiants, démarre, prépare les données
./deploy/demo/validate.py     # validation de bout en bout
./deploy/demo/demo-business.sh
```

## Prérequis

| Outil | Quand | Rôle |
|---|---|---|
| Docker (Desktop ou Engine) avec Compose v2 ≥ 2.17 | toujours | exécute l'environnement ; **≥ 3,5 Go de mémoire** alloués à Docker (≈ 2 Go utilisés) |
| bash, python3, curl, openssl | toujours | scripts, appels HTTP, génération des mots de passe |
| JDK 17 et Maven 3.8+ | mode de compilation `host` seulement | compilent les quatre jars et génèrent le realm de développement |

**Aucun JDK ni Maven n'est nécessaire** si l'on compile dans Docker (voir ci-dessous). Un manque est détecté au début avec
l'instruction d'installation (`./deploy/demo/build.sh --check` vérifie sans rien compiler). Ports libres requis : voir le tableau
des ports. macOS : éprouvé (Docker Desktop). Linux : visé, **non testé**.

## Premier démarrage

```bash
git clone <dépôt> && cd CampRide && git checkout integration/campride-demo
./deploy/demo/up.sh
```

`up.sh` est **idempotent** : relancé, il ne recrée, ne réinitialise ni ne duplique rien. Au premier lancement il :
1. compile les quatre services (`Backend/eureka-server`, `user-service`, `carpooling-service`, `api-gateway`) et construit les images ;
2. génère localement les identifiants (`.env`, `gen/`) — jamais affichés, jamais versionnés ;
3. démarre MySQL, RabbitMQ, Keycloak (import du realm de développement) et Eureka ;
4. crée le client simulateur du Booking Service, démarre User Service (Flyway), applique la graine, initialise l'administrateur (une fois) ;
5. démarre Carpooling et la Passerelle puis attend que celle-ci route réellement vers Carpooling.

Durées mesurées (macOS, 8 CPU, Docker 3,9 Go) : premier démarrage depuis un clone neuf, compilation en mode Docker avec
cache Maven déjà rempli : **124 s** (dont 22 s de compilation et d'images) ; avec un cache Maven vide : environ 5 min de plus
(téléchargements) ; démarrages suivants : 5 s si tout tourne, 40 à 47 s après un arrêt.

### Modes de compilation

| `DEMO_BUILD` | Fonctionnement |
|---|---|
| `host` | `mvn` et JDK 17 de la machine (`DEMO_MVN`, `DEMO_JAVA_HOME` ou `JAVA_HOME` pour les désigner) |
| `docker` | compile dans un conteneur `maven:3.9-eclipse-temurin-17` ; le realm est généré par `eclipse-temurin:17-jdk`. Cache Maven dans le volume `campride-demo-m2` (cache seulement, modifiable par `DEMO_M2_VOLUME`) |
| `auto` (défaut) | `host` si JDK 17 et Maven sont présents, sinon `docker` |

Les deux modes produisent des jars de même taille et ont été éprouvés. Recompiler après un changement de code :
`./deploy/demo/build.sh` puis `./deploy/demo/up.sh`.

## Architecture et ports

Tous les ports publiés sont liés à `127.0.0.1`. Valeurs par défaut dans `ports.env` ; une variable d'environnement de
même nom l'emporte (`P_GATEWAY=28080 ./deploy/demo/up.sh`, à répéter pour chaque commande).

| Composant | Port hôte | Rôle |
|---|---|---|
| API Gateway | 18080 | point d'entrée de l'API (JWT, CORS, routes internes interdites) |
| User Service | 18081 | profils et rôles (base `user_db_dev`) |
| Carpooling Service | 18082 | trajets, véhicules, blocage de places (base `carpooling_db_dev`) |
| Eureka | 18761 | registre des services |
| Keycloak | 18180 | realm `campride` ; émetteur public `http://localhost:18180/realms/campride` |
| MySQL | 13306 | bases de développement dédiées |
| RabbitMQ | 25672 (AMQP), 15673 (gestion) | exchange `campride.events`, outbox de Carpooling |

Les services se parlent par leurs noms Docker (`mysql`, `rabbitmq`, `keycloak`, `eureka`, …) sur un réseau dédié. Les jetons
portent l'émetteur **public** ; les services vérifient les signatures avec l'adresse interne de Keycloak. La validation des
jetons (signature, émetteur, audience) n'est affaiblie nulle part.

**Isolation** : tous les conteneurs, volumes, réseau et images portent le préfixe `DEMO_PROJECT` (défaut `campride-demo`).
Un second environnement indépendant est possible avec `DEMO_PROJECT=autre-nom` **et** d'autres ports ; ne pas lancer deux
environnements complets sur une machine de 4 Go.

## Commandes

| Action | Commande |
|---|---|
| Démarrer (idempotent) | `./deploy/demo/up.sh` |
| État, mémoire, adresses Eureka | `./deploy/demo/status.sh` |
| Validation complète (26 contrôles) | `./deploy/demo/validate.py` |
| Persistance après redémarrage (10 contrôles) | `./deploy/demo/validate.py` puis `./deploy/demo/stop.sh && ./deploy/demo/up.sh && ./deploy/demo/validate.py persist` |
| Arrêter **sans rien supprimer** | `./deploy/demo/stop.sh` (`--remove` retire aussi les conteneurs arrêtés ; les volumes ne sont jamais supprimés) |

`validate.py persist` compare avec l'état enregistré par le dernier `validate.py` et le consomme : relancer `validate.py` avant de répéter.

## Démonstrations de présentation

Trois scripts, sortie en français, étapes numérotées, PASS/FAIL, codes HTTP et durées mesurées. Ils ne ciblent que les
conteneurs du projet (refus explicite si l'environnement n'est pas sain, aucun repli), n'affichent aucun jeton ni secret,
utilisent des données synthétiques étiquetées par exécution et peuvent être relancés sans rien supprimer d'autre.
Prérequis : `up.sh` terminé.

| Commande | Contenu | Résultat attendu |
|---|---|---|
| `./deploy/demo/demo-business.sh` | PKCE réel, points publics/protégés, véhicules, publication/recherche/modification/annulation de trajet, droits de propriété, refus du conducteur suspendu, événements, service-à-service | 40/40 PASS, ≈ 3 s |
| `./deploy/demo/demo-business.sh --outage` | + arrêt du seul conteneur User Service : 7 publications refusées en 503 (disjoncteur), recherche publique toujours 200, redémarrage du même conteneur, reprise automatique | 56/56 PASS, ≈ 40 s |
| `./deploy/demo/demo-concurrency.sh` | jeton du simulateur Booking, point interne bloqué par la Passerelle (403), deux requêtes simultanées pour la dernière place (un 201 et un 409), contrôle en base, rejeu idempotent | 18/18 PASS, ≈ 2 s |
| `./deploy/demo/demo-concurrency.sh --10` | dix manches, sortie compacte, durées min/médiane/max | 180/180 PASS, ≈ 12 s |
| `./deploy/demo/demo-rabbitmq.sh` | arrêt du seul conteneur RabbitMQ, publication puis annulation pendant la panne, événements `EN_ATTENTE`, tentatives et recul exponentiel, ordre par trajet, redémarrage, livraison automatique avec les mêmes `eventId`, Carpooling jamais redémarré | 33/33 PASS, ≈ 1 min |

`demo-rabbitmq.sh` relance toujours le même conteneur RabbitMQ (jamais supprimé ni recréé), y compris sur Ctrl-C, échec ou
`SIGTERM` ; `demo-business.sh --outage` fait de même pour le User Service. Un trajet laissé par une exécution interrompue
est inoffensif et peut être annulé par son conducteur.

Fait observé : la première réponse d'un blocage de places porte une expiration à la nanoseconde (horloge Linux du
conteneur) alors que le rejeu relit la valeur arrondie à la microseconde par MySQL ; la démonstration compare à **1 µs près**.
Sans conséquence fonctionnelle ; à signaler à l'équipe Carpooling si l'on veut une représentation identique.

## Comptes de développement (synthétiques)

Mot de passe commun généré localement dans `deploy/demo/gen/credentials.env` (clé `DEV_USER_PASSWORD`) ; il n'est jamais
affiché ni versionné. Connexion par **code d'autorisation + PKCE** (client public `campride-web`, redirection
`http://localhost:4200/callback`) ; le « password grant » reste refusé.

| Compte | Rôles | Statut |
|---|---|---|
| `membre` | MEMBRE | actif |
| `conducteur` | MEMBRE, CONDUCTEUR | actif |
| `conducteur-suspendu` | MEMBRE, CONDUCTEUR | suspendu dans User Service (jeton valide, publication refusée) |
| `organisateur` | MEMBRE, ORGANISATEUR | actif |
| `administrateur` | MEMBRE, ADMINISTRATEUR | actif (rôle accordé par l'initialisation unique du service) |

Clients de service : `carpooling-user-reader` (Carpooling → User Service, scope `users.driver-verification.read`) et
`booking-service`, **simulateur** du Booking Service (client credentials, `azp=booking-service`, scope
`carpooling.blocages.write`). Aucun n'a de rôle ni de permission d'administration.
Vérifier un compte : `./deploy/demo/pkce.py check conducteur`.

## Données persistantes, identifiants et fichiers générés

| Donnée | Emplacement | Survit à `stop.sh` / `up.sh` |
|---|---|---|
| Bases MySQL, file et exchanges RabbitMQ, realm Keycloak | volumes Docker `<projet>-mysql-data`, `-rabbitmq-data`, `-keycloak-data` | oui, jamais supprimés par les scripts |
| Mots de passe MySQL/RabbitMQ | `deploy/demo/.env` (0600) | oui, générés une seule fois |
| Realm de développement, graine, identifiants, secret Booking | `deploy/demo/gen/` (dossier 0700, fichiers sensibles 0600) | oui |
| Jars, journaux, état de validation | `deploy/demo/build/`, `logs/`, `run/` | oui |

Tout cela est ignoré par Git : ne le committez jamais. Le dossier `gen/` reste **privé (0700)** : le realm de développement
(mots de passe fictifs générés) et `mysql-init.sql` sont montés comme fichiers individuels ; le démon Docker les résout avant
le démarrage et le conteneur n'a jamais besoin de traverser le dossier de l'hôte, donc aucun autre utilisateur de la machine
n'y accède. Les fichiers sensibles ne sont jamais montés.

Pour repartir de zéro : `./deploy/demo/stop.sh --remove`, supprimer **explicitement** les volumes du projet
(`docker volume rm …`), puis `.env` et `gen/`. Ce script ne le fait jamais à votre place.

## Dépannage

| Symptôme | Cause probable | Que faire |
|---|---|---|
| « Prérequis manquants » | outil absent | suivre l'instruction affichée, ou `DEMO_BUILD=docker` |
| « le port N est déjà utilisé » | autre environnement actif | l'arrêter, ou `P_xxx=autre_port ./up.sh` |
| Conteneurs tués, Docker manque de mémoire | VM Docker trop petite ou autre environnement actif | allouer ≥ 3,5 Go ; un seul environnement CampRide à la fois |
| La Passerelle répond 503 juste après un redémarrage | elle n'a pas encore vu les services dans Eureka | attendre quelques secondes (rafraîchissement toutes les 5 s) |
| 401 avec un jeton valide | émetteur différent de `http://localhost:<P_KC>/realms/campride` | utiliser les mêmes ports partout |
| La graine est refusée | voir `logs/seed.log` | rien n'a été écrit |
| Échec de compilation | voir `logs/build-<service>.log` | JDK 17, accès à Maven Central |
| Journaux d'un service | – | `docker logs <projet>-<service>` (ex. `campride-demo-carpooling`) |

## Services simulés et limites connues

- **Booking Service** : simulé par le client Keycloak `booking-service` ; le vrai service n'existe pas encore.
- **Consommateur d'événements** : les démonstrations utilisent une file de démonstration ; ce n'est **pas** le Communication Service.
- **Communication Service** et **Config Server** : non déployés. Les événements de Carpooling (`ride.published`, `ride.cancelled`)
  ne sont pas consommés ; leurs champs (`tripId`, `driverId`) ne correspondent pas à ceux que Communication attend
  (`trajetId`, `userId`) : point à traiter avec son équipe.
- Keycloak en `start-dev` avec base H2 interne (persistante dans un volume, non adaptée à la production).
- Un seul environnement complet à la fois sur une machine de 4 Go ; Carpooling, Eureka, User Service et la Passerelle
  approchent de leur limite de mémoire (≈ 480/512, 250/256, 370/384, 310/320 Mo) : ne pas réduire les limites.
- Linux non testé ; la première compilation en mode Docker télécharge les dépendances (réseau requis).

## Développement ≠ production

Comptes, courriels et mots de passe sont fictifs et générés ; Keycloak tourne en mode développement (HTTP, administrateur
local, `start-dev`) ; MySQL et RabbitMQ n'ont ni sauvegarde ni haute disponibilité ; les ports sont limités à `localhost`.
En production : realm géré par l'équipe, HTTPS et nom d'hôte public, secrets gérés hors du dépôt, mots de passe réels,
supervision. Rien de ce dossier n'est conçu pour y servir tel quel.
