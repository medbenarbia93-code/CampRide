-- V1: the three original user tables, exactly as defined for user_db in the shared infra/mysql/init.sql.
-- No database, user or grant is created here: the target schema is the one in the connection URL.
-- Engine and collation are spelled out so that a schema created here equals one created by init.sql, whatever the
-- default collation of the target database is.

CREATE TABLE utilisateur (
    id VARCHAR(36) PRIMARY KEY,
    keycloak_subject VARCHAR(255) NOT NULL UNIQUE,
    prenom VARCHAR(100) NOT NULL,
    nom VARCHAR(100) NOT NULL,
    email VARCHAR(255) NOT NULL UNIQUE,
    telephone VARCHAR(50),
    statut ENUM('ACTIF', 'SUSPENDU') NOT NULL DEFAULT 'ACTIF',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE role (
    id VARCHAR(36) PRIMARY KEY,
    code ENUM('MEMBRE', 'CONDUCTEUR', 'ORGANISATEUR', 'ADMINISTRATEUR') NOT NULL UNIQUE,
    libelle VARCHAR(100) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE attribution_role (
    utilisateur_id VARCHAR(36) NOT NULL,
    role_id VARCHAR(36) NOT NULL,
    date_attribution DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (utilisateur_id, role_id),
    CONSTRAINT fk_attr_role_user FOREIGN KEY (utilisateur_id) REFERENCES utilisateur(id) ON DELETE CASCADE,
    CONSTRAINT fk_attr_role_role FOREIGN KEY (role_id) REFERENCES role(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
