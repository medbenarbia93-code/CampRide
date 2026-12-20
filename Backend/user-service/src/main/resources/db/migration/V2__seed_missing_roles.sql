-- V2: inserts the role codes that are missing. Existing rows keep their id and label; nothing is updated.
-- The ids are also listed in LegacySchemaBaseline.SEEDED_ROLE_IDS.

INSERT INTO role (id, code, libelle)
SELECT 'a1000000-0000-4000-8000-000000000001', 'MEMBRE', 'Membre' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role WHERE code = 'MEMBRE');

INSERT INTO role (id, code, libelle)
SELECT 'a1000000-0000-4000-8000-000000000002', 'CONDUCTEUR', 'Conducteur' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role WHERE code = 'CONDUCTEUR');

INSERT INTO role (id, code, libelle)
SELECT 'a1000000-0000-4000-8000-000000000003', 'ORGANISATEUR', 'Organisateur' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role WHERE code = 'ORGANISATEUR');

INSERT INTO role (id, code, libelle)
SELECT 'a1000000-0000-4000-8000-000000000004', 'ADMINISTRATEUR', 'Administrateur' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role WHERE code = 'ADMINISTRATEUR');
