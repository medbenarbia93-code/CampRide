-- Brings the V1 tables in line with the JPA mappings. Existing rows are kept.

ALTER TABLE conversation ADD COLUMN titre VARCHAR(150) NOT NULL DEFAULT 'Sortie camping';
ALTER TABLE conversation ADD CONSTRAINT uk_conversation_sortie UNIQUE (sortie_id);
ALTER TABLE conversation MODIFY COLUMN created_at DATETIME(6) NOT NULL;

ALTER TABLE conversation_participant ADD COLUMN joined_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);

-- microseconds: messages sent within the same second keep their order
ALTER TABLE message MODIFY COLUMN created_at DATETIME(6) NOT NULL;
CREATE INDEX idx_message_conv_date ON message (conversation_id, created_at);

-- the service stores the event name (PaymentSucceeded, ...), which is also what the API returns
ALTER TABLE notification MODIFY COLUMN type VARCHAR(60) NOT NULL;
ALTER TABLE notification MODIFY COLUMN created_at DATETIME(6) NOT NULL;
ALTER TABLE notification ADD COLUMN sortie_id VARCHAR(36);
ALTER TABLE notification ADD COLUMN event_id VARCHAR(36);
CREATE INDEX idx_notif_user_date ON notification (destinataire_id, created_at);

CREATE TABLE processed_event (
    event_id VARCHAR(36) PRIMARY KEY,
    processed_at DATETIME(6) NOT NULL
);
