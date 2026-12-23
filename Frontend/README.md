# Frontend Angular

Application dans [`campride-frontend/`](campride-frontend) : Angular 21 (composants standalone, TypeScript, SCSS), interface en français, connexion Keycloak par code + PKCE (`keycloak-js`, aucun secret).

## Démarrer

```bash
cd campride-frontend
npm ci
npm start          # http://localhost:4200
npm test -- --watch=false
npm run build      # dist/campride-frontend/browser
```

## Configuration

`public/config.json`, lu au démarrage (un même build sert tous les environnements) :

```json
{ "gatewayUrl": "http://localhost:18080", "keycloakUrl": "http://localhost:18180", "realm": "campride", "clientId": "campride-web" }
```

Le serveur web doit renvoyer `index.html` pour les chemins inconnus et servir `config.json` et `silent-check-sso.html`.

## Écrans

| Chemin | Contenu | Connexion |
|---|---|---|
| `/sorties`, `/sorties/:id` | recherche, détail, inscription, participants, matériel | publique en lecture |
| `/sorties/nouvelle`, `/sorties/:id/modifier` | organisation d'une sortie, ajout d'un lieu | organisateur |
| `/trajets`, `/trajets/:id` | covoiturages, publication, véhicules, réservation | publique en lecture |
| `/reservations` | réservations, paiement simulé, annulation | oui |
| `/discussions`, `/notifications` | messages du groupe, notifications en direct (SSE avec jeton) | oui |
| `/profil` | inscription et téléphone | oui |

Le jeton n'est envoyé qu'à l'adresse de la Gateway. Les autres membres apparaissent sous un pseudonyme.
