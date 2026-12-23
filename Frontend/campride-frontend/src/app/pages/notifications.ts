import { DatePipe } from '@angular/common';
import { Component, OnInit, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { Notification } from '../core/models';
import { Alertes } from '../core/alertes';
import { Tache } from '../core/tache';

@Component({
  imports: [DatePipe, RouterLink],
  template: `
    <header class="titre">
      <h1>Notifications</h1>
      <button type="button" (click)="charger()">Actualiser</button>
    </header>
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    <ul class="cartes">
      @for (n of notifications(); track n.id) {
        <li class="carte" [class.lue]="n.lue">
          <h2>{{ n.titre }}</h2>
          <p>{{ n.contenu }}</p>
          <p class="discret">{{ n.createdAt | date: 'd MMM y, HH:mm' }}</p>
          @if (n.sortieId) { <a [routerLink]="['/sorties', n.sortieId]">Voir la sortie</a> }
          @if (!n.lue) { <button type="button" class="lien" (click)="lire(n)">Marquer comme lue</button> }
        </li>
      } @empty {
        @if (!tache.erreur()) { <li>Aucune notification.</li> }
      }
    </ul>
  `,
})
export class NotificationsPage implements OnInit {
  private readonly api = inject(Api);
  private readonly alertes = inject(Alertes);
  readonly tache = new Tache();
  readonly notifications = signal<Notification[]>([]);

  ngOnInit(): void {
    void this.charger();
  }

  charger(): Promise<boolean> {
    return this.tache.executer(async () => this.notifications.set((await this.api.notifications(false)).elements));
  }

  lire(n: Notification): void {
    void this.tache.executer(async () => {
      await this.api.marquerLue(n.id);
      this.notifications.update((liste) => liste.map((x) => (x.id === n.id ? { ...x, lue: true } : x)));
      await this.alertes.compter();
    });
  }
}
