import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, OnInit, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { AuthService } from '../core/auth';
import { LibellePipe } from '../core/libelle';
import { Sortie, Trajet, TrajetSaisie, Vehicule } from '../core/models';
import { Tache } from '../core/tache';

@Component({
  imports: [DatePipe, DecimalPipe, FormsModule, LibellePipe, RouterLink],
  template: `
    <h1>Covoiturage</h1>
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    <form class="ligne" (ngSubmit)="chercher()">
      <label>Départ <input name="depart" [(ngModel)]="filtres.depart" /></label>
      <label>Destination <input name="destination" [(ngModel)]="filtres.destination" /></label>
      <label>Date <input name="date" type="date" [(ngModel)]="filtres.date" /></label>
      <button type="submit">Rechercher</button>
    </form>
    <ul class="cartes">
      @for (t of trajets(); track t.id) {
        <li class="carte">
          <h2><a [routerLink]="['/trajets', t.id]">{{ t.depart }} → {{ t.destination }}</a></h2>
          <p>{{ t.dateDepart | date: 'd MMMM y, HH:mm' }}</p>
          <p>{{ t.prixParPlace | number: '1.2-2' }} TND · {{ t.placesDisponibles }} place(s) · {{ t.statut | libelle }}</p>
        </li>
      } @empty {
        @if (!tache.erreur()) { <li>Aucun trajet trouvé.</li> }
      }
    </ul>

    @if (auth.a('CONDUCTEUR')) {
      <details (toggle)="preparer()">
        <summary>Publier un trajet</summary>
        <form class="formulaire" (ngSubmit)="publier()">
          <label>Véhicule
            <select name="vehicule" required [(ngModel)]="saisie.vehiculeId">
              @for (v of vehicules(); track v.id) { <option [value]="v.id">{{ v.marque }} {{ v.modele }} ({{ v.plaque }})</option> }
            </select>
          </label>
          <label>Sortie associée
            <select name="sortie" [(ngModel)]="saisie.sortieId">
              <option [ngValue]="null">Aucune</option>
              @for (s of sorties(); track s.id) { <option [ngValue]="s.id">{{ s.titre }}</option> }
            </select>
          </label>
          <label>Départ <input name="d" required [(ngModel)]="saisie.depart" /></label>
          <label>Destination <input name="a" required [(ngModel)]="saisie.destination" /></label>
          <label>Date et heure <input name="quand" type="datetime-local" required [(ngModel)]="saisie.dateDepart" /></label>
          <label>Prix par place (TND) <input name="prix" type="number" min="0" step="0.01" required [(ngModel)]="saisie.prixParPlace" /></label>
          <label>Places <input name="places" type="number" min="1" required [(ngModel)]="saisie.placesTotales" /></label>
          <button type="submit" [disabled]="tache.enCours() || !saisie.vehiculeId">Publier</button>
        </form>
      </details>
      <details>
        <summary>Ajouter un véhicule</summary>
        <form class="formulaire" (ngSubmit)="ajouterVehicule()">
          <label>Marque <input name="marque" required [(ngModel)]="vehicule.marque" /></label>
          <label>Modèle <input name="modele" required [(ngModel)]="vehicule.modele" /></label>
          <label>Plaque <input name="plaque" required [(ngModel)]="vehicule.plaque" /></label>
          <label>Places <input name="p" type="number" min="1" required [(ngModel)]="vehicule.places" /></label>
          <button type="submit" [disabled]="tache.enCours()">Ajouter</button>
        </form>
      </details>
    }
  `,
})
export class TrajetsPage implements OnInit {
  /** Query parameter: rides of one outing. */
  readonly sortieId = input<string>();
  private readonly api = inject(Api);
  private readonly router = inject(Router);
  readonly auth = inject(AuthService);
  readonly tache = new Tache();
  readonly trajets = signal<Trajet[]>([]);
  readonly vehicules = signal<Vehicule[]>([]);
  readonly sorties = signal<Sortie[]>([]);
  filtres = { depart: '', destination: '', date: '' };
  vehicule = { marque: '', modele: '', plaque: '', places: 4 };
  saisie: TrajetSaisie = {
    sortieId: null, vehiculeId: '', depart: '', destination: '', dateDepart: '', prixParPlace: 10, placesTotales: 3,
  };

  ngOnInit(): void {
    this.saisie.sortieId = this.sortieId() ?? null;
    void this.chercher();
  }

  chercher(): Promise<boolean> {
    return this.tache.executer(async () =>
      this.trajets.set(await this.api.trajets({ ...this.filtres, sortieId: this.sortieId() })),
    );
  }

  preparer(): void {
    void this.tache.executer(async () => {
      this.sorties.set(await this.api.sorties().catch(() => [])); // rides work without Camping
      this.vehicules.set(await this.api.vehicules(this.auth.userId()));
    });
  }

  publier(): void {
    void this.tache.executer(async () => {
      const trajet = await this.api.publierTrajet(this.saisie);
      await this.router.navigate(['/trajets', trajet.id]);
    });
  }

  ajouterVehicule(): void {
    void this.tache.executer(async () => {
      const cree = await this.api.ajouterVehicule(this.vehicule);
      this.vehicules.update((liste) => [...liste, cree]);
      this.saisie.vehiculeId = cree.id;
    });
  }
}
