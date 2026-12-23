import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { from, switchMap } from 'rxjs';
import { AuthService } from './auth';
import { APP_CONFIG } from './config';

/** The access token is sent to the Gateway only, never to another address. */
export const authInterceptor: HttpInterceptorFn = (request, next) => {
  const config = inject(APP_CONFIG);
  const auth = inject(AuthService);
  if (!request.url.startsWith(`${config.gatewayUrl}/`)) {
    return next(request);
  }
  return from(auth.token()).pipe(
    switchMap((token) =>
      next(token ? request.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : request),
    ),
  );
};

export const authGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthService);
  if (auth.authenticated()) {
    return true;
  }
  if (auth.indisponible()) {
    return inject(Router).parseUrl('/sorties'); // public pages keep working without Keycloak
  }
  void auth.login(state.url);
  return false;
};

/** Signed in with one role. Display only: every service checks the role again. */
export const roleGuard = (role: string): CanActivateFn => (route, state) =>
  inject(AuthService).authenticated()
    ? inject(AuthService).a(role) || inject(Router).parseUrl('/sorties')
    : authGuard(route, state);
