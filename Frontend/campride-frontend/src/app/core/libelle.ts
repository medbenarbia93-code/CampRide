import { Pipe, PipeTransform } from '@angular/core';

const LIBELLES: Record<string, string> = {
  PLANIFIEE: 'Planifiée',
  EN_COURS: 'En cours',
  TERMINEE: 'Terminée',
  ANNULEE: 'Annulée',
  PUBLIE: 'Publié',
  COMPLET: 'Complet',
  TERMINE: 'Terminé',
  ANNULE: 'Annulé',
  EN_ATTENTE: 'en attente',
  REUSSI: 'accepté',
  ECHOUE: 'refusé',
  PARTIELLEMENT_REMBOURSE: 'partiellement remboursé',
  REMBOURSE: 'remboursé',
  ACTIF: 'Actif',
  SUSPENDU: 'Suspendu',
  MEMBRE: 'Membre',
  CONDUCTEUR: 'Conducteur',
  ORGANISATEUR: 'Organisateur',
  ADMINISTRATEUR: 'Administrateur',
};

/** French text for a status or role code sent by the services; an unknown code is shown as it is. */
@Pipe({ name: 'libelle' })
export class LibellePipe implements PipeTransform {
  transform(code: string): string {
    return LIBELLES[code] ?? code;
  }
}
