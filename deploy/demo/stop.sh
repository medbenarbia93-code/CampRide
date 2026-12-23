#!/usr/bin/env bash
# Arrête l'environnement SANS rien supprimer : conteneurs arrêtés (conservés), volumes, bases, realm et identifiants intacts.
#   ./stop.sh            arrête les conteneurs
#   ./stop.sh --remove   supprime aussi les conteneurs arrêtés (docker compose down) ; les volumes ne sont JAMAIS supprimés
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/config.sh"
check_prereqs
load_env
if [ "${1:-}" = "--remove" ]; then DC down; else DC stop; fi
say "environnement arrêté ; volumes conservés : $(docker volume ls -q --filter name="$DEMO_PROJECT" | tr '\n' ' ')"
