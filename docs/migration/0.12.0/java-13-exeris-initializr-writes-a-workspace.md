---
title: "0.12.0 migration step: exeris-initializr writes a workspace of several services"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

### `exeris-initializr` writes a workspace of several services

`--topology=workspace --services=<a>,<b>` writes a root POM that aggregates the services and is their
parent, one directory per service, `exeris-workspace.json`, `first-build.sh`, and for PostgreSQL one
`docker-compose.yml` and one `compose/databases.sql` with a database and a role per service.
`--add-to=<workspace> --artifact-id=<service>` adds a service, and `--consumes` declares the peers it
consumes. The workspace change leaves what `backend-only` and `e2e` write unchanged.

What a caller of the Java API sees:

- `ProjectScaffoldRequest` gains three components between `entityName` and `integrationTests`:
  `services`, `consumes` and `frontendService`. `integrationTests` follows them as the eleventh
  component. The seven-argument constructor is kept and leaves them empty, empty and `null`. There is
  no eight-argument constructor: a caller that sets `integrationTests`, and a record pattern over the
  request, name all eleven values.
- `ProjectTopology` gains `WORKSPACE`. A `switch` over the topology that has no default must name it.
- `WorkspaceAdder.add(Path, ServiceAddition)` adds a service to a workspace directory.

What a command line sees:

- A workspace service's artifactId matches `[a-z][a-z0-9]*(-[a-z0-9]+)*`, has at most 63 characters,
  is none of `postgres`, `db-init`, `frontend` and `kafka`, and does not start with `migrate-`.
  `--package` is refused with `--topology=workspace`.
- A shared file edited by hand is left as it is by `--add-to`. The initializr prints `EXT-INIT-5101`
  and the lines to add, and exits `0`. The cost is that the workspace builds without the new service
  until those lines are in the file. The other new refusals are `EXT-INIT-5004`, `EXT-INIT-5005`
  and `EXT-INIT-5006`; see the [diagnostics reference](../../diagnostics.md).
- A project that exists as `backend-only` or `e2e` is not turned into a workspace, and an existing
  service does not take a peer by command. Both are hand edits that the service README shows.
