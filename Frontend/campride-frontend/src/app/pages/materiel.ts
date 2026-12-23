import { Component, OnInit, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Api } from '../core/api';
import { AuthService } from '../core/auth';
import { Besoin } from '../core/models';
import { Tache, pseudonyme } from '../core/tache';

@Component({
  selector: 'app-materiel',
  imports: [FormsModule],
  template: `
    <h2>Matériel</h2>
    @if (tache.erreur()) { <p class="erreur" role="alert">{{ tache.erreur() }}</p> }
    <ul class="liste">
      @for (b of besoins(); track b.id) {
        <li>
          <strong>{{ b.nom }}</strong> :
          @if (b.statut === 'ANNULE') { annulé }
          @else if (b.quantiteRestante === 0) { couvert ({{ b.quantiteRequise }} {{ b.unite }}) }
          @else { il manque {{ b.quantiteRestante }} sur {{ b.quantiteRequise }} {{ b.unite }} }
          @for (c of b.contributions; track c.id) {
            <div class="discret">
              {{ nom(c.utilisateurId) }} {{ c.utilisateurId === auth.userId() ? 'apportez' : 'apporte' }} {{ c.quantiteProposee }}
              @if (c.utilisateurId === auth.userId() && active()) {
                <button type="button" class="lien" (click)="agir(api.retirerContribution(c.id))">Retirer</button>
              }
            </div>
          }
          @if (participant() && active() && b.statut === 'OUVERT') {
            <form class="ligne" (ngSubmit)="contribuer(b)">
              <input type="number" min="1" [max]="b.quantiteRestante" required [attr.aria-label]="'Quantité apportée : ' + b.nom"
                     [name]="'q' + b.id" [(ngModel)]="quantites[b.id]" />
              <button type="submit" [disabled]="tache.enCours() || !quantites[b.id]">J’apporte</button>
            </form>
          }
          @if (organisateur() && active()) {
            <button type="button" class="lien" (click)="agir(api.supprimerBesoin(b.id))">Supprimer le besoin</button>
          }
        </li>
      } @empty {
        @if (!tache.erreur()) { <li>Aucun besoin déclaré.</li> }
      }
    </ul>
    @if (organisateur() && active()) {
      <form class="ligne" (ngSubmit)="ajouter()">
        <label>Objet <input name="nom" required [(ngModel)]="nouveau.nom" /></label>
        <label>Quantité <input name="quantite" type="number" min="1" required [(ngModel)]="nouveau.quantiteRequise" /></label>
        <label>Unité <input name="unite" required [(ngModel)]="nouveau.unite" /></label>
        <button type="submit" [disabled]="tache.enCours()">Ajouter</button>
      </form>
    }
  `,
})
export class Materiel implements OnInit {
  readonly sortieId = input.required<string>();
  readonly organisateur = input(false);
  readonly participant = input(false);
  readonly active = input(false);
  readonly api = inject(Api);
  readonly auth = inject(AuthService);
  readonly tache = new Tache();
  readonly besoins = signal<Besoin[]>([]);
  quantites: Record<string, number> = {};
  nouveau = { nom: '', quantiteRequise: 1, unite: 'unité' };

  ngOnInit(): void {
    void this.tache.executer(() => this.charger());
  }

  nom(userId: string): string {
    return pseudonyme(userId, this.auth.userId());
  }

  /** Runs a change, then reloads the list. */
  agir(action: Promise<unknown>): Promise<boolean> {
    return this.tache.executer(async () => {
      await action;
      await this.charger();
    });
  }

  contribuer(besoin: Besoin): void {
    void this.agir(this.api.contribuer(besoin.id, this.quantites[besoin.id]));
  }

  ajouter(): void {
    void this.agir(this.api.ajouterBesoin(this.sortieId(), this.nouveau));
  }

  private async charger(): Promise<void> {
    this.besoins.set(await this.api.besoins(this.sortieId()));
  }
}
