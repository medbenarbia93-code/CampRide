import { defineConfig } from '@playwright/test';

// Contre la vraie application démarrée par deploy/demo/up.sh : aucun service simulé.
export default defineConfig({
  testDir: 'tests',
  workers: 1, // un seul parcours, dont chaque étape dépend de la précédente
  timeout: 60_000,
  expect: { timeout: 15_000 },
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    actionTimeout: 15_000,
    baseURL: process.env['E2E_URL'] ?? 'http://localhost:4200',
    // E2E_CHANNEL=chrome : Chrome installé ; sinon Chromium de Playwright (npx playwright install chromium)
    channel: process.env['E2E_CHANNEL'] || undefined,
    locale: 'fr-FR',
    timezoneId: 'Africa/Tunis',
    screenshot: 'only-on-failure', // pas de trace : elle contiendrait les mots de passe saisis
  },
});
