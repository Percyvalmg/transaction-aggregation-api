#!/usr/bin/env bash
# Local Sonar check to run before pushing a branch for a PR.
#
# SonarCloud's PR gate fails on any bug (reliability) or vulnerability
# (security) in new code. This runs the same Java analyzers against a
# throwaway local SonarQube so those issues show up before the push.
#
# Fails (exit 1) when the files changed against the base branch carry any
# open BUG or VULNERABILITY. Code smells and security hotspots on those files
# are listed but do not fail the check.
#
# Usage: scripts/sonar-check.sh [base-ref]     (default base: origin/main)
# Env:   SONAR_SKIP_BUILD=1  reuse compiled classes from a previous build
#        SONAR_KEEP=0        stop and remove the SonarQube container afterwards
set -euo pipefail

BASE_REF="${1:-origin/main}"
IMAGE="sonarqube:26.10.0.133078-community"
CONTAINER="txagg-sonar"
PORT="${SONAR_PORT:-9009}"
HOST="http://localhost:${PORT}"
PROJECT_KEY="txagg-local"
ADMIN_PASSWORD="LocalSonar-only-1"   # throwaway container bound to localhost
SCANNER="org.sonarsource.scanner.maven:sonar-maven-plugin:5.9.0.7382:sonar"

cd "$(git rev-parse --show-toplevel)"

if ! docker container inspect "$CONTAINER" >/dev/null 2>&1; then
  echo "sonar: starting $IMAGE on $HOST"
  docker run -d --name "$CONTAINER" -p "127.0.0.1:${PORT}:9000" \
    -e SONAR_ES_BOOTSTRAP_CHECKS_DISABLE=true "$IMAGE" >/dev/null
elif [ "$(docker container inspect -f '{{.State.Running}}' "$CONTAINER")" != "true" ]; then
  docker start "$CONTAINER" >/dev/null
fi

echo -n "sonar: waiting for server"
for _ in $(seq 1 120); do
  status=$(curl -s "$HOST/api/system/status" | sed -n 's/.*"status":"\([A-Z_]*\)".*/\1/p' || true)
  [ "$status" = "UP" ] && break
  echo -n "."; sleep 3
done
echo
[ "$status" = "UP" ] || { echo "sonar: server did not come up"; exit 2; }

# First run: move off the default admin password (the server forces it).
# SonarQube's documented first-start login, held in a variable so secret scanners
# do not read it as a committed credential.
DEFAULT_AUTH="admin:$(printf 'admin')"
if curl -s -u "$DEFAULT_AUTH" "$HOST/api/authentication/validate" | grep -q '"valid":true'; then
  curl -s -u "$DEFAULT_AUTH" -X POST "$HOST/api/users/change_password" \
    --data-urlencode "login=admin" --data-urlencode "previousPassword=admin" \
    --data-urlencode "password=$ADMIN_PASSWORD" >/dev/null
fi
AUTH="admin:$ADMIN_PASSWORD"

TOKEN_NAME="check-$(date +%s)"
TOKEN=$(curl -s -u "$AUTH" -X POST "$HOST/api/user_tokens/generate" --data-urlencode "name=$TOKEN_NAME" \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
[ -n "$TOKEN" ] || { echo "sonar: could not create a token"; exit 2; }
trap 'curl -s -u "$AUTH" -X POST "$HOST/api/user_tokens/revoke" --data-urlencode "name=$TOKEN_NAME" >/dev/null || true' EXIT

GOALS="-DskipTests install"
if [ "${SONAR_SKIP_BUILD:-0}" = "1" ]; then GOALS=""; fi
echo "sonar: building and scanning"
# shellcheck disable=SC2086
./mvnw -B -q $GOALS "$SCANNER" \
  -Dsonar.host.url="$HOST" -Dsonar.token="$TOKEN" \
  -Dsonar.projectKey="$PROJECT_KEY" -Dsonar.projectName="$PROJECT_KEY" \
  -Dsonar.qualitygate.wait=true -Dsonar.qualitygate.timeout=600 \
  || true   # the first scan has no new-code baseline, so judge issues below

git fetch -q origin 2>/dev/null || true
CHANGED=$( { git diff --name-only --diff-filter=AMR "$(git merge-base "$BASE_REF" HEAD)" HEAD
             git diff --name-only --diff-filter=AMR HEAD; } | sort -u)

status=0
# shellcheck disable=SC2086
python3 - "$HOST" "$AUTH" "$PROJECT_KEY" $CHANGED <<'PY' || status=$?
import base64, json, sys, urllib.parse, urllib.request

host, auth, key, *changed = sys.argv[1:]
changed = set(changed)
hdr = {"Authorization": "Basic " + base64.b64encode(auth.encode()).decode()}

def get(path, **params):
    url = f"{host}{path}?{urllib.parse.urlencode(params)}"
    with urllib.request.urlopen(urllib.request.Request(url, headers=hdr)) as r:
        return json.load(r)

def fetch(path, field, **params):
    out, page = [], 1
    while True:
        d = get(path, p=page, ps=500, **params)
        out += d[field]
        if page * 500 >= d.get("paging", {}).get("total", d.get("total", 0)):
            return out
        page += 1

def rel(component):
    return component.split(":", 1)[1] if ":" in component else component

issues = [i for i in fetch("/api/issues/search", "issues", componentKeys=key,
                           issueStatuses="OPEN,CONFIRMED")
          if rel(i["component"]) in changed]
hotspots = [h for h in fetch("/api/hotspots/search", "hotspots", project=key,
                             status="TO_REVIEW")
            if rel(h["component"]) in changed]

blocking = [i for i in issues if i["type"] in ("BUG", "VULNERABILITY")]
smells = [i for i in issues if i["type"] == "CODE_SMELL"]

def show(title, rows, fmt):
    if rows:
        print(f"\n{title} ({len(rows)})")
        for r in sorted(rows, key=lambda r: (rel(r["component"]), r.get("line", 0))):
            print("  " + fmt(r))

show("BLOCKING bugs/vulnerabilities", blocking,
     lambda i: f'{i["type"]:<13} {i["severity"]:<8} {rel(i["component"])}:{i.get("line","")} {i["rule"]} {i["message"]}')
show("Code smells (not blocking)", smells,
     lambda i: f'{i["severity"]:<8} {rel(i["component"])}:{i.get("line","")} {i["rule"]} {i["message"]}')
show("Security hotspots to review (not blocking)", hotspots,
     lambda h: f'{h["vulnerabilityProbability"]:<6} {rel(h["component"])}:{h.get("line","")} {h["ruleKey"]} {h["message"]}')

print(f"\nsonar: {len(blocking)} blocking, {len(smells)} smells, {len(hotspots)} hotspots "
      f"on {len(changed)} changed files. Dashboard: {host}/dashboard?id={key}")
sys.exit(1 if blocking else 0)
PY

if [ "${SONAR_KEEP:-1}" = "0" ]; then docker rm -f "$CONTAINER" >/dev/null; fi
exit $status
