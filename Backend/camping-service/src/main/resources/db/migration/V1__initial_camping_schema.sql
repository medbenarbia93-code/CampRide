-- The camping_db tables exactly as defined in the shared infra/mysql/init.sql.
-- IF NOT EXISTS: on a database already initialised by init.sql (adopted with baseline version 0) this is a no-op.

CREATE TABLE IF NOT EXISTS lieu_camping (
    id VARCHAR(36) PRIMARY KEY,
    nom VARCHAR(255) NOT NULL,
    region VARCHAR(255) NOT NULL,
    latitude DOUBLE NOT NULL,
    longitude DOUBLE NOT NULL,
    informations TEXT
);

CREATE TABLE IF NOT EXISTS sortie_camping (
    id VARCHAR(36) PRIMARY KEY,
    organisateur_id VARCHAR(36) NOT NULL,
    lieu_id VARCHAR(36) NOT NULL,
    titre VARCHAR(255) NOT NULL,
    description TEXT,
    date_debut DATE NOT NULL,
    date_fin DATE NOT NULL,
    capacite_max INT NOT NULL,
    statut ENUM('PLANIFIEE', 'EN_COURS', 'TERMINEE', 'ANNULEE') NOT NULL DEFAULT 'PLANIFIEE',
    CONSTRAINT fk_sortie_lieu FOREIGN KEY (lieu_id) REFERENCES lieu_camping(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS participation (
    id VARCHAR(36) PRIMARY KEY,
    sortie_id VARCHAR(36) NOT NULL,
    utilisateur_id VARCHAR(36) NOT NULL,
    date_inscription DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    statut ENUM('EN_ATTENTE', 'CONFIRMEE', 'REFUSEE', 'ANNULEE') NOT NULL DEFAULT 'EN_ATTENTE',
    CONSTRAINT fk_participation_sortie FOREIGN KEY (sortie_id) REFERENCES sortie_camping(id) ON DELETE CASCADE,
    CONSTRAINT uk_sortie_utilisateur UNIQUE (sortie_id, utilisateur_id)
);
