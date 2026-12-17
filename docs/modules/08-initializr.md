---
title: Initializr
type: module
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

# Initializr

**Module:** `eu.exeris:exeris-initializr`

`exeris-initializr` writes a new application on the starter, as a directory or a ZIP archive, from one runnable jar. A backend it writes is a Maven project whose parent is `exeris-app-parent` and which depends on `exeris-app-starter`, with one `@ExerisDomain` entity in `<package>.domain`; the project's own build generates everything else.

It writes a new project, and adds a service to a workspace it wrote, rewriting only the files that obligation 7 of ADR-091 Amendment 8 lists. For PostgreSQL it also writes what runs the backend in containers: a compose file, a Dockerfile, and a Flyway service that applies the generated migrations. It does not regenerate or upgrade an existing project, and it writes no Angular source: a frontend is an npm project that runs `@exeris/codegen-ts` on the backend's metadata.

## Coordinates and dependencies

| Item | Value |
|---|---|
| Group and artifact | `eu.exeris:exeris-initializr` |
| Published | Yes, to Maven Central |
| Bundled | Its one dependency, `exeris-diagnostics`, shaded into the jar |
| Manifest | `Main-Class: eu.exeris.tooling.initializr.cli.InitializrCliMain`, with `Implementation-Version` |
| Versions it writes | `META-INF/exeris/initializr/versions.properties`, filled by its build: the tooling version (the parent's and the npm generator's), and the H2, PostgreSQL driver, JUnit and AssertJ versions |
| Images it writes | `META-INF/exeris/initializr/images.properties`: the PostgreSQL, Flyway, Java runtime, Node, nginx and Kafka images, each `<name>:<tag>@sha256:<digest>`. PostgreSQL is the image `build.yml` runs its PostgreSQL job on, and Flyway is on the 11.19 line; both are held by `ImagesTest`. The digests are refreshed by hand at each release's cut |

## Contract

```text
java -jar exeris-initializr-<version>.jar [--switch=value ...]
```

| Switch | Default |
|---|---|
| `--topology=backend-only\|e2e\|workspace` | `backend-only` |
| `--group-id=<groupId>` | `com.example` |
| `--artifact-id=<artifactId>` | `demo` |
| `--package=<package>` | derived from the group and artifact ids |
| `--name=<text>` | the artifact id |
| `--database=postgresql\|h2` | `postgresql` |
| `--broker=kafka\|none` | `none`; `kafka` adds the Community Kafka binding, a consumer group and a consumer properties file per service, and a broker to the compose file (see [The Kafka broker](#the-kafka-broker)) |
| `--entity=<TypeName>` | `Item`; `Order` with `--durable-saga` |
| `--services=<a>,<b>` | with `workspace`: the services to write, each its own directory and database |
| `--frontend=<service>` | with `workspace`: the service that carries `frontend/`; with `--add-to`: the service being added |
| `--add-to=<dir>` | add the service `--artifact-id` names to the workspace in `<dir>` |
| `--consumes=<a>,<b>` | with `--add-to`: the services of the workspace the new one consumes |
| `--integration-tests` | off; sets `exeris.integrationTests`, adds `com.h2database:h2` at test scope on PostgreSQL, and pins `src/test/generated-it/**` to LF |
| `--durable-saga` | off; writes an example saga that survives its process in place of the example entity: the entity, `<Entity>Fulfilment`, the application class and `durable-demo.sh`; needs PostgreSQL (see [The example saga](#the-example-saga)) |
| `--output-dir=<dir>` | `./<artifactId>` |
| `--zip=<file>` | write a ZIP archive instead of a directory |
| `--force` | write into a non-empty directory or over an existing archive |
| `--version`, `--help` | print and exit |

A request is validated on construction, and each of these is refused, the command line with `EXT-INIT-5001`:

- an entity name that is one of `ProjectScaffoldRequest.RESERVED_ENTITY_NAMES` (`UUID`, `Field`, `ExerisDomain`, `String`, the types the entity template refers to by simple name), and with `--durable-saga` one of `RESERVED_DURABLE_ENTITY_NAMES` (the simple names the example's sources import or declare: `Action`, `Saga`, `SagaStep`, `Long`, `Status`, `Override`, `System`, `List`, `ArrayList`, `Set`, `FlowEngine`, `FlowContext`, `FlowOutcome`, `HttpRouter`, `KernelProviders`, `TransactionalExecutor`, `Application`, `RuntimeComponents`, `Components`) or the application class written for a service (`ProjectScaffoldRequest.applicationClassName`);
- `--durable-saga` with `--database=h2`, and with `--add-to` a service added to a workspace on H2: the saga's progress is kept in PostgreSQL, and an H2 project cannot run the application;
- a package whose first segment is `java`, or that holds `$`, which a shell expands in the README's run command;
- an artifact id that does not start with a letter or a digit, ends in a dot, or is longer than `ProjectScaffoldRequest.MAX_ARTIFACT_ID_LENGTH` (100) characters, so the npm name derived from it stays within npm's limit;
- an entity name, a package segment, a group id or an artifact id that is a Windows device name (`CON`, `PRN`, `AUX`, `NUL`, `COM1` to `COM9`, `LPT1` to `LPT9`), compared without regard to case, which Windows cannot extract; for a Maven id the part before its first dot counts;
- a broker with `--database=h2`, which writes no compose file for the broker to run in; a broker with `--integration-tests`, because the generated integration tests boot the application on the in-memory event provider, which the Kafka binding outranks wherever it is on the classpath; and, outside a workspace, an artifact id `kafka`, the name of the broker's service;
- a name that holds a character XML 1.0 forbids, a line separator or a bidirectional override;
- for PostgreSQL, an artifact id whose database name (`ProjectScaffoldRequest.databaseName`) is one of `RESERVED_DATABASE_NAMES` (`public`, `none`, `postgres`, `template0`, `template1`) or starts with `pg_`, which PostgreSQL refuses for a role or already holds as a database, an artifact id that does not match `[a-z][a-z0-9]*(-[a-z0-9]+)*` (the compose file names the image `<project>-<service>` after it, which Docker accepts only as a lower-case path component), and an artifact id that is one of `RESERVED_COMPOSE_NAMES` (`db-init`, `frontend`), the names of services of the compose file.

`ZipArchiveGenerator.write` refuses an archive root that is made only of dots, ends in a dot or a space, holds `:`, or starts, before its first dot, with a Windows device name. Every name written to `docker-compose.yml` is a quoted string, and the README title is escaped.

For a workspace, `--package` is refused; each service derives its own. A service artifact id (in a workspace, in every database) matches `[a-z][a-z0-9]*(-[a-z0-9]+)*`, has at most `ProjectScaffoldRequest.MAX_SERVICE_NAME_LENGTH` (63) characters, is none of `RESERVED_SERVICE_NAMES` (`postgres`, `db-init`, `frontend`, `kafka`), does not start with `RESERVED_SERVICE_PREFIX` (`migrate-`) and gives a Java peer segment (the artifact id with its hyphens removed) that is not a keyword or a literal. A workspace needs at least one service, none of which has the artifact id of the workspace root; `--consumes` is refused for a new workspace, and so is a `--frontend` that is not one of its services. Two services of one request that share an artifact id, a package or a Java peer segment are refused with `EXT-INIT-5001`.

`--add-to` takes `--artifact-id`, `--package`, `--name`, `--entity`, `--consumes`, `--frontend` (which must name the service being added), `--integration-tests` and `--durable-saga`. It refuses `--topology`, `--group-id`, `--database`, `--broker`, `--services`, `--output-dir`, `--zip` and `--force` with `EXT-INIT-5001`, because the group, the database and the broker are the workspace's.

An unknown switch, a positional argument, a switch given twice, a value switch without its value, a flag with one, and a value the request does not accept are argument errors. `--output-dir` and `--zip` exclude each other.

| Topology | Writes |
|---|---|
| `backend-only` | `pom.xml`, `first-build.sh`, the entity, `README.md`, `.gitignore`, `.gitattributes`; with PostgreSQL, `Dockerfile`, `.dockerignore`, `docker-compose.yml` and `compose/databases.sql`; with `--broker=kafka`, `kafka-consumer.properties` and the broker in `docker-compose.yml`; with `--durable-saga`, `<package>/<Entity>Fulfilment.java`, `<package>/<ArtifactId in Pascal case>Application.java` and `durable-demo.sh` beside the compose file |
| `e2e` | The root `README.md`, `.gitignore` and `.gitattributes`; under `backend/`, `pom.xml`, `first-build.sh`, the sources (the entity, and with `--durable-saga` `<Entity>Fulfilment.java` and the application class); with `--durable-saga`, `durable-demo.sh` at the root; under `frontend/`, a `package.json` that depends on `@exeris/codegen-ts` at the initializr's version and runs `exeris-gen` on the backend's metadata; with PostgreSQL, `backend/Dockerfile`, `backend/.dockerignore`, `frontend/Dockerfile`, `frontend/nginx.conf`, `frontend/.dockerignore`, `docker-compose.yml` and `compose/databases.sql`; with `--broker=kafka`, `backend/kafka-consumer.properties` and the broker in `docker-compose.yml` |
| `workspace` | The root `pom.xml` (the aggregator and the parent of every service), `exeris-workspace.json`, `first-build.sh`, `README.md`, `.gitignore`, `.gitattributes`; per service `<service>/pom.xml`, `README.md` and the entity, and with `--durable-saga` also `<Entity>Fulfilment.java`, the application class and `<service>/durable-demo.sh`; with PostgreSQL `docker-compose.yml`, `compose/databases.sql` and per service `Dockerfile` and `.dockerignore`, and with `--broker=kafka` its `kafka-consumer.properties` and the broker in `docker-compose.yml`; with `--frontend`, `frontend/` as `e2e` writes it, its `generate` script reading the carrying service's metadata |

The POM declares only what the starter leaves to the application: the JDBC driver at runtime scope, and JUnit 5 and AssertJ at test scope, with `exeris.tests=true`. It sets `exeris.mainClass` to `<package>.Application`, or with `--durable-saga` to the example's application class, and `<finalName>` to the artifactId, so `exeris-app-parent` writes `target/<artifactId>.jar`, which `java -jar` and the Dockerfile start. `first-build.sh` runs the two-pass first build, `mvn -Dexeris.codegen.skip=true compile` then `mvn verify`. The tree is a function of the request, the versions and the images: the same input gives the same paths, order and bytes.

### A workspace

A workspace is one Maven reactor. The root POM has packaging `pom`, `exeris-app-parent` as its parent and a `<module>` per service, and manages the JDBC driver, JUnit 5 and AssertJ; a service's POM has the root as its parent and declares its dependencies without a version. `first-build.sh` runs the two passes over the reactor. After it, `mvn verify` builds every service and `mvn -pl <service> -am verify` one service and the services it consumes; `mvn compile`, and `-pl` without `-am`, leave a consumer without its producer's contract.

Each service has an HTTP port, recorded in `exeris-workspace.json` when it is written: 8443 for the service that carries the frontend, otherwise the lowest port from 8080 up that no service has, skipping 8443. The descriptor also holds the groupId, the database, the broker when there is one, each service's package, database name and peers, the versions and images the shared files were written with, and `owned`: the SHA-256 of the bytes last written to each shared file.

`--add-to=<workspace> --artifact-id=<service>` creates `<service>/` and, with `--frontend`, `frontend/`, and refuses with `EXT-INIT-5002` when either exists. It rewrites only the root `pom.xml`, `docker-compose.yml`, `compose/databases.sql` and the descriptor, and a shared file only when its bytes still hash to the value `owned` records. A file edited by hand is left as it is: the initializr prints `EXT-INIT-5101` naming it and the lines to add, and exits `0`. The new files are written first and the descriptor last. Adding `b` to a workspace written with `a` gives the bytes of one written with `--services=a,b`.

`--consumes` names services the workspace already has. For each, in name order, the service's POM declares the peer in `exeris-codegen-maven-plugin`'s configuration by the coordinate `${project.groupId}:<peer>:${project.version}` and lists the producer under the plugin's `<dependencies>` with every transitive dependency excluded, which orders the reactor. When the added service carries the frontend, `frontend/exeris-codegen.json` lists each peer with the path `../<peer>/target/classes`. Only a service being added consumes, so the peer graph has no cycle.

A build of the workspace prints `EXT-GEN-3101` once, for the root: its packaging is `pom` and it holds no entities, so the generator finds no metadata there. This is expected; each service generates its own.

### The compose file

For PostgreSQL, `docker-compose.yml` starts, in this order:

1. `postgres`, the pinned PostgreSQL 16 image with the superuser `postgres`, a named volume and host port 5432;
2. `db-init`, a one-shot service that runs `compose/databases.sql` on every start. For each service the script makes, if they are absent, a role that cannot bypass row-level security and a database that role owns, and revokes `CONNECT` on it from `PUBLIC`. The kernel refuses a role that bypasses row-level security once a tenant policy is registered, which the superuser would;
3. with `--broker=kafka`, `kafka`, one Apache Kafka broker with a health check, which each service waits for ([The Kafka broker](#the-kafka-broker));
4. `migrate-<service>`, a one-shot Flyway service that mounts the service's `src/main/generated/java/db/migration` and runs `migrate` with `-outOfOrder=true` against the service's database. The generated application does not apply its own migrations, because the kernel applies only its own;
5. `<service>`, the backend built from its Dockerfile, which starts after `migrate-<service>` completes, configured by `EXERIS_HTTP_PORT`, `EXERIS_PERSISTENCE_*` and `EXERIS_FLOW_PERSISTENCEENABLED`, which keeps a saga that waits in PostgreSQL, so a saga added later survives a restart;
6. `frontend` (`e2e`, or a workspace with `--frontend`), built from `frontend/Dockerfile`: nginx serves the Angular application the generator wrote into `frontend/app/`, gives `index.html` to a request that accepts `text/html`, and proxies every other request to the backend. It is published on host port 8000.

Flyway refuses a migration that changed after it was applied, so after an entity edit `migrate-<service>` fails and the service does not start. In development the loop is `docker compose down -v`, then `docker compose up --build`; a deployed schema is migrated by a migration its owner writes. The files are written for a list of services: one for `backend-only` and `e2e`, and in a workspace one per service in artifact id order, with one `postgres` and one `db-init`. The top-level compose project name is the root artifact id, lower-cased and with each run of characters outside `a-z`, `0-9`, `_` and `-` turned into a hyphen, so two workspaces on one machine do not share containers; they do share host ports.

### The Kafka broker

`--broker=kafka` needs PostgreSQL, because the broker is a service of the compose file, and is refused with `--integration-tests`. It writes, and changes nothing the build generates: the generated main and test trees, and the metadata they come from, are byte for byte the same with and without it, which the `initializr-broker` invoker fixture compares on a workspace. `TopologyGoldenTest` holds projects written without it to a digest recorded per file.

Per service:

- `pom.xml` declares `eu.exeris:exeris-kernel-community-kafka` at runtime scope, at `${exeris.kernel.version}`, the kernel version `exeris-app-bom` states. The binding outranks the in-memory event provider wherever it is on the classpath, and refuses to start without `events.kafka.bootstrap-servers` and `events.kafka.group-id`. It is read only when an entity declares a `@DomainEvent`, which boots the events subsystem; the starting entity declares none.
- `kafka-consumer.properties` (under `backend/` for `e2e`, in the service's directory in a workspace) holds `enable.auto.commit=false`, which the compose file mounts at `/etc/exeris/kafka-consumer.properties` and names with `events.kafka.consumer-properties-file`. With auto commit off the binding commits a batch after every handler of it returned, and an exception from a handler ends the consumer loop without committing; with it on, a handler that fails loses the event.
- In the compose file, the service waits for `kafka` to be healthy and sets `EXERIS_EVENTS_KAFKA_BOOTSTRAP_SERVERS` (`kafka:19092`), `EXERIS_EVENTS_KAFKA_GROUP_ID` (the service's own artifact id, so each service receives every event of the topics it subscribes to), `EXERIS_EVENTS_KAFKA_TOPIC_PREFIX` and `EXERIS_EVENTS_KAFKA_CONSUMER_PROPERTIES_FILE`. The community driver reads these as the keys `events.kafka.*` (`EXERIS_<KEY>`, dots and hyphens turned into underscores).
- The README describes the settings, the host-run system properties and the two points below.

For the project:

- `kafka` is one KRaft broker, the pinned `apache/kafka:3.9.1` image, listening on `kafka:19092` in the compose network and published on the host at `localhost:9092`, with a named volume. The service name `kafka` is reserved for it.
- The topic prefix is the compose project's name and a dot, the same for every service of the workspace, and a service added with `--add-to` gets the same one. A service consumes only the topics of the event types it registers, so a service with another prefix consumes nothing, and nothing reports it. `exeris-workspace.json` holds `"broker": "kafka"` and the image under `images`, so `--add-to` keeps the workspace's choice and takes no `--broker`.

Who creates the topics: no one in the kernel. The binding at `v0.13.2` has no admin client, and only produces to and subscribes to the names its registered event types give. The broker creates a topic when a client first asks for its metadata, because `auto.create.topics.enable` is on (the compose file sets it) and the Kafka clients' `allow.auto.create.topics` is on by default; the topic has the one partition `num.partitions` gives. A consumer that subscribes before anything was published therefore creates the topic empty, and its group reads it from the start (`auto.offset.reset=earliest`), so no service has to start first. A deployment creates its topics itself. `compose-smoke.sh broker` starts a consumer on a topic nothing has published to and checks that the topic exists before the first record and that the record arrives.

The binding binds no payload codec registry at the pin, so a generated publisher sends every event with an empty payload, and a generated subscriber for a peer's events refuses to subscribe when an event has a payload. The initializr writes no override, because the choice of codec is the application's. The README shows the override: `eventPayloadCodecRegistry()` of the generated `RuntimeComponents`, returning a registry with the Community JSON codec, in a subclass of `Application` that `exeris.mainClass` names. It also tells the user to declare `eu.exeris:exeris-kernel-community` at compile scope, because the project reaches it at runtime scope only. The delivery of an event between two generated services is held by `exeris-e2e-tests`, not here.

### The example saga

`--durable-saga` writes, in place of the plain entity, an example that a process killed at any point of it does not end (ADR-091 Amendment 10). It needs PostgreSQL, applies to every service the run writes and to a service added with `--add-to`, and combines with `--broker`, `--frontend` and `--integration-tests`. Without `--entity` the entity is `Order`. Every PostgreSQL project, with or without the option, sets `EXERIS_FLOW_PERSISTENCEENABLED` in its compose file and passes `exeris.flow.persistenceEnabled` in its README's command for the host; `TopologyGoldenTest` holds projects written without the option to a digest recorded per file. The option is not recorded in `exeris-workspace.json`: nothing reads it again.

Per service:

- `<Entity>`, `versioned = true`, with `title`, a read-only `status` (`NEW`, `STARTED`, `AWAITING_DECISION`, `APPROVED`, `REJECTED`, `SHIPPED`, `RELEASED`), the actions `approve` and `reject`, and `@Saga(name = "<Entity>Fulfilment")` with an `API` trigger and the steps `reserve` (compensated by `release`), `awaitDecision` and `ship`.
- `<Entity>Fulfilment` in the base package extends the generated flow and holds the step bodies. `awaitDecision` returns `PARK`, `ship` returns `FAIL` for a rejected row, which makes the kernel run `release`, and `start` stores `STARTED` before it schedules.
- `<ArtifactId in Pascal case>Application` in the base package extends `Application`, installs `<Entity>Fulfilment` through `create<Entity>FulfilmentFlow()`, stores a new row as `NEW`, wakes the saga when the service stores a decision, and before the first request reads the rows whose status is `STARTED`, `AWAITING_DECISION`, `APPROVED` or `REJECTED`, starts the saga for each and wakes it when the row holds a decision. `exeris.mainClass` names it. The kernel wakes no parked saga by itself, and a snapshot exists only from the first park on, so the row decides.
- A profile `seed-metadata` in the POM, active when `exeris.codegen.skip=true`. Pass 1 of `first-build.sh` compiles the project before anything is generated, so the profile leaves `<Entity>Fulfilment` and the application class out of that compile, and sets `maven.compiler.failOnError` to `false` for a class the application adds that uses a generated type. The annotation processor writes the metadata in either case, and pass 2 compiles every class.
- `durable-demo.sh`, executable, beside `docker-compose.yml` for `backend-only` and `e2e` and in the service's directory in a workspace. It creates two rows and starts a saga for each, kills the service's container with `docker compose kill`, starts it again, approves one row and rejects the other, waits for `SHIPPED` and `RELEASED`, prints the service's log lines of both processes, and exits non-zero when a row does not arrive. It needs a running `docker compose up` and `curl`.
- A README section that names the guarantee and its limits: progress is kept when a saga parks, fails or ends and not after each step, so a step can run twice; one instance of a service owns its sagas; an undecided saga waits, and nothing acts on its deadline until it is woken; a renamed or reordered step stops the sagas that wait at it.

The hand-written classes are not generated and not rewritten by a later build. What the build generates is the same as for a plain project with the same entity, which the `initializr-durable-saga` invoker fixture compares: it builds the project and its generated unit and integration tests, and checks the compiled classes and the manifest's `Main-Class`. `compose-smoke.sh durable` runs `durable-demo.sh` against PostgreSQL, then stores an approval while the service is stopped and expects the next start alone to bring the row to `SHIPPED`.

## Hot path

None: build-time. One process per project written.

## Failure modes

The command line exits `0` on success, `1` when the write was refused or failed, and `2` when the arguments were invalid, and prints an identifier on every non-zero exit.

| Situation | Exit | Identifier |
|---|---|---|
| Invalid arguments, or a value the request rejects (an unknown topology or database, an invalid group id, artifact id, package or entity name, a reserved database name) | `2` | `EXT-INIT-5001`, followed by the usage text |
| The output directory is not empty, or the archive exists, without `--force` | `1` | `EXT-INIT-5002`; nothing is written |
| Writing the project fails | `1` | `EXT-INIT-5003`, with the cause |
| `--add-to` names a directory with no readable `exeris-workspace.json` of format 1 | `1` | `EXT-INIT-5004`; nothing is written |
| The service to add has the artifact id, package or Java peer segment of a service of the workspace, or the artifact id of the root, or is a second frontend | `1` | `EXT-INIT-5005`; nothing is written |
| `--consumes` names a service the workspace does not have, or the service being added | `1` | `EXT-INIT-5006`; nothing is written |
| A shared file `--add-to` would rewrite was edited by hand | `0` | `EXT-INIT-5101`, followed by the lines to add; the service is written |

What to do about each is in the [diagnostics reference](../diagnostics.md). Under `--force`, files at the same paths are replaced and every other file is left in place.

Trade-off: the database is a scaffold default the application owns from its first commit. H2 builds the project and runs its generated tests with no server, but it cannot run the application, because the generated migrations are PostgreSQL SQL; the README of an H2 project says so, and an H2 project has no compose file or Dockerfile.

Trade-off: a Kafka project cannot also run the generated integration tests, and a service added to its workspace cannot either.

Trade-off: the images are pinned by digest, so a new project starts on the images of the initializr's release, security fixes included or not.

## Owning ADRs

| ADR | Decision |
|---|---|
| [ADR-091](../adr/ADR-091-opt-in-application-starter.md) | Amendment 5: the initializr, its topologies, versions and command line; Amendment 6: a new project pins its generated trees to LF; Amendment 8: the workspace topology, adding a service and peers, the compose file, the Dockerfiles, the images and the `--integration-tests` option; Amendment 10: the `--durable-saga` example and `EXERIS_FLOW_PERSISTENCEENABLED` |
| [ADR-095](../adr/ADR-095-stable-diagnostic-identifiers.md) | Amendment 2: the `INIT` area |
| [ADR-115](../adr/ADR-115-a-generated-service-receives-a-declared-peers-events.md) | Obligation 18: the broker option, its consumer settings, one topic prefix per workspace and the broker in the compose file |

## Where this does not apply

- **A frontend with no backend of its own.** ADR-091 Amendment 1's shape 2 is not written, and Amendment 8 leaves a frontend-only service out of scope. The source it would read, a backend's contract artifact, is published by every backend in its jar through `exeris:contract` ([ADR-048](../adr/ADR-048-cross-app-contract-mesh.md) Amendment 3).
- **Capabilities.** Neither the initializr nor a project it writes declares a `@CapabilityModule`; an application adds one itself.
- **An existing `backend-only` or `e2e` project.** It is not turned into a workspace, and a service of a workspace is not removed or renamed by command. An existing service takes a peer by a hand edit its README shows.
- **An existing project.** Moving a project to a new tooling release is a version bump and a regeneration, not an initializr run.
