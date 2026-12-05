-- =========================================================================
-- CAMPING & COVOITURAGE PLATFORM (CAMPRIDE) - DATABASE SCHEMA SCRIPT
-- Architecture: 7 Microservices, each with an independent MySQL database
-- =========================================================================

-- =========================================================================
-- 1. USER SERVICE DATABASE (`user_db`)
-- =========================================================================
CREATE DATABASE IF NOT EXISTS user_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE user_db;

CREATE TABLE IF NOT EXISTS utilisateur (
    id VARCHAR(36) PRIMARY KEY,
    keycloak_subject VARCHAR(255) NOT NULL UNIQUE,
    prenom VARCHAR(100) NOT NULL,
    nom VARCHAR(100) NOT NULL,
    email VARCHAR(255) NOT NULL UNIQUE,
    telephone VARCHAR(50),
    statut ENUM('ACTIF', 'SUSPENDU') NOT NULL DEFAULT 'ACTIF',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS role (
    id VARCHAR(36) PRIMARY KEY,
    code ENUM('MEMBRE', 'CONDUCTEUR', 'ORGANISATEUR', 'ADMINISTRATEUR') NOT NULL UNIQUE,
    libelle VARCHAR(100) NOT NULL
);

CREATE TABLE IF NOT EXISTS attribution_role (
    utilisateur_id VARCHAR(36) NOT NULL,
    role_id VARCHAR(36) NOT NULL,
    date_attribution DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (utilisateur_id, role_id),
    CONSTRAINT fk_attr_role_user FOREIGN KEY (utilisateur_id) REFERENCES utilisateur(id) ON DELETE CASCADE,
    CONSTRAINT fk_attr_role_role FOREIGN KEY (role_id) REFERENCES role(id) ON DELETE CASCADE
);


-- =========================================================================
-- 2. CARPOOLING SERVICE DATABASE (`carpooling_db`)
-- =========================================================================
CREATE DATABASE IF NOT EXISTS carpooling_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE carpooling_db;

CREATE TABLE IF NOT EXISTS vehicule (
    id VARCHAR(36) PRIMARY KEY,
    proprietaire_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    marque VARCHAR(100) NOT NULL,
    modele VARCHAR(100) NOT NULL,
    plaque VARCHAR(50) NOT NULL,
    places INT NOT NULL
);

CREATE TABLE IF NOT EXISTS trajet (
    id VARCHAR(36) PRIMARY KEY,
    conducteur_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    sortie_id VARCHAR(36),          -- Ref. Camping Service (UUID, optional)
    vehicule_id VARCHAR(36) NOT NULL,
    depart VARCHAR(255) NOT NULL,
    destination VARCHAR(255) NOT NULL,
    date_depart DATETIME NOT NULL,
    prix_par_place DECIMAL(10, 2) NOT NULL,
    places_totales INT NOT NULL,
    places_disponibles INT NOT NULL,
    statut ENUM('PUBLIE', 'COMPLET', 'TERMINE', 'ANNULE') NOT NULL DEFAULT 'PUBLIE',
    CONSTRAINT fk_trajet_vehicule FOREIGN KEY (vehicule_id) REFERENCES vehicule(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS etape (
    id VARCHAR(36) PRIMARY KEY,
    trajet_id VARCHAR(36) NOT NULL,
    ordre INT NOT NULL,
    ville VARCHAR(255) NOT NULL,
    heure_passage DATETIME NOT NULL,
    CONSTRAINT fk_etape_trajet FOREIGN KEY (trajet_id) REFERENCES trajet(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS blocage_places (
    id VARCHAR(36) PRIMARY KEY,
    trajet_id VARCHAR(36) NOT NULL,
    reservation_id VARCHAR(36) NOT NULL, -- Ref. Booking Service (UUID)
    nombre_places INT NOT NULL,
    expire_at DATETIME NOT NULL,
    statut ENUM('ACTIF', 'CONFIRME', 'LIBERE', 'EXPIRE') NOT NULL DEFAULT 'ACTIF',
    CONSTRAINT fk_blocage_trajet FOREIGN KEY (trajet_id) REFERENCES trajet(id) ON DELETE CASCADE
);


-- =========================================================================
-- 3. BOOKING SERVICE DATABASE (`booking_db`)
-- =========================================================================
CREATE DATABASE IF NOT EXISTS booking_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE booking_db;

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


-- =========================================================================
-- 4. CAMPING SERVICE DATABASE (`camping_db`)
-- =========================================================================
CREATE DATABASE IF NOT EXISTS camping_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE camping_db;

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
    organisateur_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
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
    utilisateur_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    date_inscription DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    statut ENUM('EN_ATTENTE', 'CONFIRMEE', 'REFUSEE', 'ANNULEE') NOT NULL DEFAULT 'EN_ATTENTE',
    CONSTRAINT fk_participation_sortie FOREIGN KEY (sortie_id) REFERENCES sortie_camping(id) ON DELETE CASCADE,
    CONSTRAINT uk_sortie_utilisateur UNIQUE (sortie_id, utilisateur_id)
);


-- =========================================================================
-- 5. EQUIPMENT SERVICE DATABASE (`equipment_db`)
-- =========================================================================
CREATE DATABASE IF NOT EXISTS equipment_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE equipment_db;

CREATE TABLE IF NOT EXISTS besoin_materiel (
    id VARCHAR(36) PRIMARY KEY,
    sortie_id VARCHAR(36) NOT NULL, -- Ref. Camping Service (UUID)
    nom VARCHAR(255) NOT NULL,
    description TEXT,
    quantite_requise INT NOT NULL,
    unite VARCHAR(50) NOT NULL,
    statut ENUM('OUVERT', 'COUVERT', 'ANNULE') NOT NULL DEFAULT 'OUVERT'
);

CREATE TABLE IF NOT EXISTS contribution_materiel (
    id VARCHAR(36) PRIMARY KEY,
    besoin_id VARCHAR(36) NOT NULL,
    utilisateur_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    quantite_proposee INT NOT NULL,
    commentaire TEXT,
    statut ENUM('PROPOSEE', 'ACCEPTEE', 'RETIREE') NOT NULL DEFAULT 'PROPOSEE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_contribution_besoin FOREIGN KEY (besoin_id) REFERENCES besoin_materiel(id) ON DELETE CASCADE
);


-- =========================================================================
-- 6. PAYMENT SERVICE DATABASE (`payment_db`)
-- =========================================================================
CREATE DATABASE IF NOT EXISTS payment_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE payment_db;

CREATE TABLE IF NOT EXISTS paiement (
    id VARCHAR(36) PRIMARY KEY,
    reservation_id VARCHAR(36) NOT NULL, -- Ref. Booking Service (UUID)
    utilisateur_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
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


-- =========================================================================
-- 7. COMMUNICATION SERVICE DATABASE (`communication_db`)
-- =========================================================================
CREATE DATABASE IF NOT EXISTS communication_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE communication_db;

CREATE TABLE IF NOT EXISTS conversation (
    id VARCHAR(36) PRIMARY KEY,
    sortie_id VARCHAR(36) NOT NULL, -- Ref. Camping Service (UUID)
    type ENUM('GROUPE_SORTIE') NOT NULL DEFAULT 'GROUPE_SORTIE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Join table to handle participants for each conversation (referenced by User UUID)
CREATE TABLE IF NOT EXISTS conversation_participant (
    conversation_id VARCHAR(36) NOT NULL,
    utilisateur_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (conversation_id, utilisateur_id),
    CONSTRAINT fk_conv_participant FOREIGN KEY (conversation_id) REFERENCES conversation(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS message (
    id VARCHAR(36) PRIMARY KEY,
    conversation_id VARCHAR(36) NOT NULL,
    expediteur_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    contenu TEXT NOT NULL,
    statut ENUM('ENVOYE', 'LIVRE', 'SUPPRIME') NOT NULL DEFAULT 'ENVOYE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_message_conversation FOREIGN KEY (conversation_id) REFERENCES conversation(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS notification (
    id VARCHAR(36) PRIMARY KEY,
    destinataire_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    type ENUM('RIDE_PUBLISHED', 'RESERVATION_CHANGED', 'OUTING_CHANGED', 'CONTRIBUTION_UPDATED', 'PAYMENT_RESULT') NOT NULL,
    titre VARCHAR(255) NOT NULL,
    contenu TEXT NOT NULL,
    lue BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- =========================================================================
-- Keycloak Database & Permissions
-- =========================================================================
CREATE DATABASE IF NOT EXISTS keycloak_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
GRANT ALL PRIVILEGES ON *.* TO 'campride'@'%';
FLUSH PRIVILEGES;
