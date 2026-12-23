#!/usr/bin/env python3
"""Aide PKCE locale : code d'autorisation + PKCE S256 avec le client public existant `campride-web`, comme le ferait un
navigateur, pour les comptes de développement générés. Ni « password grant », ni secret client. N'affiche jamais un
jeton ni un mot de passe.

Usage en bibliothèque :  import pkce; jetons = pkce.login("conducteur")      (dict, en mémoire)
En ligne de commande  :  ./pkce.py check <compte>...   affiche le compte, le sujet et les rôles du jeton (pas le jeton)."""
import base64, hashlib, html, json, os, re, secrets, sys, urllib.error, urllib.parse, urllib.request

DEMO_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT = os.environ.get("DEMO_PROJECT", "campride-core" if os.environ.get("DEMO_EXTENDED") == "0" else "campride-full")      # préfixe des conteneurs (voir config.sh)


def config():
    """Ports : ports.env (valeurs par défaut) puis variables d'environnement de même nom."""
    cfg = {}
    for line in open(os.path.join(DEMO_DIR, "ports.env")):
        k, _, v = line.strip().partition("=")
        if k and not k.startswith("#"):
            cfg[k] = os.environ.get(k, v)
    return cfg


CFG = config()
GEN = os.environ.get("DEMO_GEN", os.path.join(DEMO_DIR, "gen"))
ISSUER = os.environ.get("DEMO_ISSUER", f"http://localhost:{CFG['P_KC']}/realms/campride")
KC_URL = ISSUER.split("/realms/")[0]
CLIENT = "campride-web"
REDIRECT = "http://localhost:4200/callback"


def env_file(path):
    out = {}
    for line in open(path):
        k, _, v = line.strip().partition("=")
        if k:
            out[k] = v.strip().strip("'\"")
    return out


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


def login(account, scope="openid"):
    """Connexion type navigateur. Retourne {'access_token', ...} ou lève RuntimeError (sans secret dans le message)."""
    password = env_file(os.path.join(GEN, "credentials.env"))["DEV_USER_PASSWORD"]
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(), _NoRedirect)
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(48)).rstrip(b"=").decode()
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    state = secrets.token_urlsafe(12)
    q = urllib.parse.urlencode({"client_id": CLIENT, "response_type": "code", "scope": scope, "redirect_uri": REDIRECT,
                                "state": state, "code_challenge": challenge, "code_challenge_method": "S256"})
    try:
        page = op.open(f"{ISSUER}/protocol/openid-connect/auth?{q}", timeout=15).read().decode()
    except urllib.error.HTTPError as e:
        raise RuntimeError(f"point d'autorisation : HTTP {e.code}")
    m = re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', page) or re.search(r'action="([^"]+)"[^>]*id="kc-form-login"', page)
    if not m:
        raise RuntimeError("formulaire de connexion introuvable")
    body = urllib.parse.urlencode({"username": account, "password": password, "credentialId": ""}).encode()
    try:
        op.open(urllib.request.Request(html.unescape(m.group(1)), data=body), timeout=15)
        raise RuntimeError("connexion refusée (pas de redirection)")
    except urllib.error.HTTPError as e:
        loc = e.headers.get("Location", "")
        if e.code != 302 or not loc.startswith(REDIRECT):
            raise RuntimeError(f"pas de redirection vers le rappel (HTTP {e.code})")
    qs = urllib.parse.parse_qs(urllib.parse.urlparse(loc).query)
    if qs.get("state", [""])[0] != state or "code" not in qs:
        raise RuntimeError("état incohérent ou code absent")
    data = urllib.parse.urlencode({"grant_type": "authorization_code", "client_id": CLIENT, "code": qs["code"][0],
                                   "redirect_uri": REDIRECT, "code_verifier": verifier}).encode()
    try:
        return json.load(urllib.request.urlopen(f"{ISSUER}/protocol/openid-connect/token", data=data, timeout=15))
    except urllib.error.HTTPError as e:
        raise RuntimeError(f"point de jeton : HTTP {e.code}")


def claims(token):
    p = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(p + "=" * (-len(p) % 4)))


if __name__ == "__main__":
    if len(sys.argv) < 3 or sys.argv[1] != "check":
        sys.exit(__doc__)
    for acc in sys.argv[2:]:
        c = claims(login(acc)["access_token"])
        print(f"{acc:22} sub={c['sub']} aud={c.get('aud')} roles={sorted(r for r in c.get('realm_access', {}).get('roles', []) if r.isupper())}")
