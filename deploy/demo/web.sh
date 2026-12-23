#!/usr/bin/env bash
# Build in the temporary snapshot only. The original Angular worktree stays unchanged.
set -euo pipefail
cd "$(dirname "$0")"
[[ "${DEMO_PROJECT:-}" == campride-campride-extended-* ]] || exit 1
web() { docker compose -p "$DEMO_PROJECT-web" -f compose.web.yml "$@"; }
if [ "${1:-}" = stop ]; then web stop; exit; fi
(
  cd ../../Frontend/campride-frontend
  export NG_CLI_ANALYTICS=false NG_BUILD_MAX_WORKERS=2
  npm ci --no-fund --no-audit
  npm run build
  python3 - <<'PY'
from pathlib import Path
import json, os
p=Path('dist/campride-frontend/browser/config.json')
config=json.loads(p.read_text())
config.update(gatewayUrl="http://localhost:"+os.environ['P_GATEWAY'],
              keycloakUrl="http://localhost:"+os.environ['P_KC'])
p.write_text(json.dumps(config))
PY
)
web up -d
curl -fsS --retry 8 --retry-connrefused http://localhost:4200/config.json >/dev/null
echo "Angular ready at http://localhost:4200"
