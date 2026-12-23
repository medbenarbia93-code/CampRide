import { HttpClient, HttpErrorResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';
import { AuthService } from './auth';
import { APP_CONFIG } from './config';
import { authInterceptor } from './http';
import { cleDeReservation, oublierCle, refusDefinitif } from './idempotence';
import { lireBloc } from './sse';
import { messageErreur, pseudonyme } from './tache';

const attendre = () => new Promise((suite) => setTimeout(suite));

describe('intercepteur', () => {
  it('envoie le jeton à la Gateway seulement', async () => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
        { provide: APP_CONFIG, useValue: { gatewayUrl: 'http://localhost:18080' } },
        { provide: AuthService, useValue: { token: () => Promise.resolve('jeton') } },
      ],
    });
    const http = TestBed.inject(HttpClient);
    const serveur = TestBed.inject(HttpTestingController);

    for (const [url, attendu] of [
      ['http://localhost:18080/api/sorties', 'Bearer jeton'],
      ['http://localhost:18080.ailleurs.test/api', null],
      ['https://ailleurs.test/api', null],
    ] as const) {
      const reponse = firstValueFrom(http.get(url));
      await attendre();
      const requete = serveur.expectOne(url);
      expect(requete.request.headers.get('Authorization')).toBe(attendu);
      requete.flush({});
      await reponse;
    }
  });
});

describe('outils', () => {
  it('lit les deux formats d’erreur', () => {
    const nouveau = new HttpErrorResponse({ status: 409, error: { code: 'CONFLICT', message: 'La sortie est complète' } });
    const ancien = new HttpErrorResponse({ status: 400, error: { message: 'Requête invalide', details: ['titre'] } });

    expect(messageErreur(nouveau)).toBe('La sortie est complète');
    expect(messageErreur(ancien)).toBe('Requête invalide (titre)');
    expect(messageErreur(new HttpErrorResponse({ status: 503 }))).toContain('indisponible');
    const booking = new HttpErrorResponse({ status: 409, error: { code: 'CONFLICT', message: 'Conflict' } });
    expect(messageErreur(booking)).toContain('conflit');
  });

  it('lit un bloc d’événement serveur', () => {
    expect(lireBloc('event:notification\ndata:{"a":1}')).toEqual({ event: 'notification', data: '{"a":1}' });
    expect(lireBloc(':keepalive')).toBeNull();
  });

  it('garde la même clé de réservation tant que l’issue est inconnue', () => {
    const cle = cleDeReservation('trajet', 2);
    expect(cleDeReservation('trajet', 2)).toBe(cle);
    expect(refusDefinitif(new HttpErrorResponse({ status: 503 }))).toBe(false);
    expect(refusDefinitif(new HttpErrorResponse({ status: 409 }))).toBe(true);
    oublierCle('trajet', 2);
    expect(cleDeReservation('trajet', 2)).not.toBe(cle);
  });

  it('n’expose pas les identifiants des autres membres', () => {
    expect(pseudonyme('abcd1234', 'moi')).toBe('Campeur #abcd');
    expect(pseudonyme('moi', 'moi')).toBe('Vous');
  });
});
