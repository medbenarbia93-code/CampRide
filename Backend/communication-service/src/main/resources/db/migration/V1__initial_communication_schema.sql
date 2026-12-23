-- The communication_db tables exactly as defined in the shared infra/mysql/init.sql.
-- IF NOT EXISTS: on a database already initialised by init.sql (adopted with baseline version 0) this is a no-op.

CREATE TABLE IF NOT EXISTS conversation (
    id VARCHAR(36) PRIMARY KEY,
    sortie_id VARCHAR(36) NOT NULL,
    type ENUM('GROUPE_SORTIE') NOT NULL DEFAULT 'GROUPE_SORTIE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS conversation_participant (
    conversation_id VARCHAR(36) NOT NULL,
    utilisateur_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (conversation_id, utilisateur_id),
    CONSTRAINT fk_conv_participant FOREIGN KEY (conversation_id) REFERENCES conversation(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS message (
    id VARCHAR(36) PRIMARY KEY,
    conversation_id VARCHAR(36) NOT NULL,
    expediteur_id VARCHAR(36) NOT NULL,
    contenu TEXT NOT NULL,
    statut ENUM('ENVOYE', 'LIVRE', 'SUPPRIME') NOT NULL DEFAULT 'ENVOYE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_message_conversation FOREIGN KEY (conversation_id) REFERENCES conversation(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS notification (
    id VARCHAR(36) PRIMARY KEY,
    destinataire_id VARCHAR(36) NOT NULL,
    type ENUM('RIDE_PUBLISHED', 'RESERVATION_CHANGED', 'OUTING_CHANGED', 'CONTRIBUTION_UPDATED', 'PAYMENT_RESULT') NOT NULL,
    titre VARCHAR(255) NOT NULL,
    contenu TEXT NOT NULL,
    lue BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
