#!/usr/bin/env bash
# End-to-end check of the OpenDevTrack back end with authz-library (docs/check-authz-end-to-end.md).
#
#   e2e/authz/run.sh up      generate test credentials, start PostgreSQL, Redis and Keycloak, build and start the back
#                            end on the host (profile dev), publish ui/ to its registry, then the Quadrava runtime in
#                            front of it
#   e2e/authz/run.sh check   sign in through the runtime and run the Quadrava conformance kits (BFF, authorization,
#                            registry), the tenant checks, axe-core and the scenarios of drafts, strict
#   e2e/authz/run.sh drafts  the browser scenarios of the unsaved edits of the issue page (e2e/a11y/drafts.mjs, signed in
#                            as mario.rossi); it only reports unless given --strict, as check does.
#                            Takes its options after the command, for example: drafts --only draft-details --strict
#   e2e/authz/run.sh samples add the sample projects of stack/samples.sh, as the local stack and the demo do, and look at
#                            their statuses; check does it too
#   e2e/authz/run.sh zap     the ZAP baseline scan, signed in (ADR-23; Docker pulls the image of ZAP)
#   e2e/authz/run.sh down    stop the back end and remove the containers
#
# Needs Docker, curl, JDK 25 (JAVA_HOME), Maven and Node 24 in the PATH, for the Quadrava CLI (ui/README.md).
# Everything generated goes into e2e/authz/.work (gitignored). Development only.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
work="$here/.work"

# The conformance kits of Quadrava, downloaded file by file from the tag of the pinned release (ADR-01).
QUADRAVA_KITS="${QUADRAVA_KITS:-https://raw.githubusercontent.com/sramaccini/quadrava/v0.45.0/frontend/tools}"
# The CLI of the same release, which checks and publishes ui/.
QUADRAVA_CLI="${QUADRAVA_CLI:-@logicwarez/quadrava-cli@0.45.0}"

DB_PORT="${DB_PORT:-25432}"
REDIS_PORT="${REDIS_PORT:-26379}"
KEYCLOAK_PORT="${KEYCLOAK_PORT:-28180}"
APP_PORT="${APP_PORT:-28080}"
FRONT_PORT="${FRONT_PORT:-28090}"
SMTP_PORT="${SMTP_PORT:-21025}"
MAILPIT_PORT="${MAILPIT_PORT:-28025}"
export DB_PORT REDIS_PORT KEYCLOAK_PORT APP_PORT FRONT_PORT SMTP_PORT MAILPIT_PORT

front="http://localhost:$FRONT_PORT"
compose=(docker compose -f "$here/compose.yaml" --env-file "$work/.env")

log() { printf '\n== %s\n' "$*"; }

secret() { head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n'; }

wait_for() {
  local url="$1" what="$2"
  for _ in $(seq 1 90); do
    if curl -fs -o /dev/null "$url"; then return 0; fi
    sleep 2
  done
  echo "$what did not answer at $url" >&2
  return 1
}

up() {
  mkdir -p "$work/kits"
  if [ ! -f "$work/.env" ]; then
    {
      echo "DB_PASSWORD=$(secret)"
      echo "KEYCLOAK_ADMIN_PASSWORD=$(secret)"
      echo "BFF_CLIENT_SECRET=$(secret)"
      echo "DEV_USER_PASSWORD=$(secret)"
    } > "$work/.env"
  fi
  # The secret of the service account client opendevtrack-ci (ADR-21), also in an .env written before it existed
  grep -q '^CI_CLIENT_SECRET=' "$work/.env" || echo "CI_CLIENT_SECRET=$(secret)" >> "$work/.env"
  # The key of the secrets at rest (ADR-23), also in an .env written before it existed
  grep -q '^ODT_SECRET_KEY=' "$work/.env" || echo "ODT_SECRET_KEY=$(secret)" >> "$work/.env"

  log "Quadrava conformance kits"
  for kit in conformance-lib.mjs conformance-bff.mjs conformance-authz.mjs conformance-registry.mjs; do
    curl -fsS -o "$work/kits/$kit" "$QUADRAVA_KITS/$kit"
  done

  log "containers"
  "${compose[@]}" up -d --wait postgres redis mailpit
  "${compose[@]}" up -d keycloak
  wait_for "http://localhost:$KEYCLOAK_PORT/realms/opendevtrack/.well-known/openid-configuration" Keycloak

  log "back end (build)"
  mvn -q -B -f "$root/backend/pom.xml" package -DskipTests
  local jar
  jar="$(ls "$root"/backend/target/opendevtrack-backend-*.jar | grep -vE -- '-(sources|javadoc)\.jar$' | head -1)"

  log "back end (start, log in .work/backend.log)"
  set -a; . "$work/.env"; set +a
  # ODT_SESSION_RATE_LIMIT: the browser scenarios of check make in a few minutes the requests of many people, over the
  # 600 a minute that a session may make by default
  DB_URL="jdbc:postgresql://localhost:$DB_PORT/opendevtrack" DB_USER=opendevtrack DB_PASSWORD="$DB_PASSWORD" \
  REDIS_PORT="$REDIS_PORT" IAM_CLIENT_SECRET="$BFF_CLIENT_SECRET" ODT_SECRET_KEY="$ODT_SECRET_KEY" ODT_BEARER_CLIENTS=opendevtrack-tools,opendevtrack-ci \
  IAM_ISSUER_URI="http://localhost:$KEYCLOAK_PORT/realms/opendevtrack" FRONTEND_URL="$front" PORT="$APP_PORT" \
  SPRING_MAIL_HOST=localhost SPRING_MAIL_PORT="$SMTP_PORT" ODT_MAIL_OUTBOX_DELAY=PT5S ODT_WEBHOOKS_ALLOW_PRIVATE=true \
  ODT_SESSION_RATE_LIMIT=100000 \
    nohup "${JAVA_HOME:?set JAVA_HOME to a JDK 25}/bin/java" ${E2E_JAVA_OPTS:-} -jar "$jar" \
      --spring.profiles.active=dev > "$work/backend.log" 2>&1 &
  echo $! > "$work/backend.pid"
  # On Windows (Git Bash) $! is the MSYS stub of nohup and the JVM a native child: keep the Windows pid of the stub,
  # so that down stops the whole tree.
  if [ -r "/proc/$!/winpid" ]; then cat "/proc/$!/winpid" > "$work/backend.winpid"; fi
  wait_for "http://localhost:$APP_PORT/actuator/health" "The back end"

  log "ui/ published to the registry (environment development, author mario.rossi)"
  (cd "$root" && QUADRAVA_TOKEN="$(token mario.rossi)" npx --yes "$QUADRAVA_CLI" publish ui \
    --registry "http://localhost:$APP_PORT" --app opendevtrack --env development)

  # nginx resolves the BFF when it starts: the runtime comes last.
  "${compose[@]}" up -d runtime
  wait_for "$front/runtime-config.json" "The Quadrava runtime"
  log "ready: $front (users mario.rossi and anna.bianchi, password DEV_USER_PASSWORD in .work/.env; mails at http://localhost:$MAILPIT_PORT)"
}

# Sign in through the runtime as a browser does; prints the cookies of the session for the kits.
login() {
  local user="$1" jar="$work/$1.cookies" page action
  rm -f "$jar"
  page="$(curl -fsSL -c "$jar" -b "$jar" "$front/bff/login?return=$front/")"
  action="$(printf '%s' "$page" | grep -o 'id="kc-form-login"[^>]*action="[^"]*"' | sed -e 's/.*action="//' -e 's/"$//' -e 's/&amp;/\&/g')"
  [ -n "$action" ] || { echo "no Keycloak login form for $user" >&2; return 1; }
  curl -fsSL -o /dev/null -c "$jar" -b "$jar" --data-urlencode "username=$user" \
    --data-urlencode "password=$DEV_USER_PASSWORD" "$action"
  # A first call of the page gives the XSRF-TOKEN cookie, as in the browser.
  curl -fs -o /dev/null -c "$jar" -b "$jar" "$front/bff/user"
  awk '$6 == "SESSION_ID" || $6 == "XSRF-TOKEN" { printf "%s%s=%s", sep, $6, $7; sep = "; " }' "$jar"
}

# Access token of a user for the tools client (password grant, development only): the registry takes bearer tokens.
token() {
  curl -fs -d grant_type=password -d client_id=opendevtrack-tools -d scope=openid \
    --data-urlencode "username=$1" --data-urlencode "password=$DEV_USER_PASSWORD" \
    "http://localhost:$KEYCLOAK_PORT/realms/opendevtrack/protocol/openid-connect/token" \
    | grep -o '"access_token":"[^"]*"' | cut -d'"' -f4
}

cookie_value() { awk -v n="$2" '$6 == n { print $7 }' "$work/$1.cookies"; }

user_json() { curl -fs -b "$work/$1.cookies" "$front/bff/user"; }

current_tenant() { user_json "$1" | grep -o '"currentTenant":"[^"]*"' | cut -d'"' -f4; }

check() {
  set -a; . "$work/.env"; set +a
  local kits="$work/kits" failed=0

  log "Quadrava kit: BFF contract, no session"
  node "$kits/conformance-bff.mjs" --bff "$front" --return "$front/" || failed=1

  log "Quadrava kit: authorization contract on the session (mario.rossi, other user anna.bianchi)"
  node "$kits/conformance-authz.mjs" --authz "$front" --app opendevtrack \
    --cookie "$(login mario.rossi)" --other-cookie "$(login anna.bianchi)" || failed=1

  log "Permissions of the catalogue of OpenDevTrack in the session (ADR-07)"
  local caps
  caps="$(curl -fs -b "$work/mario.rossi.cookies" "$front/authz/capabilities?app=opendevtrack")"
  echo "mario.rossi: $caps"
  case "$caps" in *'"odt.project.create"'*) echo "ok   odt.* permissions from the repeatable migration" ;;
    *) echo "FAIL odt.project.create missing"; failed=1 ;; esac

  log "Quadrava kit: BFF contract with a session of two tenants (anna.bianchi; the session ends with the logout)"
  node "$kits/conformance-bff.mjs" --bff "$front" --return "$front/" --cookie "$(login anna.bianchi)" || failed=1

  log "Quadrava kit: registry contract (author mario.rossi, reviewer anna.bianchi, bearer tokens)"
  node "$kits/conformance-registry.mjs" --registry "http://localhost:$APP_PORT" --protected-env none \
    --token "$(token mario.rossi)" --reviewer-token "$(token anna.bianchi)" || failed=1

  log "Email notifications: a mention is mailed at once (ADR-18)"
  local key xsrf_m sent=""
  key="M$(date +%s | tail -c 6 | tr 0-9 A-J)"
  # The session of mario.rossi from the authorization kit: one login fewer, under the rate limit of the BFF.
  xsrf_m="$(cookie_value mario.rossi XSRF-TOKEN)"
  as_mario() {
    curl -fs -o /dev/null -b "$work/mario.rossi.cookies" -H "Origin: $front" -H "X-XSRF-TOKEN: $xsrf_m" \
      -H 'Content-Type: application/json' -d "$2" "$front$1"
  }
  as_mario /api/projects "{\"key\":\"$key\",\"name\":\"Mail check $key\"}" \
    && as_mario "/api/projects/$key/members" '{"username":"anna.bianchi","role":"developer"}' \
    && as_mario "/api/projects/$key/issues" '{"summary":"Mail check","type":"task"}' \
    && as_mario "/api/issues/$key-1/comments" '{"body":"@anna.bianchi please have a look"}' \
    || { echo "FAIL calls of the mail check"; failed=1; }
  for _ in $(seq 1 30); do
    sent="$(curl -fs "http://localhost:$MAILPIT_PORT/api/v1/search?query=subject:$key-1" \
      | grep -o '"messages_count":[0-9]*' | cut -d: -f2)"
    [ "${sent:-0}" -gt 0 ] && break
    sleep 1
  done
  if [ "${sent:-0}" -gt 0 ]; then echo "ok   $key-1: mail to anna.bianchi in Mailpit"; else
    echo "FAIL no mail for $key-1 in Mailpit"; failed=1; fi

  log "Tenants: the switch is kept for the next login (ADR-08)"
  login anna.bianchi > /dev/null
  local before target after xsrf
  before="$(current_tenant anna.bianchi)"
  target="$(user_json anna.bianchi | grep -o '"id":"[^"]*"' | cut -d'"' -f4 | grep -vx "$before" | head -1)"
  xsrf="$(cookie_value anna.bianchi XSRF-TOKEN)"
  curl -fs -o /dev/null -b "$work/anna.bianchi.cookies" -H "Origin: $front" -H "X-XSRF-TOKEN: $xsrf" \
    -H 'Content-Type: application/json' -d "{\"tenant\":\"$target\"}" "$front/bff/tenant"
  curl -fs -o /dev/null -b "$work/anna.bianchi.cookies" -H "Origin: $front" -H "X-XSRF-TOKEN: $xsrf" \
    -H 'Accept: application/json' -X POST "$front/logout"
  login anna.bianchi > /dev/null
  after="$(current_tenant anna.bianchi)"
  if [ -n "$target" ] && [ "$after" = "$target" ]; then echo "ok   $before → $target, kept after a new login"; else
    echo "FAIL $before → $target, after a new login: $after"; failed=1; fi

  # The checks above start about ten logins: a minute for the window of the login rate limit (20 a minute per IP)
  # before the next ones.
  sleep 60
  log "Sessions: the user sees their own, and a logout in Keycloak ends them (A7, back-channel logout)"
  login anna.bianchi > /dev/null
  if curl -fs -b "$work/anna.bianchi.cookies" "$front/bff/sessions" | grep -q '"current":true'; then
    echo "ok   GET /bff/sessions lists the current session"; else echo "FAIL GET /bff/sessions"; failed=1; fi
  local admin id code
  admin="$(curl -fs -d grant_type=password -d client_id=admin-cli -d username=admin \
    --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" \
    "http://localhost:$KEYCLOAK_PORT/realms/master/protocol/openid-connect/token" \
    | grep -o '"access_token":"[^"]*"' | cut -d'"' -f4)"
  id="$(curl -fs -H "Authorization: Bearer $admin" \
    "http://localhost:$KEYCLOAK_PORT/admin/realms/opendevtrack/users?username=anna.bianchi&exact=true" \
    | grep -o '"id":"[^"]*"' | head -1 | cut -d'"' -f4)"
  curl -fs -o /dev/null -X POST -H "Authorization: Bearer $admin" \
    "http://localhost:$KEYCLOAK_PORT/admin/realms/opendevtrack/users/$id/logout"
  code="$(curl -s -o /dev/null -w '%{http_code}' -b "$work/anna.bianchi.cookies" "$front/bff/user")"
  if [ "$code" = 401 ]; then echo "ok   Sign out in Keycloak ended the session of the BFF"; else
    echo "FAIL after Sign out in Keycloak, /bff/user answers $code"; failed=1; fi

  log "Login theme: the brand and the strength meter (O5, keycloak/themes/opendevtrack)"
  local page resources
  # The login page of the BFF client, as the browser gets it (PKCE with a fixed challenge: the page is only read)
  page="$(curl -fsG "http://localhost:$KEYCLOAK_PORT/realms/opendevtrack/protocol/openid-connect/auth" \
    -d client_id=opendevtrack-bff -d response_type=code -d scope=openid \
    --data-urlencode "redirect_uri=$front/login/oauth2/code/iam" \
    -d code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM -d code_challenge_method=S256)"
  resources="$(printf '%s' "$page" | grep -o '/resources/[^/]*/login/opendevtrack/' | head -1)"
  if printf '%s' "$page" | grep -q 'login/opendevtrack/css/opendevtrack.css'     && printf '%s' "$page" | grep -q 'login/opendevtrack/js/strength.js'     && curl -fs -o /dev/null "http://localhost:$KEYCLOAK_PORT${resources}brand/svg/odt-logo-horizontal.svg"; then
    echo "ok   the login page has the theme, the meter and the logo of brand/"; else
    echo "FAIL the login page does not have the theme of OpenDevTrack"; failed=1; fi

  samples || failed=1

  log "Accessibility: axe-core on the main screens, project $key (ADR-23, e2e/a11y)"
  # A11Y_CHANNEL=msedge (or chrome) uses a browser of the machine instead of the Chromium of Playwright.
  (cd "$root/e2e/a11y" && npm ci --silent --no-audit --no-fund --registry=https://registry.npmjs.org \
    && node axe.mjs --front "$front" --user mario.rossi --password "$DEV_USER_PASSWORD" --project "$key" \
      --report "$work/axe.json" ${A11Y_CHANNEL:+--channel "$A11Y_CHANNEL"}) || failed=1

  log "Issue page: unsaved text, changes of someone else, the side panel, the names of statuses (e2e/a11y/drafts.mjs)"
  drafts --strict || failed=1
  log "Issue page: the same in Italian, for what depends on the language"
  drafts --strict --only conflict,points-version,axe,panel,names,members,archive --locale it-IT || failed=1

  [ "$failed" = 0 ] && log "all checks passed" || { log "some checks failed"; return 1; }
}

# The sample projects as the local stack and the public demo add them: every request accepted, and the names of the
# statuses read back. In a subshell, since samples.sh has a login of its own.
samples() (
  set -a; . "$work/.env"; set +a
  SAMPLES_PASSWORD="$DEV_USER_PASSWORD"
  . "$root/stack/samples.sh"
  log "The sample projects (stack/samples.sh) and the names of their statuses"
  seed
  local expected issue name wrong=0
  for expected in "WEB-2=In progress" "WEB-3=To do" "WEB-4=In review" "WEB-5=Ready to publish" "WEB-9=On hold" "WEB-10=Done" \
      "MOB-1=In development" "MOB-2=In testing"; do
    issue="${expected%%=*}"
    name="$(api mario.rossi GET "/api/issues/$issue" | field statusLabel)"
    if [ "$name" = "${expected#*=}" ]; then echo "ok   $issue is «$name»"; else
      echo "FAIL $issue is «$name», not «${expected#*=}»"; wrong=1; fi
  done
  return "$wrong"
)

# The scenarios of the unsaved edits (e2e/a11y/drafts.mjs), run in a browser against the stack that up started, with the
# credentials of .work/.env as check does. The options after the command go to the script. A11Y_CHANNEL as in check.
drafts() {
  set -a; . "$work/.env"; set +a
  (cd "$root/e2e/a11y" && npm ci --silent --no-audit --no-fund --registry=https://registry.npmjs.org \
    && node drafts.mjs --front "$front" --user mario.rossi --password "$DEV_USER_PASSWORD" \
      ${A11Y_CHANNEL:+--channel "$A11Y_CHANNEL"} "$@")
}

# Baseline scan of ZAP (passive: it reads what it finds, attacks nothing) through the runtime, signed in as mario.rossi:
# the cookies of the session go into every request it makes. A medium or high alert fails, unless e2e/zap/allowlist.json
# names it with a reason (ADR-23). ZAP_TARGET is the address of the runtime as the container of ZAP sees it.
zap() {
  set -a; . "$work/.env"; set +a
  local target="${ZAP_TARGET:-$front}" cookie network=()
  [ -z "${ZAP_TARGET:-}" ] && network=(--network host)
  log "ZAP baseline scan of $target, signed in as mario.rossi (ADR-23)"
  # Right after check the login rate limit may still be full: try again after its window
  local attempt
  for attempt in 1 2 3; do
    login mario.rossi > /dev/null 2>&1 && cookie="SESSION_ID=$(cookie_value mario.rossi SESSION_ID)" && break
    echo "login refused (rate limit?), again in 30 s"
    sleep 30
  done
  # Only the session cookie: the scan is passive (GET only, no CSRF token needed), and a value without spaces is one
  # argument of ZAP
  [ "$cookie" != "SESSION_ID=" ] && [ -n "$cookie" ] || { echo "FAIL no session for the scan"; return 1; }
  mkdir -p "$work/zap" && chmod 777 "$work/zap"
  # On Windows (Git Bash) the folder as Docker wants it, and no rewriting of the paths of the container
  local reports
  reports="$(cd "$work/zap" && { pwd -W 2>/dev/null || pwd; })"
  MSYS_NO_PATHCONV=1 docker run --rm "${network[@]}" -v "$reports:/zap/wrk:rw" "${ZAP_IMAGE:-ghcr.io/zaproxy/zaproxy:stable}" \
    zap-baseline.py -t "$target/" -j -m 2 -I -J zap.json -r zap.html \
    -z "-config replacer.full_list(0).description=session -config replacer.full_list(0).enabled=true \
        -config replacer.full_list(0).matchtype=REQ_HEADER -config replacer.full_list(0).matchstr=Cookie \
        -config replacer.full_list(0).regex=false -config replacer.full_list(0).replacement=$cookie" || true
  node "$root/e2e/zap/check.mjs" "$work/zap/zap.json" "$root/e2e/zap/allowlist.json"
}

down() {
  if [ -f "$work/backend.winpid" ] && command -v taskkill > /dev/null; then
    taskkill //PID "$(cat "$work/backend.winpid")" //T //F > /dev/null 2>&1 || true
  fi
  if [ -f "$work/backend.pid" ]; then kill "$(cat "$work/backend.pid")" 2>/dev/null || true; fi
  rm -f "$work/backend.pid" "$work/backend.winpid"
  "${compose[@]}" down -v
}

case "${1:-}" in
  up) up ;;
  check) check ;;
  drafts) shift; drafts "$@" ;;
  samples) samples ;;
  zap) zap ;;
  down) down ;;
  *) echo "usage: $0 up | check | drafts [options] | samples | zap | down" >&2; exit 2 ;;
esac
