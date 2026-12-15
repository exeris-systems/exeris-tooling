#!/usr/bin/env bash
# Starts an e2e project written by exeris-initializr on PostgreSQL with `docker compose up --build`,
# the commands its README documents, and checks the three starts ADR-091 Amendment 8 names:
#
#   1. a first start applies the migrations; GET /items answers 200 on the backend and through the
#      frontend, which also serves a page;
#   2. a second start on the same volume applies nothing, and after an entity with no relation is
#      added it applies only that entity's migrations;
#   3. after a field of an applied entity changes, migrate-<service> fails on a checksum mismatch and
#      the service is not started; after `docker compose down -v` the next start applies every
#      migration.
#
# Usage: compose-smoke.sh <initializr jar> <exeris-codegen-ts directory> <work directory>
# The project's build resolves exeris-app-parent and the plugin from the local Maven repository, so
# the reactor's artefacts must be installed there first. Docker, JDK 25, Maven and Node are required.
set -euo pipefail

jar=$(realpath "$1")
codegen_ts=$(realpath "$2")
work=$(realpath -m "$3")
service=shop
project="$work/$service"
base_package=eu/exeris/smoke/shop

log() { printf '\n== %s\n' "$*"; }
fail() { printf 'FAILED: %s\n' "$*" >&2; exit 1; }

compose() { docker compose "$@"; }

container_of() { compose ps -a -q "$1" | head -n 1; }

# Waits until a one-shot service has exited, and prints its exit code.
exit_code_of() {
  local name=$1 id status
  for _ in $(seq 1 120); do
    id=$(container_of "$name")
    if [ -n "$id" ]; then
      status=$(docker inspect -f '{{.State.Status}}' "$id")
      if [ "$status" = exited ]; then
        docker inspect -f '{{.State.ExitCode}}' "$id"
        return 0
      fi
    fi
    sleep 2
  done
  fail "$name did not exit within 240 seconds"
}

# Waits until a URL answers the expected status.
wait_for_status() {
  local url=$1 expected=$2 accept=${3:-*/*} got=none
  for _ in $(seq 1 90); do
    got=$(curl -s -o /dev/null -w '%{http_code}' -H "Accept: $accept" "$url" || true)
    [ "$got" = "$expected" ] && return 0
    sleep 2
  done
  fail "$url answered $got, expected $expected"
}

applied_count() {
  compose logs --no-color "migrate-$service" | sed -n 's/.*Successfully applied \([0-9][0-9]*\) migration.*/\1/p' | tail -n 1
}

migration_files() {
  find backend/src/main/generated/java/db/migration -name 'V*.sql' | wc -l | tr -d ' '
}

rebuild() {
  (cd backend && sh first-build.sh -B -ntp)
}

log "write the project"
rm -rf "$project"
java -jar "$jar" --topology=e2e --group-id=eu.exeris.smoke --artifact-id="$service" \
  --package=eu.exeris.smoke.shop --output-dir="$project"
cd "$project"
# Prints every container's log when the run failed, then removes the containers and the volume.
finish() {
  local status=$?
  if [ "$status" -ne 0 ]; then
    compose ps -a || true
    compose logs --no-color || true
  fi
  compose down -v --remove-orphans >/dev/null 2>&1 || true
  exit "$status"
}
trap finish EXIT

log "build the backend and generate the frontend, as the README does"
rebuild
(cd frontend && npm install --no-audit --no-fund "$codegen_ts" && npm run generate)

log "start 1: the first start applies the migrations"
compose up --build -d || true
[ "$(exit_code_of "migrate-$service")" = 0 ] || fail "migrate-$service exited non-zero on the first start"
first=$(applied_count)
[ -n "$first" ] && [ "$first" -ge 1 ] || fail "the first start applied no migration"
[ "$first" = "$(migration_files)" ] || fail "the first start applied $first of $(migration_files) migrations"
wait_for_status "http://localhost:8443/items" 200
wait_for_status "http://localhost:8000/items" 200 "application/json"
wait_for_status "http://localhost:8000/items" 200 "text/html"
curl -s -H 'Accept: text/html' http://localhost:8000/items | grep -q '<app-root' \
  || fail "the frontend did not answer a page request with the application"
[ "$(curl -s http://localhost:8443/items)" = "$(curl -s -H 'Accept: application/json' http://localhost:8000/items)" ] \
  || fail "the frontend did not proxy the API request to the backend"

log "start 2: a second start on the same volume applies nothing"
compose down
compose up -d || true
[ "$(exit_code_of "migrate-$service")" = 0 ] || fail "migrate-$service exited non-zero on the second start"
compose logs --no-color "migrate-$service" | grep -q 'No migration necessary' \
  || fail "the second start applied a migration"
wait_for_status "http://localhost:8443/items" 200

log "start 2, an entity with no relation is added: only its migrations apply"
before=$(migration_files)
sed -e 's/Item/Tag/g' -e 's#"items"#"tags"#' -e 's#"/items"#"/tags"#' \
  "backend/src/main/java/$base_package/domain/Item.java" > "backend/src/main/java/$base_package/domain/Tag.java"
rebuild
added=$(( $(migration_files) - before ))
[ "$added" -ge 1 ] || fail "adding an entity wrote no migration"
compose down
compose up --build -d || true
[ "$(exit_code_of "migrate-$service")" = 0 ] || fail "migrate-$service exited non-zero after an entity was added"
[ "$(applied_count)" = "$added" ] || fail "applied $(applied_count) migrations, expected only the $added of the new entity"
wait_for_status "http://localhost:8443/tags" 200

log "start 3: a field of an applied entity changes, and migrate-$service refuses the migration"
item="backend/src/main/java/$base_package/domain/Item.java"
sed -i 's#^    private String description;#    private String description;\n\n    @Field(label = "Note")\n    private String note;\n\n    public String getNote() {\n        return note;\n    }\n\n    public void setNote(String note) {\n        this.note = note;\n    }#' "$item"
grep -q 'private String note;' "$item" || fail "the field was not added to Item"
rebuild
compose down
compose up --build -d || true
code=$(exit_code_of "migrate-$service")
[ "$code" != 0 ] || fail "migrate-$service accepted a changed migration"
compose logs --no-color "migrate-$service" | grep -qi 'checksum mismatch' \
  || fail "migrate-$service did not report a checksum mismatch"
id=$(container_of "$service")
if [ -n "$id" ] && [ "$(docker inspect -f '{{.State.Running}}' "$id")" = true ]; then
  fail "$service started after a refused migration"
fi

log "start 3: after docker compose down -v the next start applies every migration"
compose down -v
compose up --build -d || true
[ "$(exit_code_of "migrate-$service")" = 0 ] || fail "migrate-$service exited non-zero on a fresh volume"
[ "$(applied_count)" = "$(migration_files)" ] || fail "a fresh volume applied $(applied_count) of $(migration_files) migrations"
wait_for_status "http://localhost:8443/items" 200
wait_for_status "http://localhost:8443/tags" 200

log "the compose smoke passed"
