-- V1: the four original carpooling tables, exactly as defined for carpooling_db in the shared infra/mysql/init.sql.
-- No database, user or grant is created here: the target schema is the one in the connection URL.

CREATE TABLE vehicule (
    id VARCHAR(36) PRIMARY KEY,
    proprietaire_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    marque VARCHAR(100) NOT NULL,
    modele VARCHAR(100) NOT NULL,
    plaque VARCHAR(50) NOT NULL,
    places INT NOT NULL
);

CREATE TABLE trajet (
    id VARCHAR(36) PRIMARY KEY,
    conducteur_id VARCHAR(36) NOT NULL, -- Ref. User Service (UUID)
    sortie_id VARCHAR(36),              -- Ref. Camping Service (UUID, optional)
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

CREATE TABLE etape (
    id VARCHAR(36) PRIMARY KEY,
    trajet_id VARCHAR(36) NOT NULL,
    ordre INT NOT NULL,
    ville VARCHAR(255) NOT NULL,
    heure_passage DATETIME NOT NULL,
    CONSTRAINT fk_etape_trajet FOREIGN KEY (trajet_id) REFERENCES trajet(id) ON DELETE CASCADE
);

CREATE TABLE blocage_places (
    id VARCHAR(36) PRIMARY KEY,
    trajet_id VARCHAR(36) NOT NULL,
    reservation_id VARCHAR(36) NOT NULL, -- Ref. Booking Service (UUID)
    nombre_places INT NOT NULL,
    expire_at DATETIME NOT NULL,
    statut ENUM('ACTIF', 'CONFIRME', 'LIBERE', 'EXPIRE') NOT NULL DEFAULT 'ACTIF',
    CONSTRAINT fk_blocage_trajet FOREIGN KEY (trajet_id) REFERENCES trajet(id) ON DELETE CASCADE
);
