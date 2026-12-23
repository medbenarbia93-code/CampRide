import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { APP_CONFIG } from './config';
import * as m from './models';

/** Every REST call of the application, through the Gateway. */
@Injectable({ providedIn: 'root' })
export class Api {
  private readonly http = inject(HttpClient);
  readonly base = inject(APP_CONFIG).gatewayUrl;

  private get<T>(chemin: string, filtres: Record<string, unknown> = {}): Promise<T> {
    let params = new HttpParams();
    for (const [cle, valeur] of Object.entries(filtres)) {
      if (valeur !== undefined && valeur !== null && valeur !== '') {
        params = params.set(cle, String(valeur));
      }
    }
    return firstValueFrom(this.http.get<T>(this.base + chemin, { params }));
  }
  private post<T>(chemin: string, corps: unknown, headers?: Record<string, string>): Promise<T> {
    return firstValueFrom(this.http.post<T>(this.base + chemin, corps, { headers }));
  }
  private patch<T>(chemin: string, corps: unknown): Promise<T> {
    return firstValueFrom(this.http.patch<T>(this.base + chemin, corps));
  }
  private supprimer(chemin: string): Promise<void> {
    return firstValueFrom(this.http.delete<void>(this.base + chemin));
  }

  // User Service
  profil = (id: string) => this.get<m.Profil>(`/api/utilisateurs/${id}`);
  inscrire = (telephone: string) => this.post<m.Profil>('/api/utilisateurs', { telephone });
  modifierProfil = (id: string, telephone: string) => this.patch<m.Profil>(`/api/utilisateurs/${id}`, { telephone });

  // Camping Service
  lieux = () => this.get<m.Lieu[]>('/api/lieux');
  ajouterLieu = (lieu: Omit<m.Lieu, 'id'>) => this.post<m.Lieu>('/api/lieux', lieu);
  sorties = (lieu?: string, dateDebut?: string) => this.get<m.Sortie[]>('/api/sorties', { lieu, dateDebut });
  sortie = (id: string) => this.get<m.Sortie>(`/api/sorties/${id}`);
  creerSortie = (s: m.SortieSaisie) => this.post<m.Sortie>('/api/sorties', s);
  modifierSortie = (id: string, s: m.SortieSaisie) => this.patch<m.Sortie>(`/api/sorties/${id}`, s);
  annulerSortie = (id: string) => this.supprimer(`/api/sorties/${id}`);
  participants = (id: string) => this.get<m.Participation[]>(`/api/sorties/${id}/participations`);
  rejoindre = (id: string) => this.post<m.Participation>(`/api/sorties/${id}/participations`, {});
  quitter = (id: string, userId: string) => this.supprimer(`/api/sorties/${id}/participations/${userId}`);

  // Equipment Service
  besoins = (sortieId: string) => this.get<m.Besoin[]>(`/api/sorties/${sortieId}/besoins-materiel`);
  ajouterBesoin = (sortieId: string, besoin: { nom: string; quantiteRequise: number; unite: string }) =>
    this.post<m.Besoin>(`/api/sorties/${sortieId}/besoins-materiel`, besoin);
  supprimerBesoin = (id: string) => this.supprimer(`/api/besoins-materiel/${id}`);
  contribuer = (besoinId: string, quantiteProposee: number) =>
    this.post<m.Contribution>(`/api/besoins-materiel/${besoinId}/contributions`, { quantiteProposee });
  retirerContribution = (id: string) => this.supprimer(`/api/contributions/${id}`);

  // Communication Service
  conversations = () => this.get<m.Conversation[]>('/api/conversations');
  creerConversation = (sortieId: string, titre: string) =>
    this.post<m.Conversation>('/api/conversations', { sortieId, titre });
  messages = (id: string) => this.get<m.Page<m.Message>>(`/api/conversations/${id}/messages`, { size: 50 });
  envoyer = (id: string, contenu: string) =>
    this.post<m.Message>(`/api/conversations/${id}/messages`, { contenu });
  notifications = (nonLues: boolean, size = 50) =>
    this.get<m.Page<m.Notification>>('/api/notifications', { nonLues, size });
  marquerLue = (id: string) => this.patch<m.Notification>(`/api/notifications/${id}`, { lue: true });

  // Carpooling Service
  trajets = (filtres: { depart?: string; destination?: string; date?: string; sortieId?: string }) =>
    this.get<m.Trajet[]>('/api/trajets', filtres);
  trajet = (id: string) => this.get<m.Trajet>(`/api/trajets/${id}`);
  publierTrajet = (t: m.TrajetSaisie) => this.post<m.Trajet>('/api/trajets', t);
  annulerTrajet = (id: string) => this.supprimer(`/api/trajets/${id}`);
  vehicules = (userId: string) => this.get<m.Vehicule[]>(`/api/utilisateurs/${userId}/vehicules`);
  ajouterVehicule = (v: Omit<m.Vehicule, 'id'>) => this.post<m.Vehicule>('/api/vehicules', v);

  // Booking and Payment Services (contracts/CONTRACTS.md)
  reserver = (trajetId: string, nombrePlaces: number, cle: string) =>
    this.post<m.Reservation>('/api/reservations', { trajetId, nombrePlaces }, { 'Idempotency-Key': cle });
  reservations = (userId: string) => this.get<m.Reservation[]>(`/api/utilisateurs/${userId}/reservations`);
  annulerReservation = (id: string) => this.supprimer(`/api/reservations/${id}`);
  paiement = (reservationId: string) => this.get<m.Paiement>(`/api/reservations/${reservationId}/paiement`);
}
