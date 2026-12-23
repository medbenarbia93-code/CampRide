-- V2: brings the V1 schema in line with the JPA mappings.
--
-- MySQL DDL is not transactional: if a statement fails, earlier ones stay applied and Flyway records the
-- migration as failed. MigrationPreflightCallback therefore rejects the data situations that would make a
-- statement fail (duplicate reservation ids, existing holds without a historical price, pre-existing V2 tables)
-- BEFORE the first statement runs. Existing data is never deleted and no price is ever invented.

-- hold price (DECIMAL(12,2), see BlocagePlacesServiceImpl.PRIX_TOTAL_MAX); the preflight guarantees the table is
-- empty, so NOT NULL needs no default
ALTER TABLE blocage_places ADD COLUMN prix_total DECIMAL(12, 2) NOT NULL AFTER nombre_places;

-- one hold per reservation (idempotent seat blocking relies on it)
ALTER TABLE blocage_places ADD CONSTRAINT uk_blocage_reservation UNIQUE (reservation_id);

-- microsecond precision, as written by java.time.LocalDateTime (existing values are kept as they are)
ALTER TABLE trajet MODIFY date_depart DATETIME(6) NOT NULL;
ALTER TABLE etape MODIFY heure_passage DATETIME(6) NOT NULL;
ALTER TABLE blocage_places MODIFY expire_at DATETIME(6) NOT NULL;

-- transactional outbox (entity OutboxEvent)
CREATE TABLE outbox_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(36) NOT NULL,
    aggregate_id VARCHAR(36) NOT NULL,
    event_type VARCHAR(50) NOT NULL,
    routing_key VARCHAR(100) NOT NULL,
    payload VARCHAR(2000) NOT NULL,
    statut ENUM('EN_ATTENTE', 'ENVOYE') NOT NULL,
    created_at DATETIME(6) NOT NULL,
    published_at DATETIME(6),
    attempts INT NOT NULL,
    next_attempt_at DATETIME(6) NOT NULL,
    last_error VARCHAR(500),
    claimed_by VARCHAR(64),
    claimed_at DATETIME(6),
    CONSTRAINT uk_outbox_event_id UNIQUE (event_id),
    INDEX idx_outbox_pending (statut, next_attempt_at),
    INDEX idx_outbox_aggregate (aggregate_id, id)
);

-- processed reservation events (entity EvenementTraite)
CREATE TABLE evenement_traite (
    id VARCHAR(36) PRIMARY KEY,
    event_id VARCHAR(36) NOT NULL,
    type VARCHAR(50) NOT NULL,
    reservation_id VARCHAR(36) NOT NULL,
    traite_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_evenement_traite_event UNIQUE (event_id)
);
