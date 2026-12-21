-- V3: the one-time marker of the first administrator's initialization. Exactly one row, id 1, for the life of the
-- database: initialise_le is NULL until the initialization is consumed, and is never reset by the application.
-- No foreign key on purpose: deleting users or roles must never bring the marker back to "pending".

CREATE TABLE initialisation_admin (
    id INT NOT NULL PRIMARY KEY,
    initialise_le DATETIME NULL,
    CONSTRAINT ck_initialisation_admin_ligne_unique CHECK (id = 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO initialisation_admin (id, initialise_le) VALUES (1, NULL);
