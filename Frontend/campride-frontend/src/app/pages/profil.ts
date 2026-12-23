import { HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Api } from '../core/api';
import { AuthService } from '../core/auth';
import { LibellePipe } from '../core/libelle';
import { Profil } from '../core/models';
import { Tache } from '../core/tache';

@Component({
  imports: [FormsModule, LibellePipe],
  template: `
    <h1>Mon profil</h1>
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    @if (profil(); as p) {
      <dl>
        <dt>Nom</dt><dd>{{ p.prenom }} {{ p.nom }}</dd>
        <dt>E-mail</dt><dd>{{ p.email }}</dd>
        <dt>Statut</dt><dd>{{ p.statut | libelle }}</dd>
        <dt>Rôles</dt><dd>@for (role of p.roles; track role; let dernier = $last) { {{ role | libelle }}{{ dernier ? '' : ', ' }} }</dd>
      </dl>
    } @else if (aInscrire()) {
      <p>Bienvenue {{ auth.nom() }} ! Terminez votre inscription CampRide : le téléphone est facultatif.</p>
    }
    @if (profil() || aInscrire()) {
      <form class="formulaire" (ngSubmit)="enregistrer()">
        <label>Téléphone <input name="telephone" type="tel" maxlength="50" [(ngModel)]="telephone" /></label>
        <button type="submit" [disabled]="tache.enCours()">{{ profil() ? 'Enregistrer' : 'M’inscrire' }}</button>
      </form>
    }
  `,
})
export class ProfilPage implements OnInit {
  private readonly api = inject(Api);
  readonly auth = inject(AuthService);
  readonly tache = new Tache();
  readonly profil = signal<Profil | null>(null);
  readonly aInscrire = signal(false);
  telephone = '';

  ngOnInit(): void {
    void this.tache.executer(async () => {
      try {
        this.afficher(await this.api.profil(this.auth.userId()));
      } catch (e) {
        if (!(e instanceof HttpErrorResponse && e.status === 404)) {
          throw e;
        }
        this.aInscrire.set(true);
      }
    });
  }

  enregistrer(): void {
    void this.tache.executer(async () => {
      this.afficher(
        this.profil()
          ? await this.api.modifierProfil(this.auth.userId(), this.telephone)
          : await this.api.inscrire(this.telephone),
      );
    });
  }

  private afficher(profil: Profil): void {
    this.telephone = profil.telephone ?? '';
    this.profil.set(profil);
    this.auth.profilManquant.set(false);
  }
}
