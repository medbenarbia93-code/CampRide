#!/usr/bin/env python3
"""Démonstration métier de bout en bout sur l'environnement conteneurisé campride-demo, TOUS les appels passant par la
Passerelle. Authentification réelle (code d'autorisation + PKCE S256), véhicules, trajets, droits, refus du conducteur
suspendu, événements. Aucun jeton, mot de passe ou secret n'est affiché ; données synthétiques, étiquetées par exécution,
trajets annulés à la fin.
  ./demo-business.sh            scénarios métier        ./demo-business.sh --outage   ajoute la panne du User Service
SIMULÉS : le Booking Service (client Keycloak) et le consommateur d'événements (file de démonstration)."""
import atexit, signal, subprocess, sys, time
import demolib as L
from demolib import B, G, R, DM, N, C, GW, check, title, note, out, call, sql, count, rmq, pkce, P

TAG = "BIZ" + time.strftime("%H%M%S")
QUEUE = "campride.demo.business"
USER_C = P + "user-service"


def expect(label, expected, actual, ms=None, detail=""):
    ok = expected == actual
    shown = detail or (f"HTTP {actual}" if isinstance(actual, int) and not isinstance(actual, bool) else (f"= {expected}" if ok and len(str(expected)) < 20 else ""))
    if not ok:
        shown = f"attendu={str(expected)[:14]} obtenu={str(actual)[:14]}"
    return check(label, ok, shown, ms)


def msg_has(js, text):
    return text in ((js or {}).get("message") or "")


def trip_body(vid, depart, price=12.5, places=3):
    return {"vehiculeId": vid, "depart": depart, "destination": f"Sfax-{TAG}", "dateDepart": L.future(3), "prixParPlace": price,
            "placesTotales": places, "etapes": []}


def ensure_user_service():
    if L.inspect("user-service", "{{.State.Running}}") != "true":
        subprocess.run(["docker", "start", USER_C], capture_output=True)


def main():
    t_all = time.time()
    outage = "--outage" in sys.argv
    atexit.register(ensure_user_service)
    signal.signal(signal.SIGTERM, lambda *a: sys.exit(130))
    L.guard()
    print(f"{B}CampRide — démonstration métier (run {TAG}, données synthétiques){N}")
    print(f"{DM}Services réels (conteneurs campride-demo-*), tous les appels via la Passerelle. SIMULÉS : Booking (client Keycloak), consommateur d'événements.{N}")

    title("1. Authentification réelle : code d'autorisation + PKCE S256 (client public campride-web)")
    tok, sub = {}, {}
    for acc in ("membre", "conducteur", "conducteur-suspendu"):
        t0 = time.perf_counter()
        try:
            tok[acc] = pkce.login(acc)["access_token"]
            sub[acc] = pkce.claims(tok[acc])["sub"]
            check(f"Connexion PKCE du compte « {acc} »", True, "jeton obtenu (non affiché)", int((time.perf_counter() - t0) * 1000))
        except Exception as e:
            check(f"Connexion PKCE du compte « {acc} »", False, str(e)[:40])
            return L.verdict(t_all)
    pg = call("POST", pkce.ISSUER + "/protocol/openid-connect/token", form={"grant_type": "password", "client_id": "campride-web", "username": "membre", "password": "invalide"})[0]
    check("Le « password grant » reste refusé pour campride-web", pg in (400, 401), f"HTTP {pg}")
    rmq("PUT", f"/queues/%2F/{QUEUE}", {"durable": False, "auto_delete": True})
    for rk in ("ride.published", "ride.cancelled"):
        rmq("POST", f"/bindings/%2F/e/campride.events/q/{QUEUE}", {"routing_key": rk})

    title("2. Points d'accès publics et protégés (via la Passerelle)")
    c, _, ms = call("GET", GW + "/api/trajets")
    expect("Recherche publique de trajets, sans jeton", 200, c, ms)
    v0, t0n, o0n = count("vehicule"), count("trajet"), count("outbox_event")
    c, _, ms = call("POST", GW + "/api/vehicules", None, {"marque": "X", "modele": "Y", "plaque": "T-1", "places": 4})
    expect("Création de véhicule sans jeton", 401, c, ms)
    c, _, ms = call("POST", GW + "/api/vehicules", tok["membre"], {"marque": "X", "modele": "Y", "plaque": "T-1", "places": 4})
    expect("Simple membre : création de véhicule (réservée aux conducteurs)", 403, c, ms)
    c, _, ms = call("POST", GW + "/api/trajets", tok["membre"], trip_body("00000000-0000-4000-8000-0000000000aa", f"Tunis-{TAG}"))
    expect("Simple membre : publication d'un trajet", 403, c, ms)
    check("Aucun véhicule, trajet ni événement écrit par les refus", (v0, t0n, o0n) == (count("vehicule"), count("trajet"), count("outbox_event")))
    c, _, ms = call("POST", GW + "/api/trajets/00000000-0000-4000-8000-0000000000aa/blocages", tok["conducteur"], {"reservationId": "x", "nombrePlaces": 1})
    expect("Point interne de blocage de places via la Passerelle", 403, c, ms)

    title("3. Véhicules (propriété)")
    c, veh, ms = call("POST", GW + "/api/vehicules", tok["conducteur"], {"marque": "Peugeot", "modele": "208 " + TAG, "plaque": TAG + "-A", "places": 4})
    expect("Conducteur actif : création d'un véhicule", 201, c, ms)
    vid = (veh or {}).get("id")
    check("Le véhicule appartient au sujet Keycloak du conducteur", (veh or {}).get("proprietaireId") == sub["conducteur"])
    c, lst, ms = call("GET", f"{GW}/api/utilisateurs/{sub['conducteur']}/vehicules", tok["conducteur"])
    check("Le conducteur liste ses véhicules (le nouveau y figure)", c == 200 and any(v["id"] == vid for v in lst or []), f"HTTP {c}", ms)
    c, js, ms = call("GET", f"{GW}/api/utilisateurs/{sub['conducteur']}/vehicules", tok["membre"])
    expect("Un autre utilisateur ne peut pas lister ces véhicules", 403, c, ms)
    check("… refus pour propriété, pas pour rôle", msg_has(js, "proprietaire"))
    c, sveh, ms = call("POST", GW + "/api/vehicules", tok["conducteur-suspendu"], {"marque": "Renault", "modele": "Clio " + TAG, "plaque": TAG + "-S", "places": 4})
    expect("Conducteur suspendu : son véhicule (seul le rôle est requis)", 201, c, ms)
    svid = (sveh or {}).get("id")

    title("4. Trajets : publication, recherche, modification, annulation")
    n0 = count("trajet")
    c, trip, ms = call("POST", GW + "/api/trajets", tok["conducteur"], trip_body(vid, f"Tunis-{TAG}"))
    expect("Publication d'un trajet futur (vérification du conducteur auprès de User Service)", 201, c, ms)
    tid = (trip or {}).get("id")
    st = sql(f"SELECT statut, conducteur_id FROM trajet WHERE id='{tid}'").split("\t")
    check("Trajet créé en base : statut PUBLIE, conducteur = sujet du jeton", (count("trajet"), st[0], st[-1]) == (n0 + 1, "PUBLIE", sub["conducteur"]), "PUBLIE")
    check("Un événement ride.published dans l'outbox", count("outbox_event", f"aggregate_id='{tid}' AND routing_key='ride.published'") == 1)
    c, js, ms = call("GET", f"{GW}/api/trajets?depart=Tunis-{TAG}")
    check("La recherche publique trouve le trajet", c == 200 and any(t["id"] == tid for t in js or []), f"HTTP {c}", ms)
    c, _, ms = call("GET", f"{GW}/api/trajets/{tid}")
    expect("Consultation publique du trajet", 200, c, ms)
    c, _, ms = call("PATCH", f"{GW}/api/trajets/{tid}", tok["conducteur"], {"prixParPlace": 15.5})
    expect("Le conducteur modifie son trajet (prix 15,5)", 200, c, ms)
    check("… nouveau prix visible publiquement", float((call("GET", f"{GW}/api/trajets/{tid}")[1] or {}).get("prixParPlace", 0)) == 15.5)
    c, js, ms = call("PATCH", f"{GW}/api/trajets/{tid}", tok["conducteur-suspendu"], {"prixParPlace": 1})
    expect("Un autre conducteur ne peut pas modifier ce trajet", 403, c, ms)
    check("… refus : il n'en est pas le conducteur", msg_has(js, "Seul le conducteur du trajet"))
    c, js, ms = call("DELETE", f"{GW}/api/trajets/{tid}", tok["conducteur-suspendu"])
    expect("Un autre conducteur ne peut pas l'annuler", 403, c, ms)
    check("… trajet inchangé (PUBLIE, 15,50)", sql(f"SELECT CONCAT(statut,'/',prix_par_place) FROM trajet WHERE id='{tid}'") == "PUBLIE/15.50")

    title("5. Conducteur suspendu : publication refusée")
    t1, o1 = count("trajet"), count("outbox_event")
    c, js, ms = call("POST", GW + "/api/trajets", tok["conducteur-suspendu"], trip_body(svid, f"Tunis-{TAG}-S"))
    expect("Le conducteur suspendu ne peut pas publier", 403, c, ms)
    check("… verdict de User Service : compte non actif", msg_has(js, "non actif"))
    check("… ni trajet ni événement créés", (t1, o1) == (count("trajet"), count("outbox_event")))

    title("6. Événements RabbitMQ (file de démonstration SIMULANT un consommateur, pas Communication)")
    ok = L.wait(30, lambda: count("outbox_event", f"aggregate_id='{tid}' AND statut='ENVOYE'") == 1)
    check("Événement du trajet marqué ENVOYE par le planificateur de l'outbox", ok)
    msgs = rmq("POST", f"/queues/%2F/{QUEUE}/get", {"count": 50, "ackmode": "ack_requeue_false", "encoding": "auto"})[1] or []
    check("ride.published reçu dans la file de démonstration", len([m for m in msgs if tid in m.get("payload", "")]) == 1)
    c, _, ms = call("DELETE", f"{GW}/api/trajets/{tid}", tok["conducteur"])
    expect("Le conducteur annule son trajet", 204, c, ms)
    check("… statut ANNULE et un événement ride.cancelled",
          sql(f"SELECT statut FROM trajet WHERE id='{tid}'") == "ANNULE" and count("outbox_event", f"aggregate_id='{tid}' AND routing_key='ride.cancelled'") == 1)
    c, js, ms = call("GET", f"{GW}/api/trajets?depart=Tunis-{TAG}")
    check("… le trajet annulé n'apparaît plus dans la recherche", not any(t["id"] == tid for t in js or []), f"HTTP {c}", ms)

    title("7. Service-à-service : Eureka et compte de service")
    c, _, ms = call("GET", f"{L.EUR}/eureka/apps/USER-SERVICE")
    expect("Eureka référence USER-SERVICE (nom résolu par le client Feign de Carpooling)", 200, c, ms)
    cred = L.envf(f"{L.GEN}/credentials.env")
    svc = call("POST", pkce.ISSUER + "/protocol/openid-connect/token", basic="carpooling-user-reader:" + cred["DEV_READER_SECRET"],
               form={"grant_type": "client_credentials", "scope": "users.driver-verification.read"})
    expect("Jeton de service du client carpooling-user-reader", 200, svc[0], svc[2])
    stok = (svc[1] or {}).get("access_token")
    c, js, ms = call("GET", f"{L.USER}/api/utilisateurs/{sub['conducteur']}", stok)
    check("Consultation machine du conducteur actif", (c, (js or {}).get("statut")) == (200, "ACTIF"), "ACTIF", ms)
    c, js, ms = call("GET", f"{L.USER}/api/utilisateurs/{sub['conducteur-suspendu']}", stok)
    check("Consultation machine du conducteur suspendu", (c, (js or {}).get("statut")) == (200, "SUSPENDU"), "SUSPENDU", ms)
    c, _, ms = call("GET", f"{L.USER}/api/utilisateurs/{sub['conducteur']}", tok["membre"])
    expect("Le jeton d'un membre ne peut pas faire cette consultation machine", 403, c, ms)

    if outage:
        run_outage(tok, vid)
    rmq("DELETE", f"/queues/%2F/{QUEUE}")
    sys.exit(L.verdict(t_all))


def run_outage(tok, vid):
    title("8. Panne contrôlée du User Service : disjoncteur et reprise automatique")
    note(f"Seul le conteneur {USER_C} est arrêté puis relancé (jamais supprimé), même en cas d'échec.")
    c, keep, _ = call("POST", GW + "/api/trajets", tok["conducteur"], trip_body(vid, f"Tunis-{TAG}-KEEP"))
    keep_id = (keep or {}).get("id")
    check("Préparation : un trajet publié existe avant la panne", c == 201, f"HTTP {c}")
    subprocess.run(["docker", "stop", USER_C], capture_output=True, timeout=90)
    check("User Service arrêté", L.inspect("user-service", "{{.State.Running}}") == "false")
    t0n, o0n = count("trajet"), count("outbox_event")
    for i in range(1, 8):
        c, js, ms = call("POST", GW + "/api/trajets", tok["conducteur"], trip_body(vid, f"Tunis-{TAG}-OUT{i}"))
        expect(f"Publication n°{i} pendant la panne : refus propre", 503, c, ms, "disjoncteur ouvert après 5 échecs" if i == 6 else f"HTTP {c}")
    check("Aucun trajet ni événement partiel créé pendant la panne", (t0n, o0n) == (count("trajet"), count("outbox_event")))
    c, _, ms = call("GET", GW + "/api/trajets")
    expect("La recherche publique reste opérationnelle", 200, c, ms)
    c, _, ms = call("GET", f"{GW}/api/trajets/{keep_id}")
    expect("La consultation publique reste opérationnelle", 200, c, ms)
    t0 = time.time()
    subprocess.run(["docker", "start", USER_C], capture_output=True, timeout=90)
    ok = L.wait(120, lambda: L.inspect("user-service", "{{.State.Health.Status}}") == "healthy", 2)
    check("Le même conteneur User Service redémarre et devient sain", ok is not None, f"{time.time() - t0:.0f} s")
    reg = L.wait(60, lambda: call("GET", f"{L.EUR}/eureka/apps/USER-SERVICE")[0] == 200, 2)
    check("User Service s'enregistre de nouveau dans Eureka", reg is not None, f"{time.time() - t0:.0f} s")
    tok2 = pkce.login("conducteur")["access_token"]
    first, recovered, rid, n = None, False, None, 0
    end = time.time() + 150
    while time.time() < end:
        n += 1
        c, js, ms = call("POST", GW + "/api/trajets", tok2, trip_body(vid, f"Tunis-{TAG}-REC"))
        first = first or (c, ms)
        if c == 201:
            recovered, rid = True, js["id"]
            break
        time.sleep(3)
    check("La publication réussit de nouveau (reprise automatique, sans intervention)", recovered, f"après {n} essai(s) ; 1er : HTTP {first[0]}", ms)
    if rid:
        call("DELETE", f"{GW}/api/trajets/{rid}", tok2)
    call("DELETE", f"{GW}/api/trajets/{keep_id}", tok2)
    check("Eureka, User Service et Carpooling de nouveau en bonne santé",
          tuple((call("GET", f"http://localhost:{p}/actuator/health")[1] or {}).get("status") for p in (C["P_EUREKA"], C["P_USER"], C["P_CARPOOLING"])) == ("UP",) * 3)


if __name__ == "__main__":
    main()
