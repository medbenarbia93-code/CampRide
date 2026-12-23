#!/usr/bin/env bash
# État de l'environnement (statuts et compteurs seulement : aucun jeton, aucun mot de passe).
. "$(dirname "${BASH_SOURCE[0]}")/config.sh"
load_env 2>/dev/null || die "environnement non initialisé"
say "Conteneurs (projet $DEMO_PROJECT)"
docker ps -a --filter label=com.docker.compose.project=$DEMO_PROJECT --format '  {{printf "%-34s" .Names}} {{.Status}}' | sort
say "Mémoire / CPU"
docker stats --no-stream --format '  {{printf "%-34s" .Name}} {{.MemUsage}}  {{.CPUPerc}}' $(docker ps -q --filter label=com.docker.compose.project=$DEMO_PROJECT) 2>/dev/null
say "Eureka (adresses annoncées)"
curl -s -H 'Accept: application/json' "http://localhost:$P_EUREKA/eureka/apps" | python3 -c "
import json,sys
try:
    d=json.load(sys.stdin)
    for a in d['applications']['application']:
        for i in a['instance']:
            print('  %-20s %-5s %s:%s' % (a['name'], i['status'], i['hostName'], i['port']['\$']))
except Exception:
    print('  Eureka indisponible')"
say "Keycloak"
echo "  émetteur public conforme : $(curl -s "$ISSUER/.well-known/openid-configuration" | json_get "d['issuer'] == '$ISSUER'")"
say "Passerelle -> recherche publique anonyme : HTTP $(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$P_GATEWAY/api/trajets")"
say "Bases"
dbs="user_db_dev carpooling_db_dev"
[ "$DEMO_EXTENDED" = 1 ] && dbs="$dbs booking_db_dev payment_db_dev camping_db_dev equipment_db_dev communication_db_dev"
for db in $dbs; do echo "  $db : migrations Flyway réussies = $(echo 'SELECT COUNT(*) FROM flyway_schema_history WHERE success=1' | mysql_app -N $db 2>/dev/null)"; done
echo "  profils : $(echo 'SELECT COUNT(*) FROM utilisateur' | mysql_app -N user_db_dev 2>/dev/null) ; administrateur initialisé : $(echo 'SELECT initialise_le IS NOT NULL FROM initialisation_admin WHERE id=1' | mysql_app -N user_db_dev 2>/dev/null)"
