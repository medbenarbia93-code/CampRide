export interface Profil {
  keycloakSubject: string;
  prenom: string;
  nom: string;
  email: string;
  telephone: string | null;
  statut: 'ACTIF' | 'SUSPENDU';
  roles: string[];
}

export interface Lieu {
  id: string;
  nom: string;
  region: string;
  latitude: number;
  longitude: number;
  informations: string | null;
}

export interface Sortie {
  id: string;
  organisateurId: string;
  lieu: Lieu;
  titre: string;
  description: string | null;
  dateDebut: string;
  dateFin: string;
  capaciteMax: number;
  placesRestantes: number;
  statut: 'PLANIFIEE' | 'EN_COURS' | 'TERMINEE' | 'ANNULEE';
}

export interface SortieSaisie {
  lieuId: string;
  titre: string;
  description: string;
  dateDebut: string;
  dateFin: string;
  capaciteMax: number;
}

export interface Participation {
  id: string;
  utilisateurId: string;
  statut: string;
  dateInscription: string;
}

export interface Contribution {
  id: string;
  besoinId: string;
  utilisateurId: string;
  quantiteProposee: number;
  commentaire: string | null;
}

export interface Besoin {
  id: string;
  nom: string;
  description: string | null;
  quantiteRequise: number;
  unite: string;
  statut: 'OUVERT' | 'COUVERT' | 'ANNULE';
  quantiteRestante: number;
  contributions: Contribution[];
}

export interface Conversation {
  id: string;
  sortieId: string;
  titre: string;
}

export interface Message {
  id: string;
  expediteurId: string;
  contenu: string;
  createdAt: string;
}

export interface Notification {
  id: string;
  titre: string;
  contenu: string;
  lue: boolean;
  sortieId: string | null;
  createdAt: string;
}

/** Page format of the Communication Service. */
export interface Page<T> {
  elements: T[];
  page: number;
  size: number;
  total: number;
}

export interface Vehicule {
  id: string;
  marque: string;
  modele: string;
  plaque: string;
  places: number;
}

export interface Trajet {
  id: string;
  conducteurId: string;
  sortieId: string | null;
  vehiculeMarque: string;
  vehiculeModele: string;
  depart: string;
  destination: string;
  dateDepart: string;
  prixParPlace: number;
  placesTotales: number;
  placesDisponibles: number;
  statut: 'PUBLIE' | 'COMPLET' | 'TERMINE' | 'ANNULE';
  etapes: { ordre: number; ville: string; heurePassage: string }[];
}

export interface TrajetSaisie {
  sortieId: string | null;
  vehiculeId: string;
  depart: string;
  destination: string;
  dateDepart: string;
  prixParPlace: number;
  placesTotales: number;
}

export interface Reservation {
  id: string;
  trajetId: string;
  nombrePlaces: number;
  montantTotal: number;
  statut: 'EN_ATTENTE_PAIEMENT' | 'CONFIRMEE' | 'ANNULEE' | 'EXPIREE';
  expirationPaiementAt: string | null;
  createdAt: string;
}

export interface Paiement {
  id: string;
  montant: number;
  devise: string;
  statut: string;
  remboursements?: { montant: number; motif: string }[];
}
