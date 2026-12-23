"""Extend a fresh local demo import, never a running Keycloak database."""
import copy
import json
import os
from pathlib import Path
import secrets

gen = Path(__file__).resolve().parent / "gen"
path = gen / "campride-dev-realm.json"
realm = json.loads(path.read_text())
clients = {c["clientId"]: c for c in realm["clients"]}
scopes = {s["name"]: s for s in realm["clientScopes"]}

for name in ["booking-service", "payment-service", "camping-service", "communication-service", "equipment-service"]:
    scope = name + "-audience"
    if scope in scopes:
        continue
    audience = copy.deepcopy(scopes["user-service-audience"])
    audience["name"] = scope
    mapper = audience["protocolMappers"][0]
    mapper["name"] = scope
    mapper["config"]["included.client.audience"] = name
    realm["clientScopes"].append(audience)
    clients["campride-web"]["defaultClientScopes"].append(scope)
    # Booking doubles as a service account, provisioned separately by up.sh.
    if name != "booking-service":
        realm["clients"].append(dict(clientId=name, enabled=True, protocol="openid-connect", bearerOnly=True))

for name, target, scope, variable in [
    ("camping-user-reader", "user-service", "users.organizer-verification.read", "CAMPING_USER_SERVICE_CLIENT_SECRET"),
    ("communication-camping-reader", "camping-service", "camping.ownership.read", "COMMUNICATION_CAMPING_CLIENT_SECRET"),
    ("equipment-camping-reader", "camping-service", "camping.participations.read", "EQUIPMENT_CAMPING_CLIENT_SECRET"),
]:
    if name in clients:
        if not (gen / (name + ".env")).exists():
            raise SystemExit("Missing service credentials for " + name)
        continue
    client = copy.deepcopy(clients["carpooling-user-reader"])
    client.update(clientId=name, name=name, secret=secrets.token_urlsafe(32),
                  defaultClientScopes=["basic", target+"-audience"], optionalClientScopes=[scope])
    realm["clients"].append(client)
    realm["clientScopes"].append(dict(name=scope, protocol="openid-connect",
                                          attributes={"include.in.token.scope":"true"}))
    env = gen / (name + ".env")
    with env.open("x") as output:
        os.fchmod(output.fileno(), 0o600)
        output.write(variable + "=" + client["secret"] + "\n")

# Self-service registration: the address is verified by e-mail before the first login, and every new account gets MEMBRE.
realm.update(registrationAllowed=True, verifyEmail=True, resetPasswordAllowed=True, passwordPolicy="length(8)",
             internationalizationEnabled=True, supportedLocales=["fr"], defaultLocale="fr",
             smtpServer={"host": "mail", "port": "1025", "from": "ne-pas-repondre@campride.test",
                         "fromDisplayName": "CampRide", "auth": "false", "ssl": "false", "starttls": "false"},
             defaultRole={"name": "default-roles-campride", "composite": True, "clientRole": False})
if not any(r["name"] == "default-roles-campride" for r in realm["roles"]["realm"]):
    realm["roles"]["realm"].append({"name": "default-roles-campride", "composite": True,
                                     "composites": {"realm": ["MEMBRE"]}})

temp = path.with_suffix(".tmp")
temp.write_text(json.dumps(realm))
temp.replace(path)
