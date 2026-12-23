import { Component, OnInit, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { Api } from '../core/api';
import { Lieu, SortieSaisie } from '../core/models';
import { Tache } from '../core/tache';

@Component({
  imports: [FormsModule],
  template: `
    <h1>{{ id() ? 'Modifier la sortie' : 'Organiser une sortie' }}</h1>
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    <form class="formulaire" (ngSubmit)="enregistrer()">
      <label>Titre <input name="titre" required maxlength="255" [(ngModel)]="saisie.titre" /></label>
      <label>Lieu
        <select name="lieu" required [(ngModel)]="saisie.lieuId">
          @for (l of lieux(); track l.id) { <option [value]="l.id">{{ l.nom }} ({{ l.region }})</option> }
        </select>
      </label>
      <label>Description <textarea name="description" rows="4" maxlength="5000" [(ngModel)]="saisie.description"></textarea></label>
      <label>Début <input name="debut" type="date" required [(ngModel)]="saisie.dateDebut" /></label>
      <label>Fin <input name="fin" type="date" required [min]="saisie.dateDebut" [(ngModel)]="saisie.dateFin" /></label>
      <label>Capacité <input name="capacite" type="number" min="1" required [(ngModel)]="saisie.capaciteMax" /></label>
      <button type="submit" [disabled]="tache.enCours() || !saisie.lieuId">Enregistrer</button>
    </form>

    <details>
      <summary>Ajouter un lieu</summary>
      <form class="formulaire" (ngSubmit)="ajouterLieu()">
        <label>Nom <input name="nom" required [(ngModel)]="lieu.nom" /></label>
        <label>Région <input name="region" required [(ngModel)]="lieu.region" /></label>
        <label>Latitude <input name="lat" type="number" step="any" min="-90" max="90" required [(ngModel)]="lieu.latitude" /></label>
        <label>Longitude <input name="lon" type="number" step="any" min="-180" max="180" required [(ngModel)]="lieu.longitude" /></label>
        <label>Informations <textarea name="infos" [(ngModel)]="lieu.informations"></textarea></label>
        <button type="submit" [disabled]="tache.enCours()">Ajouter le lieu</button>
      </form>
    </details>
  `,
})
export class SortieFormPage implements OnInit {
  /** Present when editing. */
  readonly id = input<string>();
  private readonly api = inject(Api);
  private readonly router = inject(Router);
  readonly tache = new Tache();
  readonly lieux = signal<Lieu[]>([]);
  saisie: SortieSaisie = { lieuId: '', titre: '', description: '', dateDebut: '', dateFin: '', capaciteMax: 10 };
  lieu = { nom: '', region: '', latitude: 36.8, longitude: 10.18, informations: '' };

  ngOnInit(): void {
    void this.tache.executer(async () => {
      const id = this.id();
      if (id) {
        const s = await this.api.sortie(id);
        this.saisie = {
          lieuId: s.lieu.id, titre: s.titre, description: s.description ?? '',
          dateDebut: s.dateDebut, dateFin: s.dateFin, capaciteMax: s.capaciteMax,
        };
      }
      this.lieux.set(await this.api.lieux()); // last: this signal refreshes the form
    });
  }

  enregistrer(): void {
    void this.tache.executer(async () => {
      const id = this.id();
      const sortie = id ? await this.api.modifierSortie(id, this.saisie) : await this.api.creerSortie(this.saisie);
      await this.router.navigate(['/sorties', sortie.id]);
    });
  }

  ajouterLieu(): void {
    void this.tache.executer(async () => {
      const cree = await this.api.ajouterLieu(this.lieu);
      this.saisie.lieuId = cree.id;
      this.lieux.update((liste) => [...liste, cree]);
    });
  }
}
