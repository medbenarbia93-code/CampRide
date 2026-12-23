import { bootstrapApplication } from '@angular/platform-browser';
import { App } from './app/app';
import { appConfig } from './app/app.config';
import { loadConfig } from './app/core/config';

loadConfig()
  .then((config) => bootstrapApplication(App, appConfig(config)))
  .catch((erreur) => {
    console.error(erreur);
    document.body.textContent = 'CampRide ne peut pas démarrer : configuration indisponible.';
  });
