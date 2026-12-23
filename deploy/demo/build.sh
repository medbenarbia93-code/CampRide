#!/usr/bin/env bash
# Prépare et (re)compile l'environnement : secrets et realm de développement (une seule fois, conservés ensuite),
# jars Spring Boot compilés depuis CE dépôt, puis les images (l'application Angular est compilée dans la sienne).
#   ./build.sh               tout (recompile les jars)
#   ./build.sh --if-missing  ne compile que ce qui manque (utilisé par up.sh)
#   ./build.sh --check       vérifie seulement les prérequis, ne compile rien
#   ./build.sh --no-images   jars seulement
# Variables : DEMO_BUILD=host|docker|auto, DEMO_JAVA_HOME (JDK 17), DEMO_MVN (binaire Maven).
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/config.sh"
IF_MISSING=0; NO_IMAGES=0; CHECK=0
for a in "$@"; do case "$a" in --if-missing) IF_MISSING=1;; --no-images) NO_IMAGES=1;; --check) CHECK=1;; *) die "option inconnue : $a";; esac; done
check_prereqs build
say "Prérequis OK (compilation : $BUILD_MODE)"
[ "$CHECK" = 1 ] && exit 0
umask 077
mkdir -p "$GEN" "$BUILD_DIR" "$LOG_DIR" "$RUN_DIR"

# 1. Identifiants de CET environnement : générés localement une seule fois, conservés d'un démarrage à l'autre.
if [ ! -f "$ENV_FILE" ]; then
  say "Génération des identifiants de développement (aucun n'est affiché)"
  rm -rf "$GEN"; mkdir -p "$GEN"
  if [ "$BUILD_MODE" = host ]; then
    ( cd "$REPO_ROOT/Backend/user-service" && "$JAVA_BIN" dev/DevEnvironment.java init --out "$GEN" >/dev/null )
  else
    docker image inspect eclipse-temurin:17-jdk >/dev/null 2>&1 || docker pull -q eclipse-temurin:17-jdk >/dev/null
    docker run --rm -u "$(id -u):$(id -g)" -v "$REPO_ROOT/Backend/user-service:/src:ro" -v "$GEN:/out" -w /src \
      eclipse-temurin:17-jdk java dev/DevEnvironment.java init --out /out >/dev/null
  fi
  . "$GEN/credentials.env"
  { echo "MYSQL_ROOT_PASSWORD=$(openssl rand -hex 24)"; echo "MYSQL_APP_PASSWORD=$(openssl rand -hex 24)"
    echo "RABBIT_PASSWORD=$(openssl rand -hex 24)"; echo "DEV_READER_SECRET=$DEV_READER_SECRET"; } > "$ENV_FILE"
fi
chmod 600 "$ENV_FILE"
# gen/ reste PRIVÉ (0700) : aucun autre utilisateur de l'hôte ne peut le traverser ni lire son contenu. Les conteneurs n'ont
# pas besoin de le traverser : compose monte des FICHIERS individuels (le démon Docker les résout, root, avant le démarrage)
# et le conteneur ne voit que le mode du fichier lui-même (0644 pour le realm et mysql-init.sql, qui n'ont pas de secret
# d'infrastructure ; les fichiers sensibles restent 0600 et ne sont jamais montés).
chmod 700 "$GEN"
[ -f "$GEN/campride-dev-realm.json" ] || die "realm de développement absent : supprimer $ENV_FILE et gen/ pour tout regénérer"
cat > "$GEN/mysql-init.sql" <<SQL
-- Premier démarrage d'un volume MySQL vide seulement : les deux bases de développement dédiées (aucun secret ici).
CREATE DATABASE IF NOT EXISTS user_db_dev CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS carpooling_db_dev CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
GRANT ALL PRIVILEGES ON user_db_dev.* TO 'campride'@'%';
GRANT ALL PRIVILEGES ON carpooling_db_dev.* TO 'campride'@'%';
SQL
# lisibles par l'utilisateur non privilégié des conteneurs (le dossier gen/ reste en 0700, donc privé sur l'hôte)
if [ "$DEMO_EXTENDED" = 1 ]; then
  python3 "$DEMO_DIR/extend-realm.py"
  for service in payment booking camping communication equipment; do
    echo "CREATE DATABASE IF NOT EXISTS ${service}_db_dev CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;" >> "$GEN/mysql-init.sql"
    echo "GRANT ALL PRIVILEGES ON ${service}_db_dev.* TO 'campride'@'%';" >> "$GEN/mysql-init.sql"
  done
fi
chmod 644 "$GEN/mysql-init.sql" "$GEN/campride-dev-realm.json"

# 2. Jars : le code de ce dépôt, chemins relatifs, aucune dépendance à un autre dossier de travail.
mvn_build() {  # mvn_build <dossier relatif>
  local dir="$REPO_ROOT/$1"
  if [ "$BUILD_MODE" = host ]; then
    ( cd "$dir" && JAVA_HOME="${JAVA_HOME_RESOLVED:-${JAVA_HOME:-}}" "${DEMO_MVN:-mvn}" -q -B -DskipTests clean package )
  else
    docker image inspect maven:3.9-eclipse-temurin-17 >/dev/null 2>&1 || docker pull -q maven:3.9-eclipse-temurin-17 >/dev/null
    docker volume create "$M2_VOLUME" >/dev/null
    docker run --rm -u 0 -v "$M2_VOLUME":/m2 --entrypoint chown maven:3.9-eclipse-temurin-17 -R "$(id -u):$(id -g)" /m2
    docker run --rm -u "$(id -u):$(id -g)" -e HOME=/tmp -e MAVEN_CONFIG=/tmp/.m2 -e MAVEN_OPTS="-Xmx384m -XX:+UseSerialGC" -v "$REPO_ROOT:/repo" -v "$M2_VOLUME":/m2 -w "/repo/$1" \
      maven:3.9-eclipse-temurin-17 mvn -q -B -Dmaven.repo.local=/m2 -DskipTests clean package
  fi
}
for entry in $SERVICES; do
  name="${entry%%:*}"; rel="${entry#*:}"
  if [ "$IF_MISSING" = 1 ] && [ -f "$BUILD_DIR/$name.jar" ]; then continue; fi
  say "  jar $name  <-  $rel  ($(git -C "$REPO_ROOT" rev-parse --short HEAD 2>/dev/null || echo 'sans git'))"
  mvn_build "$rel" > "$LOG_DIR/build-$name.log" 2>&1 || {
    [ $? = 137 ] && die "compilation de $name interrompue faute de mémoire Docker : ./deploy/demo/stop.sh, puis relancer"
    die "compilation de $name en échec : voir deploy/demo/logs/build-$name.log"
  }
  jar="$(ls "$REPO_ROOT/$rel"/target/*.jar | grep -v '\.original$' | head -1)"
  cp "$jar" "$BUILD_DIR/$name.jar"
done

# 3. Images
if [ "$NO_IMAGES" = 0 ]; then
  missing=0
  images="eureka user-service carpooling-service api-gateway"
  [ "$DEMO_EXTENDED" = 1 ] && images="$images payment-service booking-service camping-service communication-service equipment-service config-server web"
  for img in $images; do docker image inspect "$DEMO_PROJECT/$img:local" >/dev/null 2>&1 || missing=1; done
  if [ "$IF_MISSING" = 0 ] || [ "$missing" = 1 ]; then
    say "Images Docker"
    DC build > "$LOG_DIR/images.log" 2>&1 || die "construction des images en échec : voir deploy/demo/logs/images.log"
  fi
fi
say "Compilation terminée"
