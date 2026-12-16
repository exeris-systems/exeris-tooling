---
title: "0.12.0 migration step: exeris-initializr writes a Kafka broker"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

### `exeris-initializr` writes a Kafka broker

`--broker=kafka` adds the Community Kafka binding, a consumer group per service and a broker to the
compose file of a PostgreSQL project. A project written without the switch is unchanged, byte for
byte, and what the build generates is the same with and without it.

What a project written with the switch holds:

- `pom.xml` declares `eu.exeris:exeris-kernel-community-kafka` at runtime scope, at
  `${exeris.kernel.version}`.
- `kafka-consumer.properties` (under `backend/` for `e2e`, in the service's directory in a
  workspace) sets `enable.auto.commit=false`. The compose file mounts it and names it with
  `events.kafka.consumer-properties-file`.
- `docker-compose.yml` has a `kafka` service, the pinned `apache/kafka:3.9.1` image, which every
  service waits for. Each service gets `EXERIS_EVENTS_KAFKA_BOOTSTRAP_SERVERS`, its own artifactId as
  `EXERIS_EVENTS_KAFKA_GROUP_ID`, and `EXERIS_EVENTS_KAFKA_TOPIC_PREFIX`, which is the compose project's
  name and a dot, the same for every service of a workspace.
- `exeris-workspace.json` records the broker, so `--add-to` keeps it and takes no `--broker`.

The Kafka binding outranks the in-memory event provider wherever it is on the classpath, and it binds
no payload codec registry. The application overrides `eventPayloadCodecRegistry()` of the generated
`RuntimeComponents`, which every publisher and peer subscriber takes its registry from, and declares
`eu.exeris:exeris-kernel-community` at compile scope; the README of a written project shows both.

What a caller of the Java API sees:

- `ProjectScaffoldRequest` gains the component `broker`, of the new enum `Broker`, after
  `integrationTests`. The eleven-argument constructor is kept and writes no broker. A record pattern
  over the request takes the twelfth value.
- `Images` gains the component `kafka`, which is `null` for images that name no broker. The
  five-argument constructor is kept.

What a command line sees: `--broker=kafka` with `--database=h2`, with `--integration-tests`, or, outside
a workspace, with `--artifact-id=kafka`, is refused with
[`EXT-INIT-5001`](../../diagnostics.md). A service added with `--integration-tests` to a workspace that
has a broker is refused the same way.
