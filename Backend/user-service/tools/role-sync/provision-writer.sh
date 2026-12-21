#!/usr/bin/env bash
# DEVELOPMENT ONLY: provisions, enables or disables the fine-grained writer of tools/role-sync on a disposable or
# isolated Keycloak (loopback only). See tools/role-sync/ProvisionWriter.java and the README.
set -euo pipefail
export ROLESYNC_MAIN=ProvisionWriter
exec "$(dirname "$0")/rolesync.sh" "$@"
