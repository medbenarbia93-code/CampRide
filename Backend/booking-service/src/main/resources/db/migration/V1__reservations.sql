CREATE TABLE IF NOT EXISTS reservation (
    id VARCHAR(36) PRIMARY KEY,
    utilisateur_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    trajet_id VARCHAR(36) NOT NULL,      -- Ref. Carpooling Service (UUID)
    blocage_id VARCHAR(36) NOT NULL,     -- Ref. Carpooling Service (UUID)
    nombre_places INT NOT NULL,
    montant_total DECIMAL(10, 2) NOT NULL,
    statut ENUM('EN_ATTENTE_PAIEMENT', 'CONFIRMEE', 'ANNULEE', 'EXPIREE') NOT NULL DEFAULT 'EN_ATTENTE_PAIEMENT',
    expiration_paiement_at DATETIME NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS historique_reservation (
    id VARCHAR(36) PRIMARY KEY,
    reservation_id VARCHAR(36) NOT NULL,
    ancien_statut ENUM('EN_ATTENTE_PAIEMENT', 'CONFIRMEE', 'ANNULEE', 'EXPIREE'),
    nouveau_statut ENUM('EN_ATTENTE_PAIEMENT', 'CONFIRMEE', 'ANNULEE', 'EXPIREE') NOT NULL,
    motif TEXT,
    date_changement DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_historique_reservation FOREIGN KEY (reservation_id) REFERENCES reservation(id) ON DELETE CASCADE
);
