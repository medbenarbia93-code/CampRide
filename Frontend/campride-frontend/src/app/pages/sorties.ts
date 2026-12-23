import { DatePipe } from '@angular/common';
import { Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { AuthService } from '../core/auth';
import { LibellePipe } from '../core/libelle';
import { Sortie } from '../core/models';
import { Tache } from '../core/tache';

@Component({
  imports: [DatePipe, FormsModule, LibellePipe, RouterLink],
  template: `
    <header class="titre">
      <h1>Sorties camping</h1>
      @if (auth.a('ORGANISATEUR')) {
        <a class="bouton" routerLink="/sorties/nouvelle">Organiser une sortie</a>
      }
    </header>
    <form class="ligne" (ngSubmit)="chercher()">
      <label>Lieu <input name="lieu" [(ngModel)]="lieu" /></label>
      <label>À partir du <input name="date" type="date" [(ngModel)]="date" /></label>
      <button type="submit">Rechercher</button>
    </form>
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    @if (tache.enCours()) { <p>Chargement…</p> }
    <ul class="cartes">
      @for (s of sorties(); track s.id) {
        <li class="carte">
          <h2><a [routerLink]="['/sorties', s.id]">{{ s.titre }}</a></h2>
          <p>{{ s.lieu.nom }}, {{ s.lieu.region }}</p>
          <p>Du {{ s.dateDebut | date: 'd MMMM' }} au {{ s.dateFin | date: 'd MMMM y' }}</p>
          <p class="discret">{{ s.placesRestantes }} place(s) sur {{ s.capaciteMax }} · {{ s.statut | libelle }}</p>
        </li>
      } @empty {
        @if (!tache.enCours() && !tache.erreur()) { <li>Aucune sortie trouvée.</li> }
      }
    </ul>
  `,
})
export class SortiesPage implements OnInit {
  private readonly api = inject(Api);
  readonly auth = inject(AuthService);
  readonly tache = new Tache();
  readonly sorties = signal<Sortie[]>([]);
  lieu = '';
  date = '';

  ngOnInit(): void {
    void this.chercher();
  }

  chercher(): Promise<boolean> {
    return this.tache.executer(async () => this.sorties.set(await this.api.sorties(this.lieu, this.date)));
  }
}
