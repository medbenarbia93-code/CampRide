import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { Browser, Page, expect } from '@playwright/test';

const MAIL = process.env['E2E_MAIL_URL'] ?? 'http://localhost:18025';
const IDENTIFIANTS = process.env['E2E_CREDENTIALS'] ?? join(__dirname, '../../deploy/demo/gen/credentials.env');

/** Mot de passe généré localement des comptes de développement ; jamais affiché. */
function motDePasseDeDemo(): string {
  const ligne = readFileSync(IDENTIFIANTS, 'utf8').split('\n').find((l) => l.startsWith('DEV_USER_PASSWORD='));
  if (!ligne) {
    throw new Error('DEV_USER_PASSWORD absent : lancer deploy/demo/up.sh');
  }
  return ligne.slice(ligne.indexOf('=') + 1).trim();
}

/** Réponses en erreur prévues par l'interface, qui les traite sans les afficher. */
const ATTENDUES = [
  /^404 GET \/api\/utilisateurs\/[^/]+$/, // compte tout neuf : profil à compléter
  /^403 GET \/api\/sorties\/[^/]+\/participations$/, // la liste est réservée aux participants
  /^403 GET \/api\/sorties\/[^/]+\/besoins-materiel$/,
];

/** Une page dans sa propre session, qui note tout ce qui se passe mal pendant le parcours. */
export class Visiteur {
  readonly problemes: string[] = [];
  private constructor(readonly page: Page, readonly nom: string) {}

  static async ouvrir(browser: Browser, nom: string, options = {}): Promise<Visiteur> {
    const page = await (await browser.newContext(options)).newPage();
    const v = new Visiteur(page, nom);
    page.on('pageerror', (e) => v.problemes.push(`exception : ${e.message}`));
    page.on('response', (r) => {
      const ligne = `${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}`;
      if (r.status() >= 400 && !ATTENDUES.some((a) => a.test(ligne))) {
        v.problemes.push(ligne);
      }
    });
    page.on('console', (m) => {
      // les réponses HTTP en erreur sont déjà notées ci-dessus
      if (m.type() === 'error' && !m.text().startsWith('Failed to load resource')) {
        v.problemes.push(`console : ${m.text()}`);
      }
    });
    return v;
  }

  async saisirIdentifiants(compte: string, motDePasse = motDePasseDeDemo()): Promise<void> {
    await this.page.locator('#username').fill(compte);
    await this.page.locator('#password').fill(motDePasse);
    await this.page.locator('#kc-login').click();
  }

  async connecter(compte: string, motDePasse?: string): Promise<void> {
    await this.page.goto('/');
    await this.page.getByRole('button', { name: 'Se connecter' }).click();
    await this.saisirIdentifiants(compte, motDePasse);
    await expect(this.page.getByRole('button', { name: 'Se déconnecter' })).toBeVisible();
  }

  sansProbleme(): void {
    expect(this.problemes, `erreurs inattendues chez ${this.nom}`).toEqual([]);
  }
}

/** Lien de vérification reçu dans la messagerie de test. */
export async function lienDeVerification(adresse: string): Promise<string> {
  let lien = '';
  await expect
    .poll(async () => {
      const { messages } = await (await fetch(`${MAIL}/api/v1/search?query=${encodeURIComponent(`to:${adresse}`)}`)).json();
      if (messages.length) {
        const { Text } = await (await fetch(`${MAIL}/api/v1/message/${messages[0].ID}`)).json();
        lien = /https?:\/\/\S+action-token\S+/.exec(Text)?.[0] ?? '';
      }
      return lien;
    }, { message: 'courriel de vérification' })
    .not.toBe('');
  return lien;
}

/** Date locale dans n jours, au format des champs HTML. */
export function jour(n: number): string {
  const d = new Date(Date.now() + n * 86_400_000);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}
