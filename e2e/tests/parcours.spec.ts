import { randomBytes } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { Visiteur, jour, lienDeVerification } from './support';

// Le parcours complet de CampRide dans un vrai navigateur, contre les vrais services.
const marque = randomBytes(4).toString('hex').toUpperCase();
const membre = {
  compte: `camille-${marque.toLowerCase()}`,
  courriel: `camille-${marque.toLowerCase()}@campride.test`,
  motDePasse: randomBytes(12).toString('base64url'), // compte jetable de cette exécution
};
const sortie = `Bivouac ${marque}`;
const depart = `Tunis ${marque}`;
let urlSortie = '';
let urlTrajet = '';
let nouveau: Visiteur;
let organisateur: Visiteur;
let conducteur: Visiteur;
let autre: Visiteur;

test.describe.configure({ mode: 'serial' });

test.beforeAll(async ({ browser }) => {
  nouveau = await Visiteur.ouvrir(browser, 'nouveau membre');
  organisateur = await Visiteur.ouvrir(browser, 'organisateur');
  conducteur = await Visiteur.ouvrir(browser, 'conducteur');
  autre = await Visiteur.ouvrir(browser, 'autre membre');
});

test('1. créer un compte, l’adresse devant être vérifiée', async () => {
  const { page } = nouveau;
  await page.goto('/');
  await page.getByRole('button', { name: 'Créer un compte' }).click();
  await page.locator('#username').fill(membre.compte);
  await page.locator('#password').fill(membre.motDePasse);
  await page.locator('#password-confirm').fill(membre.motDePasse);
  await page.locator('#email').fill(membre.courriel);
  await page.locator('#firstName').fill('Camille');
  await page.locator('#lastName').fill('Essai');
  await page.locator('input[type=submit], button[type=submit]').click();
  await expect(page.getByText(/vérifi/i).first()).toBeVisible(); // en français
  await page.goto('/reservations'); // toujours pas connecté tant que l'adresse n'est pas vérifiée
  await expect(page.getByRole('button', { name: 'Se déconnecter' })).toHaveCount(0);
});

test('2. vérifier l’adresse ouvre la session', async () => {
  const { page } = nouveau;
  await page.goto(await lienDeVerification(membre.courriel));
  await page.goto('/'); // la vérification ouvre la session
  await expect(page.getByRole('button', { name: 'Se déconnecter' })).toBeVisible();
});

test('3. compléter le profil et obtenir le rôle MEMBRE', async () => {
  const { page } = nouveau;
  await page.getByRole('link', { name: 'Compléter mon profil' }).click();
  await page.getByLabel('Téléphone').fill('+216 20 000 000');
  await page.getByRole('button', { name: 'M’inscrire' }).click();
  await expect(page.getByText(membre.courriel)).toBeVisible();
  await expect(page.locator('dd', { hasText: 'MEMBRE' })).toBeVisible();
  await expect(page.getByText('Votre inscription n’est pas terminée')).toHaveCount(0);
});

test('4. un membre voit son espace, pas celui des organisateurs', async () => {
  const { page } = nouveau;
  await page.goto('/reservations');
  await expect(page.getByText('Aucune réservation.')).toBeVisible();
  await page.goto('/sorties/nouvelle');
  await expect(page).toHaveURL(/\/sorties$/);
  await expect(page.getByRole('link', { name: 'Organiser une sortie' })).toHaveCount(0);
  await page.goto('/trajets');
  await expect(page.getByText('Publier un trajet')).toHaveCount(0);
});

test('5-7. l’organisateur crée un lieu puis une sortie', async () => {
  const { page } = organisateur;
  await organisateur.connecter('organisateur');
  await page.getByRole('link', { name: 'Organiser une sortie' }).click();
  await page.getByText('Ajouter un lieu').click();
  await page.getByLabel('Nom').fill(`Forêt ${marque}`);
  await page.getByLabel('Région').fill('Jendouba');
  await page.getByRole('button', { name: 'Ajouter le lieu' }).click();
  await expect(page.locator('option', { hasText: `Forêt ${marque}` })).toHaveCount(1);
  await page.getByLabel('Titre').fill(sortie);
  await page.getByLabel('Lieu').selectOption({ label: `Forêt ${marque} (Jendouba)` });
  await page.getByLabel('Début').fill(jour(10));
  await page.getByLabel('Fin').fill(jour(12));
  await page.getByLabel('Capacité').fill('6');
  await page.getByRole('button', { name: 'Enregistrer' }).click();
  await expect(page.getByRole('heading', { name: sortie })).toBeVisible();
  urlSortie = new URL(page.url()).pathname;
});

test('8. le nouveau membre rejoint la sortie', async () => {
  const { page } = nouveau;
  await page.goto('/sorties');
  await page.getByRole('link', { name: sortie }).click();
  await page.getByRole('button', { name: 'Rejoindre' }).click();
  await expect(page.getByRole('button', { name: 'Quitter la sortie' })).toBeVisible();
  await expect(page.getByText('4 place(s) restante(s) sur 6')).toBeVisible();
});

test('9-11. le conducteur ajoute un véhicule et publie un trajet lié à la sortie', async () => {
  const { page } = conducteur;
  await conducteur.connecter('conducteur');
  await page.goto('/trajets');
  await page.getByText('Ajouter un véhicule').click();
  await page.getByLabel('Marque').fill('Peugeot');
  await page.getByLabel('Modèle').fill('Partner');
  await page.getByLabel('Plaque').fill(marque);
  await page.getByRole('button', { name: 'Ajouter', exact: true }).click();
  await page.getByText('Publier un trajet').click();
  await expect(page.locator('option', { hasText: `(${marque})` })).toHaveCount(1);
  const publication = page.locator('details', { hasText: 'Publier un trajet' });
  await publication.getByLabel('Véhicule').selectOption({ label: `Peugeot Partner (${marque})` });
  await publication.getByLabel('Sortie associée').selectOption({ label: sortie });
  await publication.getByLabel('Départ').fill(depart);
  await publication.getByLabel('Destination').fill('Aïn Draham');
  await publication.getByLabel('Date et heure').fill(`${jour(10)}T08:30`);
  await publication.getByLabel('Prix par place (TND)').fill('12.5');
  await publication.getByLabel('Places', { exact: true }).fill('3');
  await publication.getByRole('button', { name: 'Publier' }).click();
  await expect(page.getByRole('heading', { name: `${depart} → Aïn Draham` })).toBeVisible();
  await expect(page.getByText(/08:30/)).toBeVisible();
  urlTrajet = new URL(page.url()).pathname;
});

test('12-15. trouver le trajet, réserver, payer et voir la confirmation', async () => {
  const { page } = nouveau;
  await page.goto(urlSortie);
  await page.getByRole('link', { name: 'Voir les covoiturages de cette sortie' }).click();
  await page.getByLabel('Départ').fill(depart);
  await page.getByRole('button', { name: 'Rechercher' }).click();
  await page.getByRole('link', { name: `${depart} → Aïn Draham` }).click();
  await expect(page.getByText('3 sur 3 disponible(s)')).toBeVisible();
  await page.getByLabel('Places').fill('2');
  await page.getByRole('button', { name: 'Réserver' }).click();
  await page.getByRole('button', { name: /Confirmer : 25,00 TND/ }).click();
  await expect(page).toHaveURL(/\/reservations$/);
  await expect(page.getByText('Confirmée')).toBeVisible();
  await page.getByRole('button', { name: 'Voir le paiement' }).click();
  await expect(page.getByText(/Paiement .*25,00 TND/)).toBeVisible();
});

test('16. la notification de paiement arrive en direct', async () => {
  const { page } = nouveau;
  await expect(page.locator('nav .pastille')).toBeVisible(); // flux d'événements, sans recharger la page
  await page.getByRole('link', { name: /Notifications/ }).click();
  await expect(page.getByRole('heading', { name: 'Paiement accepté' })).toBeVisible();
});

test('17-19. besoins en matériel, contribution et quantité restante', async () => {
  await organisateur.page.goto(urlSortie);
  await organisateur.page.getByLabel('Objet').fill('Jeu de cartes');
  await organisateur.page.getByLabel('Quantité', { exact: true }).fill('3');
  await organisateur.page.getByRole('button', { name: 'Ajouter', exact: true }).click();
  await expect(organisateur.page.getByText(/il manque 3 sur 3/)).toBeVisible();

  await nouveau.page.goto(urlSortie);
  const besoin = nouveau.page.getByRole('listitem').filter({ hasText: 'Jeu de cartes' });
  await besoin.getByLabel('Quantité apportée').fill('2');
  await besoin.getByRole('button', { name: 'J’apporte' }).click();
  await expect(nouveau.page.getByText(/il manque 1 sur 3/)).toBeVisible();
  await expect(nouveau.page.getByText('Vous apportez 2')).toBeVisible();
});

test('20-21. conversation de groupe entre deux comptes, fermée aux autres', async () => {
  await nouveau.page.goto('/discussions');
  await nouveau.page.getByRole('button', { name: sortie }).click();
  await nouveau.page.getByLabel('Message').fill(`Bonjour de Camille ${marque}`);
  await nouveau.page.getByRole('button', { name: 'Envoyer' }).click();
  await organisateur.page.getByRole('button', { name: 'Discussion du groupe' }).click();
  await organisateur.page.getByRole('button', { name: sortie }).click();
  await expect(organisateur.page.getByText(`Bonjour de Camille ${marque}`)).toBeVisible();
  await organisateur.page.getByLabel('Message').fill(`Bienvenue ${marque}`);
  await organisateur.page.getByRole('button', { name: 'Envoyer' }).click();
  await expect(nouveau.page.getByText(`Bienvenue ${marque}`)).toBeVisible();

  await autre.connecter('membre');
  await autre.page.goto('/discussions');
  await expect(autre.page.getByRole('heading', { name: 'Discussions' })).toBeVisible();
  await expect(autre.page.getByRole('button', { name: sortie })).toHaveCount(0);
  await autre.page.goto(urlSortie);
  await expect(autre.page.getByRole('button', { name: 'Rejoindre' })).toBeVisible();
});

test('22-25. annuler rend les places, rembourse une fois et prévient le membre', async () => {
  const { page } = nouveau;
  await page.goto('/reservations');
  // l'heure affichée est l'heure tunisienne, pas celle des serveurs
  const heures = [0, 1, 2].map((minutes) => new Date(Date.now() - minutes * 60_000)
    .toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit', timeZone: 'Africa/Tunis' }));
  await expect(page.getByText(new RegExp(`(${heures.join('|')}) · Confirmée`))).toBeVisible();
  await page.getByRole('button', { name: 'Annuler' }).click();
  await page.getByRole('button', { name: 'Confirmer l’annulation' }).click();
  await expect(page.getByText('Annulée')).toBeVisible();
  await expect(async () => {
    await page.getByRole('button', { name: 'Voir le paiement' }).click();
    await expect(page.getByText('Remboursé : 25,00 TND', { exact: true })).toHaveCount(1, { timeout: 2_000 });
  }).toPass();
  await expect(async () => {
    await page.goto(urlTrajet);
    await expect(page.getByText('3 sur 3 disponible(s)')).toBeVisible({ timeout: 2_000 });
  }).toPass();
  await expect(async () => {
    await page.goto('/notifications');
    await expect(page.getByRole('heading', { name: 'Remboursement effectué' })).toHaveCount(1, { timeout: 2_000 });
  }).toPass();
});

test('26. se déconnecter referme les pages protégées', async () => {
  const { page } = nouveau;
  await page.getByRole('button', { name: 'Se déconnecter' }).click();
  await expect(page.getByRole('button', { name: 'Se connecter' })).toBeVisible();
  await page.goto('/reservations');
  await expect(page.locator('#kc-login')).toBeVisible();
  // un lien profond protégé ramène à la bonne page après la connexion
  await nouveau.saisirIdentifiants(membre.compte, membre.motDePasse);
  await expect(page).toHaveURL(/\/reservations/);
  await expect(page.getByRole('heading', { name: 'Mes réservations' })).toBeVisible();
});

test('27. les pages publiques et les liens profonds marchent sans compte, y compris sur téléphone', async ({ browser }) => {
  const telephone = await Visiteur.ouvrir(browser, 'visiteur mobile', { viewport: { width: 375, height: 812 }, isMobile: true });
  for (const [chemin, texte] of [['/sorties', sortie], [urlSortie, sortie], ['/trajets', depart], [urlTrajet, depart]]) {
    await telephone.page.goto(chemin);
    await expect(telephone.page.getByText(texte).first()).toBeVisible();
    const largeur = await telephone.page.evaluate(() => document.documentElement.scrollWidth);
    expect(largeur, `débordement horizontal sur ${chemin}`).toBeLessThanOrEqual(375);
  }
  telephone.sansProbleme();
});

test('28. aucune erreur inattendue pendant tout le parcours', () => {
  for (const v of [nouveau, organisateur, conducteur, autre]) {
    v.sansProbleme();
  }
});
