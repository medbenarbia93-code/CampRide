# Payment Service

- Port : **8086** · Base : **MySQL `payment_db`** · Responsable : Membre 5
- Responsabilités : Paiement des réservations de places (simulé), suivi des statuts, idempotence, remboursements totaux ou partiels.
- Entités : Paiement, Remboursement

## Contrat d'API

| Méthode | URI | Description | Codes |
|---|---|---|---|
| GET | `/api/paiements/{id}` | Consulter un paiement | 200, 403, 404 |
| GET | `/api/reservations/{reservationId}/paiement` | Paiement d'une réservation | 200, 403, 404 |
| POST | `/api/paiements/{id}/remboursements` | Demander un remboursement (ADMIN ou événement) | 201, 403, 404, 409 |
| GET | `/api/paiements/{id}/remboursements` | Lister les remboursements | 200, 403, 404 |

## Interactions

- **Appelle** : aucun service (le montant est dans l'événement PaymentRequested).
- **Appelé par** : la Gateway uniquement.
- **Publie** : PaymentSucceeded, PaymentFailed.
- **Consomme** : PaymentRequested (traite le paiement), ReservationCancelled (déclenche le remboursement).
- **Si un service appelé est indisponible** : Si Payment est arrêté, PaymentRequested attend dans sa file durable ; la réservation reste EN_ATTENTE_PAIEMENT jusqu'à expiration du blocage. L'idempotence évite tout double paiement au redémarrage.

> État : projet Spring Boot initialisé (pas de logique métier à ce stade).
