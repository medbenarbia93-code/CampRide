import { HttpErrorResponse } from '@angular/common/http';

/** One key per reservation intent, kept across retries (and page reloads) until the server has decided. */
export function cleDeReservation(trajetId: string, places: number): string {
  const nom = `reservation:${trajetId}:${places}`;
  let cle = sessionStorage.getItem(nom);
  if (!cle) {
    cle = crypto.randomUUID();
    sessionStorage.setItem(nom, cle);
  }
  return cle;
}

export function oublierCle(trajetId: string, places: number): void {
  sessionStorage.removeItem(`reservation:${trajetId}:${places}`);
}

/** A refusal is final. A network failure or a 5xx leaves the outcome unknown: the same key must be sent again. */
export function refusDefinitif(erreur: unknown): boolean {
  return erreur instanceof HttpErrorResponse && erreur.status >= 400 && erreur.status < 500 && erreur.status !== 401;
}
