#!/usr/bin/env bash
# Démonstration : panne réelle de RabbitMQ et reprise de l'outbox transactionnel de Carpooling.
# Seul le conteneur campride-demo-rabbitmq est arrêté puis relancé (jamais supprimé), même en cas d'échec ou d'interruption.
exec python3 "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/demo_rabbitmq.py" "$@"
