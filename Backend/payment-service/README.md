# Payment Service

- Port : **8086** · Base : **MySQL `payment_db`** · Responsable : Membre 5
- Responsabilités : Paiement des réservations de places (simulé), suivi des statuts, idempotence, remboursements totaux ou partiels.
- Entités : Paiement, Remboursement

## Contrat d'API

| Méthode | URI | Description | Codes |
|---|---|---|---|
| GET | `/api/paiements/{id}` | Consulter un paiement | 200, 403, 404 |
| GET | `/api/reservations/{reservationId}/paiement` | Paiement d'une réservation | 200, 403, 404 |
| POST | `/api/paiements/{id}/remboursements` | Demander un remboursement (ADMINISTRATEUR ou événement) | 201, 403, 404, 409 |
| GET | `/api/paiements/{id}/remboursements` | Lister les remboursements | 200, 403, 404 |

## Interactions

- **Appelle** : aucun service (le montant est dans l'événement PaymentRequested).
- **Appelé par** : la Gateway uniquement.
- **Publie** : PaymentSucceeded, PaymentFailed, RefundCompleted.
- **Consomme** : PaymentRequested (traite le paiement), ReservationCancelled (déclenche le remboursement).
- **Si un service appelé est indisponible** : Si Payment est arrêté, PaymentRequested attend dans sa file durable ; la réservation reste EN_ATTENTE_PAIEMENT jusqu'à expiration du blocage. L'idempotence évite tout double paiement au redémarrage.

## Intégration F4

Le service réserve les écritures REST et les listes globales aux administrateurs. La consultation des paiements et des remboursements exige le propriétaire ou un administrateur. Les jetons doivent porter l’audience payment-service, azp campride-web et le rôle approprié. La route historique GET /api/paiements/reservation/{id} retourne une liste. La route de la passerelle GET /api/reservations/{id}/paiement retourne un objet ou 404, et 409 en cas de doublons historiques.

Le consommateur payment.events traite payment.requested et reservation.cancelled. La simulation accepte le paiement sauf expiration ou PAYMENT_SIMULATE_FAILURE=true. Le solde restant après un remboursement partiel est remboursé lors de l’annulation. Les événements payment.succeeded, payment.failed et refund.completed sont conservés dans payment_outbox jusqu’à confirmation du courtier.

Utiliser une base vide pour le nouveau déploiement Flyway. Les bases historiques non suivies nécessitent une vérification du schéma avant adoption. Les tests unitaires et H2 se lancent avec Maven. Le scénario de la branche de déploiement utilise MySQL et RabbitMQ temporaires.
