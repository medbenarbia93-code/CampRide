import { Routes } from '@angular/router';
import { authGuard, roleGuard } from './core/http';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'sorties' },
  { path: 'sorties', title: 'Sorties · CampRide', loadComponent: () => import('./pages/sorties').then((m) => m.SortiesPage) },
  { path: 'sorties/nouvelle', canActivate: [roleGuard('ORGANISATEUR')], loadComponent: () => import('./pages/sortie-form').then((m) => m.SortieFormPage) },
  { path: 'sorties/:id', loadComponent: () => import('./pages/sortie-detail').then((m) => m.SortieDetailPage) },
  { path: 'sorties/:id/modifier', canActivate: [authGuard], loadComponent: () => import('./pages/sortie-form').then((m) => m.SortieFormPage) },
  { path: 'trajets', title: 'Covoiturage · CampRide', loadComponent: () => import('./pages/trajets').then((m) => m.TrajetsPage) },
  { path: 'trajets/:id', loadComponent: () => import('./pages/trajet-detail').then((m) => m.TrajetDetailPage) },
  { path: 'reservations', canActivate: [authGuard], loadComponent: () => import('./pages/reservations').then((m) => m.ReservationsPage) },
  { path: 'discussions', canActivate: [authGuard], loadComponent: () => import('./pages/discussions').then((m) => m.DiscussionsPage) },
  { path: 'notifications', canActivate: [authGuard], loadComponent: () => import('./pages/notifications').then((m) => m.NotificationsPage) },
  { path: 'profil', canActivate: [authGuard], loadComponent: () => import('./pages/profil').then((m) => m.ProfilPage) },
  { path: '**', redirectTo: 'sorties' },
];
