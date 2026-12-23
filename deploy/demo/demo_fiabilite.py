#!/usr/bin/env python3
"""Fiabilité de l'application complète, à travers la Passerelle et les vrais services. Aucun jeton ni secret affiché.
Deux échéances sont avancées par SQL dans les bases isolées du projet, pour ne pas attendre 15 minutes ; rien d'autre
n'y est modifié."""
import atexit, datetime, json, subprocess, sys, threading, time, uuid
import demolib as d
import pkce

if pkce.PROJECT in ("campride-demo", "campride-core"):
    sys.exit("demo-fiabilite.sh exige l'application complète, sous un autre projet que campride-demo")

T0 = time.time()
TAG = uuid.uuid4().hex[:6].upper()
ARRETES = set()
TOK = {}


def docker(action, name):
    subprocess.run(["docker", action, d.P + name], check=True, capture_output=True)
    (ARRETES.add if action == "stop" else ARRETES.discard)(name)


def relancer(name):
    docker("start", name)
    if not d.wait(120, lambda: d.inspect(name, "{{.State.Health.Status}}") == "healthy"):
        sys.exit(f"{name} ne redémarre pas")


atexit.register(lambda: [docker("start", n) for n in list(ARRETES)])


def api(method, path, who="membre", body=None, headers=None):
    code, js, _ = d.call(method, d.GW + "/api/" + path, TOK.get(who), body, headers=headers)
    return code, js


def creer(path, who, body):
    code, js = api("POST", path, who, body)
    if code != 201:
        sys.exit(f"préparation impossible : POST {path} répond {code}")
    return js


def trajet(places=3, prix=10):
    return creer("trajets", "conducteur", dict(vehiculeId=VEHICULE, depart="Tunis-" + TAG, destination="Beja-" + TAG,
                 dateDepart=d.future(4), prixParPlace=prix, placesTotales=places, etapes=[]))["id"]


def reserver(trip, who="membre", places=1):
    return api("POST", "reservations", who, dict(trajetId=trip, nombrePlaces=places), {"Idempotency-Key": str(uuid.uuid4())})


def statut(r, who="membre"):
    return (api("GET", f"reservations/{r}", who)[1] or {}).get("statut")


def attendre(r, voulu, who="membre", secs=60):
    return bool(d.wait(secs, lambda: statut(r, who) == voulu))


def places(trip):
    return api("GET", f"trajets/{trip}", None)[1]["placesDisponibles"]


def solde(r):
    """(nombre de paiements encaissés, total encaissé - total remboursé, nombre de remboursements) lu en base."""
    f = lambda q: d.sql(q, "payment_db_dev")
    n = int(f(f"SELECT COUNT(*) FROM paiement WHERE reservation_id='{r}' AND statut<>'ECHOUE'"))
    paye = float(f(f"SELECT COALESCE(SUM(montant),0) FROM paiement WHERE reservation_id='{r}' AND statut<>'ECHOUE'"))
    rows = f(f"SELECT COUNT(*),COALESCE(SUM(m.montant),0) FROM remboursement m JOIN paiement p ON p.id=m.paiement_id "
             f"WHERE p.reservation_id='{r}' AND m.statut<>'REFUSE'").split()
    return n, round(paye - float(rows[1]), 2), int(rows[0])


def ensemble(*actions):
    res = [None] * len(actions)
    barriere = threading.Barrier(len(actions))
    def run(i):
        barriere.wait()
        res[i] = actions[i]()
    ts = [threading.Thread(target=run, args=(i,)) for i in range(len(actions))]
    [t.start() for t in ts]; [t.join() for t in ts]
    return res


def publier(key, corps, exchange="campride.events"):
    c, js, _ = d.rmq("POST", f"/exchanges/%2f/{exchange or 'amq.default'}/publish", dict(
        properties=dict(delivery_mode=2, content_type="application/json"), routing_key=key,
        payload=corps if isinstance(corps, str) else json.dumps(corps), payload_encoding="string"))
    return c == 200 and js.get("routed")


def file(name):
    return (d.rmq("GET", f"/queues/%2f/{name}")[1] or {})


d.guard()
for compte in ("membre", "organisateur", "conducteur", "conducteur-suspendu", "administrateur"):
    TOK[compte] = pkce.login(compte)["access_token"]
VEHICULE = creer("vehicules", "conducteur", dict(marque="Test", modele="Fiable", plaque="F" + TAG, places=4))["id"]

d.title("1. Dernière place demandée par deux membres en même temps")
t = trajet(places=1)
codes = ensemble(lambda: reserver(t, "membre"), lambda: reserver(t, "organisateur"))
d.check("Une seule réservation acceptée, l'autre refusée (409)", sorted(c for c, _ in codes) == [201, 409], [c for c, _ in codes])
d.check("Aucune place négative", places(t) == 0)

d.title("2. Même demande rejouée : une réservation, un paiement")
t = trajet()
cle = {"Idempotency-Key": str(uuid.uuid4())}
corps = dict(trajetId=t, nombrePlaces=1)
rejeu = ensemble(*[lambda: api("POST", "reservations", "membre", corps, cle)] * 4)
ids = {js["id"] for c, js in rejeu if c in (200, 201)}
d.check("Quatre envois simultanés, une seule réservation", len(ids) == 1 and all(c in (200, 201) for c, _ in rejeu), [c for c, _ in rejeu])
r = ids.pop()
d.check("Réservation confirmée", attendre(r, "CONFIRMEE"))
d.check("Un seul paiement encaissé", solde(r)[0] == 1)

d.title("3. Remboursement partiel, demandes concurrentes, puis annulation")
paiement = api("GET", f"reservations/{r}/paiement")[1]["id"]
chemin = f"paiements/{paiement}/remboursements"
d.check("Un membre ne peut pas se rembourser lui-même (403)", api("POST", chemin, "membre", dict(montant=1, motif="x"))[0] == 403)
d.check("Remboursement partiel par l'administrateur", api("POST", chemin, "administrateur", dict(montant=4, motif="geste"))[0] == 201)
codes = [c for c, _ in ensemble(*[lambda: api("POST", chemin, "administrateur", dict(montant=5, motif="double"))] * 2)]
d.check("Deux remboursements concurrents de 5 sur 6 restants : un seul", codes.count(201) == 1, codes)
ensemble(*[lambda: api("DELETE", f"reservations/{r}")] * 3)
d.check("Solde restant remboursé, rien de plus", d.wait(40, lambda: solde(r)[1] == 0), solde(r))
compte = solde(r)[2]
publier("reservation.cancelled", dict(eventId=str(uuid.uuid4()), eventType="ReservationCancelled", reservationId=r, tripId=t,
        userId=pkce.claims(TOK["membre"])["sub"], nombrePlaces=1, motif="rejeu"))
time.sleep(4)
d.check("Une annulation rejouée ne rembourse pas deux fois", solde(r)[1] == 0 and solde(r)[2] == compte, solde(r))
d.check("Places rendues une seule fois", places(t) == 3, places(t))

d.title("4. Paiement réussi alors que la place n'est plus retenue")
docker("stop", "payment")
t = trajet()
perdu, expire = reserver(t)[1]["id"], reserver(t)[1]["id"]
d.check("Payment arrêté : les réservations attendent", statut(perdu) == statut(expire) == "EN_ATTENTE_PAIEMENT")
d.sql(f"UPDATE blocage_places SET expire_at=UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE WHERE reservation_id='{perdu}'")
d.sql(f"UPDATE reservation SET expiration_paiement_at=UTC_TIMESTAMP() - INTERVAL 1 MINUTE WHERE id='{expire}'", "booking_db_dev")
d.check("Délai de paiement dépassé : réservation expirée", attendre(expire, "EXPIREE"))
relancer("payment")
d.check("Place perdue après paiement : réservation annulée", attendre(perdu, "ANNULEE"), statut(perdu))
motifs = [h["motif"] for h in api("GET", f"reservations/{perdu}/historique")[1]]
d.check("Historique conservé, motif explicite", "PAIEMENT_REUSSI" in motifs and "PLACE_NON_CONFIRMEE" in motifs, motifs)
d.check("Membre remboursé en totalité, une fois", d.wait(40, lambda: solde(perdu) == (1, 0, 1)), solde(perdu))
d.check("Réservation expirée : rien n'est conservé", d.wait(40, lambda: solde(expire)[1] == 0), solde(expire))
d.check("Toutes les places sont de nouveau libres", d.wait(90, lambda: places(t) == 3), places(t))

d.title("5. Trajet annulé par le conducteur")
t = trajet()
r = reserver(t)[1]["id"]
attendre(r, "CONFIRMEE")
d.check("Annulation du trajet", api("DELETE", f"trajets/{t}", "conducteur")[0] in (200, 204))
d.check("Réservation annulée et remboursée", attendre(r, "ANNULEE") and d.wait(40, lambda: solde(r) == (1, 0, 1)), solde(r))
d.check("Plus aucune réservation possible (409)", reserver(t)[0] == 409)

d.title("6. Sortie : départ d'un participant, puis annulation")
jour = lambda n: str(datetime.date.today() + datetime.timedelta(days=n))
lieu = creer("lieux", "organisateur", dict(nom="Lieu " + TAG, region="Beja", latitude=36.7, longitude=9.2))["id"]
s = creer("sorties", "organisateur", dict(titre="Sortie " + TAG, lieuId=lieu, dateDebut=jour(5), dateFin=jour(6), capaciteMax=5))["id"]
creer(f"sorties/{s}/participations", "membre", {})
b = creer(f"sorties/{s}/besoins-materiel", "organisateur", dict(nom="Lampe", quantiteRequise=2, unite="piece"))["id"]
besoin = lambda: next((x for x in api("GET", f"sorties/{s}/besoins-materiel", "organisateur")[1] or [] if x["id"] == b), {})
creer(f"besoins-materiel/{b}/contributions", "membre", dict(quantiteProposee=2))
d.check("Contribution comptée", besoin().get("quantiteRestante") == 0)
groupe = d.wait(30, lambda: next((g["id"] for g in api("GET", "conversations")[1] if g["sortieId"] == s), None))
d.check("Conversation refusée à un non-participant", api("GET", f"conversations/{groupe}/messages", "conducteur")[0] in (403, 404))
sub = pkce.claims(TOK["membre"])["sub"]
d.check("Le membre quitte la sortie", api("DELETE", f"sorties/{s}/participations/{sub}")[0] == 204)
d.check("Sa contribution est retirée", d.wait(30, lambda: besoin().get("quantiteRestante") == 2), besoin().get("quantiteRestante"))
d.check("Il n'accède plus à la conversation", d.wait(30, lambda: api("GET", f"conversations/{groupe}/messages")[0] in (403, 404)))
d.check("Annulation de la sortie", api("DELETE", f"sorties/{s}", "organisateur")[0] == 204)
d.check("Besoins en matériel annulés", d.wait(30, lambda: besoin().get("statut") == "ANNULE"), besoin().get("statut"))

d.title("7. Droits d'accès")
t = trajet()
r = reserver(t)[1]["id"]
for libelle, methode, chemin, qui, corps, attendus in [
    ("Réservation d'un autre membre", "GET", f"reservations/{r}", "organisateur", None, (403, 404)),
    ("Annulation par un autre membre", "DELETE", f"reservations/{r}", "organisateur", None, (403, 404)),
    ("Paiement d'un autre membre", "GET", f"reservations/{r}/paiement", "organisateur", None, (403, 404)),
    ("Réservations d'un autre membre", "GET", f"utilisateurs/{sub}/reservations", "organisateur", None, (403,)),
    ("Profil d'un autre membre", "GET", f"utilisateurs/{sub}", "organisateur", None, (403,)),
    ("Trajet annulé par un autre membre", "DELETE", f"trajets/{t}", "membre", None, (403,)),
    ("Sortie créée par un simple membre", "POST", "sorties", "membre",
     dict(titre="x", lieuId=lieu, dateDebut=jour(5), dateFin=jour(6), capaciteMax=2), (403,)),
    ("Publication par un conducteur suspendu", "POST", "trajets", "conducteur-suspendu",
     dict(vehiculeId=VEHICULE, depart="a", destination="b", dateDepart=d.future(3), prixParPlace=1, placesTotales=1, etapes=[]), (403,)),
    ("Blocage de places par la Passerelle", "POST", f"trajets/{t}/blocages", "membre", dict(reservationId=r, nombrePlaces=1), (403, 404)),
    ("Réservations sans connexion", "GET", f"reservations/{r}", None, None, (401,)),
]:
    c = api(methode, chemin, qui, corps)[0]
    d.check(f"{libelle} : refusé", c in attendus, c)

d.title("8. RabbitMQ : message illisible et panne du courtier")
avant = file("booking.events.dlq").get("messages", 0)
publier("booking.events", "{illisible", exchange="")
d.check("Message illisible mis de côté, le service continue",
        d.wait(40, lambda: file("booking.events.dlq").get("messages", 0) == avant + 1), file("booking.events.dlq").get("messages"))
docker("stop", "rabbitmq")
c, js = reserver(t)
d.check("Courtier arrêté : la réservation est acceptée et attend", c == 201 and js["statut"] == "EN_ATTENTE_PAIEMENT", c)
relancer("rabbitmq")
d.check("Courtier relancé : paiement et confirmation reprennent seuls", attendre(js["id"], "CONFIRMEE", secs=90), statut(js["id"]))

d.title("9. Carpooling indisponible")
docker("stop", "carpooling")
avant = len(api("GET", f"utilisateurs/{sub}/reservations")[1])
c = reserver(t)[0]
d.check("Réservation refusée proprement (503), aucune trace", c == 503 and len(api("GET", f"utilisateurs/{sub}/reservations")[1]) == avant, c)
relancer("carpooling")
d.check("Le service revenu, on réserve de nouveau", d.wait(90, lambda: reserver(t)[0] == 201, 3))

sys.exit(d.verdict(T0))
