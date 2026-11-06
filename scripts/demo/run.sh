#!/usr/bin/env bash
# Start the Docker Compose stack with throwaway secrets, run a scenario, remove it all.
#
#   scripts/demo/run.sh [demo|acceptance|all]     (default: all)
#
# Needs Docker with Compose v2, curl, jq, openssl and python3. The secrets exist only in
# this process and its children; no file is written. Removing the stack also deletes its
# database volume. KEEP_STACK=1 leaves the stack running afterwards, and APP_PORT picks
# the host port (default 18080).
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
mode="${1:-all}"
case "$mode" in
  demo | acceptance | all) ;;
  *) echo "usage: scripts/demo/run.sh [demo|acceptance|all]" >&2; exit 2 ;;
esac

export APP_PORT="${APP_PORT:-18080}"
POSTGRES_PASSWORD="$(openssl rand -hex 24)"
APP_JWT_SECRET="$(openssl rand -base64 48)"
export POSTGRES_PASSWORD APP_JWT_SECRET
export BASE_URL="http://127.0.0.1:$APP_PORT"
compose() { docker compose --project-name playlist-demo "$@"; }

finish() {
  local status=$?
  trap - EXIT
  [ "$status" -eq 0 ] || compose logs --no-color --tail 60 || true
  if [ "${KEEP_STACK:-}" = "1" ] && [ "$status" -eq 0 ]; then
    echo "Stack left running on $BASE_URL. Remove it with:"
    echo "  POSTGRES_PASSWORD=unused APP_JWT_SECRET=unused docker compose --project-name playlist-demo down --volumes"
  else
    compose down --volumes --remove-orphans || true
  fi
  exit "$status"
}
trap finish EXIT

compose up --build --detach

printf 'Waiting for readiness on %s ' "$BASE_URL"
for _ in $(seq 1 90); do
  if curl --silent --fail --max-time 2 "$BASE_URL/actuator/health/readiness" >/dev/null; then
    ready=1
    break
  fi
  printf '.'
  sleep 2
done
echo
[ "${ready:-}" = "1" ] || { echo "The API did not become ready within 3 minutes" >&2; exit 1; }

if [ "$mode" != "acceptance" ]; then
  bash scripts/demo/demo.sh
fi
if [ "$mode" != "demo" ]; then
  python3 scripts/demo/acceptance.py
fi
