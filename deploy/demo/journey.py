"""Isolated extended demo only. Exercise all seven services through the Gateway."""
import datetime
import os
import time
import uuid
import demolib as demo
import pkce

if os.getenv("DEMO_EXTENDED") != "1" or not pkce.PROJECT.startswith("campride-campride-extended-"):
    raise SystemExit("Use the staged extended.sh journey command")

tag = uuid.uuid4().hex[:8].upper()
tokens = {name: pkce.login(name)["access_token"] for name in ("conducteur","organisateur","membre")}

def api(method, path, who="membre", body=None, expected=200, headers=None):
    status, response, _ = demo.call(method, demo.GW+"/api/"+path, tokens.get(who),body,headers=headers)
    if status != expected:
        raise RuntimeError(f"{method} {path} returned HTTP {status}, expected {expected}")
    return response

def post(path,who,body):
    value = api("POST",path,who,body,201)
    print("Created",path,flush=True)
    return value

def wait(label, condition):
    for _ in range(60):
        if condition():
            print("Verified",label,flush=True)
            return
        time.sleep(1)
    raise RuntimeError("Timeout waiting for "+label)

def notice(title):
    result=api("GET","notifications")
    return any(n["titre"]==title and n["id"] not in previous for n in result["elements"])

def day(n):
    return str(datetime.date.today()+datetime.timedelta(days=n))

api("GET","lieux",None)
previous={n["id"] for n in api("GET","notifications")["elements"]}
place=post("lieux","organisateur",dict(nom="Camp "+tag,region="Tunis",latitude=36.8,longitude=10.2))
outing=post("sorties","organisateur",dict(titre="Camping "+tag,lieuId=place["id"],
             dateDebut=day(4),dateFin=day(6),capaciteMax=8))
oid=outing["id"]
post(f"sorties/{oid}/participations","membre",{})
vehicle=post("vehicules","conducteur",dict(marque="Peugeot",modele="208",plaque=tag+"-A",places=4))
trip=post("trajets","conducteur",dict(vehiculeId=vehicle["id"],sortieId=oid,depart="Tunis-"+tag,
          destination="Sfax-"+tag,dateDepart=demo.future(3),prixParPlace=12.5,placesTotales=3,etapes=[]))
headers={"Idempotency-Key":str(uuid.uuid4())}
request=dict(trajetId=trip["id"],nombrePlaces=1)
booking=api("POST","reservations","membre",request,201,headers)
if api("POST","reservations","membre",request,200,headers)["id"]!=booking["id"]:
    raise RuntimeError("Idempotent replay mismatch")
path="reservations/"+booking["id"]
wait("confirmed reservation",lambda:api("GET",path)["statut"]=="CONFIRMEE")
payment=api("GET",path+"/paiement")
if payment["statut"]!="REUSSI" or payment["montant"]!=12.5:
    raise RuntimeError("Payment mismatch")
api("GET",path+"/paiement","conducteur",expected=404)
wait("payment notification",lambda:notice("Paiement accepté"))
need=post(f"sorties/{oid}/besoins-materiel","organisateur",dict(nom="Tente "+tag,quantiteRequise=2,unite="piece"))
post("besoins-materiel/"+need["id"]+"/contributions","membre",dict(quantiteProposee=1))
def conversation():
    return next((g["id"] for g in api("GET","conversations") if g["sortieId"]==oid),None)
wait("group membership",conversation)
messages="conversations/"+conversation()+"/messages"
message=post(messages,"membre",dict(contenu="Camping "+tag))
if not any(row["id"]==message["id"] for row in api("GET",messages,"organisateur")["elements"]):
    raise RuntimeError("Message missing")
for _ in range(2):
    api("DELETE",path,expected=204)
wait("automatic refund",lambda:api("GET",path+"/paiement")["statut"]=="REMBOURSE")
refunds=api("GET","paiements/"+payment["id"]+"/remboursements")
if len(refunds)!=1 or refunds[0]["montant"]!=12.5:
    raise RuntimeError("Refund mismatch")
wait("seat restoration",lambda:api("GET","trajets/"+trip["id"])["placesDisponibles"]==3)
wait("refund notification",lambda:notice("Remboursement effectué"))
print("Extended journey passed with seeded users")
