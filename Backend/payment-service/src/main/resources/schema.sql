-- Payment Service Database Schema (`payment_db`)
CREATE TABLE IF NOT EXISTS paiement (
    id VARCHAR(36) PRIMARY KEY,
    reservation_id VARCHAR(36) NOT NULL,
    utilisateur_id VARCHAR(36) NOT NULL,
    montant DECIMAL(10, 2) NOT NULL,
    devise VARCHAR(10) NOT NULL DEFAULT 'TND',
    methode ENUM('CARTE_SIMULEE', 'SIMULE') NOT NULL DEFAULT 'CARTE_SIMULEE',
    reference_transaction VARCHAR(255) UNIQUE,
    idempotency_key VARCHAR(255) NOT NULL UNIQUE,
    statut ENUM('EN_ATTENTE', 'REUSSI', 'ECHOUE', 'PARTIELLEMENT_REMBOURSE', 'REMBOURSE') NOT NULL DEFAULT 'EN_ATTENTE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS remboursement (
    id VARCHAR(36) PRIMARY KEY,
    paiement_id VARCHAR(36) NOT NULL,
    montant DECIMAL(10, 2) NOT NULL,
    motif TEXT,
    statut ENUM('EN_ATTENTE', 'TERMINE', 'REFUSE') NOT NULL DEFAULT 'EN_ATTENTE',
    CONSTRAINT fk_remboursement_paiement FOREIGN KEY (paiement_id) REFERENCES paiement(id) ON DELETE CASCADE
);

