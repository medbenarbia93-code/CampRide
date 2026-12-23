import { HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { Alertes } from './core/alertes';
import { Api } from './core/api';
import { AuthService } from './core/auth';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  template: `
    <nav aria-label="Navigation principale">
      <a routerLink="/" class="marque">CampRide</a>
      <a routerLink="/sorties" routerLinkActive="actif">Sorties</a>
      <a routerLink="/trajets" routerLinkActive="actif">Covoiturage</a>
      @if (auth.authenticated()) {
        <a routerLink="/reservations" routerLinkActive="actif">Réservations</a>
        <a routerLink="/discussions" routerLinkActive="actif">Discussions</a>
        <a routerLink="/notifications" routerLinkActive="actif">
          Notifications @if (alertes.nonLues()) { <span class="pastille">{{ alertes.nonLues() }}</span> }
        </a>
        <a routerLink="/profil" routerLinkActive="actif">{{ auth.nom() || 'Profil' }}</a>
        <button type="button" (click)="auth.logout()">Se déconnecter</button>
      } @else if (auth.indisponible()) {
        <span class="discret">Connexion indisponible</span>
      } @else {
        <button type="button" (click)="auth.creerCompte()">Créer un compte</button>
        <button type="button" (click)="auth.login()">Se connecter</button>
      }
    </nav>
    @if (auth.profilManquant()) {
      <p class="bandeau" role="status">
        Votre inscription n’est pas terminée. <a routerLink="/profil">Compléter mon profil</a>
      </p>
    }
    <main><router-outlet /></main>
  `,
})
export class App implements OnInit {
  readonly auth = inject(AuthService);
  readonly alertes = inject(Alertes);
  private readonly api = inject(Api);

  ngOnInit(): void {
    this.alertes.demarrer();
    if (this.auth.authenticated()) {
      void this.verifierProfil();
    }
  }

  private async verifierProfil(): Promise<void> {
    try {
      await this.api.profil(this.auth.userId());
    } catch (e) {
      this.auth.profilManquant.set(e instanceof HttpErrorResponse && e.status === 404);
    }
  }
}
