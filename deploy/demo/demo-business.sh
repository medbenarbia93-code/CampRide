#!/usr/bin/env bash
# Démonstration métier de bout en bout (via la Passerelle).  Usage : ./demo-business.sh [--outage]
#   --outage : ajoute la panne contrôlée du User Service (disjoncteur et reprise automatique).
exec python3 "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/demo_business.py" "$@"
