-- The equipment_db tables exactly as defined in the shared infra/mysql/init.sql.
-- IF NOT EXISTS: on a database already initialised by init.sql (adopted with baseline version 0) this is a no-op.

CREATE TABLE IF NOT EXISTS besoin_materiel (
    id VARCHAR(36) PRIMARY KEY,
    sortie_id VARCHAR(36) NOT NULL,
    nom VARCHAR(255) NOT NULL,
    description TEXT,
    quantite_requise INT NOT NULL,
    unite VARCHAR(50) NOT NULL,
    statut ENUM('OUVERT', 'COUVERT', 'ANNULE') NOT NULL DEFAULT 'OUVERT'
);

CREATE TABLE IF NOT EXISTS contribution_materiel (
    id VARCHAR(36) PRIMARY KEY,
    besoin_id VARCHAR(36) NOT NULL,
    utilisateur_id VARCHAR(36) NOT NULL,
    quantite_proposee INT NOT NULL,
    commentaire TEXT,
    statut ENUM('PROPOSEE', 'ACCEPTEE', 'RETIREE') NOT NULL DEFAULT 'PROPOSEE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_contribution_besoin FOREIGN KEY (besoin_id) REFERENCES besoin_materiel(id) ON DELETE CASCADE
);
