#!/usr/bin/env bash
# Fiabilité de l'application complète : argent, places, pannes et droits d'accès (environ 2 minutes).
# Arrête puis relance trois conteneurs du projet (payment, carpooling, rabbitmq), toujours relancés même en cas d'échec.
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/config.sh"
exec python3 "$DEMO_DIR/demo_fiabilite.py" "$@"
