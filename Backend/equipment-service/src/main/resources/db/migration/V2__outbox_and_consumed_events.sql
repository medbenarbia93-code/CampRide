-- Organiser of the outing, as known when the need was created (null for rows that predate it).
ALTER TABLE besoin_materiel ADD COLUMN organisateur_id VARCHAR(36);
CREATE INDEX idx_besoin_sortie ON besoin_materiel (sortie_id);

CREATE TABLE outbox_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(36) NOT NULL,
    aggregate_id VARCHAR(36) NOT NULL,
    routing_key VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    published_at DATETIME(6),
    CONSTRAINT uk_outbox_event_id UNIQUE (event_id)
);
CREATE INDEX idx_outbox_pending ON outbox_event (published_at, id);

CREATE TABLE processed_event (
    event_id VARCHAR(36) PRIMARY KEY,
    processed_at DATETIME(6) NOT NULL
);
