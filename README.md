# Exeris Tooling

Build-time tooling for the Exeris platform: annotation processor, code generators,
and end-to-end conformance tests.

This repository contains the **compile-time pipeline** that turns annotated
Entity-First Java sources (`@ExerisDomain`, `@Action`, `@Field`, …) into clean
kernel-target code: handlers, services, repositories, OpenAPI specs, Flyway
migrations, sagas, and corresponding Angular/TypeScript frontend artifacts.

The documentation starts at [`docs/README.md`](docs/README.md): architecture, one page per
module, glossary and stability matrix.

## Requirements

- **Maven on JDK 25 LTS or newer (a GA release).** The reactor compiles at `--release 25` and builds
  class v69 artifacts, including `exeris-codegen-maven-plugin`, whose classes load into
  Maven's own JVM — so an older JDK dies at plugin load with an opaque classworlds
  `UnsupportedClassVersionError` realm dump. A `maven-enforcer` rule fails with one
  clear line instead. No `--enable-preview` anywhere, and none imposed on you.
- Maven 3.9+ (enforced alongside the JDK rule).
- Node 22.12+ to build and run `exeris-codegen-ts`; the **generated** Angular v22 app targets
  Node 22+.
- `eu.exeris:exeris-kernel-*:0.13.2` and `eu.exeris:exeris-sdk-*:0.13.3`, both final
  releases on Maven Central, with Jackson 3 `3.3.0` (the pins in `exeris-tooling-bom/pom.xml`). Every dependency
  resolves from Central with no settings file, and nothing is built from source first. A
  local repository that holds a kernel or SDK of the pinned version fetched from GitHub
  Packages, or installed from source, before
  the release keeps serving it, because Maven never re-fetches a release; delete
  `~/.m2/repository/eu/exeris/exeris-kernel*` and
  `~/.m2/repository/eu/exeris/exeris-sdk*` once. The POMs name no repository of their
  own, because a published POM would hand that registry to every consumer. Take the
  **`eu.exeris`** kernel coordinates, not `eu.exeris.preview` — the preview line is
  JDK 28 EA with `--enable-preview`, and nothing generated here differs between them.

## Pipeline

```
@ExerisDomain Order.java
        ↓
[ exeris-processor ]               ← reads javax.lang.model at build time
        ↓
exeris-metadata/Order.json         ← canonical DomainMetadata (records defined in
                                     exeris-sdk-source-model)
        ↓
[ exeris-codegen-core ]            ← MetadataLoader + GeneratorRegistry
   ├── exeris-codegen-java         ← kernel-target Java emission
   └── exeris-codegen-ts           ← Angular components, services, stores (npm package, separate build)
        ↓
src/main/generated/java/...        ← committed to repo, regenerated on demand
src/app/generated/...              ← the Angular application (exeris-gen's default --output)
```

## Modules

| Module | Stack | Purpose |
|---|---|---|
| [`exeris-diagnostics`](exeris-diagnostics) | Java 25 | The stable diagnostic identifiers (`EXT-PROC`, `EXT-PLUG`, `EXT-GEN`, `EXT-INIT`) every tooling module prints; no dependencies ([reference](docs/diagnostics.md), ADR-095). |
| [`exeris-processor`](exeris-processor) | Java 25 | Annotation processor — extracts `DomainMetadata` from annotated sources at compile time. Self-registered via `@AutoService`. |
| [`exeris-codegen-core`](exeris-codegen-core) | Java 25 | Shared infrastructure: `MetadataLoader`, `GeneratorRegistry`, `KernelArtifactGenerator` interface. |
| [`exeris-codegen-java`](exeris-codegen-java) | Java 25 | Java code generators — kernel-target only (handlers, services, repositories, sagas, events, OpenAPI). |
| [`exeris-codegen-maven-plugin`](exeris-codegen-maven-plugin) | Java 25 | The Maven plugin: `exeris:generate`, `verify-capabilities`, `verify-runtime`, `contract` and `detach`; `exeris-app-parent` binds every goal but `detach`. |
| [`exeris-codegen-cli`](exeris-codegen-cli) | Java 25 | The Java generator as one runnable jar (`java -jar`), for tools that generate outside a Maven build ([below](#running-the-java-generator-without-maven), ADR-097). Not an application dependency. |
| [`exeris-initializr`](exeris-initializr) | Java 25 | Writes a new project on the starter, as one runnable jar ([below](#start-a-new-project), ADR-091 Amendment 5). Not an application dependency. |
| [`exeris-codegen-ts`](exeris-codegen-ts) | Node 22.12+ / TypeScript | Angular generators — component, service, store, guard, form, list, detail, app structure, sagas. |
| [`exeris-e2e-tests`](exeris-e2e-tests) | JUnit 5 | Codegen output verification: generated sources compiled and booted on a real kernel, and the `@Tag("postgres")` classes run on PostgreSQL in the `e2e-postgres` profile. Not published. |
| `exeris-tooling-bom` | — | Bill of materials for this reactor's own build. Not for applications. |
| `exeris-tooling-parent` | — | Common Maven build configuration for this reactor. |
| [`exeris-app-bom`](exeris-app-bom) | — | The tested tooling + kernel + SDK versions, for an application ([Quick start](#quick-start-an-application-on-the-starter)). |
| [`exeris-app-parent`](exeris-app-parent) | — | Parent POM for an application: processor, bound codegen goals, generated resources. |
| [`exeris-app-starter`](exeris-app-starter) | — | The dependency set generated code compiles and runs against (type `pom`). |
| [`exeris-app-starter-it`](exeris-app-starter-it) | Maven Invoker | Builds an application on the parent and the starter with the real plugin. Not published. |
| [`exeris-coverage-aggregate`](exeris-coverage-aggregate) | JaCoCo | Folds the coverage of every module into one report. Not published. |

## Targets

**Single target: Exeris kernel.** Spring/Quarkus/Micronaut/Vanilla generators were
removed in this split — the platform commits to a kernel-native runtime story,
with `exeris-spring-runtime` available as a host-Spring-on-kernel migration
bridge for legacy applications (in a separate repo, not generated by this
tooling).

## Start a new project

From 0.10.0, `eu.exeris:exeris-initializr` writes a new application on the starter below
([ADR-091](docs/adr/ADR-091-opt-in-application-starter.md), Amendment 5). It runs on JDK 25 or newer:

```bash
java -jar exeris-initializr-<version>.jar --group-id=com.example --artifact-id=orders
cd orders
sh first-build.sh      # the two passes of the first build, below
docker compose up --build
```

The project is a POM on `exeris-app-parent` of the initializr's own version, depending on
`exeris-app-starter`, a JDBC driver and the generated tests' JUnit 5 and AssertJ; one
`@ExerisDomain` entity (`--entity`, default `Item`); `first-build.sh`; and a README that says how to
run it. The database is PostgreSQL unless you pass `--database=h2`. A PostgreSQL project also has a
`docker-compose.yml`, a `Dockerfile`, a `.dockerignore` and `compose/databases.sql`; an H2 project has none of them. `docker compose up --build` starts
the server, makes a database and a role for the backend, applies the generated migrations with a
Flyway one-shot service, and starts the backend from the jar `mvn verify` wrote
(`java -jar target/<artifactId>.jar` starts it on the host). The images are pinned by digest. An
entity edit changes a migration Flyway has applied, and the service refuses it: in development run
`docker compose down -v` and start again. An H2 project builds and runs the generated tests but cannot
run the application: the generated migrations are PostgreSQL SQL. `--integration-tests` writes the
backend with the generated integration tests on. `--broker=kafka`, for PostgreSQL only, adds the
Community Kafka binding, its configuration and a broker in the compose file; the generated code is
the same with and without it. `--durable-saga`, for PostgreSQL only, writes an example saga in place of
the example entity, with `durable-demo.sh`, which kills the container while sagas wait and shows a new
process finish them.

`--topology` picks one of three shapes, two of them from ADR-091 Amendment 1:

| `--topology` | What it writes |
|---|---|
| `backend-only` (default) | The Maven project above. |
| `e2e` | The Maven project under `backend/`, and under `frontend/` an npm project whose `npm run generate` runs `@exeris/codegen-ts` on the backend build's metadata and writes the Angular application into `frontend/app/`. With PostgreSQL, a `frontend` service builds that application and serves it with nginx, which proxies an API request to the backend. |
| `workspace` | A root POM that aggregates and parents the services named by `--services=<a>,<b>`, one directory per service, `exeris-workspace.json`, and with PostgreSQL one server with a database and a role per service. `--frontend=<service>` adds `frontend/`. `--add-to=<dir> --artifact-id=<service> [--consumes=<peer>]` adds a service later and declares the peers it consumes (ADR-091 Amendment 8). |

A frontend with no backend of its own is not written: ADR-091 Amendment 8 leaves it out of scope.

The initializr refuses to write into a directory that is not empty unless you pass `--force`, and
writes a ZIP archive instead with `--zip=<file>`. `--help` lists every switch. The exit status is `0`
on success, `1` when the write was refused or failed, and `2` when the arguments were invalid, each
non-zero exit with an `EXT-` identifier ([`docs/diagnostics.md`](docs/diagnostics.md)).

## Quick start: an application on the starter

Tooling generates an application's sources, migrations and OpenAPI, and no build file. Three
published POMs carry the build instead ([ADR-091](docs/adr/ADR-091-opt-in-application-starter.md)),
all versioned with tooling, from 0.9.0:

- **`exeris-app-bom`** names the tooling, kernel and SDK versions this tooling release was built and
  tested against, the kernel's Jackson 3 line, and the starter itself.
- **`exeris-app-parent`** runs the annotation processor, binds `exeris:generate` (`generate-sources`)
  and `exeris:verify-capabilities` + `exeris:verify-runtime` + `exeris:contract` (`process-classes`),
  compiles at `--release 25` on JDK 25+ and Maven 3.9+, and puts the generated migrations (`db/migration`) and
  OpenAPI document (`openapi`) on the classpath.
- **`exeris-app-starter`** (type `pom`) is the dependency set the generated code compiles and runs
  against: the SDK annotations, kernel SPI and Core, the community driver at runtime, the
  composition runtime and Jackson 3.

**From 0.10.0, every tooling artefact is published under the `eu.exeris` group**, the group of the
kernel and SDK artefacts, as in the snippets below. 0.9.0 and earlier are under
`eu.exeris.tooling`; the artifactIds are the same in both groups ([MIGRATION](docs/MIGRATION-0.x-to-1.0.md#0100-train--regeneration-deltas)).

**The JDBC driver and the logging backend are the application's choice.** The starter declares
neither. Generated code logs through `System.Logger`; to route it, put a `System.LoggerFinder`
provider on the classpath. To run on a driver other than the community one, exclude
`eu.exeris:exeris-kernel-community` from the starter and declare yours; `exeris:verify-runtime`
checks for registered providers, not for a particular artefact.

### Route 1: the parent

```xml
<parent>
    <groupId>eu.exeris</groupId>
    <artifactId>exeris-app-parent</artifactId>
    <version>0.11.0</version>
    <relativePath/>
</parent>

<groupId>com.example</groupId>
<artifactId>orders</artifactId>
<version>1.0.0</version>
<description>Your application's description.</description>

<!-- The parent carries Exeris's own publication metadata, and anything you do not declare is
     inherited. State yours, or blank it as here. -->
<url/>
<licenses>
    <license/>
</licenses>
<developers>
    <developer/>
</developers>
<scm>
    <connection/>
    <developerConnection/>
    <tag/>
    <url/>
</scm>

<dependencies>
    <dependency>
        <groupId>eu.exeris</groupId>
        <artifactId>exeris-app-starter</artifactId>
        <type>pom</type>
    </dependency>
    <dependency>
        <groupId>org.postgresql</groupId>
        <artifactId>postgresql</artifactId>
        <version>42.7.14</version>
        <scope>runtime</scope>
    </dependency>
</dependencies>
```

The parent manages the starter's version, so the tooling version appears once, on the parent. The
parent is a published Exeris POM and carries Exeris's `url`, `licenses`, `developers`, `scm` and
`description`; the empty elements above keep them out of your effective POM. A `<resources>` section
in your POM replaces the parent's, so keep its `src/main/generated/java` entry (below) if you
declare one.

### Route 2: an application that already has a parent

Import the BOM and copy the build block. An imported BOM brings `dependencyManagement` only: Maven
imports no properties, `pluginManagement` or goal bindings from it, which is why the block is copied
and why the tooling version is a property of your own.

```xml
<properties>
    <exeris.tooling.version>0.11.0</exeris.tooling.version>
    <maven.compiler.release>25</maven.compiler.release>
    <exeris.mainClass/>
</properties>

<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>eu.exeris</groupId>
            <artifactId>exeris-app-bom</artifactId>
            <version>${exeris.tooling.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>eu.exeris</groupId>
        <artifactId>exeris-app-starter</artifactId>
        <type>pom</type>
    </dependency>
    <!-- your JDBC driver, at runtime scope -->
</dependencies>

<build>
    <resources>
        <resource>
            <directory>${project.basedir}/src/main/resources</directory>
        </resource>
        <resource>
            <directory>${project.basedir}/src/main/generated/java</directory>
            <includes>
                <include>db/migration/**</include>
                <include>openapi/**</include>
            </includes>
        </resource>
    </resources>
    <plugins>
        <!-- BEGIN exeris build block: identical to exeris-app-parent's -->
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-compiler-plugin</artifactId>
            <configuration>
                <annotationProcessorPaths>
                    <path>
                        <groupId>eu.exeris</groupId>
                        <artifactId>exeris-processor</artifactId>
                        <version>${exeris.tooling.version}</version>
                    </path>
                </annotationProcessorPaths>
            </configuration>
        </plugin>
        <plugin>
            <groupId>eu.exeris</groupId>
            <artifactId>exeris-codegen-maven-plugin</artifactId>
            <version>${exeris.tooling.version}</version>
            <executions>
                <execution>
                    <id>exeris-generate</id>
                    <phase>generate-sources</phase>
                    <goals>
                        <goal>generate</goal>
                    </goals>
                </execution>
                <execution>
                    <id>exeris-verify</id>
                    <phase>process-classes</phase>
                    <goals>
                        <goal>verify-capabilities</goal>
                        <goal>verify-runtime</goal>
                        <goal>contract</goal>
                    </goals>
                </execution>
            </executions>
        </plugin>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-dependency-plugin</artifactId>
            <version>3.11.0</version>
            <executions>
                <execution>
                    <id>exeris-copy-dependencies</id>
                    <phase>package</phase>
                    <goals>
                        <goal>copy-dependencies</goal>
                    </goals>
                    <configuration>
                        <outputDirectory>${project.build.directory}/lib</outputDirectory>
                        <includeScope>runtime</includeScope>
                        <excludeTypes>pom</excludeTypes>
                    </configuration>
                </execution>
            </executions>
        </plugin>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-jar-plugin</artifactId>
            <version>3.5.1</version>
            <configuration>
                <archive>
                    <manifest>
                        <addClasspath>true</addClasspath>
                        <classpathPrefix>lib/</classpathPrefix>
                        <useUniqueVersions>false</useUniqueVersions>
                        <mainClass>${exeris.mainClass}</mainClass>
                    </manifest>
                    <manifestEntries>
                        <Enable-Native-Access>ALL-UNNAMED</Enable-Native-Access>
                    </manifestEntries>
                </archive>
            </configuration>
        </plugin>
        <!-- END exeris build block -->
    </plugins>
</build>
```

The block is the one `exeris-app-parent` binds, kept identical to it. The invoker fixture
(`exeris-app-starter-it`) builds route 1 only, so this copy is checked by review, not by a build.

### The first build takes two passes

The processor writes `target/classes/exeris-metadata/*.json` during `compile`, which runs after
`exeris:generate` at `generate-sources`. On a tree with no metadata yet, seed it first:

```bash
mvn compile -Dexeris.codegen.skip=true   # pass 1: compile your entities; the processor writes the metadata
mvn verify                               # pass 2: generate, compile, verify-capabilities, verify-runtime, contract, test
```

Do not `clean` between the passes: it deletes the metadata pass 1 wrote.

The same two passes follow every change to an entity source, not only the first build, because the
metadata `exeris:generate` reads is the previous `compile`'s. A committed generated tree makes a build
with no entity change a single pass; it does not make the metadata current. `exeris:generate` compares
the `sourceDigest` each metadata file carries with the entity's source file, and when they differ it
stops with `EXT-PLUG-2008` before writing anything, naming the entity and this pair of commands.
Without that stop, `javac` would fail inside the old generated tree, or, where the old tree still
compiles, the build would pass on output that is a build behind. A comment or whitespace-only edit to an
entity file changes the text the digest covers, so it takes the two passes as well, apart from trailing
whitespace and line endings, which the digest ignores.

### Run the application

`mvn package`, and so `mvn verify`, writes `target/lib/`, the runtime jars of the application, and
`target/<finalName>.jar`, whose manifest lists those jars as its class path and grants native
access. Set `exeris.mainClass` to the generated entry point, `<base package>.Application`, and the
jar starts the application from any directory:

```xml
<properties>
    <exeris.mainClass>com.example.orders.Application</exeris.mainClass>
</properties>

<build>
    <finalName>orders</finalName>
</build>
```

`finalName` is the jar's name: without it the jar is `<artifactId>-<version>.jar`.

```bash
mvn verify
java -Dexeris.http.port=8080 \
     -Dexeris.persistence.jdbcUrl=jdbc:postgresql://localhost:5432/orders \
     -Dexeris.persistence.username=orders -Dexeris.persistence.password=orders \
     -jar target/orders.jar
```

The community kernel driver reads `exeris.<key>` system properties and `EXERIS_<KEY>` environment
variables, and no file. `exeris:verify-runtime` fails with `EXT-PLUG-2303` when the class named by
`exeris.mainClass` was not compiled. `-Dmdep.skip=true` leaves `target/lib/` unwritten. A project
whose kernel line is `eu.exeris.preview` adds `--enable-preview` to the command.

The kernel applies only its own tables. Apply the application's migrations, which the build writes
to `src/main/generated/java/db/migration`, before the application starts, with Flyway or the
`flyway/flyway` image (`-locations=filesystem:<dir> -outOfOrder=true migrate`). A build that takes
neither the parent nor the build block above launches from the class path instead:

```bash
mvn dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/classpath.txt
java --enable-native-access=ALL-UNNAMED -cp "target/classes:$(cat target/classpath.txt)" \
     com.example.orders.Application
```

### Commit the generated tree once your own code depends on it

Hand-written code that extends or imports a generated type, for example a class that `extends` a
generated `*SagaFlow`, compiles only while that type exists. So once such code is in the tree,
deleting `src/main/generated` and rebuilding is not a safe loop: the first pass compiles your
sources before `exeris:generate` has anything to generate from, and fails on the missing types.
Keep `src/main/generated/java` committed, and regenerate over it rather than from an empty tree.
To own the code outright, run `mvn exeris:detach`. It moves the generated sources into
`src/main/java` and leaves any file that already exists there untouched. Then remove the
`exeris:generate` execution from your build.

### Check the generated tree out with LF line endings

The Java generators write every file with LF line endings on every platform, over an existing file
too, so the same metadata yields the same bytes everywhere. A checkout that converts to CRLF
(`core.autocrlf=true` on Windows) shows every regenerated Java file as changed, by line endings
alone. The TypeScript generator writes a new file as LF, leaves a file that differs from its output
only in line endings as it is, and rewrites a CRLF file as CRLF, so its tree keeps whatever endings
the checkout gave it. Pin the generated roots to LF in the application's `.gitattributes`, so both
trees hold LF in the working copy as in the repository:

```
src/main/generated/** text eol=lf
src/test/generated/** text eol=lf
src/test/generated-it/** text eol=lf
src/app/generated/**  text eol=lf
```

The last line is the TypeScript generator's default output directory; use the directory your
`exeris-codegen.json` or `--output` names.

A project written by `exeris-initializr` already carries these lines for the trees it lays out
(ADR-091 Amendment 6).

### Generated tests

Set `<exeris.tests>true</exeris.tests>` to emit tests for the generated code under
`src/test/generated/java` ([ADR-058](docs/adr/ADR-058-generated-test-emission-channel.md)). They need JUnit 5 and AssertJ in your `test` scope
and nothing else; the starter carries neither.

Set `<exeris.integrationTests>true</exeris.integrationTests>` to emit integration tests under
`src/test/generated-it/java` (ADR-058 Amendment 1). `mvn verify` runs them through Failsafe: they
boot the generated application on a database and call its routes over HTTP. The database follows
the build: an application whose entities are all `GLOBAL` boots on in-memory H2, and needs
`com.h2database:h2` at `test` scope beside JUnit 5 and AssertJ. An application with a `TENANT` or
`UNIVERSE` entity boots on PostgreSQL, and needs `org.testcontainers:testcontainers-postgresql` and
`org.postgresql:postgresql` at `test` scope; `exeris-app-bom` manages the Testcontainers and H2
versions, and the PostgreSQL driver is `42.7.14`, the kernel BOM's. It gets, besides the CRUD tests,
an `<Entity>TenantIsolationIT` per tenant-partitioned entity with REST routes and a create body the
generator can fill, and a `RowLevelSecurityIT`, run as a role that is neither a superuser nor
`BYPASSRLS`. Testcontainers starts the server and needs Docker; without Docker,
`-Dexeris.it.postgres.url=jdbc:postgresql://host:port/db` with `-Dexeris.it.postgres.username` and
`-Dexeris.it.postgres.password` names one, and `-DskipITs` skips the integration tests
(ADR-058 Amendment 2). A tenant-partitioned entity must declare access on its routes
(`@RouteAccess(AUTHENTICATED)`). They are emitted only for an application with no graph entity,
`@Blob` field or `@CapabilityModule`, and whose tenant-partitioned entities declare access; any other
application gets a warning (`EXT-GEN-3105`) and no tree. `-Dexeris.it.application=<class>` boots a
subclass of the generated `Application` instead.

Failsafe is bound by `exeris-app-parent`'s `exeris-integration-tests` profile, which is active only
when `src/test/generated-it/java` exists as the build starts. An application without that directory
binds no Failsafe, so an `*IT` class of its own runs, or does not, exactly as before. Maven decides
activation before `exeris:generate` runs: the build that first writes the directory compiles the
integration tests, and every build after it, including one from a checkout that committed the
directory, runs them. An application that moves the root with `exeris.integrationTestOutputDir`
binds Failsafe itself. On route 2, copy the profile into your own `<profiles>`, and set
`<skipTests>false</skipTests>` and `<skipITs>${skipTests}</skipITs>` in your `<properties>` as the
parent does: Failsafe reads `skipITs` only, so without them `-DskipTests` leaves the integration
tests running:

```xml
<profiles>
    <!-- BEGIN exeris integration-test profile: identical to exeris-app-parent's -->
    <profile>
        <id>exeris-integration-tests</id>
        <activation>
            <file>
                <exists>${basedir}/src/test/generated-it/java</exists>
            </file>
        </activation>
        <build>
            <plugins>
                <plugin>
                    <groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-failsafe-plugin</artifactId>
                    <version>3.7.0</version>
                    <executions>
                        <execution>
                            <id>exeris-integration-tests</id>
                            <goals>
                                <goal>integration-test</goal>
                                <goal>verify</goal>
                            </goals>
                        </execution>
                    </executions>
                </plugin>
            </plugins>
        </build>
    </profile>
    <!-- END exeris integration-test profile -->
</profiles>
```

## Running the Java generator without Maven

From 0.10.0, `eu.exeris:exeris-codegen-cli` is the Java generator and its dependencies in one jar
([ADR-097](docs/adr/ADR-097-generator-catalogue-and-launchable-generator.md)). It runs on JDK 25 or
newer over the metadata the processor wrote, and writes what `exeris:generate` writes:

```bash
java -jar exeris-codegen-cli-<version>.jar \
    --metadata-dir=target/classes/exeris-metadata \
    --output-dir=src/main/generated/java \
    --base-package=com.example.shop \
    --tests --test-output-dir=src/test/generated/java   # optional, ADR-058
```

`--integration-tests --integration-test-output-dir=src/test/generated-it/java` also writes the
generated integration tests, as `-Dexeris.integrationTests=true` does.

`--allow-empty` permits deleting a previously generated tree when no `@ExerisDomain` is found, as
`-Dexeris.codegen.allowEmpty=true` does. `--print-catalogue` prints the generator catalogue
([`docs/generators.md`](docs/generators.md)) and exits. The exit status is `0` on success, `1`
when generation was refused or failed, and `2` when the arguments were invalid, an unknown switch
included; each non-zero exit prints an `EXT-` identifier ([`docs/diagnostics.md`](docs/diagnostics.md)).
An application builds through the Maven plugin; the jar is for tools.

## Build

> **Note:** `exeris-codegen-ts` is **not** part of the Maven reactor. The Java
> and TypeScript generators are built independently — `mvn install` builds only
> the Java side. Build the TS generator separately as shown below.

```bash
mvn clean install                                  # build + test Java modules (no TS)
cd exeris-codegen-ts && npm install && npm test    # frontend generator (separate build)
```

## License

Apache-2.0. See [LICENSE](LICENSE).
