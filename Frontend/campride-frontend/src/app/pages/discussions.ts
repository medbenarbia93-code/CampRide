import { DatePipe } from '@angular/common';
import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Api } from '../core/api';
import { AuthService } from '../core/auth';
import { Conversation, Message } from '../core/models';
import { Tache, pseudonyme } from '../core/tache';

@Component({
  imports: [DatePipe, FormsModule],
  template: `
    <h1>Discussions</h1>
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    <div class="ligne">
      @for (c of conversations(); track c.id) {
        <button type="button" [class.choisi]="c.id === choisie()?.id" (click)="ouvrir(c)">{{ c.titre }}</button>
      } @empty {
        @if (!tache.erreur()) { <p>Rejoignez une sortie pour accéder à sa discussion.</p> }
      }
    </div>
    @if (choisie(); as c) {
      <ul class="liste messages" aria-live="polite">
        @for (m of messages(); track m.id) {
          <li>
            <strong>{{ nom(m.expediteurId) }}</strong>
            <span class="discret">{{ m.createdAt | date: 'd MMM, HH:mm' }}</span>
            <div>{{ m.contenu }}</div>
          </li>
        } @empty {
          <li>Aucun message.</li>
        }
      </ul>
      <form class="ligne" (ngSubmit)="envoyer(c)">
        <input name="contenu" aria-label="Message" maxlength="2000" required [(ngModel)]="contenu" />
        <button type="submit" [disabled]="tache.enCours()">Envoyer</button>
      </form>
    }
  `,
})
export class DiscussionsPage implements OnInit, OnDestroy {
  private readonly api = inject(Api);
  private readonly auth = inject(AuthService);
  readonly tache = new Tache();
  readonly conversations = signal<Conversation[]>([]);
  readonly choisie = signal<Conversation | null>(null);
  readonly messages = signal<Message[]>([]);
  contenu = '';
  private minuteur?: ReturnType<typeof setInterval>;

  ngOnInit(): void {
    void this.tache.executer(async () => this.conversations.set(await this.api.conversations()));
    // the Communication Service pushes notifications only, so messages are polled
    this.minuteur = setInterval(() => {
      const c = this.choisie();
      if (c) {
        void this.charger(c).catch(() => undefined);
      }
    }, 5000);
  }

  ngOnDestroy(): void {
    clearInterval(this.minuteur);
  }

  nom(userId: string): string {
    return pseudonyme(userId, this.auth.userId());
  }

  ouvrir(c: Conversation): void {
    this.choisie.set(c);
    this.messages.set([]);
    void this.tache.executer(() => this.charger(c));
  }

  envoyer(c: Conversation): void {
    const texte = this.contenu.trim();
    if (!texte) {
      return;
    }
    void this.tache.executer(async () => {
      await this.api.envoyer(c.id, texte);
      this.contenu = '';
      await this.charger(c);
    });
  }

  private async charger(c: Conversation): Promise<void> {
    const page = await this.api.messages(c.id);
    if (this.choisie()?.id === c.id) {
      this.messages.set([...page.elements].reverse()); // the API returns the newest first
    }
  }
}
