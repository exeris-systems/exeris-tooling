---
title: End-to-end tests
type: module
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-08
---

# End-to-end tests

**Modules:** `exeris-e2e-tests`, `exeris-app-starter-it`, `exeris-coverage-aggregate`; none is published

`exeris-e2e-tests` is where the pipeline is held to what it produces: generated sources compiled against the real kernel jars, generated applications booted on a real kernel, generated SQL run on H2 and PostgreSQL, and the contract files that the Java build and the TypeScript build both read. `exeris-app-starter-it` builds whole applications on the published POMs with the real plugin. `exeris-coverage-aggregate` folds coverage from every module into one report.

Unit tests of each module stay in that module. These modules test the seams between modules, and between the tooling and the kernel, which no module can test alone.

## Coordinates and dependencies

| Module | Shape | Release |
|---|---|---|
| `exeris-e2e-tests` | Test sources only, under `eu.exeris.e2e` (`app`, `boot`, `build`, `caps`, `codegen`, `examples`, `postgres`) | `maven.deploy.skip`, and excluded from the Central upload |
| `exeris-app-starter-it` | Maven Invoker fixtures under `src/it/`, no code | Same |
| `exeris-coverage-aggregate` | JaCoCo `report-aggregate`, no code | Same, and `maven.install.skip` |

`exeris-e2e-tests` puts the processor, `exeris-codegen-core` and `exeris-codegen-java` beside the real `exeris-kernel-spi`, `-core`, `-community`, `-community-testkit` and `exeris-sdk-composition-runtime` at test scope, with H2, the PostgreSQL driver, Jackson 3 and swagger for reading what was emitted. The versions come from `exeris-tooling-bom`; no test restates one.

## Contract

### What the gates prove

| Gate | What it holds |
|---|---|
| `KernelCodegenCompileTest` | Generated sources compile with `javac` against the real kernel SPI and Core, once without capability composition and once with it, against the SDK composition runtime |
| `KernelCodegenE2ETest` | Substring and structural assertions on the emitted Java |
| `EmittedLintGateTest` | Emitted Java compiled with `-Xlint:all`; an unaccepted warning fails |
| `GeneratedTestsE2ETest` | The emitted tests run against the emitted services |
| `boot/GeneratedIntegrationTestsE2ETest` | The emitted integration tests compile against JUnit, AssertJ and the kernel alone, and pass against the emitted application booted on in-memory H2, with tokens from a loopback key set; a `TENANT` build whose routes declare no access gets no tree |
| `boot/GeneratedPostgresIntegrationTestsCompileE2ETest` | The integration-test tree of a build with `TENANT`, `UNIVERSE` and `GLOBAL` entities compiles against the kernel and Testcontainers 2.0.5, only `ApplicationUnderTest` imports Testcontainers, the tree is deterministic and a `UNIVERSE` body never names its shared-scope field. Needs no server |
| `boot/GeneratedIntegrationTestsPostgresE2ETest` | Group `postgres` (`-Pe2e-postgres`): the same tree run against a PostgreSQL server, and, with `FORCE ROW LEVEL SECURITY` removed from the migrations, the isolation test fails |
| `postgres/PostgresImageReferenceTest`, `postgres/PostgresContainerE2ETest` | One digest-pinned PostgreSQL image across `build.yml` and the support class, accepted by Testcontainers; group `containers` (`-Pe2e-containers`, needs Docker): that image starts and its login creates roles and databases |
| `boot/PeerEventsBrokerFreeE2ETest`, `containers/KafkaImageReferenceTest` | Two services, `shipping` (publishes a `GLOBAL` and a `TENANT` event) and `dispatch` (declares `shipping` as a peer), build and their hand-written classes compile; no emitted main source names a broker in code; the Kafka binding is off this JVM's class path and on the one the service processes use; the broker image is pinned by digest and accepted by Testcontainers. Needs no Docker |
| `boot/PeerEventsKafkaE2ETest` | Group `containers` (`-Pe2e-containers`, needs Docker): the same two services, each in a JVM of its own with its own kernel, configuration and consumer group, on the Community Kafka binding against a broker started by Testcontainers. A `GLOBAL` event published by `shipping`'s generated publisher reaches `dispatch`'s generated subscriber decoded, under the ordinal `events.json` records. A `TENANT` event reaches only the subscription of its own tenant, both services registering both keys with the same ordinals. `dispatch` consumes with `enable.auto.commit=false`. Makes no redelivery or ordering claim. The `e2e-containers` job checks the report: three tests, none skipped |
| `boot/*BootE2ETest` | The emitted `Application` booted through `KernelBootstrap`, on in-memory H2 or, in the `postgres` group, on PostgreSQL, and driven over a real socket |
| `GeneratorCatalogueConformanceE2ETest` | Every path the processor and pipeline write, main, test and integration-test roots, reaches its row in the [generator catalogue](../generators.md), and every row is reached ([ADR-097](../adr/ADR-097-generator-catalogue-and-launchable-generator.md) obligation 8) |
| `RoutePolicyRouterConformanceE2ETest` | `GeneratedRoutePolicy` answers for the route the kernel's `HttpRouter` actually dispatches to |
| `RoutePolicyFromProcessorE2ETest` | The `RoutePolicyFixture` declarations as annotated source through the processor: `@RouteAccess` and `permissions` reach the metadata as `RoutePolicyFixture` builds it, the emitted `GeneratedRoutePolicy` equals the fixture's and answers `route-policy.json`, and each OpenAPI operation declares its row's security |
| `UiMetadataFromProcessorE2ETest` | `@UI`, `@UIGroup`, `@Tab` and `@NavMenu` through the processor: every declared value reaches `UIMetadata` and `NavMenuMetadata` |
| `ViewMetadataFromProcessorE2ETest` | A `@View` class through the processor: its attributes, regions and component tree reach `view_*.json` under the names the TS view emitter parses, with no `null` value |
| `ViewSiteFixtureE2ETest` | The Java sources of `src/test/fixtures/view-site` (a `PAGE` view with a `HERO`, a `GRID` of `CARD`s, a `FORM` leaf and an entity-bound `LIST`, an entity-free `About` page, and the entity) through the processor; its metadata is what the `ng build (generated sample app)` job generates an Angular app from and builds, in the `csr` and the `ssg` render mode |
| `CapCompositionE2ETest` | Annotated `@CapabilityModule` sources through the processor, the capability checks and the pipeline to a booted kernel, where the SDK's `CompositionStampAssertion` must agree with the emitted stamp and `CompositionConductor` replays the emitted `initOrder` |
| `ClassFileBaselineTest` | The class files this reactor ships: major version and no preview stamp, read off the bytes |
| `SdkExamplesE2ETest` | The SDK's example corpus at the pinned SDK tag, through the processor, the pipeline, javac and the emitted tests, twice, compared file by file |

### Contract files

`src/test/resources/contract/` is the one place the Java build and the TypeScript build meet; they never run together. Each file is read by a Java test here and a spec in `exeris-codegen-ts`, and is changed only together with the generator it describes.

| File | Java test | TypeScript spec | Pins |
|---|---|---|---|
| `crud-routes.json` | `CrudRouteParityE2ETest` | `crud-route-parity.spec.ts` | The routes the router registers per entity; the Java client and the TS service call only these |
| `stream-routes.json` | `StreamRouteParityE2ETest` | `stream-route-parity.spec.ts` | The SSE routes, and which of them a TS client opens |
| `list-query.json` | `ListQueryContractE2ETest` | `list-query-contract.spec.ts` | The list route's query parameters and page envelope |
| `route-policy.json` | `RoutePolicyContractE2ETest` | `route-policy-parity.spec.ts`, `route-requirements.spec.ts` | The requirement `GeneratedRoutePolicy` declares per route of the `RoutePolicyFixture` model |
| `route-policy.example.json` | `RoutePolicyContractE2ETest` (shape only) | `auth-interceptor-gen.spec.ts`, `route-requirements.spec.ts` | Representative rows, never held against emitted code |
| `update-parity/` | `UpdateSchemaParityE2ETest` | `server-owned-fields.spec.ts` | The create and update body properties per entity: which fields are server-owned |
| `lifecycle-flags/` | `LifecycleFlagsContractE2ETest` | `lifecycle-flags.spec.ts` | Processor-written metadata of an entity with `inCreate = false` and `inUpdate = false` fields, and the property names of its create and update bodies |
| `absent-flags/` | `AbsentLifecycleFlagsContractE2ETest` | `absent-lifecycle-flags.spec.ts` | The fields the create and update bodies offer for a metadata file that omits `inCreate` and `inUpdate`, one that names both `true` and one that names each `false` |

### Test groups

The surefire run reads `e2e.groups` and `e2e.excludedGroups`. By default nothing is selected by group and `postgres` is excluded. `-Pe2e-postgres` selects only the `@Tag("postgres")` classes and refuses to start without `-Dexeris.e2e.postgres.url`, so a run that asked for PostgreSQL cannot pass by skipping. The `e2e-postgres` job in `.github/workflows/build.yml` runs it on PostgreSQL 16.

`SdkExamplesE2ETest` reads `exeris-sdk-examples` at tag `v<sdk version>`, the version taken from the `exeris-sdk-annotations` jar on the classpath. It takes the checkout named by `exeris.sdk.examples.dir` or `EXERIS_SDK_EXAMPLES_DIR`, else an `exeris-sdk` clone beside this repository that carries the tag. Without either it is skipped, except under `CI=true`, where it fails. The processor reads every domain scenario as written, with no error or warning; the Java application generated from all of them compiles under `-Xlint:all` with no error or warning, and its emitted tests run and pass.

### `exeris-app-starter-it`

| Fixture | What it builds |
|---|---|
| `app-on-starter` | An application on `exeris-app-parent` and `exeris-app-starter`: the two-pass build, then `verify`, then the effective POM under `-P release`. With `exeris.integrationTests` off, its own `NoteArchiveIT` must not run and no Failsafe may be bound. Its jar has no `Main-Class` and a `Class-Path` that names exactly the jars of `target/lib`; the build's `maven-jar-plugin` and `maven-dependency-plugin` versions equal the parent's `pluginManagement` entries |
| `app-off-starter` | An application without the starter, which must fail at `javac` after `exeris:generate` named the one missing artifact (`EXT-PLUG-2004`) |
| `app-integration-tests` | An application on `exeris-app-parent` with `exeris.integrationTests` on: the two-pass build, which writes the integration-test root, then a second `verify`, which starts with the root in place, so the parent's profile binds Failsafe and it runs the generated `*IT` classes on H2 the BOM manages and none of them fails |
| `app-integration-tests-postgres` | As `app-integration-tests` with a `TENANT` entity: Failsafe runs the generated `*IT` classes, isolation and row-level security included, on PostgreSQL started by Testcontainers. Needs Docker, so only `-Pe2e-containers` selects it |
| `app-integration-tests-no-docker` | The same application on a machine without Docker: the build fails and the Failsafe report carries the `AssertionError` that names the three ways out. Run by the `e2e-containers` job after Docker is made unreachable |
| `app-launch` | An application that sets `exeris.mainClass`: the two-pass build writes a jar whose manifest names the main class and the `lib/` class path, and `java -jar` starts it from another directory on H2 with `runMigrations=true`, to an answer other than `503` from a path no route serves. The JDK prints no restricted-method warning |
| `initializr-backend`, `initializr-e2e` | The projects `exeris-initializr` writes, built the same two-pass way; `initializr-backend` is written with `--integration-tests` and built a third time, and every generated `*IT` has a Failsafe report that records no failure. Each jar names the generated `Application` as its main class |

`-DskipTests` skips the fixture builds as well.

### `exeris-coverage-aggregate`

Reporting only, and no merge gate: per-module JaCoCo gates in `exeris-tooling-parent` stay the enforcement. It is also where the Sonar scanner is pointed at the `exeris-codegen-ts` sources, which no Maven module carries.

## Hot path

None: build-time. These modules run under `mvn verify`.

## Failure modes

A failure here is a failed build, and the test names what drifted. Three are worth knowing in advance:

| Situation | What the build sees |
|---|---|
| A contract file changed without the generator, or the reverse | The Java test or the TS spec of that file fails; the other build stays green until it runs |
| An emitted path with no catalogue row, or a row nothing writes | `GeneratorCatalogueConformanceE2ETest` fails |
| `-Pe2e-postgres` without `-Dexeris.e2e.postgres.url` | The enforcer's `require-postgres-url` rule fails before any test runs |

Trade-off: the boot tests run on H2, which accepts SQL that PostgreSQL refuses; only the `postgres` group shows those failures, and it does not run in the default build.

## Owning ADRs

| ADR | Decision |
|---|---|
| [ADR-097](../adr/ADR-097-generator-catalogue-and-launchable-generator.md) | The catalogue conformance test |
| [ADR-105](../adr/ADR-105-generated-route-policy-emission.md) | `route-policy.json` and the router conformance test (obligations 4 and 20) |
| [ADR-096](../adr/ADR-096-generated-list-route-query-and-page-envelope.md) | `list-query.json` |
| [ADR-091](../adr/ADR-091-opt-in-application-starter.md) | Obligation 7 and Amendment 5: the invoker fixtures |
| [ADR-058](../adr/ADR-058-generated-test-emission-channel.md) | The generated tests that `GeneratedTestsE2ETest` runs, and the integration tests `GeneratedIntegrationTestsE2ETest` runs (Amendment 1) |

## Where this does not apply

- **Runtime behavior of a deployed application.** Heavyweight integration tests against a real deployment belong to downstream repositories.
- **Performance.** Nothing here measures throughput or latency; benchmarks are `exeris-benchmarks`'s.
- **The TypeScript suite.** Its specs run under Vitest in `exeris-codegen-ts`; this module only owns the contract files they read.
