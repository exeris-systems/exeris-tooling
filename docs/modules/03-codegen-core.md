---
title: Codegen core
type: module
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

# Codegen core

**Module:** `eu.exeris:exeris-codegen-core`

`exeris-codegen-core` holds what a generator needs that is not Java emission: the generator interface and its registry, the output writer that owns a generated tree, the derivations from `DomainMetadata` that both the emitted code and the build-time checks must agree on (subsystems, drivers, route requirements), the capability graph with its composition stamp and bytecode Wall scan, and the reader of a peer backend's contract artifact.

It depends on no emission library. JavaPoet stays in [codegen-java](04-codegen-java.md), because a helper whose signature exposes `TypeSpec.Builder` would pull it in here ([ADR-015](../adr/ADR-015-codegen-emission-strategy.md), decision 4).

## Coordinates and dependencies

| Item | Value |
|---|---|
| Group and artifact | `eu.exeris:exeris-codegen-core` |
| Published | Yes, to Maven Central |
| Compile dependencies | `exeris-sdk-source-model`, `exeris-sdk-composition-spec`, `exeris-diagnostics`, Jackson 2 `jackson-databind` and `jackson-datatype-jsr310` |
| Test dependencies | JUnit Jupiter, AssertJ, ArchUnit |

The `ban-host-and-kernel-runtime` enforcer execution holds the resolved graph free of host frameworks and of the kernel runtime. `CodegenCoreArchitectureTest` holds the bytecode: no `javax.lang.model..` other than `Modifier`, no `javax.annotation.processing..`, no clock and no randomness ([DomainMetadata contract](../../.agents/policies/domain-metadata-contract.md), [codegen determinism](../../.agents/policies/codegen-determinism.md)).

## Contract

### Generators

| Type | Guarantee |
|---|---|
| `generator.KernelArtifactGenerator` | One per artifact kind. `generate(DomainMetadata)` returns one `GeneratedFile` or `null` when the generator does not apply. `generateMultiple(metadata)` returns zero or more, and `generateMultiple(metadata, build)` sees every entity of the build; the defaults delegate down the chain. `ArtifactType` names the artifact kind |
| `generator.GeneratorRegistry` | An ordered list of generators. `generateAll(metadata, build)` runs each one whose `supports` holds, in ascending `priority()` order (registration order among equal priorities; the default is 100), and drops `null` results; `generateAll(metadata)` treats the entity as a build of one |
| `generator.GeneratedFile` | One emitted file: its package (or directory), its file name without extension, its content, its `ArtifactType` and its extension, `java` by default |

The build-time pipeline in `exeris-codegen-java` iterates `generateMultiple(metadata, build)` on every registered generator and does not consult `supports`; a generator decides inside `generate` whether to write a file. [ADR-097](../adr/ADR-097-generator-catalogue-and-launchable-generator.md) obligation 9 keeps the generator catalogue off this interface, because the interface is public.

### Output tree ownership

`OutputWriter` writes generated files and records every relative path it writes. `pruneOrphansAndWriteManifest()` deletes each path the previous run's `.exeris-codegen-manifest` listed and this run did not write, prunes the directories that leaves empty, and writes the new manifest, sorted. A file that never appeared in a manifest is never deleted. `countOrphans()` lets a caller ask what a prune would delete before it runs one, which is how the pipeline refuses to wipe a committed tree on empty metadata (`EXT-PLUG-2001`). `preserve(path)` keeps a file the previous manifest listed, when it is still present, in this run's manifest without rewriting it.

### Derivations shared with the emitted code

| Type | Derives | Read by |
|---|---|---|
| `driver.RequiredSubsystems` | The subsystem names the emitted `Application.subsystems()` returns: `http`, `persistence` and `crypto` always; `graph`, `flow`, `events`, `security`, `storage` when some entity needs them. The order is fixed whatever order the domains arrive in | `KernelApplicationGenerator`; `KernelIntegrationScope`, which withholds the generated integration tests from a build that boots `graph` or `storage`, carries a `@CapabilityModule`, or has a tenant-partitioned entity whose routes demand no identity |
| `driver.RequiredDrivers` | The kernel SPIs a provider must be registered for: `SubsystemProvider`, `PersistenceProvider` and `HttpProvider` always; `EventProvider`, `GraphProvider`, `FlowProvider`, `BlobStorageProvider` on the same predicates as the subsystems. `crypto` is deliberately absent: no emitted artifact uses it | `exeris:verify-runtime` |
| `driver.RuntimeDriverCheck` | Which of those SPIs have no `META-INF/services` entry anywhere on a classpath. A file lookup: no consumer class is loaded | `exeris:verify-runtime` |
| `access.RouteRequirements` | The requirement each generated route carries: `PERMIT_ALL`, `AUTHENTICATED`, `ANY_SCOPE` over the declared scopes, or none. The nearest declaration wins, and an action's list replaces its entity's | `KernelApplicationGenerator`, the OpenAPI security builders |

Because the emitted list and the build-time requirement read the same predicates, the default `subsystems()` asks for exactly the subsystems whose providers the build requires, plus `crypto`.

### Capabilities

| Type | Guarantee |
|---|---|
| `capability.CapabilityGraph` | Resolves `@Provides` against `@Requires` over the build's capability modules, and throws `CapabilityGraphException` listing every unsatisfied requirement, version mismatch and cycle. `SCHEMA_VERSION` is `2` |
| `capability.VersionRange` | Parses and matches the version ranges a `@Requires` declares |
| `capability.CompositionStamp` | The validation stamp written into `cap-manifest.json` |
| `capability.CapTierWall` | Scans compiled classes with the JDK Class-File API, adding no dependency, and reports each reference to a host-runtime package, a kernel private package or a sibling capability's `internal` package as a `WallViolation`; `CapTierWallException` carries them |

`CapTierWall` unions the constant pool, field and method descriptors, `Signature` attributes and annotation types. Reflective reach-through by string is not caught, and string constants are deliberately not scanned; the class Javadoc names both limits.

### Peer contracts

The `contract` package reads what another backend publishes under `META-INF/exeris/contract/` ([ADR-048](../adr/ADR-048-cross-app-contract-mesh.md) Amendment 3).

| Type | Guarantee |
|---|---|
| `contract.ContractLayout` | The location, `META-INF/exeris/contract`, and which file names carry which meaning: `cap-manifest.json` is the manifest, `enum_*.json` an enum, `events.json` the per-event specification, and any other `*.json` an entity candidate unless it is a `capability_`, `view_` or `events.json` file |
| `contract.PeerReference` | A peer the consumer declares: a name, exactly one of a path or a `groupId:artifactId:version` coordinate, and the names of the peer's events it lists, none by default. The name is an ASCII letter followed by letters, digits and single hyphens, because it lands in generated source |
| `contract.PeerContractReader` | Reads one contract from a contract directory, a directory holding `META-INF/exeris/contract/`, or a `.jar`. The manifest is required and its `schemaVersion` must be at least `2`. Only the manifest, `enum_*.json` and entity files are read, and `events.json` for a peer whose declaration lists events, each at most 16 MiB; `events.json` must carry `schemaVersion` 1, members it does not know are ignored, and every listed event must be one of its entries; entities and enums are sorted by qualified name. An entity whose `schemaVersion` differs from the SDK's current one is kept and adds a warning; an entity with none is refused |
| `contract.PeerContractResolver` | Reads every declared peer, sorted by name. A coordinate goes to a `CoordinateResolver` the caller supplies, which keeps the Maven resolver out of this module. A name declared twice, and a path that lies inside a module of the current reactor, are refused |
| `contract.PeerContract` | The result: the parsed manifest, the entity and enum files, the warnings, the parsed `events.json` (`null` when the peer lists no event) and the listed event names, sorted and without duplicates |
| `contract.PeerContractException` | A refusal; its message begins `peer '<name>'` |

### Also in the module

`DomainMetadataDefaults` writes into a metadata tree, before it is bound, the defaults the `DomainMetadata` record cannot express: `restApi` `true` when the key is absent, and `false` for an absent `inCreate` or `inUpdate`. It also reads the `standaloneSaga` key, which marks a `@Saga` type with no `@ExerisDomain`. `LoadedDomains` holds a build split by that key into its entities and its standalone sagas.

`MetadataLoader` reads `exeris-metadata/*.json` into a type the caller names, in file-name order, ignoring unknown properties and applying `DomainMetadataDefaults`. The Java pipeline does not call it: `CodegenPipeline.loadDomains` reads the same files with the same defaults and additionally resolves enum types, skips the `enum_` and `capability_` files and splits the build. `CodegenContext` is a record of generation options that no main code in the reactor constructs.

## Hot path

None: build-time. Everything here runs inside `exeris:generate`, the `verify-*` goals or `CodegenMain`. The emitted application does not depend on this module; what it shares with it is the derivation, emitted into the code.

## Failure modes

| Situation | What the caller sees |
|---|---|
| The capability graph does not resolve | `CapabilityGraphException` with its `problems()`. The plugin and `CodegenMain` print it as `EXT-PLUG-2201` |
| A `@Requires` on a kernel SPI type (`eu.exeris.kernel.spi..`) names a type the `KernelTypeCatalog` reports absent, or carries a range | A problem of that `CapabilityGraphException`, prefixed `EXT-PLUG-2207`. With no classpath, or an incomplete one (an unresolved artefact, a missing or unreadable entry) that does not hold the type, the catalog answers unverifiable and `CapabilityGraph.unverifiedKernelRequirements()` lists the requirement (`EXT-PLUG-2208`) |
| A capability module's classes cross the Wall | `CapTierWallException` with its `violations()`, printed as `EXT-PLUG-2203` |
| A class file cannot be read during the Wall scan | `IOException`, printed as `EXT-PLUG-2204` |
| An unparseable version range | `IllegalArgumentException` from `VersionRange.parse` |
| A peer's contract is refused: the location does not exist, is a file that is not a `.jar`, holds no manifest or no contract directory, has a manifest below `schemaVersion` 2 or without one, has an unreadable JSON file, a file over 16 MiB or an entity with no `schemaVersion`; the peer lists events and the contract has no `events.json`, one whose `schemaVersion` is not 1, or one that does not carry a listed event; or the peer is declared twice, has an unusable name or lies inside the current reactor | `PeerContractException` naming the peer. The Maven plugin prints it as `EXT-PLUG-2006` |
| A required SPI has no registration on the runtime classpath | A `RuntimeDriverCheck.Result` whose `missing()` is non-empty; `exeris:verify-runtime` fails with `EXT-PLUG-2302`. `scanned()` is carried so a pass over an empty classpath cannot read as a pass |
| A metadata file named to `MetadataLoader.load` does not exist | `IOException` naming the path |

`RuntimeDriverCheck` proves at least one registered implementation per SPI, nothing more: not that it supplies a given subsystem name, matches a version or starts. Answering those means running the provider, which a build-time gate does not do.

Trade-off: deriving subsystems and drivers from the metadata, not from the emitted `subsystems()` string, means a consumer that overrides `subsystems()` to boot less still gets the full driver requirement. The alternative, reading the string, would check something the running application may not ask for and fail correct builds.

## Owning ADRs

| ADR | Decision |
|---|---|
| [ADR-015](../adr/ADR-015-codegen-emission-strategy.md) | Core stays free of emission libraries |
| [ADR-078](../adr/ADR-078-runtime-driver-gate.md) | The runtime driver gate: required SPIs derived from what was emitted |
| [ADR-105](../adr/ADR-105-generated-route-policy-emission.md) | Route requirements, nearest declaration, any-of over permissions; `security` derived |
| [ADR-055](../adr/ADR-055-cap-tier-wall-guard.md) | The bytecode Wall scan |
| [ADR-024](https://github.com/exeris-systems/exeris-docs/blob/main/adr/ADR-024-capability-composition-model.md) | Capability composition and its build-time validation predicates |
| [ADR-097](../adr/ADR-097-generator-catalogue-and-launchable-generator.md) | The generator catalogue is not a method on `KernelArtifactGenerator` |

## Where this does not apply

- **Emitting Java.** The `Kernel*Generator` classes, JavaPoet and the shared scaffold live in [codegen-java](04-codegen-java.md).
- **The TypeScript side.** `exeris-codegen-ts` carries its own route-requirement and server-owned-field derivations in TypeScript, held to the Java ones by the shared contract files, not by this module ([e2e tests](10-e2e-tests.md)).
- **Boot-time composition.** `cap-manifest.json` is read and asserted at boot by `exeris-sdk-composition-runtime`; this module only writes what it asserts.
