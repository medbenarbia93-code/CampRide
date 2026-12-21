#!/usr/bin/env bash
# Runs tools/role-sync/RoleSync.java with the two things it needs on the class path: Jackson and the MySQL driver,
# both already pinned by the service's pom. Nothing is compiled into the service, nothing is installed.
#   tools/role-sync/rolesync.sh plan --keycloak-url ... (see the README)
# ROLESYNC_CLASSPATH may name the jars yourself (colon separated) to skip Maven.
set -euo pipefail
cd "$(dirname "$0")/../.."
cache=tools/role-sync/.out/classpath.txt
if [ -z "${ROLESYNC_CLASSPATH:-}" ]; then
  if [ ! -s "$cache" ]; then
    mkdir -p tools/role-sync/.out
    mvn -q -B dependency:build-classpath -Dmdep.includeScope=runtime -Dmdep.outputFile="$cache.full" >/dev/null
    tr ':' '\n' < "$cache.full" | grep -E '/(jackson-(core|databind|annotations)|mysql-connector-j)-[^/]*\.jar$' | paste -sd: - > "$cache"
    rm -f "$cache.full"
  fi
  ROLESYNC_CLASSPATH="$(cat "$cache")"
fi
exec java -cp "$ROLESYNC_CLASSPATH" "tools/role-sync/${ROLESYNC_MAIN:-RoleSync}.java" "$@"
