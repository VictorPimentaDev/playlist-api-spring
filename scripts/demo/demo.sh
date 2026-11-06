#!/usr/bin/env bash
# Guided tour of the Playlist API using curl and jq.
#
#   BASE_URL=http://127.0.0.1:8080 scripts/demo/demo.sh
#
# Every step checks its response and the script stops at the first surprise, so a
# finished run means each behaviour shown really happened. Accounts and passwords are
# generated per run, which makes it repeatable, and credentials never reach the output.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
for tool in curl jq openssl; do
  command -v "$tool" >/dev/null || { echo "demo.sh needs $tool" >&2; exit 2; }
done

response="$(mktemp)"
trap 'rm -f "$response"' EXIT
BODY=""

step() { printf '\n== %s\n' "$*"; }

# call <expected status> <method> <path> [json] [token]
# The body goes through stdin and the token through a config descriptor, so neither
# shows up in the process list.
call() {
  local expected="$1" method="$2" path="$3" json="${4:-}" token="${5:-}" status
  local args=(--silent --show-error --max-time 30 --request "$method" --output "$response" --write-out '%{http_code}')
  [ -n "$json" ] && args+=(--header 'Content-Type: application/json' --data @-)
  printf '$ curl -X %s %s%s\n' "$method" "$path" "${token:+  [Authorization: Bearer <token>]}"
  status="$(curl "${args[@]}" --config <(
    [ -z "$token" ] || printf 'header = "Authorization: Bearer %s"\n' "$token"
  ) "$BASE_URL$path" <<<"$json")"
  BODY="$(cat "$response")"
  if [ -n "$BODY" ]; then
    jq 'if type == "object" and has("accessToken") then .accessToken = "<redacted>" else . end' <<<"$BODY" 2>/dev/null \
      || printf '%s\n' "${BODY:0:200}"
  fi
  printf -- '-> HTTP %s\n' "$status"
  if [ "$status" != "$expected" ]; then
    echo "Demo stopped: expected HTTP $expected from $method $path, got $status" >&2
    exit 1
  fi
}

expect() { # expect <jq filter that must be true> <what it shows>
  if ! jq -e "$1" <<<"$BODY" >/dev/null; then
    echo "Demo stopped: expected $2" >&2
    exit 1
  fi
}

field() { jq -r "$1" <<<"$BODY"; }

credentials() { jq -cn --arg email "$1" --arg password "$2" '{email: $email, password: $password}'; }

run_id="$(openssl rand -hex 4)"
ana_email="ana-$run_id@example.com"
bruno_email="bruno-$run_id@example.com"
ana_password="$(openssl rand -hex 16)"
bruno_password="$(openssl rand -hex 16)"

step "The API is healthy, and health shows nothing but the status"
call 200 GET /actuator/health/readiness
expect '. == {status: "UP"}' 'only {"status":"UP"}'

step "Without a token, everything else answers 401 as RFC 9457 problem JSON"
call 401 GET /api/v1/tracks
expect '.code == "unauthorized"' 'the unauthorized code'

step "Ana and Bruno register. Passwords are stored as bcrypt hashes and never returned"
call 201 POST /api/v1/auth/register "$(credentials "$ana_email" "$ana_password")"
expect 'has("password") or has("passwordHash") | not' 'no password in the response'
call 201 POST /api/v1/auth/register "$(credentials "$bruno_email" "$bruno_password")"

step "Each logs in and gets a short-lived JWT (redacted here)"
call 200 POST /api/v1/auth/login "$(credentials "$ana_email" "$ana_password")"
ana_token="$(field .accessToken)"
call 200 POST /api/v1/auth/login "$(credentials "$bruno_email" "$bruno_password")"
bruno_token="$(field .accessToken)"
call 200 GET /api/v1/auth/me "" "$ana_token"

step "A wrong password and an unknown email give the same answer"
call 401 POST /api/v1/auth/login "$(credentials "$ana_email" "wrong-password-for-demo")"
wrong_password="$BODY"
call 401 POST /api/v1/auth/login "$(credentials "nobody-$run_id@example.com" "wrong-password-for-demo")"
[ "$wrong_password" = "$BODY" ] || { echo "Demo stopped: login failures differ" >&2; exit 1; }

step "Invalid input comes back field by field"
call 400 POST /api/v1/tracks '{"title":"","artist":"Nina Example","durationSeconds":0}' "$ana_token"
expect '.code == "validation_failed" and (.errors | length) >= 2' 'one error per invalid field'

step "Ana adds three tracks"
call 201 POST /api/v1/tracks '{"title":"Morning Light","artist":"Nina Example","album":"Sunrise","durationSeconds":215,"genre":"Jazz"}' "$ana_token"
first_track="$(field .id)"
call 201 POST /api/v1/tracks '{"title":"Night Drive","artist":"The Placeholders","durationSeconds":184}' "$ana_token"
second_track="$(field .id)"
call 201 POST /api/v1/tracks '{"title":"Afternoon Rain","artist":"Nina Example"}' "$ana_token"
third_track="$(field .id)"

step "Lists are paginated and sortable"
call 200 GET '/api/v1/tracks?size=2&sort=title,asc' "" "$ana_token"
expect '.page.totalElements == 3 and (.content | length) == 2 and .content[0].title == "Afternoon Rain"' 'two of three tracks by title'

step "She builds a playlist. Adding a track is idempotent and safe to retry"
call 201 POST /api/v1/playlists '{"name":"Road Trip","description":"Windows down"}' "$ana_token"
playlist="$(field .id)"
for track in "$second_track" "$first_track" "$first_track"; do
  call 204 PUT "/api/v1/playlists/$playlist/tracks/$track" "" "$ana_token"
done
call 200 GET "/api/v1/playlists/$playlist" "" "$ana_token"
expect '.trackCount == 2 and .version == 0' 'two tracks after three requests, version untouched'
call 200 GET "/api/v1/playlists/$playlist/tracks" "" "$ana_token"
expect '[.content[].title] == ["Night Drive", "Morning Light"]' 'tracks in the order added'

step "Optimistic locking: an update with an old version loses instead of overwriting"
call 200 PUT "/api/v1/tracks/$third_track" '{"title":"Afternoon Rain (Live)","artist":"Nina Example","version":0}' "$ana_token"
expect '.version == 1' 'version 1 after the update'
call 409 PUT "/api/v1/tracks/$third_track" '{"title":"Overwrite attempt","artist":"Nina Example","version":0}' "$ana_token"
expect '.code == "stale_version"' 'the stale_version code'

step "Ownership: Bruno cannot see or touch Ana's data, and cannot even tell it exists"
call 404 GET "/api/v1/playlists/$playlist" "" "$bruno_token"
call 404 PUT "/api/v1/tracks/$first_track" '{"title":"Hijacked","artist":"Bruno","version":0}' "$bruno_token"
call 404 PUT "/api/v1/playlists/$playlist/tracks/$first_track" "" "$bruno_token"
call 200 GET /api/v1/playlists "" "$bruno_token"
expect '.page.totalElements == 0' 'an empty list for Bruno'

step "Referential guards: in-use data cannot disappear by accident"
call 409 DELETE "/api/v1/tracks/$first_track" "" "$ana_token"
expect '.code == "track_in_use"' 'the track_in_use code'
call 409 DELETE "/api/v1/playlists/$playlist" "" "$ana_token"
expect '.code == "playlist_not_empty"' 'the playlist_not_empty code'

step "Removing a track is idempotent too, and then the deletes succeed"
for track in "$first_track" "$first_track" "$second_track"; do
  call 204 DELETE "/api/v1/playlists/$playlist/tracks/$track" "" "$ana_token"
done
call 204 DELETE "/api/v1/playlists/$playlist" "" "$ana_token"
call 204 DELETE "/api/v1/tracks/$first_track" "" "$ana_token"

printf '\nDemo finished. API docs: %s/swagger-ui.html\n' "$BASE_URL"
