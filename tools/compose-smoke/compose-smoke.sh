#!/usr/bin/env bash
# Starts a project written by exeris-initializr on PostgreSQL with `docker compose up --build`, the
# commands its README documents, and checks the starts ADR-091 Amendment 8 names. The topology is
# `e2e` (one service with a frontend) or `workspace` (two services, one of them with the frontend,
# and a third added later that consumes the first).
#
#   1. a first start applies the migrations; GET /items answers 200 on each backend and through the
#      frontend, which also serves a page;
#   2. a second start on the same volume applies nothing; after a service is added to a workspace it
#      applies only that service's migrations, and after an entity with no relation is added it
#      applies only that entity's migrations;
#   3. after a field of an applied entity changes, migrate-<service> fails on a checksum mismatch and
#      the service is not started; after `docker compose down -v` the next start applies every
#      migration.
#
# The `broker` topology is a workspace of two services written with --broker=kafka (ADR-115,
# obligation 18). It checks a plain start of the broker, not a delivery: the broker becomes healthy
# before any service starts, each service starts and answers, a consumer that subscribes to a topic
# before anything was published finds the topic created and receives the first record, and the broker
# starts again on its volume. An event delivered between two generated services needs hand-written
# application code (the Kafka binding binds no payload codec registry), so exeris-e2e-tests holds it.
#
# The `durable` topology is a backend-only project written with --durable-saga (ADR-091 Amendment 10).
# It runs the project's own durable-demo.sh, which kills the service's container while two sagas wait
# for a decision and starts it again, and fails when the script does. It then stores an approval in
# PostgreSQL while the service is stopped, which is the state a process leaves that died between the
# decision and the wake, starts the service, and expects the row to reach SHIPPED with no request.
#
# Usage: compose-smoke.sh <initializr jar> <exeris-codegen-ts directory> <work directory> [e2e|workspace|broker|durable]
# The project's build resolves exeris-app-parent and the plugin from the local Maven repository, so
# the reactor's artefacts must be installed there first. Docker, JDK 25, Maven and Node are required.
set -euo pipefail

jar=$(realpath "$1")
codegen_ts=$(realpath "$2")
work=$(realpath -m "$3")
topology=${4:-e2e}
case "$topology" in e2e | workspace | broker | durable) ;; *) echo "the topology is e2e, workspace, broker or durable: $topology" >&2; exit 2 ;; esac

log() { printf '\n== %s\n' "$*"; }
fail() { printf 'FAILED: %s\n' "$*" >&2; exit 1; }

compose() { docker compose "$@"; }

container_of() { compose ps -a -q "$1" | head -n 1; }

# Whether a command's output matches a pattern; $1 is the pattern, the rest is the command. The output
# is read to its end first: `grep -q` at the end of a pipe exits on the first match, the command then
# fails on its next write, and pipefail would report a match as a failure.
output_matches() {
  local pattern=$1 output
  shift
  output=$("$@") || return 1
  grep -qi -- "$pattern" <<< "$output"
}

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

# The number of migrations a migrate-<service> run applied.
applied_count() {
  compose logs --no-color "migrate-$1" | sed -n 's/.*Successfully applied \([0-9][0-9]*\) migration.*/\1/p' | tail -n 1
}

# The number of migration files a service's build generated; $1 is the service's directory.
migration_files() {
  find "$1/src/main/generated/java/db/migration" -name 'V*.sql' | wc -l | tr -d ' '
}

# The two-pass build of a project; $1 is its directory.
rebuild() {
  (cd "$1" && sh first-build.sh -B -ntp)
}

# Adds a field to the Item of a service and rebuilds, which rewrites its tier-1 migration.
change_field() {
  local item=$1/src/main/java/$2/domain/Item.java
  sed -i 's#^    private String description;#    private String description;\n\n    @Field(label = "Note")\n    private String note;\n\n    public String getNote() {\n        return note;\n    }\n\n    public void setNote(String note) {\n        this.note = note;\n    }#' "$item"
  grep -q 'private String note;' "$item" || fail "the field was not added to $item"
}

# Copies Item.java to another entity in the same service; $1 is the service's directory.
add_entity() {
  local domain=$1/src/main/java/$2/domain
  sed -e 's/Item/Tag/g' -e 's#"items"#"tags"#' -e 's#"/items"#"/tags"#' "$domain/Item.java" > "$domain/Tag.java"
}

# Fails unless migrate-<service> exited 0 on this start; $2 says which start.
migrated() {
  [ "$(exit_code_of "migrate-$1")" = 0 ] || fail "migrate-$1 exited non-zero on $2"
}

# Fails unless the migrate-<service> of this start applied nothing.
nothing_applied() {
  output_matches 'No migration necessary' compose logs --no-color "migrate-$1" || fail "migrate-$1 applied a migration on a second start"
}

# Fails unless migrate-<service> exited non-zero on a checksum mismatch and <service> did not start.
refused() {
  local code id
  code=$(exit_code_of "migrate-$1")
  [ "$code" != 0 ] || fail "migrate-$1 accepted a changed migration"
  output_matches 'checksum mismatch' compose logs --no-color "migrate-$1" || fail "migrate-$1 did not report a checksum mismatch"
  id=$(container_of "$1")
  if [ -n "$id" ] && [ "$(docker inspect -f '{{.State.Running}}' "$id")" = true ]; then
    fail "$1 started after a refused migration"
  fi
}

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

# A page and an API request through the frontend; $1 is the path the API request asks for.
check_frontend() {
  wait_for_status "http://localhost:8000$1" 200 "application/json"
  wait_for_status "http://localhost:8000$1" 200 "text/html"
  output_matches '<app-root' curl -s -H 'Accept: text/html' "http://localhost:8000$1" \
    || fail "the frontend did not answer a page request with the application"
}

# One service with a frontend: the three starts, on the e2e topology.
smoke_e2e() {
  local service=shop pkg=eu/exeris/smoke/shop project="$work/shop"
  log "write the project"
  rm -rf "$project"
  java -jar "$jar" --topology=e2e --group-id=eu.exeris.smoke --artifact-id="$service" \
    --package=eu.exeris.smoke.shop --output-dir="$project"
  cd "$project"
  trap finish EXIT

  log "build the backend and generate the frontend, as the README does"
  rebuild backend
  (cd frontend && npm install --no-audit --no-fund "$codegen_ts" && npm run generate)

  log "start 1: the first start applies the migrations"
  compose up --build -d || true
  migrated "$service" "the first start"
  local first
  first=$(applied_count "$service")
  [ -n "$first" ] && [ "$first" -ge 1 ] || fail "the first start applied no migration"
  [ "$first" = "$(migration_files backend)" ] || fail "the first start applied $first of $(migration_files backend) migrations"
  wait_for_status "http://localhost:8443/items" 200
  check_frontend /items
  [ "$(curl -s http://localhost:8443/items)" = "$(curl -s -H 'Accept: application/json' http://localhost:8000/items)" ] \
    || fail "the frontend did not proxy the API request to the backend"

  log "start 2: a second start on the same volume applies nothing"
  compose down
  compose up -d || true
  migrated "$service" "the second start"
  nothing_applied "$service"
  wait_for_status "http://localhost:8443/items" 200

  log "start 2, an entity with no relation is added: only its migrations apply"
  local before added
  before=$(migration_files backend)
  add_entity backend "$pkg"
  rebuild backend
  added=$(( $(migration_files backend) - before ))
  [ "$added" -ge 1 ] || fail "adding an entity wrote no migration"
  compose down
  compose up --build -d || true
  migrated "$service" "the start after an entity was added"
  [ "$(applied_count "$service")" = "$added" ] || fail "applied $(applied_count "$service") migrations, expected only the $added of the new entity"
  wait_for_status "http://localhost:8443/tags" 200

  log "start 3: a field of an applied entity changes, and migrate-$service refuses the migration"
  change_field backend "$pkg"
  rebuild backend
  compose down
  compose up --build -d || true
  refused "$service"

  log "start 3: after docker compose down -v the next start applies every migration"
  compose down -v
  compose up --build -d || true
  migrated "$service" "a fresh volume"
  [ "$(applied_count "$service")" = "$(migration_files backend)" ] || fail "a fresh volume applied $(applied_count "$service") of $(migration_files backend) migrations"
  wait_for_status "http://localhost:8443/items" 200
  wait_for_status "http://localhost:8443/tags" 200
}

# Two services, one with the frontend, and a third added later that consumes the first.
smoke_workspace() {
  local project="$work/smoke" pkg=eu/exeris/smoke
  log "write the workspace"
  rm -rf "$project"
  java -jar "$jar" --topology=workspace --group-id=eu.exeris.smoke --artifact-id=smoke \
    --services=catalog,orders --frontend=orders --output-dir="$project"
  cd "$project"
  trap finish EXIT

  log "build the reactor and generate the frontend, as the README does"
  sh first-build.sh -B -ntp
  (cd frontend && npm install --no-audit --no-fund "$codegen_ts" && npm run generate)

  log "start 1: the first start applies each service's migrations"
  compose up --build -d || true
  local service first
  for service in catalog orders; do
    migrated "$service" "the first start"
    first=$(applied_count "$service")
    [ -n "$first" ] && [ "$first" -ge 1 ] || fail "the first start applied no migration of $service"
    [ "$first" = "$(migration_files "$service")" ] || fail "the first start applied $first of $(migration_files "$service") migrations of $service"
  done
  wait_for_status "http://localhost:8080/items" 200
  wait_for_status "http://localhost:8443/items" 200
  check_frontend /items
  [ "$(curl -s http://localhost:8443/items)" = "$(curl -s -H 'Accept: application/json' http://localhost:8000/items)" ] \
    || fail "the frontend did not proxy the API request to the service that carries it"

  log "start 2: a second start on the same volume applies nothing"
  compose down
  compose up -d || true
  for service in catalog orders; do
    migrated "$service" "the second start"
    nothing_applied "$service"
  done
  wait_for_status "http://localhost:8080/items" 200

  log "start 2, a service that consumes catalog is added: only its migrations apply"
  java -jar "$jar" --add-to=. --artifact-id=reports --consumes=catalog --entity=Report
  grep -q '<module>reports</module>' pom.xml || fail "the root POM does not list the added service"
  sh first-build.sh -B -ntp
  compose down
  compose up --build -d || true
  for service in catalog orders; do
    migrated "$service" "the start after a service was added"
    nothing_applied "$service"
  done
  migrated reports "its first start"
  [ "$(applied_count reports)" = "$(migration_files reports)" ] || fail "reports applied $(applied_count reports) of $(migration_files reports) migrations"
  wait_for_status "http://localhost:8081/reports" 200

  log "start 2, an entity with no relation is added to orders: only its migrations apply"
  local before added
  before=$(migration_files orders)
  add_entity orders "$pkg/orders"
  rebuild .
  added=$(( $(migration_files orders) - before ))
  [ "$added" -ge 1 ] || fail "adding an entity wrote no migration"
  compose down
  compose up --build -d || true
  migrated orders "the start after an entity was added"
  [ "$(applied_count orders)" = "$added" ] || fail "applied $(applied_count orders) migrations, expected only the $added of the new entity"
  nothing_applied catalog
  wait_for_status "http://localhost:8443/tags" 200

  log "start 3: a field of an applied entity changes, and migrate-catalog refuses the migration"
  change_field catalog "$pkg/catalog"
  rebuild .
  compose down
  compose up --build -d || true
  refused catalog

  log "start 3: after docker compose down -v the next start applies every migration"
  compose down -v
  compose up --build -d || true
  for service in catalog orders reports; do
    migrated "$service" "a fresh volume"
    [ "$(applied_count "$service")" = "$(migration_files "$service")" ] \
      || fail "a fresh volume applied $(applied_count "$service") of $(migration_files "$service") migrations of $service"
  done
  wait_for_status "http://localhost:8080/items" 200
  wait_for_status "http://localhost:8443/tags" 200
  wait_for_status "http://localhost:8081/reports" 200
}

# Waits until the compose service's health check passes.
wait_healthy() {
  local id status
  for _ in $(seq 1 90); do
    id=$(container_of "$1")
    if [ -n "$id" ]; then
      status=$(docker inspect -f '{{.State.Health.Status}}' "$id")
      [ "$status" = healthy ] && return 0
    fi
    sleep 2
  done
  fail "$1 was not healthy within 180 seconds"
}

# The Kafka tools of the broker's image, against the listener of the compose network.
kafka_tool() {
  local tool=$1
  shift
  compose exec -T kafka "/opt/kafka/bin/$tool" --bootstrap-server localhost:19092 "$@"
}

# Whether the broker lists a topic.
has_topic() {
  local topics
  topics=$(kafka_tool kafka-topics.sh --list 2> /dev/null || true)
  grep -qx "$1" <<< "$topics"
}

# A consumer subscribes to a topic nothing has published to, the topic exists before the first record
# is produced, and the consumer receives that record.
topic_probe() {
  local topic=$1 received="$work/probe-received.txt"
  rm -f "$received"
  kafka_tool kafka-console-consumer.sh --topic "$topic" --group "probe-$topic" --from-beginning \
    --max-messages 1 --timeout-ms 90000 > "$received" &
  local consumer=$!
  for _ in $(seq 1 30); do
    has_topic "$topic" && break
    sleep 2
  done
  has_topic "$topic" || fail "the consumer's subscription did not create $topic"
  echo first-record | kafka_tool kafka-console-producer.sh --topic "$topic"
  wait "$consumer" || fail "the consumer of $topic did not end cleanly"
  grep -qx first-record "$received" || fail "the consumer of $topic did not receive the first record"
}

# A workspace written with the broker: the broker starts first and each service starts and answers.
smoke_broker() {
  local project="$work/broker"
  log "write the workspace with a broker"
  rm -rf "$project"
  java -jar "$jar" --topology=workspace --broker=kafka --group-id=eu.exeris.smoke --artifact-id=broker \
    --services=catalog,orders --output-dir="$project"
  cd "$project"
  trap finish EXIT

  log "build the reactor, as the README does"
  sh first-build.sh -B -ntp

  log "start 1: the broker is healthy, and each service starts and answers"
  compose up --build -d || true
  wait_healthy kafka
  local service
  for service in catalog orders; do
    migrated "$service" "the first start"
    [ "$(docker inspect -f '{{.State.Running}}' "$(container_of "$service")")" = true ] || fail "$service is not running"
  done
  wait_for_status "http://localhost:8080/items" 200
  wait_for_status "http://localhost:8081/items" 200

  log "a consumer subscribes before anything is published: the topic is created, and the record is received"
  topic_probe broker.probe-1

  log "start 2: the broker starts again on its volume, and the topic is still there"
  compose down
  compose up -d || true
  wait_healthy kafka
  has_topic broker.probe-1 || fail "the topic did not survive a restart on the volume"
  wait_for_status "http://localhost:8080/items" 200
}

# The status of a row of the durable example's entity; empty while the request fails.
row_status() {
  local body
  body=$(curl -s "http://localhost:8080/orders/$1" || true)
  sed -n 's/.*"status":"\([A-Z_]*\)".*/\1/p' <<< "$body"
}

# Waits until a row has a status.
wait_for_row_status() {
  local id=$1 expected=$2 got=none
  for _ in $(seq 1 90); do
    got=$(row_status "$id")
    [ "$got" = "$expected" ] && return 0
    sleep 1
  done
  fail "the row $id is $got, expected $expected"
}

# A backend written with the example saga: the project's script, then a decision stored while the
# service is down.
smoke_durable() {
  local project="$work/durable" service=durable id
  log "write the project with --durable-saga"
  rm -rf "$project"
  java -jar "$jar" --durable-saga --group-id=eu.exeris.smoke --artifact-id="$service" --output-dir="$project"
  cd "$project"
  trap finish EXIT

  log "build the backend, as the README does"
  sh first-build.sh -B -ntp

  log "start: the migrations apply and the service answers"
  compose up --build -d || true
  migrated "$service" "the first start"
  wait_for_status "http://localhost:8080/orders" 200

  log "durable-demo.sh: two sagas outlive a killed process"
  sh durable-demo.sh || fail "durable-demo.sh exited non-zero"

  log "a decision stored while the service is stopped is acted on by the next start alone"
  id=$(curl -fs -X POST -H 'Content-Type: application/json' -d '{"title":"decided while down"}' \
    http://localhost:8080/orders | sed -n 's/.*"id":"\([^"]*\)".*/\1/p')
  [ -n "$id" ] || fail "POST /orders made no row"
  curl -fs -o /dev/null -X POST "http://localhost:8080/orders/$id/saga" || fail "POST /orders/$id/saga"
  wait_for_row_status "$id" AWAITING_DECISION
  compose stop "$service"
  compose exec -T postgres psql -U postgres -d "$service" -v ON_ERROR_STOP=1 \
    -c "UPDATE orders SET status='APPROVED', version=version+1 WHERE id='$id'"
  compose start "$service"
  wait_for_row_status "$id" SHIPPED
}

case "$topology" in
  workspace) smoke_workspace ;;
  broker) smoke_broker ;;
  durable) smoke_durable ;;
  *) smoke_e2e ;;
esac

log "the compose smoke passed"
