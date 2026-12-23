import { Injectable, inject, signal } from '@angular/core';
import { Api } from './api';
import { AuthService } from './auth';
import { Notification } from './models';
import { ecouterFlux } from './sse';

/** Unread notification counter, kept up to date by the server-sent events stream. */
@Injectable({ providedIn: 'root' })
export class Alertes {
  private readonly api = inject(Api);
  private readonly auth = inject(AuthService);
  private fermer?: () => void;
  readonly nonLues = signal(0);

  demarrer(): void {
    if (this.fermer || !this.auth.authenticated()) {
      return;
    }
    void this.compter();
    this.fermer = ecouterFlux<Notification>(
      `${this.api.base}/api/notifications/flux`,
      () => this.auth.token(),
      () => this.nonLues.update((n) => n + 1),
    );
  }

  async compter(): Promise<void> {
    try {
      this.nonLues.set((await this.api.notifications(true, 1)).total);
    } catch {
      // the counter is secondary: the notifications page reports errors
    }
  }
}
