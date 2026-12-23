CREATE TABLE booking_event (event_id VARCHAR(36) PRIMARY KEY);
CREATE TABLE booking_trip_state (trip_id VARCHAR(36) PRIMARY KEY, cancelled BOOLEAN NOT NULL);
CREATE TABLE booking_outbox (
 event_id VARCHAR(36) PRIMARY KEY, routing_key VARCHAR(64) NOT NULL,
 payload TEXT NOT NULL, seq BIGINT AUTO_INCREMENT UNIQUE
);
CREATE INDEX booking_due ON reservation(statut,expiration_paiement_at);
CREATE INDEX booking_trip ON reservation(trajet_id);
CREATE INDEX booking_user ON reservation(utilisateur_id);
