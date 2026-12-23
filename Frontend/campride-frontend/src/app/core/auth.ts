import { Injectable, inject, signal } from '@angular/core';
import Keycloak from 'keycloak-js';
import { APP_CONFIG } from './config';

/** Keycloak with authorization code + PKCE. Tokens stay in memory; there is no client secret. */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly config = inject(APP_CONFIG);
  private readonly keycloak = new Keycloak({
    url: this.config.keycloakUrl,
    realm: this.config.realm,
    clientId: this.config.clientId,
  });

  readonly authenticated = signal(false);
  readonly userId = signal('');
  readonly nom = signal('');
  readonly roles = signal<string[]>([]);
  readonly indisponible = signal(false);
  /** Signed in with Keycloak, but the CampRide profile does not exist yet. */
  readonly profilManquant = signal(false);

  async init(): Promise<void> {
    this.keycloak.onAuthRefreshSuccess = () => this.synchroniser();
    this.keycloak.onAuthLogout = () => this.synchroniser();
    try {
      await this.keycloak.init({
        onLoad: 'check-sso',
        pkceMethod: 'S256',
        scope: 'openid profile email',
        checkLoginIframe: false,
        silentCheckSsoRedirectUri: `${location.origin}/silent-check-sso.html`,
      });
      this.synchroniser();
    } catch {
      this.indisponible.set(true); // public pages keep working without Keycloak
    }
  }

  a(role: string): boolean {
    return this.roles().includes(role);
  }

  login(path = location.pathname): Promise<void> {
    return this.keycloak.login({ redirectUri: location.origin + path, scope: 'openid profile email' });
  }

  /** Keycloak creates the account and verifies the e-mail address; the profile is completed on return. */
  creerCompte(): Promise<void> {
    return this.keycloak.register({ redirectUri: `${location.origin}/profil`, scope: 'openid profile email' });
  }

  logout(): Promise<void> {
    return this.keycloak.logout({ redirectUri: `${location.origin}/` });
  }

  /** A token valid for at least 30 more seconds, or null when nobody is signed in. */
  async token(): Promise<string | null> {
    if (!this.keycloak.authenticated) {
      return null;
    }
    try {
      await this.keycloak.updateToken(30);
    } catch {
      this.keycloak.clearToken();
      this.synchroniser();
      return null;
    }
    return this.keycloak.token ?? null;
  }

  private synchroniser(): void {
    const claims = this.keycloak.tokenParsed;
    this.authenticated.set(!!this.keycloak.authenticated);
    this.userId.set(claims?.sub ?? '');
    this.nom.set(claims?.['given_name'] ?? claims?.['preferred_username'] ?? '');
    this.roles.set(claims?.realm_access?.roles ?? []);
  }
}
