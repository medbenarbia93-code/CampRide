#!/usr/bin/env python3
"""Validation de l'environnement conteneurisé (projet campride-demo) UNIQUEMENT : chaque appel vise un port publié par un
conteneur campride-demo-* (voir ports.env) ; aucun processus de la machine hôte n'est contacté.
  ./validate.py            scénarios complets (enregistre un état dans run/state.json)
  ./validate.py persist    après stop.sh puis up.sh : données, realm et file ont survécu
N'affiche aucun jeton, mot de passe ou secret."""
import base64, datetime, http.client as hc, json, os, subprocess, sys, threading, time, urllib.error, urllib.parse, urllib.request, uuid

D = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, D)
import pkce

GEN = pkce.GEN
C = pkce.CFG
GW, CARP, EUR, RMQ = (f"http://localhost:{C['P_GATEWAY']}", f"http://localhost:{C['P_CARPOOLING']}", f"http://localhost:{C['P_EUREKA']}",
                      f"http://localhost:{C['P_RMQ_UI']}")
KC_PUBLIC = pkce.ISSUER
os.makedirs(os.path.join(D, "run"), exist_ok=True)
STATE = os.path.join(D, "run", "state.json")
B, G, R, DM, N = "\033[1m", "\033[32m", "\033[31m", "\033[2m", "\033[0m"
if not sys.stdout.isatty():
    B = G = R = DM = N = ""
CHECKS = []


def envf(p):
    d = {}
    for l in open(p):
        k, _, v = l.strip().partition("=")
        if k:
            d[k] = v
    return d


for _f in (os.path.join(D, ".env"), os.path.join(GEN, "booking-service.env")):
    if not os.path.exists(_f):
        sys.exit("environnement non démarré : lancer d'abord ./up.sh")
ENV = envf(os.path.join(D, ".env"))
BOOK = envf(os.path.join(GEN, "booking-service.env"))


def check(label, ok, detail=""):
    CHECKS.append(bool(ok))
    print(f"  {G + 'PASS' + N if ok else R + 'FAIL' + N}  {label:<64} {detail}", flush=True)
    return ok


def title(s):
    print(f"\n{B}== {s}{N}", flush=True)


def call(method, url, token=None, body=None, basic=None, form=None, timeout=20):
    h = {"Accept": "application/json"}
    data = None
    if token:
        h["Authorization"] = "Bearer " + token
    if basic:
        h["Authorization"] = "Basic " + base64.b64encode(basic.encode()).decode()
    if body is not None:
        data = json.dumps(body).encode(); h["Content-Type"] = "application/json"
    if form is not None:
        data = urllib.parse.urlencode(form).encode(); h["Content-Type"] = "application/x-www-form-urlencoded"
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=data, method=method, headers=h), timeout=timeout) as r:
            code, raw = r.status, r.read()
    except urllib.error.HTTPError as e:
        code, raw = e.code, e.read()
    except Exception:
        code, raw = 0, b""
    ms = int((time.perf_counter() - t0) * 1000)
    try:
        js = json.loads(raw) if raw else None
    except ValueError:
        js = None
    return code, js, ms


def sql(db, q):
    r = subprocess.run(["docker", "exec", "-i", "-e", "MYSQL_PWD", pkce.PROJECT + "-mysql", "mysql", "-ucampride", "-N", db], input=q, capture_output=True,
                       text=True, env={**os.environ, "MYSQL_PWD": ENV["MYSQL_APP_PASSWORD"]})
    return r.stdout.strip()


def rmq(method, path, body=None):
    return call(method, RMQ + "/api" + path, body=body, basic="campride:" + ENV["RABBIT_PASSWORD"])


def guard():
    """Pas de repli silencieux : chaque port visé doit être publié par un conteneur campride-demo-*."""
    title("0. Garde-fou : la cible est bien l'environnement conteneurisé")
    want = {C["P_GATEWAY"]: pkce.PROJECT + "-gateway", C["P_CARPOOLING"]: pkce.PROJECT + "-carpooling", C["P_EUREKA"]: pkce.PROJECT + "-eureka",
            C["P_KC"]: pkce.PROJECT + "-keycloak", C["P_RMQ_UI"]: pkce.PROJECT + "-rabbitmq", C["P_USER"]: pkce.PROJECT + "-user-service"}
    ok = True
    for port, name in want.items():
        out = subprocess.run(["docker", "port", name], capture_output=True, text=True).stdout
        ok &= f":{port}" in out
    check("Ports visés publiés par les conteneurs campride-demo-* uniquement", ok)
    names = ("mysql", "rabbitmq", "keycloak", "eureka", "user-service", "carpooling", "gateway")
    health = {n: subprocess.run(["docker", "inspect", "-f", "{{.State.Health.Status}}", pkce.PROJECT + "-" + n], capture_output=True, text=True).stdout.strip() for n in names}
    check("Les 7 conteneurs sont healthy", all(v == "healthy" for v in health.values()), ",".join(k for k, v in health.items() if v != "healthy"))
    return ok


def main():
    t_all = time.time()
    print(f"{B}CampRide — validation de l'environnement conteneurisé (campride-demo){N}")
    if not guard():
        return finish()
    tag = "DEMO" + time.strftime("%H%M%S")

    title("1. Eureka")
    c, js, _ = call("GET", EUR + "/eureka/apps")
    apps = {a["name"]: a["instance"] for a in (js or {}).get("applications", {}).get("application", [])}
    for n, host in (("USER-SERVICE", "user-service"), ("CARPOOLING-SERVICE", "carpooling-service"), ("API-GATEWAY", "api-gateway")):
        up = [i for i in apps.get(n, []) if i["status"] == "UP"]
        check(f"{n} enregistré UP à l'adresse Docker « {host} »", len(up) == 1 and up[0]["hostName"] == host)

    title("2. Authentification Keycloak réelle (PKCE) et émetteur")
    tok, sub = {}, {}
    for acc in ("membre", "conducteur", "conducteur-suspendu"):
        tok[acc] = pkce.login(acc)["access_token"]
        sub[acc] = pkce.claims(tok[acc])["sub"]
    iss = pkce.claims(tok["conducteur"])["iss"]
    check("Connexion PKCE S256 de trois comptes de développement", len(tok) == 3)
    check("Émetteur public des jetons", iss == KC_PUBLIC, iss)
    parts = tok["conducteur"].split(".")
    # NB : modifier « iss » sans re-signer invalide d'abord la signature ; ce test prouve l'intégrité de la signature,
    # il ne prouve PAS à lui seul la validation de l'émetteur.
    forged = ".".join([parts[0], base64.urlsafe_b64encode(json.dumps({**pkce.claims(tok["conducteur"]), "iss": "http://autre.invalide/realms/campride"}).encode()).rstrip(b"=").decode(), parts[2]])
    c, _, _ = call("POST", GW + "/api/vehicules", forged, {"marque": "X", "modele": "Y", "plaque": "Z", "places": 4})
    check("Jeton altéré (charge modifiée, signature d'origine devenue invalide) refusé par la Passerelle", c == 401, f"HTTP {c}")
    c, _, _ = call("POST", CARP + "/api/vehicules", forged, {"marque": "X", "modele": "Y", "plaque": "Z", "places": 4})
    check("… et directement par Carpooling (contrôle d'intégrité de la signature, pas une preuve de validation d'émetteur)", c == 401, f"HTTP {c}")

    title("3. Parcours métier via la Passerelle")
    # file de démonstration (consommateur simulé, pas le Communication Service) liée au RabbitMQ conteneurisé
    q = "campride.demo.validation"
    rmq("DELETE", f"/queues/%2F/{q}")
    rmq("PUT", f"/queues/%2F/{q}", {"durable": True, "auto_delete": False})
    for rk in ("ride.published", "ride.cancelled"):
        rmq("POST", f"/bindings/%2F/e/campride.events/q/{q}", {"routing_key": rk})
    c, _, ms = call("GET", GW + "/api/trajets")
    check("Recherche publique anonyme", c == 200, f"HTTP {c} en {ms} ms")
    c, _, ms = call("POST", GW + "/api/vehicules", None, {"marque": "X", "modele": "Y", "plaque": "Z", "places": 4})
    check("Requête protégée anonyme refusée", c == 401, f"HTTP {c}")
    c, veh, ms = call("POST", GW + "/api/vehicules", tok["conducteur"], {"marque": "Peugeot", "modele": "208 " + tag, "plaque": tag, "places": 4})
    check("Création d'un véhicule par le conducteur actif", c == 201, f"HTTP {c} en {ms} ms")
    date = (datetime.datetime.now() + datetime.timedelta(days=4)).replace(microsecond=0, second=0).isoformat()
    body = lambda dep, places=3: {"vehiculeId": (veh or {}).get("id"), "depart": dep, "destination": "Sfax-" + tag, "dateDepart": date, "prixParPlace": 14.0, "placesTotales": places, "etapes": []}
    c, trip, ms = call("POST", GW + "/api/trajets", tok["conducteur"], body("Tunis-" + tag))
    check("Publication par le conducteur actif (Feign + jeton de service)", c == 201, f"HTTP {c} en {ms} ms")
    tid = (trip or {}).get("id")
    c, lst, _ = call("GET", f"{GW}/api/trajets?depart=Tunis-{tag}")
    check("Recherche publique : le trajet publié est trouvé", c == 200 and any(t["id"] == tid for t in lst or []))
    c, sv, _ = call("POST", GW + "/api/vehicules", tok["conducteur-suspendu"], {"marque": "Renault", "modele": "Clio " + tag, "plaque": tag + "S", "places": 4})
    t0n = sql("carpooling_db_dev", "SELECT COUNT(*) FROM trajet")
    sb = dict(body("Tunis-" + tag + "S"), vehiculeId=(sv or {}).get("id"))
    c, js, ms = call("POST", GW + "/api/trajets", tok["conducteur-suspendu"], sb)
    check("Conducteur suspendu refusé (verdict de User Service)", c == 403 and "non actif" in ((js or {}).get("message") or ""), f"HTTP {c} en {ms} ms")
    check("… aucun trajet créé", sql("carpooling_db_dev", "SELECT COUNT(*) FROM trajet") == t0n)
    c, js, _ = call("GET", f"{GW}/api/utilisateurs/{sub['conducteur']}/vehicules", tok["conducteur"])
    check("Liste des véhicules via la Passerelle (route imbriquée Carpooling)", c == 200 and any(v["id"] == (veh or {}).get("id") for v in js or []))

    title("4. Blocage de la dernière place (simulateur Booking)")
    c, one, _ = call("POST", GW + "/api/trajets", tok["conducteur"], body("Tunis-" + tag + "L", 1))
    lid = (one or {}).get("id")
    bk = call("POST", KC_PUBLIC + "/protocol/openid-connect/token", basic=f"{BOOK['BOOKING_CLIENT_ID']}:{BOOK['BOOKING_CLIENT_SECRET']}",
              form={"grant_type": "client_credentials", "scope": "carpooling.blocages.write"})[1]["access_token"]
    claims = pkce.claims(bk)
    check("Jeton Booking : azp=booking-service, aud=carpooling-service, scope d'écriture", claims.get("azp") == "booking-service" and "carpooling-service" in claims.get("aud", []) and claims.get("scope") == "carpooling.blocages.write")
    rb = {"reservationId": str(uuid.uuid4()), "nombrePlaces": 1}
    c, _, _ = call("POST", f"{GW}/api/trajets/{lid}/blocages", bk, rb)
    check("Jeton Booking valide via la Passerelle : refusé", c == 403, f"HTTP {c}")
    c, _, _ = call("POST", f"{CARP}/api/trajets/{lid}/blocages", tok["membre"], rb)
    check("Utilisateur ordinaire en direct : refusé", c == 403, f"HTTP {c}")
    barrier, res = threading.Barrier(3), {}
    ids = [str(uuid.uuid4()), str(uuid.uuid4())]

    def worker(rid):
        conn = hc.HTTPConnection("localhost", int(C["P_CARPOOLING"]), timeout=30); conn.connect()
        barrier.wait()
        t0 = time.perf_counter()
        conn.request("POST", f"/api/trajets/{lid}/blocages", json.dumps({"reservationId": rid, "nombrePlaces": 1}),
                     {"Authorization": "Bearer " + bk, "Content-Type": "application/json"})
        r = conn.getresponse(); r.read()
        res[rid] = (r.status, (time.perf_counter() - t0) * 1000); conn.close()
    ths = [threading.Thread(target=worker, args=(i,)) for i in ids]
    [t.start() for t in ths]; barrier.wait(); [t.join() for t in ths]
    codes = sorted(v[0] for v in res.values())
    check("Deux requêtes simultanées : un 201 et un 409", codes == [201, 409], f"{codes} en {res[ids[0]][1]:.0f}/{res[ids[1]][1]:.0f} ms")
    row = sql("carpooling_db_dev", f"SELECT places_disponibles, statut FROM trajet WHERE id='{lid}'")
    holds = sql("carpooling_db_dev", f"SELECT COUNT(*) FROM blocage_places WHERE trajet_id='{lid}' AND statut='ACTIF'")
    check("Base : 0 place, trajet COMPLET, un seul blocage actif", row == "0\tCOMPLET" and holds == "1", row.replace("\t", " ") + f", {holds} blocage")

    title("5. Événements RabbitMQ (file de démonstration = consommateur simulé, pas Communication Service)")
    c, _, _ = call("DELETE", f"{GW}/api/trajets/{lid}", tok["conducteur"])
    check("Annulation du trajet d'une place", c == 204)
    sql_ev = lambda: sql("carpooling_db_dev", "SELECT COUNT(*) FROM outbox_event WHERE statut='EN_ATTENTE'")
    end = time.time() + 60
    while time.time() < end and sql_ev() != "0":
        time.sleep(2)
    check("Outbox : plus aucun événement EN_ATTENTE", sql_ev() == "0")
    time.sleep(2)
    msgs = rmq("POST", f"/queues/%2F/{q}/get", {"count": 50, "ackmode": "ack_requeue_false", "encoding": "auto"})[1] or []
    mine = [m for m in msgs if tid in m["payload"] or lid in m["payload"]]
    kinds = sorted(m["routing_key"] for m in mine)
    check("Événements livrés dans la file (published ×2, cancelled ×1)", kinds == ["ride.cancelled", "ride.published", "ride.published"], ", ".join(kinds))
    rmq("DELETE", f"/queues/%2F/{q}")

    title("6. Persistance : état enregistré pour le contrôle après arrêt / redémarrage")
    state = {"trip": tid, "tag": tag, "profiles": sql("user_db_dev", "SELECT COUNT(*) FROM utilisateur"),
             "admin_marker": sql("user_db_dev", "SELECT initialise_le FROM initialisation_admin WHERE id=1"),
             "admins": sql("user_db_dev", "SELECT COUNT(*) FROM attribution_role a JOIN role r ON r.id=a.role_id WHERE r.code='ADMINISTRATEUR'"),
             "trips": sql("carpooling_db_dev", "SELECT COUNT(*) FROM trajet"), "outbox": sql("carpooling_db_dev", "SELECT COUNT(*) FROM outbox_event")}
    json.dump(state, open(STATE, "w"))
    check("État enregistré", True, f"{state['profiles']} profils, {state['trips']} trajets, {state['outbox']} événements outbox")
    return finish(t_all)


def persist():
    print(f"{B}CampRide — contrôle de persistance après arrêt et redémarrage{N}")
    if not guard():
        return finish()
    if not os.path.exists(STATE):
        sys.exit("Aucun état à contrôler : lancer d'abord ./validate.py (il enregistre l'état avant l'arrêt). Le contrôle de persistance consomme cet état.")
    st = json.load(open(STATE))
    title("Données, realm et file")
    c, t, _ = call("GET", f"{GW}/api/trajets/{st['trip']}")
    check("Le trajet publié avant l'arrêt est toujours là (via la Passerelle)", c == 200 and (t or {}).get("statut") == "PUBLIE")
    now = {"profiles": sql("user_db_dev", "SELECT COUNT(*) FROM utilisateur"), "admin_marker": sql("user_db_dev", "SELECT initialise_le FROM initialisation_admin WHERE id=1"),
           "admins": sql("user_db_dev", "SELECT COUNT(*) FROM attribution_role a JOIN role r ON r.id=a.role_id WHERE r.code='ADMINISTRATEUR'"),
           "trips": sql("carpooling_db_dev", "SELECT COUNT(*) FROM trajet"), "outbox": sql("carpooling_db_dev", "SELECT COUNT(*) FROM outbox_event")}
    check("Profils inchangés (graine non dupliquée)", now["profiles"] == st["profiles"], now["profiles"])
    check("Administrateur : même initialisation, aucun second octroi", now["admin_marker"] == st["admin_marker"] and now["admins"] == st["admins"] == "1")
    check("Trajets et événements outbox conservés", now["trips"] == st["trips"] and now["outbox"] == st["outbox"])
    tok = pkce.login("conducteur")["access_token"]
    check("Realm Keycloak conservé : connexion PKCE de nouveau possible", bool(tok))
    c, _, _ = call("POST", KC_PUBLIC + "/protocol/openid-connect/token", basic=f"{BOOK['BOOKING_CLIENT_ID']}:{BOOK['BOOKING_CLIENT_SECRET']}", form={"grant_type": "client_credentials"})
    check("Client simulateur Booking conservé", c == 200)
    c, _, _ = call("POST", GW + "/api/vehicules", tok, {"marque": "Peugeot", "modele": "after", "plaque": "AFTER" + time.strftime("%H%M%S"), "places": 4})
    check("Service pleinement opérationnel après redémarrage (création de véhicule)", c == 201, f"HTTP {c}")
    c, _, _ = call("DELETE", f"{GW}/api/trajets/{st['trip']}", tok)
    check("Nettoyage : trajet de contrôle annulé", c == 204)
    os.remove(STATE)       # l'état est consommé : le contrôle modifie les compteurs, il faut relancer ./validate.py pour le répéter
    return finish()


def finish(t0=None):
    n, ok = len(CHECKS), sum(CHECKS)
    print(f"\n  Contrôles : {ok}/{n}" + (f"   durée : {time.time() - t0:.0f} s" if t0 else ""))
    print(f"  {B}{(G + 'RÉSULTAT : PASS' if ok == n and n else R + 'RÉSULTAT : FAIL')}{N}")
    return 0 if ok == n and n else 1


if __name__ == "__main__":
    sys.exit(persist() if len(sys.argv) > 1 and sys.argv[1] == "persist" else main())
