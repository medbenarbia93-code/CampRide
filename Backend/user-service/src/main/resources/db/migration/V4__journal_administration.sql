-- V4: the journal of successful administrative changes, each written in the transaction of the change it records.
-- Identifiers and codes only: there is no column a name, email, telephone, token or request body could go in.
-- No foreign key on purpose: deleting a user or a role must never delete, or be blocked by, the history.
-- date_action is set by the database, in UTC whatever the time zone of the server or of the service.

CREATE TABLE journal_administration (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    date_action DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    acteur_id VARCHAR(36) NOT NULL,   -- utilisateur.id of the administrator, or 'SYSTEM' for the bootstrap
    cible_id VARCHAR(36) NOT NULL,    -- utilisateur.id of the changed profile
    action ENUM('INITIALISATION_ADMINISTRATEUR', 'ATTRIBUTION_ROLE', 'RETRAIT_ROLE', 'SUSPENSION',
                'REACTIVATION') NOT NULL,
    role_code ENUM('MEMBRE', 'CONDUCTEUR', 'ORGANISATEUR', 'ADMINISTRATEUR') NULL,
    ancien_statut ENUM('ACTIF', 'SUSPENDU') NULL,
    nouveau_statut ENUM('ACTIF', 'SUSPENDU') NULL,
    CONSTRAINT ck_journal_administration_detail CHECK (
        (action IN ('SUSPENSION', 'REACTIVATION')
            AND role_code IS NULL AND ancien_statut IS NOT NULL AND nouveau_statut IS NOT NULL)
        OR (action NOT IN ('SUSPENSION', 'REACTIVATION')
            AND role_code IS NOT NULL AND ancien_statut IS NULL AND nouveau_statut IS NULL)),
    CONSTRAINT ck_journal_administration_acteur CHECK (
        (action = 'INITIALISATION_ADMINISTRATEUR') = (acteur_id = 'SYSTEM')),
    KEY idx_journal_administration_cible (cible_id, date_action),
    KEY idx_journal_administration_date (date_action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
