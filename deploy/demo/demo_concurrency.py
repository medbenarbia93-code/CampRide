#!/usr/bin/env python3
"""Démonstration en direct : blocage concurrent de la dernière place (Carpooling) sur l'environnement conteneurisé.
Le client « booking-service » est un SIMULATEUR (le vrai Booking Service n'existe pas encore). Aucun jeton, mot de passe ou
secret n'est affiché. Données synthétiques, uniques à chaque exécution ; le trajet de démonstration est annulé à la fin.
  ./demo-concurrency.sh        une exécution détaillée          ./demo-concurrency.sh --10    dix manches, sortie compacte"""
import datetime, http.client as hc, json, os, subprocess, sys, threading, time, uuid
import demolib as L
from demolib import (B, G, R, DM, N, C, GW, CARP, check, title, out, note, call, sql, pkce)


def trip_state(tid):
    row = sql(f"SELECT places_disponibles, statut FROM trajet WHERE id='{tid}'").split("\t")
    holds = sql(f"SELECT COUNT(*), COALESCE(SUM(nombre_places),0) FROM blocage_places WHERE trajet_id='{tid}' AND statut='ACTIF'").split("\t")
    total = int(sql(f"SELECT COUNT(*) FROM blocage_places WHERE trajet_id='{tid}'"))
    return {"places": int(row[0]), "statut": row[1], "actifs": int(holds[0]), "places_bloquees": int(holds[1]), "total": total}


def race(tid, bearer, rids):
    """Deux requêtes HTTP réellement simultanées : connexions indépendantes, ouvertes avant la barrière."""
    barrier = threading.Barrier(len(rids) + 1)
    res = {}

    def worker(rid):
        conn = hc.HTTPConnection("localhost", int(C["P_CARPOOLING"]), timeout=30)
        conn.connect()
        body = json.dumps({"reservationId": rid, "nombrePlaces": 1})
        hdr = {"Authorization": "Bearer " + bearer, "Content-Type": "application/json", "Accept": "application/json"}
        barrier.wait()
        t0 = time.perf_counter()
        conn.request("POST", f"/api/trajets/{tid}/blocages", body, hdr)
        r = conn.getresponse()
        raw = r.read()
        res[rid] = (r.status, json.loads(raw) if raw else None, (time.perf_counter() - t0) * 1000)
        conn.close()

    ths = [threading.Thread(target=worker, args=(r,)) for r in rids]
    for t in ths:
        t.start()
    barrier.wait()  # libération simultanée
    for t in ths:
        t.join()
    return res


def one_round(n, total_rounds):
    v = []
    tag = f"CONC{time.strftime('%H%M%S')}{n:02d}"
    conducteur = pkce.login("conducteur")["access_token"]
    membre = pkce.login("membre")["access_token"]
    driver = pkce.claims(conducteur)["sub"]
    bk = L.booking_token()
    info = {}

    title(f"1. Préparation (Passerelle) — manche {n}/{total_rounds}" if total_rounds > 1 else "1. Préparation du scénario via la Passerelle")
    out(f"  Authentification réelle : code d'autorisation + PKCE S256 (client campride-web), compte « conducteur »")
    c, veh, ms = call("POST", GW + "/api/vehicules", conducteur, {"marque": "Peugeot", "modele": "Demo " + tag, "plaque": tag, "places": 4})
    vcheck(v, "Véhicule créé par le conducteur actif", 201, c, int(ms))
    date = (datetime.datetime.now() + datetime.timedelta(days=5)).replace(microsecond=0, second=0).isoformat()
    c, trip, ms = call("POST", GW + "/api/trajets", conducteur, {"vehiculeId": (veh or {}).get("id"), "depart": f"Tunis-{tag}", "destination": f"Sousse-{tag}",
                       "dateDepart": date, "prixParPlace": 18.5, "placesTotales": 1, "etapes": []})
    vcheck(v, "Trajet futur publié (1 seule place)", 201, c, int(ms))
    tid = (trip or {}).get("id")
    if not tid:
        out(f"  {R}Préparation impossible{N}")
        return v, info
    st = trip_state(tid)
    out(f"  Trajet {tid}  {tag}\n  Tunis → Sousse, 18,50 TND/place  |  places disponibles : {st['places']}  |  statut : {st['statut']}  |  blocages : {st['total']}")
    vcheck(v, "Une seule place disponible avant la course", (1, "PUBLIE", 0), (st["places"], st["statut"], st["total"]))

    title("2. Sécurité de l'endpoint interne POST /api/trajets/{id}/blocages")
    out(f"  {DM}Réservé au service Booking : azp=booking-service + scope carpooling.blocages.write.{N}")
    body = {"reservationId": str(uuid.uuid4()), "nombrePlaces": 1}
    url = f"/api/trajets/{tid}/blocages"
    before = trip_state(tid)
    c, _, ms = call("POST", CARP + url, None, body)
    vcheck(v, "Anonyme, direct sur Carpooling", 401, c, int(ms))
    c, _, ms = call("POST", CARP + url, membre, body)
    vcheck(v, "Utilisateur ordinaire (jeton PKCE), direct sur Carpooling", 403, c, int(ms))
    c, _, ms = call("POST", GW + url, bk, body)
    vcheck(v, "Jeton Booking valide via la Passerelle", 403, c, int(ms))
    c, _, ms = call("POST", f"{CARP}/api/trajets/{uuid.uuid4()}/blocages", bk, body)
    vcheck(v, "Jeton Booking direct sur Carpooling : autorisé (trajet inconnu : 404)", 404, c, int(ms))
    vcheck(v, "Requêtes refusées : base de données inchangée", before, trip_state(tid))

    title("3. Course : deux réservations simultanées pour la dernière place")
    out(f"  {DM}Client « booking-service » = SIMULATEUR local (client credentials). Deux connexions HTTP indépendantes,\n  libérées ensemble par une barrière. reservationId différents, 1 place chacun.{N}")
    r1, r2 = str(uuid.uuid4()), str(uuid.uuid4())
    res = race(tid, bk, [r1, r2])
    for i, rid in enumerate((r1, r2), 1):
        c, js, ms = res[rid]
        detail = f"blocageId={js['blocageId']}  prix={js['prixTotal']}" if c == 201 else (js or {}).get("message", "")[:60]
        out(f"  Réservation {i}  {rid[:8]}…  → HTTP {c}  en {ms:>6.1f} ms   {detail}")
    codes = sorted(res[r][0] for r in (r1, r2))
    vcheck(v, "Exactement un HTTP 201 et un HTTP 409", [201, 409], codes)
    winner = next((r for r in (r1, r2) if res[r][0] == 201), None)
    loser = next((r for r in (r1, r2) if res[r][0] == 409), None)
    info["ms"] = sorted(res[r][2] for r in (r1, r2))
    out(f"\n  {B}Réservation gagnante : {winner[:8] + '…' if winner else '—'}{N}")

    title("4. Vérification indépendante en base de données (client MySQL séparé)")
    st = trip_state(tid)
    out(f"  trajet : places_disponibles={st['places']}  statut={st['statut']}\n  blocage_places : {st['total']} ligne(s), {st['actifs']} ACTIF, {st['places_bloquees']} place(s) bloquée(s)")
    vcheck(v, "Places disponibles", 0, st["places"])
    vcheck(v, "Statut du trajet", "COMPLET", st["statut"])
    vcheck(v, "Exactement un blocage actif pour la place contestée", (1, 1, 1), (st["actifs"], st["places_bloquees"], st["total"]))
    held = sql(f"SELECT reservation_id FROM blocage_places WHERE trajet_id='{tid}' AND statut='ACTIF'")
    vcheck(v, "Le blocage appartient à la réservation gagnante", winner, held)
    vcheck(v, "Aucune écriture partielle de la requête perdante", 0, int(sql(f"SELECT COUNT(*) FROM blocage_places WHERE reservation_id='{loser}'")))

    title("5. Idempotence : rejeu de la requête gagnante")
    first = res[winner][1]
    c, again, ms = call("POST", CARP + url, bk, {"reservationId": winner, "nombrePlaces": 1})
    vcheck(v, "Rejeu avec le même reservationId", 200, c, int(ms))
    vcheck(v, "Même blocageId", first["blocageId"], (again or {}).get("blocageId"))
    # La 1re réponse porte des nanosecondes (horloge Linux) ; le rejeu relit la valeur persistée, arrondie par MySQL à la microseconde.
    def close(a_, b_):
        try:
            return abs(datetime.datetime.fromisoformat(a_[:26]) - datetime.datetime.fromisoformat(b_[:26])) <= datetime.timedelta(microseconds=1)
        except Exception:
            return False
    vcheck(v, "Même prix et même expiration (à 1 µs près : précision de la base)", True,
           (again or {}).get("prixTotal") == first["prixTotal"] and close(first["expireAt"], (again or {}).get("expireAt")))
    st2 = trip_state(tid)
    vcheck(v, "Aucun blocage ni décrément supplémentaire", st, st2)

    # nettoyage : le trajet de démonstration est annulé (son blocage ACTIF expire de toute façon après 15 min)
    call("DELETE", f"{GW}/api/trajets/{tid}", conducteur)
    info["tid"] = tid
    return v, info


def vcheck(v, label, expected, actual, ms=None):
    ok = expected == actual
    v.append((label, ok))
    shown = f"= {expected}" if ok and isinstance(expected, (int, str)) and len(str(expected)) <= 12 else ("valeurs identiques" if ok else f"attendu={str(expected)[:14]} obtenu={str(actual)[:14]}")
    L.CHECKS.append(ok)
    out(f"  {G + 'PASS' + N if ok else R + 'FAIL' + N}  {label:<58} {shown:<34} {('%5d ms' % ms) if ms is not None else ''}")
    return ok


def main():
    t_all = time.time()
    rounds = 10 if ("--10" in sys.argv or "--dix" in sys.argv) else 1
    L.VERBOSE = rounds == 1
    L.guard()
    print(f"{B}CampRide — blocage concurrent de la dernière place{N}")
    print(f"{DM}Services réels : Passerelle, Carpooling, User Service, MySQL, Keycloak (conteneurs campride-demo-*).\n"
          f"SIMULÉ : le service Booking (client Keycloak « booking-service »), qui n'est pas encore développé.{N}")
    try:
        subprocess.run([sys.executable, os.path.join(L.D, "provision-booking-client.py")], capture_output=True, check=True, timeout=60)
    except Exception:
        sys.exit("Provisioning du client simulateur impossible")
    results = []
    for n in range(1, rounds + 1):
        v, info = one_round(n, rounds)
        results.append((v, info))
        if rounds > 1:
            ms = info.get("ms", [0, 0])
            fails = [l for l, o in v if not o]
            print(f"  Manche {n:>2}/{rounds}  {G + 'PASS' + N if all(o for _, o in v) else R + 'FAIL' + N}   {len(v)} contrôles   requêtes : {ms[0]:.0f} ms / {ms[1]:.0f} ms" + (f"   ÉCHEC : {fails[0]}" if fails else ""))
    extra = ""
    if rounds > 1:
        allms = [m for _, i in results for m in i.get("ms", [])]
        print(f"\n  Manches réussies : {sum(1 for v, _ in results if all(o for _, o in v))}/{rounds}   |  gagnant unique à chaque manche, aucune place négative")
        print(f"  Temps des requêtes concurrentes : min {min(allms):.0f} ms, médiane {sorted(allms)[len(allms) // 2]:.0f} ms, max {max(allms):.0f} ms")
    L.VERBOSE = True
    sys.exit(L.verdict(t_all))


if __name__ == "__main__":
    main()
