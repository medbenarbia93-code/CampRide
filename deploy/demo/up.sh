#!/usr/bin/env bash
# Démarre tout l'environnement conteneurisé, dans l'ordre, depuis un clone neuf, et prépare les données.
# Peut être relancé sans risque : rien n'est recréé, remis à zéro ni supprimé ; la graine n'ajoute que ce qui manque ;
# l'initialisation de l'administrateur ne s'exécute qu'une fois.
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/config.sh"
T0=$(date +%s)
check_prereqs
"$DEMO_DIR/build.sh" --if-missing
load_env

MEM=$(docker info --format '{{.MemTotal}}')
say "Docker : $((MEM/1048576)) Mo alloués à la VM (environ 2 Go sont nécessaires pour cet environnement)"
[ "$MEM" -ge 3500000000 ] || say "ATTENTION : moins de 3,5 Go alloués à Docker ; augmenter la mémoire dans les réglages de Docker Desktop."
PORTS="$P_MYSQL $P_AMQP $P_RMQ_UI $P_KC $P_EUREKA $P_USER $P_CARPOOLING $P_GATEWAY"
[ "$DEMO_EXTENDED" = 1 ] && PORTS="$PORTS $P_CONFIG $P_MAIL $P_WEB"
for p in $PORTS; do
  if port_busy "$p" && ! docker ps --format '{{.Ports}}' --filter name="$DEMO_PROJECT-" | grep -q ":$p->"; then
    die "le port $p est déjà utilisé par autre chose ; en choisir un autre (ex. P_GATEWAY=28080 ./up.sh) ou le libérer"
  fi
done

say "1/5 Infrastructure : MySQL 8.4, RabbitMQ 3.13, Keycloak 25 (realm de développement), Eureka"
DC up -d --wait --wait-timeout 300 mysql rabbitmq keycloak eureka >/dev/null
if [ "$DEMO_EXTENDED" = 1 ]; then DC up -d --wait --wait-timeout 120 config-server mail >/dev/null; fi

say "2/5 Client de service Booking (idempotent)"
python3 "$DEMO_DIR/provision-booking-client.py" | sed 's/^/    /'

say "3/5 User Service (Flyway), graine de développement, initialisation de l'administrateur"
DC up -d --wait --wait-timeout 300 user-service >/dev/null
mysql_app --init-command="SET @campride_dev_seed='development-database'" user_db_dev < "$GEN/dev-seed.sql" > "$LOG_DIR/seed.log" 2>&1 \
  || die "graine refusée : voir deploy/demo/logs/seed.log"
marker() { [ "$(echo "SELECT initialise_le IS NOT NULL FROM initialisation_admin WHERE id=1" | mysql_app -N user_db_dev 2>/dev/null)" = 1 ]; }
if ! marker; then
  say "    initialisation unique de l'administrateur de développement"
  USER_BOOTSTRAP_ADMIN_SUBJECT="$ADMIN_SUBJECT" DC up -d --wait --wait-timeout 300 --force-recreate --no-deps user-service >/dev/null
  for _ in $(seq 1 30); do marker && break; sleep 2; done
  marker || die "l'initialisation de l'administrateur n'a pas abouti"
  DC up -d --wait --wait-timeout 300 --force-recreate --no-deps user-service >/dev/null     # relancé sans la variable
fi

say "4/5 Carpooling Service et Passerelle"
DC up -d --wait --wait-timeout 300 carpooling-service api-gateway >/dev/null

say "5/5 Enregistrement Eureka et routage de la Passerelle"
expected=3
if [ "$DEMO_EXTENDED" = 1 ]; then
  DC up -d --wait --wait-timeout 300 payment-service communication-service >/dev/null
  DC up -d --wait --wait-timeout 300 booking-service camping-service >/dev/null
  DC up -d --wait --wait-timeout 300 equipment-service >/dev/null
  DC up -d --wait --wait-timeout 120 web >/dev/null
  expected=8
fi
for _ in $(seq 1 30); do
  n=$(curl -s -H 'Accept: application/json' "http://localhost:$P_EUREKA/eureka/apps" | json_get "len(d['applications']['application'])" || echo 0)
  [ "${n:-0}" = "$expected" ] && break; sleep 2
done
# la Passerelle rafraîchit sa vue d'Eureka : attendre qu'elle route réellement vers Carpooling
[ "${n:-0}" = "$expected" ] || die "enregistrement Eureka incomplet ($n sur $expected) : voir ./status.sh"
for _ in $(seq 1 60); do [ "$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$P_GATEWAY/api/trajets")" = 200 ] && break; sleep 2; done
[ "$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$P_GATEWAY/api/trajets")" = 200 ] || die "la Passerelle ne route pas encore vers Carpooling (voir ./status.sh)"
if [ "$DEMO_EXTENDED" = 1 ]; then
  say "Application : http://localhost:$P_WEB   Messagerie de test : http://localhost:$P_MAIL"
fi
say "Environnement prêt en $(( $(date +%s) - T0 )) s — ./status.sh pour l'état, ./validate.py pour les scénarios"
