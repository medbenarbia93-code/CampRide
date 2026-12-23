# Réglages communs de l'environnement CampRide « demo » (sourcé par les autres scripts, jamais exécuté seul).
# Aucun chemin personnel : tout part de la racine du dépôt, déduite de l'emplacement de ce fichier.
DEMO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$DEMO_DIR/../.." && pwd)"
# Nom du projet Compose : préfixe de TOUS les conteneurs, volumes, réseau et images. Changer DEMO_PROJECT (minuscules,
# chiffres, tirets) donne un environnement entièrement isolé du premier (autres ports : voir ports.env).
# DEMO_EXTENDED=1 (défaut) : application complète (sept services métier, Config Server, web, messagerie de test).
# DEMO_EXTENDED=0 : socle réduit (User, Carpooling, Passerelle), utilisé par validate.py et les démonstrations demo-*.sh.
export DEMO_EXTENDED="${DEMO_EXTENDED:-1}"
if [ "$DEMO_EXTENDED" = 1 ]; then DEMO_PROJECT="${DEMO_PROJECT:-campride-full}"; else DEMO_PROJECT="${DEMO_PROJECT:-campride-core}"; fi
case "$DEMO_PROJECT" in ''|*[!a-z0-9-]*|-*) echo "ERREUR : DEMO_PROJECT invalide (minuscules, chiffres, tirets)" >&2; exit 1 ;; esac
export DEMO_PROJECT COMPOSE_PROJECT_NAME="$DEMO_PROJECT"
M2_VOLUME="${DEMO_M2_VOLUME:-campride-demo-m2}"   # cache Maven du mode docker (cache seulement, partagé, jamais de données)
COMPOSE_FILE_PATH="$DEMO_DIR/compose.yml"
ENV_FILE="$DEMO_DIR/.env"          # mots de passe MySQL/RabbitMQ générés (0600, ignoré par Git)
GEN="$DEMO_DIR/gen"                # realm de développement, graine, identifiants générés (ignoré par Git)
BUILD_DIR="$DEMO_DIR/build"        # jars, seul contexte de build des images (ignoré par Git)
LOG_DIR="$DEMO_DIR/logs"
RUN_DIR="$DEMO_DIR/run"

# Ports : ports.env fournit les valeurs par défaut, une variable d'environnement de même nom l'emporte.
while IFS='=' read -r _k _v; do
  case "$_k" in ''|\#*) continue ;; esac
  [ -z "${!_k:-}" ] && export "$_k=$_v"
done < "$DEMO_DIR/ports.env"
ISSUER="http://localhost:${P_KC}/realms/campride"          # émetteur public, identique dans tous les jetons
ADMIN_SUBJECT=00000000-0000-4000-8000-000000000005          # compte de développement « administrateur »

# Services Spring : nom → dossier du dépôt → jar. Tous viennent de CE dépôt (chemins relatifs).
SERVICES="eureka:Backend/eureka-server user:Backend/user-service carpooling:Backend/carpooling-service gateway:Backend/api-gateway"

if [ "$DEMO_EXTENDED" = 1 ]; then
  [ "$DEMO_PROJECT" != campride-demo ] || { echo "ERREUR : campride-demo est le projet de la démonstration d'origine ; choisir un autre DEMO_PROJECT" >&2; exit 1; }
  SERVICES="$SERVICES payment:Backend/payment-service booking:Backend/booking-service camping:Backend/camping-service communication:Backend/communication-service equipment:Backend/equipment-service config:Backend/config-server"
fi

say() { printf '%s\n' "$*"; }
die() { printf 'ERREUR : %s\n' "$*" >&2; exit 1; }
DC() {
  local files=(-f "$COMPOSE_FILE_PATH")
  if [ "$DEMO_EXTENDED" = 1 ]; then
    files+=(-f "$DEMO_DIR/compose.extra.yml")
    if [ -f "$GEN/booking-service.env" ]; then
      files+=(--env-file "$GEN/booking-service.env")
    fi
  fi
  docker compose -p "$DEMO_PROJECT" --env-file "$ENV_FILE" "${files[@]}" "$@"
}
load_env() { [ -f "$ENV_FILE" ] || die "environnement non initialisé : lancer ./build.sh (ou ./up.sh)"; set -a; . "$ENV_FILE"; set +a; }
mysql_app() { docker exec -i -e MYSQL_PWD="$MYSQL_APP_PASSWORD" "$DEMO_PROJECT-mysql" mysql -ucampride "$@"; }
port_busy() { (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }
# lit un champ JSON sur l'entrée standard : json_get 'expression python sur d'
json_get() { python3 -c "import json,sys; d=json.load(sys.stdin); print($1)" 2>/dev/null; }

# Prérequis : un message clair et l'action à faire, jamais une erreur obscure plus tard.
java_major() { "$1" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -1; }
resolve_java() {  # définit JAVA_BIN (JDK >= 17) : DEMO_JAVA_HOME, JAVA_HOME, java_home macOS, puis PATH
  local c
  for c in "${DEMO_JAVA_HOME:-}" "${JAVA_HOME:-}" "$( [ -x /usr/libexec/java_home ] && /usr/libexec/java_home -v 17 2>/dev/null )"; do
    [ -n "$c" ] && [ -x "$c/bin/javac" ] && [ "$(java_major "$c/bin/java")" -ge 17 ] 2>/dev/null && { JAVA_HOME_RESOLVED="$c"; JAVA_BIN="$c/bin/java"; return 0; }
  done
  if command -v javac >/dev/null 2>&1 && [ "$(java_major java)" -ge 17 ] 2>/dev/null; then JAVA_BIN=java; JAVA_HOME_RESOLVED=""; return 0; fi
  return 1
}
check_prereqs() {  # check_prereqs [build]  : build ajoute JDK + Maven (ou Docker pour compiler)
  local miss=""
  command -v docker >/dev/null 2>&1 || miss="$miss\n  - docker : installer Docker Desktop (macOS/Windows) ou Docker Engine (Linux), https://docs.docker.com/get-docker/"
  if command -v docker >/dev/null 2>&1; then
    docker info >/dev/null 2>&1 || miss="$miss\n  - le démon Docker ne répond pas : démarrer Docker Desktop / le service docker"
    docker compose version >/dev/null 2>&1 || miss="$miss\n  - docker compose v2 (>= 2.17) : mettre à jour Docker"
  fi
  for t in python3 curl openssl; do command -v "$t" >/dev/null 2>&1 || miss="$miss\n  - $t : à installer par le gestionnaire de paquets (brew / apt)"; done
  if [ "${1:-}" = build ] && [ "$BUILD_MODE" = host ]; then
    resolve_java || miss="$miss\n  - JDK 17 : installer un JDK 17 (ex. brew install openjdk@17, apt install openjdk-17-jdk) puis exporter JAVA_HOME ou DEMO_JAVA_HOME ; ou compiler dans Docker : DEMO_BUILD=docker"
    command -v "${DEMO_MVN:-mvn}" >/dev/null 2>&1 || miss="$miss\n  - Maven 3.8+ : installer maven (ex. brew install maven) ou indiquer DEMO_MVN=/chemin/vers/mvn ; ou compiler dans Docker : DEMO_BUILD=docker"
  fi
  [ -z "$miss" ] || { printf 'Prérequis manquants :%b\n' "$miss" >&2; exit 1; }
}
# Mode de compilation : host (JDK + Maven locaux), docker (conteneur maven, rien à installer), auto (host si possible).
BUILD_MODE="${DEMO_BUILD:-auto}"
if [ "$BUILD_MODE" = auto ]; then
  if resolve_java && command -v "${DEMO_MVN:-mvn}" >/dev/null 2>&1; then BUILD_MODE=host; else BUILD_MODE=docker; fi
fi
