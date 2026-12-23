#!/usr/bin/env bash
# Démonstration du blocage concurrent de la dernière place.  Usage : ./demo-concurrency.sh [--10]
#   sans option : une exécution détaillée ; --10 : dix manches, sortie compacte.
exec python3 "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/demo_concurrency.py" "$@"
