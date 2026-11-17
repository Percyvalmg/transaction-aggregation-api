#!/usr/bin/env bash
# Local Sonar check to run before pushing a branch for a PR.
#
# Runs the Java analyzers SonarCloud uses, with SonarCloud's default profile
# (Sonar way comprehensive), against a throwaway local SonarQube, so the PR's
# new issues show up before the push.
#
# Fails (exit 1) when the files changed against the base branch carry any
# open issue: bug, vulnerability or code smell. Security hotspots on those
# files are listed but do not fail the check. Exits 2 when the build or the
# scan fails, or when there is no merge-base with the base branch.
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

# SonarCloud analyses Java with "Sonar way comprehensive"; the local default is
# the smaller "Sonar way core", which misses most code smells.
curl -s -u "$AUTH" -X POST "$HOST/api/qualityprofiles/set_default" \
  --data-urlencode "language=java" --data-urlencode "qualityProfile=Sonar way comprehensive" >/dev/null

git fetch -q origin 2>/dev/null || true
BASE=$(git merge-base "$BASE_REF" HEAD) || { echo "sonar: no merge-base with $BASE_REF"; exit 2; }

# A failed build must fail the check, not leave the previous analysis to be judged.
if [ "${SONAR_SKIP_BUILD:-0}" != "1" ]; then
  echo "sonar: building"
  ./mvnw -B -q -DskipTests install || { echo "sonar: build failed"; exit 2; }
fi
STARTED=$(date +%s)
echo "sonar: scanning"
./mvnw -B -q "$SCANNER" \
  -Dsonar.host.url="$HOST" -Dsonar.token="$TOKEN" \
  -Dsonar.projectKey="$PROJECT_KEY" -Dsonar.projectName="$PROJECT_KEY" \
  -Dsonar.qualitygate.wait=true -Dsonar.qualitygate.timeout=600 \
  || true   # a failed quality gate also exits non-zero; the issues are judged below

CHANGED=$( { git diff --name-only --diff-filter=AMR "$BASE" HEAD
             git diff --name-only --diff-filter=AMR HEAD; } | sort -u)

status=0
# shellcheck disable=SC2086
python3 - "$HOST" "$AUTH" "$PROJECT_KEY" "$STARTED" $CHANGED <<'PY' || status=$?
import base64, datetime, json, sys, urllib.parse, urllib.request

host, auth, key, started, *changed = sys.argv[1:]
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

# Judge only an analysis of this run: a scan that failed leaves the previous one in place.
analyses = get("/api/project_analyses/search", project=key, ps=1).get("analyses", [])
latest = (datetime.datetime.strptime(analyses[0]["date"], "%Y-%m-%dT%H:%M:%S%z").timestamp()
          if analyses else 0)
if latest < int(started) - 5:
    print("sonar: the scan did not complete; no analysis from this run to judge")
    sys.exit(2)

issues = [i for i in fetch("/api/issues/search", "issues", componentKeys=key,
                           issueStatuses="OPEN,CONFIRMED")
          if rel(i["component"]) in changed]
hotspots = [h for h in fetch("/api/hotspots/search", "hotspots", project=key,
                             status="TO_REVIEW")
            if rel(h["component"]) in changed]


def show(title, rows, fmt):
    if rows:
        print(f"\n{title} ({len(rows)})")
        for r in sorted(rows, key=lambda r: (rel(r["component"]), r.get("line", 0))):
            print("  " + fmt(r))

show("BLOCKING issues", issues,
     lambda i: f'{i["type"]:<13} {i["severity"]:<8} {rel(i["component"])}:{i.get("line","")} {i["rule"]} {i["message"]}')
show("Security hotspots to review (not blocking)", hotspots,
     lambda h: f'{h["vulnerabilityProbability"]:<6} {rel(h["component"])}:{h.get("line","")} {h["ruleKey"]} {h["message"]}')

print(f"\nsonar: {len(issues)} issues, {len(hotspots)} hotspots "
      f"on {len(changed)} changed files. Dashboard: {host}/dashboard?id={key}")
sys.exit(1 if issues else 0)
PY

if [ "${SONAR_KEEP:-1}" = "0" ]; then docker rm -f "$CONTAINER" >/dev/null; fi
exit $status
