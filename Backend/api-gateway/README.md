# api-gateway

Spring Cloud Gateway (WebFlux) sur le port **8080**: point d'entree unique du frontend. Routage `lb://` via Eureka,
validation des JWT Keycloak, CORS. Les regles metier (proprietaire, role, scope, audience) restent dans chaque service:
le Gateway **transmet le jeton d'origine** sans le modifier.

## Table de routage (ordre d'evaluation)

Les chemins imbriques sont evalues **avant** la route generique de leur parent (`order: -50`).

| Chemin | Service | Remarque |
|---|---|---|
| `/api/utilisateurs/{id}/vehicules` | carpooling-service | avant la route User |
| `/api/utilisateurs/{id}/reservations` | booking-service | avant la route User |
| `/api/reservations/{id}/paiement` | payment-service | avant la route Booking |
| `/api/sorties/{id}/besoins-materiel[/**]` | equipment-service | avant la route Camping |
| `/api/utilisateurs[/**]` | user-service | |
| `/api/trajets[/**]`, `/api/vehicules[/**]` | carpooling-service | |
| `/api/reservations[/**]` | booking-service | |
| `/api/sorties[/**]`, `/api/lieux[/**]` | camping-service | `participations` reste a Camping |
| `/api/besoins-materiel/**`, `/api/contributions/**` | equipment-service | |
| `/api/paiements[/**]` | payment-service | |
| `/api/conversations[/**]`, `/api/notifications[/**]` | communication-service | y compris le flux SSE |

Le *discovery locator* est **desactive** (`spring.cloud.gateway.discovery.locator.enabled=false`): aucune route
`/<service-id>/**` n'est generee, donc aucun acces detourne aux endpoints internes.

## Securite

* Serveur de ressources JWT reactif, sans etat, **deny by default**. Emetteur: `GATEWAY_KEYCLOAK_ISSUER_URI`
  (defaut `http://localhost:8180/realms/campride`, sans `/` final). Les cles sont lues paresseusement: le Gateway demarre
  meme si Keycloak est arrete (un jeton est alors refuse en 503, jamais accepte).
* Verifie: signature, emetteur, dates. **Ne verifie pas** `aud`, roles, scopes, `azp`: c'est le role des services.
* Public (anonyme), conformement au dossier technique (« consultation publique des trajets et sorties »):
  `GET /api/trajets`, `GET /api/trajets/{id}`, `GET /api/sorties`, `GET /api/sorties/{id}`, `GET /actuator/health`.
  Il n'y a **pas** de regle `/api/sorties/**`: participations, besoins de materiel, creation, modification et annulation
  restent proteges (ainsi que `/api/lieux`). Le contrat de Camping (README/dossier) ne prevoit aucun 401/403 sur ces deux
  lectures; Camping n'etant pas encore implemente, **son proprietaire doit s'assurer que la reponse d'une sortie
  n'embarque ni liste de participants ni donnee personnelle** (le diagramme de classes ne porte que `organisateurId`,
  un identifiant opaque). Ouvrir d'autres GET: `GATEWAY_EXTRA_PUBLIC_GET_PATHS` (liste Ant). Tout le reste de `/api/**`
  exige un JWT valide; tout chemin inconnu est refuse.
* Seule decision de role prise par le Gateway: `POST /api/paiements/{id}/remboursements` exige le role de realm Keycloak
  `ADMINISTRATEUR` (`realm_access.roles`; 403 JSON sinon, 401 sans jeton). Le dossier reserve les remboursements aux
  administrateurs ou au traitement par evenement: le second passe par RabbitMQ (`ReservationCancelled`) et ne traverse pas
  le Gateway, il n'est donc pas affecte. **A faire par le proprietaire de Payment Service**: ce service n'autorise rien
  lui-meme (`permitAll` sur `/api/paiements/**`, aucun controle de role ou de proprietaire dans le controleur ni le
  service); le Gateway n'est qu'une premiere barriere, et les autres operations (consultation, mise a jour, suppression,
  `PATCH .../statut`, suppression de remboursements) restent ouvertes a tout JWT valide.
* Endpoints internes **jamais atteignables** par le Gateway (403 JSON, quel que soit l'appelant et la methode):
  `/api/trajets/{id}/blocages[/**]` (appele par Booking directement, avec son jeton de service) et
  `/api/paiements/health/**` (diagnostic base de donnees de Payment).
* Chemins ambigus (`..`, `//`, `;`, `%2f`, `%5c`, `%00`, `%25`) refuses en 400: le Gateway route sur le chemin decode mais
  transmet le chemin brut, qu'un conteneur servlet normaliserait.
* Erreurs du Gateway: JSON `{timestamp, status, error, message, path, details}` (401, 403, 400, 503), comme les services.
  Un service arrete, en redemarrage ou absent d'Eureka donne un 503, jamais un 500. Les adresses resolues par DNS sont
  gardees 5 secondes au plus: un conteneur recree sur une autre adresse est retrouve sans redemarrer le Gateway.
  Aucun jeton n'est repete dans une reponse ni journalise (ne pas passer `org.springframework.cloud.gateway` ni la
  securite en DEBUG/TRACE sur un environnement partage).

## CORS

Origines exactes seulement, `GATEWAY_CORS_ALLOWED_ORIGINS` (defaut `http://localhost:4200`; `*`, chemins et identifiants
refuses au demarrage). Methodes `GET POST PUT PATCH DELETE OPTIONS`; en-tetes `Authorization`, `Content-Type`, `Accept`,
`Last-Event-ID`; pas de cookies. Le pre-vol (`OPTIONS`) est traite avant l'authentification, sans jeton, et les reponses
401/403 portent aussi les en-tetes CORS (le navigateur peut les lire).

## Tests

```
mvn test        # JDK 17; aucun service ni Keycloak requis (stubs Reactor Netty + cle RSA locale)
```
