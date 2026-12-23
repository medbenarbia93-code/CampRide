import { registerLocaleData } from '@angular/common';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import localeFr from '@angular/common/locales/fr';
import {
  ApplicationConfig, LOCALE_ID, inject, provideAppInitializer, provideBrowserGlobalErrorListeners,
} from '@angular/core';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { routes } from './app.routes';
import { AuthService } from './core/auth';
import { APP_CONFIG, AppConfig } from './core/config';
import { authInterceptor } from './core/http';

registerLocaleData(localeFr);

export const appConfig = (config: AppConfig): ApplicationConfig => ({
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(routes, withComponentInputBinding()),
    provideHttpClient(withInterceptors([authInterceptor])),
    { provide: APP_CONFIG, useValue: config },
    { provide: LOCALE_ID, useValue: 'fr' },
    provideAppInitializer(() => inject(AuthService).init()),
  ],
});
