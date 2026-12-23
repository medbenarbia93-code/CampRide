import { HttpErrorResponse } from '@angular/common/http';
import { signal } from '@angular/core';

const PAR_STATUT: Record<number, string> = {
  0: 'Le serveur est injoignable.',
  400: 'La demande est invalide.',
  401: 'Veuillez vous reconnecter.',
  403: 'Vous n’avez pas accès à cette action.',
  404: 'Élément introuvable.',
  409: 'Cette action est en conflit avec l’état actuel.',
  503: 'Service momentanément indisponible, réessayez.',
};

/** Some services put the English HTTP reason phrase as message: the French text is shown instead. */
const PHRASES_HTTP = /^(Bad Request|Unauthorized|Forbidden|Not Found|Conflict|Internal Server Error|Service Unavailable)$/;

/** Reads both error formats of the platform: {code, message} and {timestamp, status, error, message, ...}. */
export function messageErreur(erreur: unknown): string {
  if (!(erreur instanceof HttpErrorResponse)) {
    return 'Une erreur inattendue est survenue.';
  }
  const corps = erreur.error as { message?: unknown; details?: unknown } | null;
  if (erreur.status !== 0 && typeof corps?.message === 'string' && corps.message && !PHRASES_HTTP.test(corps.message)) {
    const details = Array.isArray(corps.details) && corps.details.length ? ` (${corps.details.join(', ')})` : '';
    return corps.message + details;
  }
  return PAR_STATUT[erreur.status] ?? `Erreur ${erreur.status}`;
}

/** Busy flag and error message of the actions of one view. */
export class Tache {
  readonly enCours = signal(false);
  readonly erreur = signal('');

  async executer(action: () => Promise<unknown>): Promise<boolean> {
    this.enCours.set(true);
    this.erreur.set('');
    try {
      await action();
      return true;
    } catch (e) {
      this.erreur.set(messageErreur(e));
      return false;
    } finally {
      this.enCours.set(false);
    }
  }
}

/** Other members are shown under a pseudonym: profiles are private. */
export function pseudonyme(userId: string, moi: string): string {
  return userId === moi ? 'Vous' : `Campeur #${userId.slice(0, 4)}`;
}
