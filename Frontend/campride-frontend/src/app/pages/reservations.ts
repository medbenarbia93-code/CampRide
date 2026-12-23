import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { AuthService } from '../core/auth';
import { LibellePipe } from '../core/libelle';
import { Paiement, Reservation } from '../core/models';
import { Tache } from '../core/tache';

@Component({
  imports: [DatePipe, DecimalPipe, LibellePipe, RouterLink],
  template: `
    <h1>Mes réservations</h1>
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    <ul class="cartes">
      <!-- createdAt : UTC sans suffixe -->
      @for (r of reservations(); track r.id) {
        <li class="carte">
          <h2><a [routerLink]="['/trajets', r.trajetId]">{{ r.nombrePlaces }} place(s) · {{ r.montantTotal | number: '1.2-2' }} TND</a></h2>
          <p>{{ r.createdAt + 'Z' | date: 'd MMM y, HH:mm' }} · {{ libelle[r.statut] }}</p>
          @if (paiements()[r.id]; as p) {
            <p class="discret">Paiement {{ p.statut | libelle }} : {{ p.montant | number: '1.2-2' }} {{ p.devise }}</p>
            @for (remboursement of p.remboursements ?? []; track $index) {
              <p class="discret">Remboursé : {{ remboursement.montant | number: '1.2-2' }} {{ p.devise }}</p>
            }
          }
          <button type="button" class="lien" (click)="voirPaiement(r)">Voir le paiement</button>
          @if (r.statut === 'CONFIRMEE' || r.statut === 'EN_ATTENTE_PAIEMENT') {
            <button type="button" class="danger" (click)="annuler(r)" [disabled]="tache.enCours()">
              {{ aAnnuler() === r.id ? 'Confirmer l’annulation' : 'Annuler' }}
            </button>
          }
        </li>
      } @empty {
        @if (!tache.erreur()) { <li>Aucune réservation.</li> }
      }
    </ul>
  `,
})
export class ReservationsPage implements OnInit, OnDestroy {
  private readonly api = inject(Api);
  private readonly auth = inject(AuthService);
  readonly tache = new Tache();
  readonly reservations = signal<Reservation[]>([]);
  readonly paiements = signal<Record<string, Paiement>>({});
  readonly aAnnuler = signal('');
  readonly libelle: Record<Reservation['statut'], string> = {
    EN_ATTENTE_PAIEMENT: 'Paiement en cours…',
    CONFIRMEE: 'Confirmée',
    ANNULEE: 'Annulée',
    EXPIREE: 'Expirée',
  };
  private minuteur?: ReturnType<typeof setInterval>;

  ngOnInit(): void {
    void this.tache.executer(() => this.charger());
    // a pending payment is decided asynchronously
    this.minuteur = setInterval(() => {
      if (this.reservations().some((r) => r.statut === 'EN_ATTENTE_PAIEMENT')) {
        void this.charger().catch(() => undefined);
      }
    }, 3000);
  }

  ngOnDestroy(): void {
    clearInterval(this.minuteur);
  }

  voirPaiement(r: Reservation): void {
    void this.tache.executer(async () => {
      const paiement = await this.api.paiement(r.id);
      this.paiements.update((tous) => ({ ...tous, [r.id]: paiement }));
    });
  }

  annuler(r: Reservation): void {
    if (this.aAnnuler() !== r.id) {
      this.aAnnuler.set(r.id);
      return;
    }
    void this.tache.executer(async () => {
      await this.api.annulerReservation(r.id);
      this.aAnnuler.set('');
      await this.charger();
    });
  }

  private async charger(): Promise<void> {
    this.reservations.set(await this.api.reservations(this.auth.userId()));
  }
}
