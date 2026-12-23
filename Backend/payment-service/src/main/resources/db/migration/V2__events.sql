CREATE TABLE payment_event (event_id VARCHAR(36) PRIMARY KEY);
CREATE TABLE payment_flow (
 reservation_id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL,
 trip_id VARCHAR(36) NOT NULL, cancelled BOOLEAN NOT NULL, payment_id VARCHAR(36)
);
CREATE TABLE payment_outbox (
 event_id VARCHAR(36) PRIMARY KEY, routing_key VARCHAR(64) NOT NULL,
 payload TEXT NOT NULL, seq BIGINT AUTO_INCREMENT UNIQUE
);
