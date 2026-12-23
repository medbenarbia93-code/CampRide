import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { Api } from '../core/api';
import { AuthService } from '../core/auth';
import { cleDeReservation, oublierCle, refusDefinitif } from '../core/idempotence';
import { LibellePipe } from '../core/libelle';
import { Trajet } from '../core/models';
import { Tache } from '../core/tache';

@Component({
  imports: [DatePipe, DecimalPipe, FormsModule, LibellePipe],
  template: `
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    @if (trajet(); as t) {
      <header class="titre">
        <h1>{{ t.depart }} → {{ t.destination }}</h1>
        <span class="etiquette">{{ t.statut | libelle }}</span>
      </header>
      <p>{{ t.dateDepart | date: 'd MMMM y, HH:mm' }} · {{ t.vehiculeMarque }} {{ t.vehiculeModele }}</p>
      <p>{{ t.prixParPlace | number: '1.2-2' }} TND par place · {{ t.placesDisponibles }} sur {{ t.placesTotales }} disponible(s)</p>
      @if (t.etapes.length) {
        <ol>@for (e of t.etapes; track e.ordre) { <li>{{ e.ville }} à {{ e.heurePassage | date: 'HH:mm' }}</li> }</ol>
      }
      @if (!auth.authenticated()) {
        <button type="button" (click)="auth.login()">Se connecter pour réserver</button>
      } @else if (conducteur()) {
        @if (t.statut === 'PUBLIE' || t.statut === 'COMPLET') {
          <button type="button" class="danger" (click)="annuler()" [disabled]="tache.enCours()">
            {{ confirmation() ? 'Confirmer l’annulation' : 'Annuler le trajet' }}
          </button>
        }
      } @else if (t.statut === 'PUBLIE') {
        <form class="ligne" (ngSubmit)="reserver(t)">
          <label>Places <input name="places" type="number" min="1" [max]="t.placesDisponibles" required
                               [(ngModel)]="places" (ngModelChange)="confirmation.set(false)" /></label>
          <button type="submit" [disabled]="tache.enCours()">
            {{ confirmation() ? 'Confirmer : ' + (places * t.prixParPlace | number: '1.2-2') + ' TND' : 'Réserver' }}
          </button>
        </form>
        <p class="discret">Paiement simulé : aucune carte bancaire n’est demandée.</p>
      }
    }
  `,
})
export class TrajetDetailPage implements OnInit {
  readonly id = input.required<string>();
  private readonly api = inject(Api);
  private readonly router = inject(Router);
  readonly auth = inject(AuthService);
  readonly tache = new Tache();
  readonly trajet = signal<Trajet | null>(null);
  readonly confirmation = signal(false);
  readonly conducteur = computed(() => this.trajet()?.conducteurId === this.auth.userId());
  places = 1;

  ngOnInit(): void {
    void this.tache.executer(async () => this.trajet.set(await this.api.trajet(this.id())));
  }

  /** First click shows the price, the second one reserves. */
  reserver(trajet: Trajet): void {
    if (!this.confirmation()) {
      this.confirmation.set(true);
      return;
    }
    const places = this.places;
    void this.tache.executer(async () => {
      try {
        await this.api.reserver(trajet.id, places, cleDeReservation(trajet.id, places));
      } catch (e) {
        if (refusDefinitif(e)) {
          oublierCle(trajet.id, places);
        }
        throw e;
      }
      oublierCle(trajet.id, places);
      await this.router.navigate(['/reservations']);
    });
  }

  annuler(): void {
    if (!this.confirmation()) {
      this.confirmation.set(true);
      return;
    }
    void this.tache.executer(async () => {
      await this.api.annulerTrajet(this.id());
      this.trajet.set(await this.api.trajet(this.id()));
    });
  }
}
