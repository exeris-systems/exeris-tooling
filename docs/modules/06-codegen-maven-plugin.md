---
title: Maven plugin
type: module
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

# Maven plugin

**Module:** `eu.exeris:exeris-codegen-maven-plugin`, goal prefix `exeris`

`exeris-codegen-maven-plugin` runs the Java pipeline inside an application's Maven build and checks what the build hands the generated code: `generate` writes the generated trees, `verify-capabilities` validates the capability graph and the Wall against fresh metadata, `verify-runtime` checks that a kernel driver is on the runtime classpath, `contract` publishes the backend's contract artifact inside its jar, and `detach` hands the generated sources to the application.

Each goal is a thin shell. Emission and every check live in `CodegenPipeline` and [codegen-core](03-codegen-core.md); the plugin chooses where to read metadata and where to write sources, and maps failures to `EXT-PLUG` identifiers.

## Coordinates and dependencies

| Item | Value |
|---|---|
| Group and artifact | `eu.exeris:exeris-codegen-maven-plugin`, packaging `maven-plugin` |
| Published | Yes, to Maven Central; managed in `exeris-app-bom`'s `pluginManagement`, and its goals bound by `exeris-app-parent` |
| Compile dependencies | `exeris-codegen-java`, `exeris-diagnostics`; `maven-plugin-api`, `maven-core`, `maven-plugin-annotations` provided; the Maven resolver comes with `maven-core` |
| JDK | Its classes load into Maven's own JVM, so Maven must run on JDK 25 or newer; the reactor's enforcer rule says so in one line |

## Contract

Every goal is `threadSafe`.

| Goal | Default phase | Parameters (user property, default) |
|---|---|---|
| `generate` | `generate-sources` | `exeris.metadataDir` (`${project.build.outputDirectory}/exeris-metadata`), `exeris.outputDir` (`src/main/generated/java`), `exeris.basePackage` (unset), `exeris.codegen.skip` (`false`), `exeris.codegen.allowEmpty` (`false`), `exeris.tests` (`false`), `exeris.testOutputDir` (`src/test/generated/java`), `exeris.integrationTests` (`false`), `exeris.integrationTestOutputDir` (`src/test/generated-it/java`), `exeris.addCompileSourceRoot` (`true`), `peers` (none; no user property) |
| `verify-capabilities` | `process-classes` | `exeris.metadataDir`, `exeris.classesDir` (`${project.build.outputDirectory}`), `exeris.codegen.skip`, `exeris.wall.skip` (`false`) |
| `verify-runtime` | `process-classes` | `exeris.metadataDir`, `exeris.codegen.skip`, `exeris.verifyRuntime.skip` (`false`), `exeris.mainClass` (unset); reads the resolved runtime classpath |
| `contract` | `process-classes` | `exeris.metadataDir`, `exeris.contractDir` (`${project.build.outputDirectory}/META-INF/exeris/contract`), `exeris.codegen.skip`, `exeris.contract.skip` (`false`) |
| `detach` | none (run by hand) | `exeris.generatedDir` (`src/main/generated/java`), `exeris.targetDir` (`src/main/java`), `exeris.gitignore` (`.gitignore`), `exeris.ignoreEntry` (`src/main/generated/`), `exeris.failOnConflict` (`false`) |

### `generate`

Runs `CodegenPipeline.run`, under `exeris.tests` `runTests`, and under `exeris.integrationTests` `runIntegrationTests`, and registers each output root as a compile or test-compile source root unless `exeris.addCompileSourceRoot=false`. Because the processor writes metadata during `compile`, which runs after `generate-sources`, the metadata this goal reads is the previous build's. The first build of a project is two passes: `mvn compile -Dexeris.codegen.skip=true` to seed the metadata, then an ordinary build.

When `verify-capabilities` is bound at `process-classes` or later, a capability-graph failure here degrades to a warning, the previous `cap-manifest.json` is kept, and the later gate decides on fresh metadata. Without that gate the failure stays fatal here.

After writing, the goal compares the artifacts the generated code imports, plus H2, which the generated integration tests need at test runtime (`RequiredCompileArtifacts`), with the dependencies Maven collected for the module, and warns with `EXT-PLUG-2004` for each one absent. The check reads coordinates from dependency collection and downloads nothing.

#### `peers`

A consumer of another backend's contract declares it under `peers` ([ADR-048](../adr/ADR-048-cross-app-contract-mesh.md) Amendment 3). Each entry has a `name`, which the consumer chooses and which must be a letter followed by letters, digits and single hyphens, and exactly one of:

- `path`: a contract directory, a directory that holds `META-INF/exeris/contract/` (such as a `target/classes`), or a `.jar`, of which only the entries under `META-INF/exeris/contract/` are read and nothing is extracted;
- `coordinate`: `groupId:artifactId:version` of the backend's main jar, resolved through the Maven resolver against the project's remote repositories. It is not added to the project's dependencies, so the peer's jar is not on the module's classpath. A jar whose checksum does not match, or whose repository serves no checksum, is refused whatever the build's own checksum flags (`-c`, `-C`).

```xml
<plugin>
  <groupId>eu.exeris</groupId>
  <artifactId>exeris-codegen-maven-plugin</artifactId>
  <configuration>
    <peers>
      <peer><name>billing</name><coordinate>com.acme:billing-service:1.4.0</coordinate></peer>
    </peers>
  </configuration>
</plugin>
```

A peer entry may also list `events`, the names of the peer's events as its `events.json` writes them:

```xml
<peer>
  <name>billing</name><coordinate>com.acme:billing-service:1.4.0</coordinate>
  <events><event>InvoicePaidEvent</event></events>
</peer>
```

The goal reads a peer's `events.json` only when its entry lists events, and skips the file by name for any other peer. It accepts `schemaVersion` 1 and ignores members it does not know, at every level. An `events.json` that is not a JSON object, that has no `events` array or whose `schemaVersion` is not 1, a listed event with no `events.json` in the contract, and a listed event the file does not carry are refused with `EXT-PLUG-2006`. A listed name selects every entry of `events.json` with that name; a name listed twice is read once. A listed event gives a subscriber ([ADR-115](../adr/ADR-115-a-generated-service-receives-a-declared-peers-events.md) obligations 5 to 13): the goal writes `<basePackage>.peers.<segment>.<Entity>EventSubscriber` for each peer entity that owns a listed event, and the build's `RuntimeComponents` and `RuntimeLifecycle` wire it. Two events, own or listed, that cannot be registered together (one ordinal for different events, or one name for different specs) fail the goal with `EXT-PLUG-2009` before anything is written. A peer that lists no event changes no generated file.

Every peer's contract is read before anything is generated, in declared-name order, and each refusal names the peer and carries `EXT-PLUG-2006`. A manifest below `schemaVersion` 2, a missing manifest, and an entity with no `schemaVersion` are refused; an entity whose `schemaVersion` differs from this build's is a warning, `EXT-PLUG-2007`. From each contract the goal writes the peer's types and clients into the generated tree, in `<basePackage>.peers.<segment>` (the peer name lower-cased, hyphens removed): a record per entity that serves an HTTP API, an enum per enum, and a client per entity with `restApi = true`, whatever the producer's `internalClient` is. A segment that is a Java keyword or literal or not an identifier, two peers with the same segment, and two types of one peer with the same simple name are refused with `EXT-PLUG-2006`. Nothing is written for a build with no `@ExerisDomain` entity, since the base package places the peer.

Maven orders reactor modules by project dependencies, the parent, plugin dependencies and build extensions, and a `path` creates no edge. A consumer in the same reactor as its producer declares the peer by `coordinate` and lists the producer under this plugin's `<dependencies>`, with its transitive dependencies excluded, which orders the reactor and puts the producer's jar in the plugin's realm; nothing loads its classes, and the producer is not on the consumer's classpath. A `path` that lies inside a module of the current build is refused. A build that stops before `process-classes` (`mvn compile`) leaves the producer with no contract, and the consumer is refused with the missing contract named.

### `verify-capabilities`

Validates the capability graph over the metadata the processor wrote in this build's `compile`, then scans `exeris.classesDir` with `CapTierWall`. It writes nothing. A build with no capability metadata passes.

### `generate` and metadata older than the sources

Before it writes anything, `generate` recomputes each entity's `sourceDigest` from its source file and compares it with the one in the metadata. A mismatch fails the build with `EXT-PLUG-2008`, which names the entity and gives the two passes (`mvn compile -Dexeris.codegen.skip=true`, then the build again). The comparison is made only when the metadata carries a digest and the current `schemaVersion`, and exactly one compile source root holds `<package>/<Entity>.java`; any other case builds as before. There is no property to skip it: `exeris.codegen.skip` skips generation, and with it the check.

### `verify-runtime`

Fails when an SPI that `RequiredDrivers` derives from the emitted artifacts has no `META-INF/services` registration on the runtime classpath. It accepts any driver that registers the providers, not a particular artifact ([ADR-078](../adr/ADR-078-runtime-driver-gate.md)).

It also fails when `exeris.mainClass` is set and has no class file under `${project.build.outputDirectory}`: `exeris-app-parent` passes the property to `maven-jar-plugin` as the jar's `Main-Class`, and a jar that names a class it does not hold cannot start. An unset or empty property is not checked. `exeris.verifyRuntime.skip` degrades both failures to warnings that carry the same identifier: the build reports `EXT-PLUG-2302` or `EXT-PLUG-2303` and does not fail ([ADR-091](../adr/ADR-091-opt-in-application-starter.md) Amendment 8).

### `contract`

Writes `META-INF/exeris/contract/` under the class output, so that it is in the backend's jar:

- `cap-manifest.json`, the resolved capability graph of the build. A build with no `@CapabilityModule` writes the graph of the empty composition: `schemaVersion` 2, a validated stamp over the empty module set, and empty `modules`, `resolutions`, `initOrder` and `warnings`. The graph is built with the serializer and the `exeris.composition.version` input `exeris:generate` uses, so for the same metadata the two manifests are byte-identical;
- `events.json`, when the build declares at least one `@DomainEvent`: per event, the name, ordinal and topic it travels under and the schema of its payload ([ADR-115](../adr/ADR-115-a-generated-service-receives-a-declared-peers-events.md) obligations 1 to 3). It is serialized by the pipeline from the metadata the publishers are generated from, and a build with no event writes no such file;
- each entity's metadata file and each `enum_*.json` from `exeris.metadataDir`, byte for byte, under the same file name. `view_*.json` and `capability_*.json` are not published.

The directory is deleted and written anew, so the contract holds what the metadata of this build holds. A graph that does not resolve fails the goal before anything is deleted. The contract is as fresh as `exeris-metadata/`: an incremental build that leaves a deleted entity's file there publishes it, and a build with `clean` does not. A module with `pom` packaging has no jar and writes nothing.

### `detach`

Moves the files under `exeris.generatedDir` byte for byte into `exeris.targetDir`, prunes the emptied generated tree and removes `exeris.ignoreEntry` from the ignore file. A missing or empty generated tree is a no-op, so rerunning is safe. A file that already exists at the target is a conflict and is left in place, never overwritten. After it the application owns the code and removes the `generate` execution from its build. It moves the one tree `exeris.generatedDir` names; the generated-test and integration-test trees are not moved.

## Hot path

None: build-time. Each goal runs once per module per build.

## Failure modes

| Goal | Situation | What the build sees |
|---|---|---|
| `generate` | No metadata, and a previous run owns a committed tree | Failure `EXT-PLUG-2001`; nothing deleted. `-Dexeris.codegen.allowEmpty=true` permits the teardown |
| `generate` | Reading metadata or writing the main tree fails | Error `EXT-PLUG-2002`, ending with the cause |
| `generate` | Writing the generated-test tree fails | Error `EXT-PLUG-2003` |
| `generate` | Writing the generated integration-test tree fails | Error `EXT-PLUG-2005` |
| `generate` | `exeris.integrationTests` on a build the integration tests do not boot: a tenant-partitioned entity whose routes declare no access or are public, a graph entity, a `@Blob` field or a `@CapabilityModule` | Warning `EXT-GEN-3105` naming the reason; nothing written or pruned in that root |
| `generate` | A generated import's artifact, or the database under `exeris.integrationTests` (H2; PostgreSQL's driver for a tenant build), is not on the classpath | Warning `EXT-PLUG-2004` naming `groupId:artifactId`; `javac` fails next on a missing import, the integration tests on a missing driver; add H2, or Testcontainers' PostgreSQL module and the PostgreSQL driver for a tenant build, at test scope (ADR-058 Amendments 1 and 2) |
| `generate` | An entity's `sourceDigest` differs from the one recomputed from its source: the metadata is older than the source | Failure `EXT-PLUG-2008` naming the entity and the two passes; nothing written |
| `generate` | A refusal from the pipeline: an entity outside a `.domain` package (`EXT-PROC-1033`), a field type the repository cannot store (`EXT-GEN-3003`), a `SCHEDULED` saga trigger (`EXT-PROC-1036`), an `EVENT` trigger that matches no `@DomainEvent` of the build or more than one (`EXT-PROC-1038`) | Failure carrying the pipeline's message |
| `generate` | Two events, own or a peer's listed ones, that cannot be registered together | Failure `EXT-PLUG-2009`; nothing written |
| `generate`, `verify-capabilities` | The capability graph does not resolve | Failure `EXT-PLUG-2201`, every problem listed |
| `verify-capabilities` | Capability metadata cannot be read | Error `EXT-PLUG-2202` |
| `verify-capabilities` | A capability module's classes cross the Wall | Failure `EXT-PLUG-2203` |
| `verify-capabilities` | A class file cannot be read during the scan | Error `EXT-PLUG-2204` |
| `verify-capabilities` | `exeris.wall.skip=true` | Warning `EXT-PLUG-2205` on every build |
| `verify-capabilities` | Capability modules declared, no compiled class found | Warning `EXT-PLUG-2206` |
| `generate`, `verify-capabilities`, `contract` | A `@Requires` on a kernel SPI type names a type the compile classpath's kernel does not have, or carries a version range | Failure `EXT-PLUG-2201` listing `EXT-PLUG-2207` for each; a satisfied one is listed in `cap-manifest.json` as `providedByKernel` and logged as provided by the kernel |
| `generate` | A `@Requires` on a kernel SPI type, and a main-scope dependency that cannot be resolved while the type is not on the others | Warning for each unresolved dependency, then `EXT-PLUG-2208`; `verify-capabilities` decides |
| `verify-runtime` | Metadata cannot be read | Error `EXT-PLUG-2301` |
| `verify-runtime` | A required SPI has no provider on the runtime classpath | Failure `EXT-PLUG-2302` naming what is missing |
| `verify-runtime` | `exeris.mainClass` names a class the build did not compile | Failure `EXT-PLUG-2303` naming the class; a warning with `exeris.verifyRuntime.skip=true` |
| `generate` | A declared peer's contract is refused: unreadable or unresolvable, no manifest, manifest below `schemaVersion` 2, an entity with no `schemaVersion`, a package segment that is not a Java package name or is shared by two peers, two types of one peer sharing a simple name, a `<path>` inside the current build, a downloaded jar whose checksum does not match, or whose repository serves no checksum (refused whatever the build's own checksum flags) | Failure `EXT-PLUG-2006` naming the peer; nothing generated |
| `generate` | A peer entity's `schemaVersion` differs from this build's | Warning `EXT-PLUG-2007` naming the peer, the entity and both versions |
| `contract` | The capability graph does not resolve | Failure `EXT-PLUG-2401`, every problem listed; the previous contract stays |
| `contract` | The metadata cannot be read or the contract cannot be written | Error `EXT-PLUG-2401`, ending with the cause |
| `detach` | Moving the sources or editing the ignore file fails | Error `EXT-PLUG-2101`; the tree may be partly moved |
| `detach` | Files already exist at the target | Warning `EXT-PLUG-2102`, or a failure under `exeris.failOnConflict=true` |

What to do about each is in the [diagnostics reference](../diagnostics.md). An I/O failure ends with the cause's `toString()`, so it is visible without `mvn -e`.

Trade-off: binding `generate` before `compile` makes the generated sources part of the same build, at the price of reading the previous build's metadata. The two-pass first build and the deferred capability verdict are what that costs; `exeris-app-parent` binds the goals so that a consumer pays it once.

## Owning ADRs

| ADR | Decision |
|---|---|
| [ADR-078](../adr/ADR-078-runtime-driver-gate.md) | `verify-runtime` |
| [ADR-055](../adr/ADR-055-cap-tier-wall-guard.md) | The Wall scan behind `verify-capabilities` |
| [ADR-058](../adr/ADR-058-generated-test-emission-channel.md) | `exeris.tests` and the separate test root; Amendment 1, `exeris.integrationTests` and the integration-test root; Amendment 2, PostgreSQL for a tenant build |
| [ADR-095](../adr/ADR-095-stable-diagnostic-identifiers.md) | The `EXT-PLUG` identifiers, grouped by goal |
| [ADR-091](../adr/ADR-091-opt-in-application-starter.md) | Which goals `exeris-app-parent` binds, and where |
| [ADR-048](../adr/ADR-048-cross-app-contract-mesh.md) | The contract artifact `contract` writes and the `peers` `generate` reads: Amendment 3 |

## Where this does not apply

- **Reattaching a detached tree.** There is no `reattach` goal; the edit-safety question is open in [RFC-2026-06-05](../rfc/RFC-2026-06-05-reattach-edit-safety-and-provenance.md).
- **Generating the frontend.** The plugin runs the Java pipeline only; the Angular application comes from `exeris-gen`.
- **A build without Maven.** [codegen-cli](07-codegen-cli.md) runs the same pipeline from `java -jar`.
- **Plugin API stability.** No ADR freezes the goals or their parameters; see the [stability matrix](../stability-matrix.md).
