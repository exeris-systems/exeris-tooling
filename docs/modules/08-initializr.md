---
title: Initializr
type: module
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-08
---

# Initializr

**Module:** `eu.exeris:exeris-initializr`

`exeris-initializr` writes a new application on the starter, as a directory or a ZIP archive, from one runnable jar. A backend it writes is a Maven project whose parent is `exeris-app-parent` and which depends on `exeris-app-starter`, with one `@ExerisDomain` entity in `<package>.domain`; the project's own build generates everything else.

It writes a project once. For PostgreSQL it also writes what runs the backend in containers: a compose file, a Dockerfile, and a Flyway service that applies the generated migrations. It does not regenerate, upgrade or inspect an existing project, and it writes no Angular source: a frontend is an npm project that runs `@exeris/codegen-ts` on the backend's metadata.

## Coordinates and dependencies

| Item | Value |
|---|---|
| Group and artifact | `eu.exeris:exeris-initializr` |
| Published | Yes, to Maven Central |
| Bundled | Its one dependency, `exeris-diagnostics`, shaded into the jar |
| Manifest | `Main-Class: eu.exeris.tooling.initializr.cli.InitializrCliMain`, with `Implementation-Version` |
| Versions it writes | `META-INF/exeris/initializr/versions.properties`, filled by its build: the tooling version (the parent's and the npm generator's), and the H2, PostgreSQL driver, JUnit and AssertJ versions |
| Images it writes | `META-INF/exeris/initializr/images.properties`: the PostgreSQL, Flyway, Java runtime, Node and nginx images, each `<name>:<tag>@sha256:<digest>`. PostgreSQL is the image `build.yml` runs its PostgreSQL job on, and Flyway is on the 11.19 line; both are held by `ImagesTest`. The digests are refreshed by hand at each release's cut |

## Contract

```text
java -jar exeris-initializr-<version>.jar [--switch=value ...]
```

| Switch | Default |
|---|---|
| `--topology=backend-only\|e2e` | `backend-only` |
| `--group-id=<groupId>` | `com.example` |
| `--artifact-id=<artifactId>` | `demo` |
| `--package=<package>` | derived from the group and artifact ids |
| `--name=<text>` | the artifact id |
| `--database=postgresql\|h2` | `postgresql` |
| `--entity=<TypeName>` | `Item` |
| `--integration-tests` | off; sets `exeris.integrationTests`, adds `com.h2database:h2` at test scope on PostgreSQL, and pins `src/test/generated-it/**` to LF |
| `--output-dir=<dir>` | `./<artifactId>` |
| `--zip=<file>` | write a ZIP archive instead of a directory |
| `--force` | write into a non-empty directory or over an existing archive |
| `--version`, `--help` | print and exit |

A request is validated on construction, and each of these is refused, the command line with `EXT-INIT-5001`:

- an entity name that is one of `ProjectScaffoldRequest.RESERVED_ENTITY_NAMES` (`UUID`, `Field`, `ExerisDomain`, `String`, the types the entity template refers to by simple name);
- a package whose first segment is `java`, or that holds `$`, which a shell expands in the README's run command;
- an artifact id that does not start with a letter or a digit, ends in a dot, or is longer than `ProjectScaffoldRequest.MAX_ARTIFACT_ID_LENGTH` (100) characters, so the npm name derived from it stays within npm's limit;
- an entity name, a package segment, a group id or an artifact id that is a Windows device name (`CON`, `PRN`, `AUX`, `NUL`, `COM1` to `COM9`, `LPT1` to `LPT9`), compared without regard to case, which Windows cannot extract; for a Maven id the part before its first dot counts;
- a name that holds a character XML 1.0 forbids, a line separator or a bidirectional override;
- for PostgreSQL, an artifact id whose database name (`ProjectScaffoldRequest.databaseName`) is one of `RESERVED_DATABASE_NAMES` (`public`, `none`, `postgres`, `template0`, `template1`) or starts with `pg_`, which PostgreSQL refuses for a role or already holds as a database, an artifact id that does not match `[a-z][a-z0-9]*(-[a-z0-9]+)*` (the compose file names the image `<project>-<service>` after it, which Docker accepts only as a lower-case path component), and an artifact id that is one of `RESERVED_COMPOSE_NAMES` (`db-init`, `frontend`), the names of services of the compose file.

`ZipArchiveGenerator.write` refuses an archive root that is made only of dots, ends in a dot or a space, holds `:`, or starts, before its first dot, with a Windows device name. Every name written to `docker-compose.yml` is a quoted string, and the README title is escaped.

An unknown switch, a positional argument, a switch given twice, a value switch without its value, a flag with one, and a value the request does not accept are argument errors. `--output-dir` and `--zip` exclude each other.

| Topology | Writes |
|---|---|
| `backend-only` | `pom.xml`, `first-build.sh`, the entity, `README.md`, `.gitignore`, `.gitattributes`; with PostgreSQL, `Dockerfile`, `.dockerignore`, `docker-compose.yml` and `compose/databases.sql` |
| `e2e` | The backend under `backend/`; under `frontend/`, a `package.json` that depends on `@exeris/codegen-ts` at the initializr's version and runs `exeris-gen` on the backend's metadata; with PostgreSQL, `backend/Dockerfile`, `backend/.dockerignore`, `frontend/Dockerfile`, `frontend/nginx.conf`, `frontend/.dockerignore`, `docker-compose.yml` and `compose/databases.sql` |

The POM declares only what the starter leaves to the application: the JDBC driver at runtime scope, and JUnit 5 and AssertJ at test scope, with `exeris.tests=true`. It sets `exeris.mainClass` to `<package>.Application` and `<finalName>` to the artifactId, so `exeris-app-parent` writes `target/<artifactId>.jar`, which `java -jar` and the Dockerfile start. `first-build.sh` runs the two-pass first build, `mvn -Dexeris.codegen.skip=true compile` then `mvn verify`. The tree is a function of the request, the versions and the images: the same input gives the same paths, order and bytes.

### The compose file

For PostgreSQL, `docker-compose.yml` starts, in this order:

1. `postgres`, the pinned PostgreSQL 16 image with the superuser `postgres`, a named volume and host port 5432;
2. `db-init`, a one-shot service that runs `compose/databases.sql` on every start. For each service the script makes, if they are absent, a role that cannot bypass row-level security and a database that role owns, and revokes `CONNECT` on it from `PUBLIC`. The kernel refuses a role that bypasses row-level security once a tenant policy is registered, which the superuser would;
3. `migrate-<service>`, a one-shot Flyway service that mounts the service's `src/main/generated/java/db/migration` and runs `migrate` with `-outOfOrder=true` against the service's database. The generated application does not apply its own migrations, because the kernel applies only its own;
4. `<service>`, the backend built from its Dockerfile, which starts after `migrate-<service>` completes, configured by `EXERIS_HTTP_PORT` and `EXERIS_PERSISTENCE_*`;
5. `frontend` (`e2e`), built from `frontend/Dockerfile`: nginx serves the Angular application the generator wrote into `frontend/app/`, gives `index.html` to a request that accepts `text/html`, and proxies every other request to the backend. It is published on host port 8000.

Flyway refuses a migration that changed after it was applied, so after an entity edit `migrate-<service>` fails and the service does not start. In development the loop is `docker compose down -v`, then `docker compose up --build`; a deployed schema is migrated by a migration its owner writes. The files are written for a list of services, of which these topologies have one.

## Hot path

None: build-time. One process per project written.

## Failure modes

The command line exits `0` on success, `1` when the write was refused or failed, and `2` when the arguments were invalid, and prints an identifier on every non-zero exit.

| Situation | Exit | Identifier |
|---|---|---|
| Invalid arguments, or a value the request rejects (an unknown topology or database, an invalid group id, artifact id, package or entity name, a reserved database name) | `2` | `EXT-INIT-5001`, followed by the usage text |
| The output directory is not empty, or the archive exists, without `--force` | `1` | `EXT-INIT-5002`; nothing is written |
| Writing the project fails | `1` | `EXT-INIT-5003`, with the cause |

What to do about each is in the [diagnostics reference](../diagnostics.md). Under `--force`, files at the same paths are replaced and every other file is left in place.

Trade-off: the database is a scaffold default the application owns from its first commit. H2 builds the project and runs its generated tests with no server, but it cannot run the application, because the generated migrations are PostgreSQL SQL; the README of an H2 project says so, and an H2 project has no compose file or Dockerfile.

Trade-off: the images are pinned by digest, so a new project starts on the images of the initializr's release, security fixes included or not.

## Owning ADRs

| ADR | Decision |
|---|---|
| [ADR-091](../adr/ADR-091-opt-in-application-starter.md) | Amendment 5: the initializr, its topologies, versions and command line; Amendment 6: a new project pins its generated trees to LF; Amendment 8: the compose file, the Dockerfiles, the images and the `--integration-tests` option |
| [ADR-095](../adr/ADR-095-stable-diagnostic-identifiers.md) | Amendment 2: the `INIT` area |

## Where this does not apply

- **A frontend with no backend of its own.** ADR-091 Amendment 1's shape 2 is not written; it waits on a way for a backend without `@CapabilityModule` to publish its contract artifact.
- **Capabilities.** Neither the initializr nor a project it writes declares a `@CapabilityModule`; an application adds one itself.
- **An existing project.** Moving a project to a new tooling release is a version bump and a regeneration, not an initializr run.
