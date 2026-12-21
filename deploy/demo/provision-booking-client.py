#!/usr/bin/env python3
"""Création idempotente du client SIMULATEUR du Booking Service dans le Keycloak de développement LOCAL uniquement.
Client confidentiel, « client credentials » seulement, azp = booking-service, audience carpooling-service, scope optionnel
carpooling.blocages.write, aucun rôle, aucune permission d'administration. Le secret est généré par Keycloak et conservé
dans deploy/demo/gen/booking-service.env (0600, ignoré par Git). N'affiche que ce qui a été fait : ni secret ni jeton."""
import json, os, sys, urllib.parse, urllib.request, urllib.error

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import pkce

KC = pkce.KC_URL
REALM = "campride"
CLIENT = "booking-service"
SCOPE = "carpooling.blocages.write"
AUDIENCE_SCOPE = "carpooling-service-audience"
OUT = os.path.join(pkce.GEN, "booking-service.env")


def env(path):
    d = {}
    for l in open(path):
        k, _, v = l.strip().partition("=")
        if k:
            d[k] = v
    return d


def call(method, path, token=None, body=None, form=None):
    h = {"Accept": "application/json"}
    data = None
    if token:
        h["Authorization"] = "Bearer " + token
    if body is not None:
        data = json.dumps(body).encode(); h["Content-Type"] = "application/json"
    if form is not None:
        data = urllib.parse.urlencode(form).encode(); h["Content-Type"] = "application/x-www-form-urlencoded"
    try:
        with urllib.request.urlopen(urllib.request.Request(KC + path, data=data, method=method, headers=h), timeout=20) as r:
            raw = r.read()
            return r.status, (json.loads(raw) if raw else None), r.headers
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw), e.headers
        except ValueError:
            return e.code, None, e.headers


def main():
    adm = env(os.path.join(pkce.GEN, "keycloak-admin.env"))
    c, js, _ = call("POST", "/realms/master/protocol/openid-connect/token",
                    form={"grant_type": "password", "client_id": "admin-cli", "username": adm["KEYCLOAK_ADMIN"], "password": adm["KEYCLOAK_ADMIN_PASSWORD"]})
    if c != 200:
        sys.exit(f"admin login failed ({c})")
    t = js["access_token"]
    adminp = f"/admin/realms/{REALM}"

    # 1. client scope carrying the authority the internal endpoint requires
    _, scopes, _ = call("GET", adminp + "/client-scopes", t)
    sc = next((s for s in scopes if s["name"] == SCOPE), None)
    if not sc:
        c, _, h = call("POST", adminp + "/client-scopes", t, {"name": SCOPE, "protocol": "openid-connect",
                       "description": "Seat blocking on Carpooling (Booking Service only)",
                       "attributes": {"include.in.token.scope": "true", "display.on.consent.screen": "false"}})
        assert c == 201, f"scope creation failed ({c})"
        _, scopes, _ = call("GET", adminp + "/client-scopes", t)
        sc = next(s for s in scopes if s["name"] == SCOPE)
        print(f"created client scope {SCOPE}")
    aud = next((s for s in scopes if s["name"] == AUDIENCE_SCOPE), None)
    assert aud, "audience scope carpooling-service-audience missing from the realm"

    # 2. the client (confidential, service account only)
    _, found, _ = call("GET", adminp + "/clients?clientId=" + CLIENT, t)
    rep = {"clientId": CLIENT, "name": "Booking Service SIMULATOR (local development only)", "enabled": True,
           "protocol": "openid-connect", "publicClient": False, "serviceAccountsEnabled": True,
           "standardFlowEnabled": False, "implicitFlowEnabled": False, "directAccessGrantsEnabled": False,
           "fullScopeAllowed": False, "bearerOnly": False, "clientAuthenticatorType": "client-secret"}
    if found:
        cid = found[0]["id"]
        c, _, _ = call("PUT", f"{adminp}/clients/{cid}", t, {**found[0], **rep})
        assert c == 204, f"client update failed ({c})"
        print(f"client {CLIENT} already present (settings re-asserted)")
    else:
        c, _, h = call("POST", adminp + "/clients", t, rep)
        assert c == 201, f"client creation failed ({c})"
        cid = h["Location"].rsplit("/", 1)[1]
        print(f"created client {CLIENT}")

    # 3. scopes: audience by default, the write scope only when explicitly requested
    _, dflt, _ = call("GET", f"{adminp}/clients/{cid}/default-client-scopes", t)
    _, opt, _ = call("GET", f"{adminp}/clients/{cid}/optional-client-scopes", t)
    have = {s["name"] for s in dflt} | {s["name"] for s in opt}
    for s in dflt:
        if s["name"] not in ("basic", AUDIENCE_SCOPE):
            call("DELETE", f"{adminp}/clients/{cid}/default-client-scopes/{s['id']}", t)
    for s in opt:
        if s["name"] != SCOPE:
            call("DELETE", f"{adminp}/clients/{cid}/optional-client-scopes/{s['id']}", t)
    if AUDIENCE_SCOPE not in have:
        call("PUT", f"{adminp}/clients/{cid}/default-client-scopes/{aud['id']}", t)
    if SCOPE not in have:
        call("PUT", f"{adminp}/clients/{cid}/optional-client-scopes/{sc['id']}", t)

    # 4. secret: generated by Keycloak, kept outside Git with restrictive permissions
    _, sec, _ = call("GET", f"{adminp}/clients/{cid}/client-secret", t)
    secret = (sec or {}).get("value")
    if not secret:
        _, sec, _ = call("POST", f"{adminp}/clients/{cid}/client-secret", t)
        secret = sec["value"]
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    old = env(OUT).get("BOOKING_CLIENT_SECRET") if os.path.exists(OUT) else None
    if old != secret:
        fd = os.open(OUT, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(f"BOOKING_CLIENT_ID={CLIENT}\nBOOKING_CLIENT_SECRET={secret}\n")
        print("secret stored in deploy/demo/gen/booking-service.env (0600)")
    os.chmod(OUT, 0o600)
    print("booking-service simulator client ready")


if __name__ == "__main__":
    main()
