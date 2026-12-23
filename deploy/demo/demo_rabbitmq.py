#!/usr/bin/env python3
"""Démonstration en direct : panne réelle de RabbitMQ et reprise de l'outbox transactionnel de Carpooling
(environnement conteneurisé campride-demo). La file « campride.demo.outbox » simule un CONSOMMATEUR : ce n'est PAS le
Communication Service. Seul le conteneur campride-demo-rabbitmq est arrêté puis redémarré (jamais supprimé ni recréé), même
en cas d'échec ou d'interruption. Aucun jeton, mot de passe ou secret n'est affiché. Données synthétiques."""
import atexit, json, signal, socket, subprocess, sys, time
import demolib as L
from demolib import B, G, R, DM, N, C, GW, check, title, note, out, call, sql, rmq, pkce, P

RABBIT = P + "rabbitmq"
QUEUE = "campride.demo.outbox"


def info(s):
    out("  " + s)


def rabbit_up():
    return rmq("GET", "/overview", timeout=4)[0] == 200


def amqp_open():
    try:
        socket.create_connection(("localhost", int(C["P_AMQP"])), timeout=2).close()
        return True
    except OSError:
        return False


def running(name="rabbitmq"):
    return L.inspect(name, "{{.State.Running}}") == "true"


def ensure_rabbit():
    """Filet de sécurité : le même conteneur est toujours relancé."""
    if not running():
        subprocess.run(["docker", "start", RABBIT], capture_output=True)


def on_signal(signum, frame):
    raise SystemExit(130)


def events(tid):
    rows = sql("SELECT id,event_id,routing_key,statut,attempts,IFNULL(claimed_by,''),next_attempt_at,IFNULL(LEFT(last_error,200),''),"
               f"IFNULL(published_at,''),payload FROM outbox_event WHERE aggregate_id='{tid}' ORDER BY id")
    res = []
    for line in filter(None, rows.split("\n")):
        f = line.split("\t")
        res.append(dict(id=int(f[0]), event_id=f[1], rk=f[2], statut=f[3], attempts=int(f[4]), claimed=f[5], next=f[6], err=f[7], pub=f[8], payload=f[9]))
    return res


def main():
    t_script = time.time()
    signal.signal(signal.SIGINT, on_signal)
    signal.signal(signal.SIGTERM, on_signal)
    atexit.register(ensure_rabbit)
    print(f"{B}CampRide — panne de RabbitMQ et reprise de l'outbox transactionnel{N}")
    print(f"{DM}Services réels (conteneurs campride-demo-*). SIMULÉ : le consommateur (file de démonstration) ; ce n'est PAS le Communication Service.{N}")
    ensure_rabbit()
    wait_ready = L.wait(90, rabbit_up, 2)
    L.guard()

    title("1. État initial de l'infrastructure")
    for name, port in (("Passerelle", C["P_GATEWAY"]), ("Eureka", C["P_EUREKA"]), ("User Service", C["P_USER"]), ("Carpooling", C["P_CARPOOLING"])):
        st = (call("GET", f"http://localhost:{port}/actuator/health")[1] or {}).get("status")
        check(f"{name} (port {port})", st == "UP", st or "indisponible")
    check("MySQL (base carpooling_db_dev)", sql("SELECT 1") == "1")
    check("RabbitMQ (API de gestion)", rabbit_up())
    if not all(L.CHECKS):
        info(f"{R}Infrastructure incomplète : lancer ./up.sh{N}")
        return L.verdict(t_script)
    carp_started = L.inspect("carpooling", "{{.State.StartedAt}}")
    carp_restarts = L.inspect("carpooling", "{{.RestartCount}}")
    rmq_started0 = L.inspect("rabbitmq", "{{.State.StartedAt}}")

    rmq("DELETE", f"/queues/%2F/{QUEUE}")
    rmq("PUT", f"/queues/%2F/{QUEUE}", {"durable": True, "auto_delete": False})
    for rk in ("ride.published", "ride.cancelled"):
        rmq("POST", f"/bindings/%2F/e/campride.events/q/{QUEUE}", {"routing_key": rk})
    q = rmq("GET", f"/queues/%2F/{QUEUE}")[1] or {}
    check("File de démonstration durable, liée à campride.events", q.get("durable") is True, "ride.published + ride.cancelled")

    tag = "RMQ" + time.strftime("%H%M%S")
    conducteur = pkce.login("conducteur")["access_token"]
    c, veh, ms = call("POST", GW + "/api/vehicules", conducteur, {"marque": "Peugeot", "modele": "Demo " + tag, "plaque": tag, "places": 4})
    check("Conducteur actif authentifié (PKCE), véhicule créé", c == 201, f"HTTP {c}", ms)
    info(f"{DM}Événements d'une exécution antérieure encore en attente : {count_other('none')} (ignorés : repérés par identifiant de trajet){N}")

    title("2. Panne réelle de RabbitMQ")
    t_stop = time.time()
    subprocess.run(["docker", "stop", RABBIT], capture_output=True, timeout=90)
    down = L.wait(20, lambda: not amqp_open() and not rabbit_up(), 1)
    check(f"Conteneur {RABBIT} arrêté (jamais supprimé)", not running())
    check("RabbitMQ réellement indisponible (AMQP et gestion)", down is not None, "connexions refusées")
    hc = (call("GET", f"http://localhost:{C['P_CARPOOLING']}/actuator/health/liveness")[1] or {}).get("status")
    info(f"{DM}Vivacité de Carpooling pendant la panne : {hc} (le service reste en marche, il n'est pas redémarré){N}")

    title("3. Continuité métier : publication et annulation pendant la panne")
    c, trip, ms = call("POST", GW + "/api/trajets", conducteur, {"vehiculeId": (veh or {}).get("id"), "depart": f"Tunis-{tag}", "destination": f"Sfax-{tag}",
                       "dateDepart": L.future(6), "prixParPlace": 21.0, "placesTotales": 3, "etapes": []})
    check("Publication du trajet via la Passerelle malgré la panne", c == 201, f"HTTP {c}", ms)
    tid = (trip or {}).get("id")
    if not tid:
        return L.verdict(t_script)
    info(f"Trajet {tid}  ({tag})")
    check("Trajet persisté (statut PUBLIE)", sql(f"SELECT statut FROM trajet WHERE id='{tid}'") == "PUBLIE")
    c, lst, ms = call("GET", f"{GW}/api/trajets?depart=Tunis-{tag}")
    check("Recherche publique toujours disponible, trajet trouvé", c == 200 and any(t["id"] == tid for t in lst or []), f"HTTP {c}", ms)
    pub = next((e for e in events(tid) if e["rk"] == "ride.published"), None)
    check("Événement RidePublished enregistré dans l'outbox", pub is not None, f"eventId={pub['event_id'][:8]}…" if pub else "")
    if not pub:
        return L.verdict(t_script)

    info(f"{DM}Attente d'une vraie tentative d'envoi (planificateur automatique toutes les 5 s)…{N}")
    failed = L.wait(45, lambda: next((e for e in events(tid) if e["rk"] == "ride.published" and e["attempts"] >= 1 and not e["claimed"] and e["err"]), None), 1)
    check("Une tentative réelle d'envoi a échoué", failed is not None, f"tentatives={failed['attempts']}" if failed else "")
    if failed:
        check("Événement toujours EN_ATTENTE, réclamation libérée", failed["statut"] == "EN_ATTENTE" and failed["claimed"] == "")
        d = float(sql(f"SELECT TIMESTAMPDIFF(MICROSECOND, UTC_TIMESTAMP(6), '{failed['next']}')/1000000") or 0)
        check("Prochaine tentative planifiée (recul exponentiel)", d > -1, f"dans {max(d, 0):.0f} s")
    logs = subprocess.run(["docker", "logs", P + "carpooling"], capture_output=True, text=True)
    n_log = (logs.stdout + logs.stderr).count(pub["event_id"])
    info(f"{DM}Journal du conteneur Carpooling : {n_log} ligne(s) mentionnent cet eventId (échec d'envoi tracé){N}")

    c, _, ms = call("DELETE", f"{GW}/api/trajets/{tid}", conducteur)
    check("Annulation du même trajet, RabbitMQ toujours arrêté", c == 204, f"HTTP {c}", ms)
    check("Trajet ANNULE", sql(f"SELECT statut FROM trajet WHERE id='{tid}'") == "ANNULE")
    can = next((e for e in events(tid) if e["rk"] == "ride.cancelled"), None)
    check("Événement RideCancelled enregistré dans l'outbox", can is not None, f"eventId={can['event_id'][:8]}…" if can else "")
    info(f"{DM}Attente d'une seconde tentative de RidePublished (le RideCancelled ne doit pas la doubler)…{N}")
    second = L.wait(60, lambda: next((e for e in events(tid) if e["rk"] == "ride.published" and e["attempts"] >= 2 and not e["claimed"]), None), 1)
    ev = events(tid)
    pub = next(e for e in ev if e["rk"] == "ride.published")
    can = next((e for e in ev if e["rk"] == "ride.cancelled"), None)
    check("RidePublished retenté (≥ 2 tentatives)", second is not None, f"tentatives={pub['attempts']}")
    check("Ordre par trajet : RideCancelled jamais tenté avant RidePublished", can is not None and can["attempts"] == 0 and can["statut"] == "EN_ATTENTE",
          f"tentatives={can['attempts'] if can else '?'}")
    out(f"\n  {B}Outbox pendant la panne{N}")
    for e in ev:
        out(f"    #{e['id']:<5} {e['rk']:<15} {e['statut']:<10} tentatives={e['attempts']}  eventId={e['event_id'][:8]}…")
    sent = {e["event_id"]: e for e in ev}

    title("4. Reprise automatique (aucun redémarrage de service, aucune intervention en base)")
    t_start = time.time()
    subprocess.run(["docker", "start", RABBIT], capture_output=True, timeout=90)
    ok = L.wait(150, rabbit_up, 2)
    t_healthy = time.time()
    check("Même conteneur redémarré, RabbitMQ de nouveau sain", ok is not None, f"{t_healthy - t_start:.0f} s")
    qq = rmq("GET", f"/queues/%2F/{QUEUE}")
    check("La file durable a survécu au redémarrage", qq[0] == 200 and (qq[1] or {}).get("durable") is True)
    info(f"{DM}Attente de l'envoi automatique par l'outbox (recul exponentiel, délai borné à 240 s)…{N}")
    done = L.wait(240, lambda: len(events(tid)) == 2 and all(e["statut"] == "ENVOYE" for e in events(tid)), 1)
    t_done = time.time()
    ev = events(tid)
    check("Les deux événements sont ENVOYE", done is not None, f"{t_done - t_healthy:.0f} s après le retour de RabbitMQ")
    check("Carpooling n'a pas été redémarré (même conteneur, même démarrage)",
          L.inspect("carpooling", "{{.State.StartedAt}}") == carp_started and L.inspect("carpooling", "{{.RestartCount}}") == carp_restarts,
          f"redémarrages={carp_restarts}")
    # l'API de gestion rafraîchit sa liste de connexions avec un léger retard : attendre au lieu de lire immédiatement
    conns = L.wait(40, lambda: rmq("GET", "/connections")[1], 2) or []
    check("Carpooling s'est reconnecté automatiquement à RabbitMQ", len(conns) >= 1, f"{len(conns)} connexion(s) AMQP")
    time.sleep(6)
    msgs = []
    for _ in range(10):
        got = rmq("POST", f"/queues/%2F/{QUEUE}/get", {"count": 100, "ackmode": "ack_requeue_false", "encoding": "auto"})[1] or []
        msgs += got
        if len(got) < 100:
            break
    mine = [m for m in msgs if tid in m.get("payload", "")]
    ids = [m["properties"].get("message_id") for m in mine]
    check("Les deux événements sont arrivés dans la file", set(ids) == set(sent), f"{len(mine)} message(s) reçu(s)")
    order = [m["routing_key"] for m in mine]
    check("Ordre par trajet : RidePublished avant RideCancelled", order[:2] == ["ride.published", "ride.cancelled"], " → ".join(order))
    check("eventId d'origine conservés (message_id = eventId de l'outbox)", all(i in sent for i in ids) and len(set(ids)) == len(sent))
    check("Charges utiles identiques à celles de l'outbox", all(sent[m["properties"]["message_id"]]["payload"] == m["payload"] for m in mine if m["properties"].get("message_id") in sent))
    info(f"{DM}Doublons : {len(mine) - len(set(ids))} (livraison au moins une fois ; le consommateur doit rester idempotent){N}")
    pubd = {e["rk"]: e["pub"] for e in ev}
    check("published_at : RidePublished envoyé avant RideCancelled", pubd.get("ride.published", "z") <= pubd.get("ride.cancelled", ""))

    title("5. État final en base de données")
    for e in ev:
        out(f"    #{e['id']:<5} {e['rk']:<15} {e['statut']:<8} tentatives={e['attempts']:<3} published_at={e['pub'][:19]}  eventId={e['event_id'][:8]}…")
    check("Trajet ANNULE, 2 événements ENVOYE, aucun EN_ATTENTE pour ce trajet",
          sql(f"SELECT statut FROM trajet WHERE id='{tid}'") == "ANNULE" and [e["statut"] for e in ev] == ["ENVOYE", "ENVOYE"])
    rmq("DELETE", f"/queues/%2F/{QUEUE}")
    info(f"{DM}Nettoyage : seule la file de démonstration a été supprimée{N}")
    return L.verdict(t_script, f"   (RabbitMQ arrêté {t_start - t_stop:.0f} s, retour en ligne {t_healthy - t_start:.0f} s)")


def count_other(tid):
    return L.count("outbox_event", f"statut='EN_ATTENTE' AND aggregate_id<>'{tid}'")


if __name__ == "__main__":
    try:
        code = main()
    finally:
        ensure_rabbit()
    sys.exit(code)
