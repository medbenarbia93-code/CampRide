"""Bibliothèque commune des démonstrations de présentation (demo-business, demo-concurrency, demo-rabbitmq).
Cible UNIQUEMENT l'environnement conteneurisé campride-demo : ports de ports.env, conteneurs <projet>-*.
N'affiche jamais un jeton, un mot de passe ou un secret."""
import base64, datetime, http.client as hc, json, os, subprocess, sys, time, urllib.error, urllib.parse, urllib.request

D = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, D)
import pkce

C = pkce.CFG
GEN = pkce.GEN
GW = f"http://localhost:{C['P_GATEWAY']}"
CARP = f"http://localhost:{C['P_CARPOOLING']}"
USER = f"http://localhost:{C['P_USER']}"
EUR = f"http://localhost:{C['P_EUREKA']}"
RMQ = f"http://localhost:{C['P_RMQ_UI']}"
KC = pkce.ISSUER
DB = "carpooling_db_dev"
P = pkce.PROJECT + "-"                   # préfixe des conteneurs
W = 80
B, G, R, DM, N = "\033[1m", "\033[32m", "\033[31m", "\033[2m", "\033[0m"
if not sys.stdout.isatty():
    B = G = R = DM = N = ""
CHECKS = []
VERBOSE = True


def envf(p):
    d = {}
    for l in open(p):
        k, _, v = l.strip().partition("=")
        if k:
            d[k] = v.strip().strip("'\"")
    return d


def need_env():
    for f in (os.path.join(D, ".env"), os.path.join(GEN, "credentials.env"), os.path.join(GEN, "booking-service.env")):
        if not os.path.exists(f):
            sys.exit("Environnement non démarré ou non initialisé : lancer d'abord ./up.sh")
    return envf(os.path.join(D, ".env"))


ENV = need_env()


def out(s=""):
    if VERBOSE:
        print(s, flush=True)


def title(s):
    out(f"\n{B}{'─' * W}\n {s}\n{'─' * W}{N}")


def note(s):
    out(f"  {DM}{s}{N}")


def check(label, ok, detail="", ms=None):
    ok = bool(ok)
    CHECKS.append(ok)
    t = f"{ms:>5} ms" if ms is not None else "        "
    out(f"  {G + 'PASS' + N if ok else R + 'FAIL' + N}  {label:<60} {str(detail)[:44]:<44} {t}")
    return ok


def call(method, url, token=None, body=None, basic=None, form=None, timeout=20, headers=None):
    h = {"Accept": "application/json", **(headers or {})}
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


def sql(q, db=DB):
    r = subprocess.run(["docker", "exec", "-i", "-e", "MYSQL_PWD", P + "mysql", "mysql", "-ucampride", "-N", db], input=q,
                       capture_output=True, text=True, env={**os.environ, "MYSQL_PWD": ENV["MYSQL_APP_PASSWORD"]})
    return r.stdout.strip()


def count(table, where="1=1", db=DB):
    try:
        return int(sql(f"SELECT COUNT(*) FROM {table} WHERE {where}", db))
    except ValueError:
        return -1


def rmq(method, path, body=None, timeout=10):
    return call(method, RMQ + "/api" + path, body=body, basic="campride:" + ENV["RABBIT_PASSWORD"], timeout=timeout)


def booking_token():
    b = envf(os.path.join(GEN, "booking-service.env"))
    c, js, _ = call("POST", KC + "/protocol/openid-connect/token", basic=f"{b['BOOKING_CLIENT_ID']}:{b['BOOKING_CLIENT_SECRET']}",
                    form={"grant_type": "client_credentials", "scope": "carpooling.blocages.write"})
    if c != 200:
        sys.exit("Jeton du simulateur Booking indisponible : relancer ./up.sh")
    return js["access_token"]


def guard():
    """Pas de repli silencieux : les ports visés doivent être publiés par les conteneurs <projet>-* sains."""
    want = {C["P_GATEWAY"]: "gateway", C["P_CARPOOLING"]: "carpooling", C["P_EUREKA"]: "eureka", C["P_KC"]: "keycloak",
            C["P_RMQ_UI"]: "rabbitmq", C["P_USER"]: "user-service", C["P_MYSQL"]: "mysql"}
    bad = []
    for port, name in want.items():
        s = subprocess.run(["docker", "inspect", "-f", "{{.State.Health.Status}}", P + name], capture_output=True, text=True).stdout.strip()
        pub = subprocess.run(["docker", "port", P + name], capture_output=True, text=True).stdout
        if s != "healthy" or f":{port}" not in pub:
            bad.append(name)
    if bad:
        sys.exit("Environnement incomplet (" + ", ".join(bad) + ") : lancer ./up.sh. Aucun repli sur un autre environnement.")


def future(days=5):
    return (datetime.datetime.now() + datetime.timedelta(days=days)).replace(microsecond=0, second=0).isoformat()


def wait(secs, fn, step=1.0):
    end = time.time() + secs
    while time.time() < end:
        r = fn()
        if r:
            return r
        time.sleep(step)
    return None


def inspect(name, fmt):
    return subprocess.run(["docker", "inspect", "-f", fmt, P + name], capture_output=True, text=True).stdout.strip()


def verdict(t0, extra=""):
    n, ok = len(CHECKS), sum(CHECKS)
    title("Résumé")
    print(f"  Contrôles : {ok}/{n}   durée totale : {time.time() - t0:.0f} s{extra}")
    allok = n > 0 and ok == n
    print(f"\n  {B}{(G + 'RÉSULTAT : PASS' if allok else R + 'RÉSULTAT : FAIL')}{N}")
    return 0 if allok else 1
