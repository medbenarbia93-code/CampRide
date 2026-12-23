import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { AuthService } from '../core/auth';
import { LibellePipe } from '../core/libelle';
import { Participation, Sortie } from '../core/models';
import { Tache, pseudonyme } from '../core/tache';
import { Materiel } from './materiel';

@Component({
  imports: [DatePipe, LibellePipe, Materiel, RouterLink],
  template: `
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    @if (sortie(); as s) {
      <header class="titre">
        <h1>{{ s.titre }}</h1>
        <span class="etiquette">{{ s.statut | libelle }}</span>
      </header>
      <p>{{ s.lieu.nom }}, {{ s.lieu.region }} · du {{ s.dateDebut | date: 'd MMMM' }} au {{ s.dateFin | date: 'd MMMM y' }}</p>
      <p>{{ s.description }}</p>
      @if (s.lieu.informations) { <p class="discret">{{ s.lieu.informations }}</p> }
      <p><strong>{{ s.placesRestantes }}</strong> place(s) restante(s) sur {{ s.capaciteMax }}</p>
      <p><a routerLink="/trajets" [queryParams]="{ sortieId: s.id }">Voir les covoiturages de cette sortie</a></p>

      <div class="ligne">
        @if (!auth.authenticated()) {
          <button type="button" (click)="auth.login()">Se connecter pour participer</button>
        } @else if (organisateur()) {
          @if (s.statut === 'PLANIFIEE') {
            <a class="bouton" [routerLink]="['/sorties', s.id, 'modifier']">Modifier</a>
          }
          @if (active()) {
            <button type="button" class="danger" (click)="annuler()" [disabled]="tache.enCours()">
              {{ confirmation() ? 'Confirmer l’annulation' : 'Annuler la sortie' }}
            </button>
          }
          <button type="button" (click)="ouvrirDiscussion(s)">Discussion du groupe</button>
        } @else if (participant()) {
          <a class="bouton" routerLink="/discussions">Discussion du groupe</a>
          @if (active()) {
            <button type="button" class="danger" (click)="quitter()" [disabled]="tache.enCours()">Quitter la sortie</button>
          }
        } @else if (s.statut === 'PLANIFIEE' && s.placesRestantes > 0) {
          <button type="button" (click)="rejoindre()" [disabled]="tache.enCours()">Rejoindre</button>
        }
      </div>

      @if (participants().length) {
        <h2>Participants</h2>
        <ul class="liste">
          @for (p of participants(); track p.id) {
            <li>{{ nom(p.utilisateurId) }}@if (p.utilisateurId === s.organisateurId) { (organisation) }</li>
          }
        </ul>
      }
      @if (auth.authenticated()) {
        <app-materiel [sortieId]="s.id" [organisateur]="organisateur()" [participant]="participant()" [active]="active()" />
      }
    }
  `,
})
export class SortieDetailPage implements OnInit {
  readonly id = input.required<string>();
  private readonly api = inject(Api);
  private readonly router = inject(Router);
  readonly auth = inject(AuthService);
  readonly tache = new Tache();
  readonly sortie = signal<Sortie | null>(null);
  readonly participants = signal<Participation[]>([]);
  readonly confirmation = signal(false);
  readonly organisateur = computed(() => this.sortie()?.organisateurId === this.auth.userId());
  readonly participant = computed(() => this.participants().some((p) => p.utilisateurId === this.auth.userId()));
  readonly active = computed(() => ['PLANIFIEE', 'EN_COURS'].includes(this.sortie()?.statut ?? ''));

  ngOnInit(): void {
    void this.tache.executer(() => this.charger());
  }

  nom(userId: string): string {
    return pseudonyme(userId, this.auth.userId());
  }

  rejoindre(): void {
    void this.agir(() => this.api.rejoindre(this.id()));
  }

  quitter(): void {
    void this.agir(() => this.api.quitter(this.id(), this.auth.userId()));
  }

  annuler(): void {
    if (!this.confirmation()) {
      this.confirmation.set(true);
      return;
    }
    void this.agir(() => this.api.annulerSortie(this.id()));
  }

  /** The group normally exists since the outing was created; create it when the event never arrived. */
  ouvrirDiscussion(sortie: Sortie): void {
    void this.tache.executer(async () => {
      const groupes = await this.api.conversations();
      if (!groupes.some((g) => g.sortieId === sortie.id)) {
        await this.api.creerConversation(sortie.id, sortie.titre.slice(0, 150));
      }
      await this.router.navigate(['/discussions']);
    });
  }

  private agir(action: () => Promise<unknown>): Promise<boolean> {
    return this.tache.executer(async () => {
      await action();
      await this.charger();
    });
  }

  private async charger(): Promise<void> {
    this.sortie.set(await this.api.sortie(this.id()));
    if (!this.auth.authenticated()) {
      return;
    }
    try {
      const liste = await this.api.participants(this.id());
      this.participants.set(liste.filter((p) => p.statut === 'CONFIRMEE'));
    } catch (e) {
      // only the organiser and confirmed participants may see the list
      if (!(e instanceof HttpErrorResponse && e.status === 403)) {
        throw e;
      }
      this.participants.set([]);
    }
  }
}
