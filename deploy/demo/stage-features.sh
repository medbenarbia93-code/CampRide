#!/usr/bin/env bash
# Assemble committed files only. No checkout or merge, no edits to the source worktrees.
set -euo pipefail
cd "$(dirname "$0")/../.."
stage="$(mktemp -d "${TMPDIR:-/tmp}/campride-extended.XXXXXXXX")"
if [ -n "${STAGE_MANIFEST:-}" ]; then printf '%s\n' "$stage" >"$STAGE_MANIFEST"; fi
printf 'Staging in %s\n' "$stage"
copy_commit() {
  local rev
  rev="$(git rev-parse --verify "$1^{commit}")"
  shift
  printf '%s %s\n' "$rev" "$*" | tee -a "$stage/revisions.txt"
  git archive "$rev" -- "$@" | tar -xf - -C "$stage"
}
copy_commit HEAD deploy/demo Backend/api-gateway Backend/user-service Backend/carpooling-service Backend/eureka-server
copy_commit "${BOOKING_REF:-feature/booking-lifecycle}" Backend/booking-service
copy_commit "${PAYMENT_REF:-feature/payment-integration}" Backend/payment-service
copy_commit "${CAMPING_REF:-feature/camping-service}" Backend/camping-service
copy_commit "${COMMUNICATION_REF:-feature/communication-integration}" Backend/communication-service
copy_commit "${EQUIPMENT_REF:-feature/equipment-service}" Backend/equipment-service
copy_commit "${FRONTEND_REF:-feature/angular-frontend}" Frontend
cd "$stage"
cat >extended.sh <<'RUN'
#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export DEMO_EXTENDED=1 DEMO_PROJECT="campride-$(basename "$PWD" | tr "[:upper:]." "[:lower:]-")"
export P_GATEWAY=28080 P_USER=28081 P_CARPOOLING=28082 P_KC=28180 P_EUREKA=28761
export P_MYSQL=23306 P_AMQP=35672 P_RMQ_UI=25673
case "${1:-build}" in
  build) deploy/demo/build.sh --no-images
         . deploy/demo/config.sh
         DC config -q ;;
  journey) python3 deploy/demo/journey.py ;;
  web) deploy/demo/web.sh ;;
  stop) deploy/demo/web.sh stop; deploy/demo/stop.sh ;;
  up|status) "deploy/demo/$1.sh" ;;
  *) echo 'Expected build, up, web, journey, stop or status' >&2; exit 1 ;;
esac
RUN
chmod 700 extended.sh
./extended.sh build
