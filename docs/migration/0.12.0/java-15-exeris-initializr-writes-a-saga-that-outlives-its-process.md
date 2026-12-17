---
title: "0.12.0 migration step: exeris-initializr writes a saga that outlives its process"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

### `exeris-initializr` writes a saga that outlives its process

`--durable-saga` writes an example saga in place of the example entity: it reserves, waits for a
decision and ships, and a process killed at any point of it is replaced by one that finishes it. It
needs PostgreSQL and combines with `--broker`, `--frontend` and `--integration-tests`. Without
`--entity` the entity is `Order`.

What a project written with the switch holds, per service:

- The entity declares `@Saga(name = "<Entity>Fulfilment")` and the actions `approve` and `reject`.
- `<Entity>Fulfilment` and `<ArtifactId>Application`, in the base package, are application code that
  the build never rewrites. `exeris.mainClass` names the application class, which also reads the
  unfinished rows at start and wakes the sagas that hold a decision.
- A profile `seed-metadata` in `pom.xml` leaves the two classes out of pass 1 of `first-build.sh`,
  because they extend types that are not generated yet; pass 2 compiles everything. The
  profile is active whenever `exeris.codegen.skip` is `true`, so do not package such a project with
  that switch: the jar would lack the class its manifest names as `Main-Class`.
- `durable-demo.sh` beside `docker-compose.yml` (in the service's directory in a workspace) kills the
  service's container while sagas wait, starts it again and decides them.

A project written without the switch is unchanged, with one exception that is not about the switch:
every PostgreSQL project sets `EXERIS_FLOW_PERSISTENCEENABLED: "true"` in the compose file, and its
README passes `exeris.flow.persistenceEnabled` in the `java` command for the host. The kernel then
keeps a waiting saga in PostgreSQL, so a saga added later survives a restart. A project with no saga
does not read the key. Add the line to the compose file of a project written earlier.

What a caller of the Java API sees:

- `ProjectScaffoldRequest` gains the component `durableSaga` after `broker`. The twelve-argument
  constructor is kept and writes no example. A record pattern over the request takes the thirteenth
  value.
- `ServiceAddition` gains the component `durableSaga` after `integrationTests`. The seven-argument
  constructor is kept.

What a command line sees: `--durable-saga` with `--database=h2`, or added with `--add-to` to a
workspace on H2, is refused with [`EXT-INIT-5001`](../../diagnostics.md), as is an entity named like a
type the example's sources use or like the service's application class.
