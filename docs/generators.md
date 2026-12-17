---
title: "Generator catalogue — which generator wrote each generated file"
type: reference
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

# Generator catalogue

Every file the Java code-generation pipeline writes has a row here: the generator that wrote it,
what the file is, and when it is written. The machine-readable form is
`META-INF/exeris/generator-catalogue.json` in the `eu.exeris:exeris-codegen-java` artefact
(`exeris-codegen-java/src/main/resources/` in this repository); this page is the same rows for a
person. The TypeScript generators are described in the last section, without machine-readable rows.

[ADR-097](adr/ADR-097-generator-catalogue-and-launchable-generator.md) is the contract.
`GeneratorCatalogueTest` fails the build when this page and the JSON disagree, or when a generator
has no row. `GeneratorCatalogueConformanceE2ETest` in `exeris-e2e-tests` runs the processor and the pipeline over
annotated sources and fails when a path they write matches no row, or when a row matches none of
them.

## How to read it

A tool that explains a generated tree reads the `.exeris-codegen-manifest` at the root of that tree
and matches the paths it lists, and nothing else: not a directory listing, and not a prediction from
the metadata. The pipeline writes three trees, each with its own manifest: `main`, the tree
`exeris:generate` writes (`src/main/generated/java` by default), `test`, the tree written under
`-Dexeris.tests=true` (`src/test/generated/java`, ADR-058), and `integration-test`, the tree written
under `-Dexeris.integrationTests=true` (`src/test/generated-it/java`, ADR-058 Amendment 1). A
manifest path is relative to its tree
and uses forward slashes. The TypeScript generator's manifest records its project-root scaffold
files with a leading `./` (`./package.json`), as composed; strip a leading `./` before matching. The
Java manifests never carry one. The contract artifact `exeris:contract` writes, `META-INF/exeris/contract/` under
the class output (`cap-manifest.json`, `events.json` when the build declares an event, one file per
entity and each `enum_*.json`), is outside these trees. It holds copies of the processor's output, the
resolved capability graph and the event specification the pipeline derives from the same metadata. It is
owned by no generator and listed in no manifest ([ADR-048](adr/ADR-048-cross-app-contract-mesh.md) Amendment 3).

For each path, take the first row, in catalogue order, whose `outputRoot` is the tree the manifest
sits in and whose `pathPattern` matches the whole path. That row names the generator. When the row
lists other rows under `ambiguousWith`, the path's shape alone cannot separate them: separate them
with the entity names the metadata directory holds, or report every candidate.

`condition` is text for a person. A tool never evaluates it: most generators decide inside
`generate(...)` whether to write a file, and evaluating the condition would be a second
implementation of that decision.

`CodegenPipeline` calls every registered generator for every entity and keeps what it returns; it
does not consult `supports()`, so a generator's own guard decides whether a file is written. Classes
named `*Generator` that write no file have no row: `OpenApiGenerator` renders the YAML that
`KernelOpenApiGenerator` writes, and `KernelGeneratorStrategy` is the registry.

Six main generators and five test generators read the whole build as well as their own entity,
the main ones through `generateMultiple(metadata, build)` and the test ones through
`generate(metadata, basePackage, build)`, because what they write for an entity depends on how the other
entities reference it or, for a saga, on the events they declare (ADR-076 Amendment 1):
`KernelRepositoryGenerator`, `KernelErrorGenerator`, `KernelHandlerGenerator`,
`KernelActionStreamHandlerGenerator`, `KernelSagaGenerator` and `KernelOpenApiGenerator`, in
the `test` tree `KernelHandlerTestGenerator`, `KernelRepositoryTestGenerator` and
`KernelSagaTestGenerator`, and in the `integration-test` tree `KernelCrudIntegrationTestGenerator`
and `KernelTenantIsolationIntegrationTestGenerator`. For them a row's
`condition` can name another entity — "referenced by a `MANY_TO_ONE` relationship of an entity of
the build" — and the same entity run on its own, as a build of one, writes fewer files than it does
in the build it belongs to.

A detached tree (`exeris:detach`) belongs to the application. The rows still explain its paths, but
none of them promises that a file still matches what its generator wrote.

### Placeholders

| Placeholder | Meaning |
|---|---|
| `{base}` | The entity's package without its trailing `.domain` segment, written as a path; the segment a template puts after it (`handler/`, `repository/`, …) is the one the generator substitutes for that trailing `.domain`. The package of an entity must end in `.domain`, or the run fails; a standalone saga's flow is written under its package with a trailing `.domain` removed, if it has one. A `domain` earlier in the package is kept: `com.domainco.app.domain` and `a.domain.b.domain` give `com/domainco/app` and `a/domain/b`. |
| `{app}` | The run's base package (`exeris.basePackage`, `--base-package` on the command line), else the package of the entity whose fully-qualified name sorts first with its trailing `.domain` removed (with no entity, that of the standalone saga which sorts first) (`EXT-GEN-3104` when the entities span several packages), written as a path. |
| `{E}` | The entity's simple class name. In the `peer-client`, `peer-event-subscriber` and `peer-type` rows, the simple name of an entity or enum of the peer's contract. |
| `{peer}` | In the `peer-client`, `peer-event-subscriber` and `peer-type` rows, a declared peer's package segment: its name lower-cased with `Locale.ROOT` and its hyphens removed, a Java package name (ADR-048 Amendment 3). |
| `{Action}` | A streaming action's `@Action(name)` in Pascal case: each character that is not a letter or digit dropped, and the character after it upper-cased. |
| `{Flow}` | The saga's flow class name, as the `saga-flow` row's condition says. |
| `{table}` | The entity's table: the `@ExerisDomain(tableName)` override trimmed and lower-cased, else the snake-cased English plural of `{E}` (`ConstructionOrder` → `construction_orders`). |
| `{tier}` | The migration tier digit, as the `create-table-migration` row's condition says. |
| `{nnnnnn}` | `Math.floorMod(qualifiedName.hashCode(), 1_000_000)` over the entity's qualified class name, written with six digits: a migration version is `{tier} × 1000000 + {nnnnnn}`, so it always has seven digits and its first is the tier. |
| `{kebab(E)}` | `{E}` with a hyphen between each ASCII lower-case letter and an ASCII upper-case letter after it, then lower-cased (`Locale.ROOT` in Java). The TypeScript generator's `DslMapper.toKebabCase` applies the same rule. |

In the `test-support` row, `Recording{HttpExchange,Persistence,…}` stands for one file per name in
the braces.

### Columns of the JSON

Each row carries `id`, `generator`, `artefact`, `outputRoot`, `pathPattern`, `pathTemplate`,
`scope`, `cardinality`, `condition`, `ambiguousWith`, `adr` and `since`, in that order. `scope` is
`entity` (files per `@ExerisDomain`) or `project` (files per run); `cardinality` counts files per
entity or per run accordingly. `pathPattern` is anchored and uses only what Java's `java.util.regex`
and ECMAScript read the same way: literals, `.`, bracket classes, `?`, `*`, `+`, `{n}`, non-capturing
groups and alternation. A retired row carries the same keys followed by `retiredIn`, the release
that retired it, and `replacedBy`, the `id` of the row that replaces it. A tool ignores keys it does
not know.

**Stability.** An `id` names one path shape for as long as it exists, and is never reused. Moving a
path retires its row: the row moves to `retired`, with the release that retired it and the id that
replaces it, and the change adds an entry to `docs/MIGRATION-0.x-to-1.0.md`. Rewording `artefact` or
`condition`, adding a row and adding a key retire nothing. `catalogueFormat` increments only when an
existing key is removed or changes meaning or type.

## Rows

### Main root, entity scope

| Row | Generator | Artefact | Path template | Cardinality | Condition | ADR |
|---|---|---|---|---|---|---|
| `spectate-stream-handler` | `KernelSpectateStreamHandlerGenerator` | The SSE stream handler of one row's events, at `GET {base}/{id}/stream`. | `{base}/handler/{E}SpectateStreamHandler.java` | zero-or-one | `@ExerisDomain(realTimeApi = true)`; refused on a `TENANT` or `UNIVERSE` entity (`EXT-PROC-1014`) | ADR-044 |
| `stream-handler` | `KernelStreamHandlerGenerator` | The live-view SSE stream handler of the entity. | `{base}/handler/{E}StreamHandler.java` | zero-or-one | `@ExerisDomain(realTimeApi = true)`; refused on a `TENANT` or `UNIVERSE` entity (`EXT-PROC-1014`) | ADR-044 |
| `action-stream-handler` | `KernelActionStreamHandlerGenerator` | The SSE stream handler of one streaming action. | `{base}/handler/{E}{Action}StreamHandler.java` | one-per-streaming-action | each `@Action(streaming = true)` | ADR-044 |
| `handler` | `KernelHandlerGenerator` | The HTTP handler serving the entity's routes, the routes of its `@Blob` fields included (ADR-108) and the start route of an `API`-triggered saga (ADR-113). | `{base}/handler/{E}Handler.java` | zero-or-one | `@ExerisDomain(restApi = true)`, the default | — |
| `service` | `KernelServiceGenerator` | The domain service the handler calls. | `{base}/service/{E}Service.java` | one | every entity | — |
| `repository` | `KernelRepositoryGenerator` | The repository over the kernel persistence SPI. | `{base}/repository/{E}Repository.java` | one | every entity | — |
| `reference-not-found-exception` | `KernelErrorGenerator` | The exception a write raises when a relationship names a row that does not exist; answered with 422. | `{base}/repository/{E}ReferenceNotFoundException.java` | zero-or-one | a `MANY_TO_ONE` relationship to an entity of the build | ADR-076 |
| `not-found-exception` | `KernelErrorGenerator` | The exception a write raises when no row matches; answered with 404. | `{base}/repository/{E}NotFoundException.java` | one | every entity | ADR-076 |
| `version-conflict-exception` | `KernelErrorGenerator` | The exception an optimistic-lock update raises when it applies to no row; answered with 409. | `{base}/repository/{E}VersionConflictException.java` | zero-or-one | `@ExerisDomain(versioned = true)` | ADR-076 |
| `tenant-mismatch-exception` | `KernelErrorGenerator` | The exception a write raises when the row names another tenant; answered with 400. | `{base}/repository/{E}TenantMismatchException.java` | zero-or-one | `dataScope` `TENANT` or `UNIVERSE` | ADR-090 |
| `shared-scope-mismatch-exception` | `KernelErrorGenerator` | The exception a write raises when the row is tagged with another shared scope; answered with 400. | `{base}/repository/{E}SharedScopeMismatchException.java` | zero-or-one | `UNIVERSE` with a `@SharedScope` field | ADR-090 |
| `still-referenced-exception` | `KernelErrorGenerator` | The exception a delete raises when other rows still reference the row; answered with 409. | `{base}/repository/{E}StillReferencedException.java` | zero-or-one | referenced by a `MANY_TO_ONE` relationship of an entity of the build, and not `softDelete` | ADR-076 |
| `list-query` | `KernelListQueryGenerator` | The list route's query record: page, sort, filters and search. | `{base}/repository/{E}ListQuery.java` | one | every entity | ADR-096 |
| `page` | `KernelListQueryGenerator` | The list route's page envelope record. | `{base}/repository/{E}Page.java` | one | every entity | ADR-096 |
| `event-publisher` | `KernelEventGenerator` | The publisher of the entity's domain events, called by the handler. | `{base}/event/{E}EventPublisher.java` | zero-or-one | at least one `@DomainEvent` | ADR-075 |
| `event-subscriber` | `KernelEventHandlerGenerator` | The subscriber skeleton for the entity's domain events. | `{base}/event/{E}EventSubscriber.java` | zero-or-one | at least one `@DomainEvent` | — |
| `graph-sync` | `KernelGraphSyncGenerator` | The projection of the entity and its edges into the graph SPI, built in RuntimeComponents, registered at boot, and called by the service unless the entity is tenant-partitioned. | `{base}/graph/{E}GraphSync.java` | zero-or-one | `@Graph` | ADR-070 |
| `saga-flow` | `KernelSagaGenerator` | The saga's flow definition against the kernel flow SPI; an `EVENT` trigger adds the subscription to its event, an `API` trigger the method that starts an instance (ADR-113). | `{base}/saga/{Flow}.java` | zero-or-one | `@Saga`, on an entity or on a type with no `@ExerisDomain` (a standalone saga, which is a flow and not an entity); `{Flow}` is `@Saga(name)`, default `{E}Saga`, with `Flow` appended unless it already ends in `Flow` | — |
| `create-table-migration` | `KernelFlywayGenerator` | The Flyway migration creating the entity's table and indexes, and its row-level security policy when tenant-partitioned. | `db/migration/V{tier}{nnnnnn}__create_{table}.sql` | one | every entity; `{tier}` is `2` for a tenant-partitioned table other than `tenants`, else `1`; `{nnnnnn}` is a hash of the entity's qualified name | — |
| `shared-scope-migration` | `KernelSharedScopeMigrationGenerator` | The Flyway migration widening reads of a `UNIVERSE` table to its shared scope. | `db/migration/V4{nnnnnn}__shared_scope_{table}.sql` | zero-or-one | `UNIVERSE` with a `@SharedScope` field; `{nnnnnn}` is the one in the table's create migration | ADR-059 |
| `tenant-policy-migration` | `KernelTenantPolicyMigrationGenerator` | The Flyway migration replacing the tenant RLS policy with an unguarded tenant cast and shared-scope tag pinning. | `db/migration/V5{nnnnnn}__tenant_policy_{table}.sql` | zero-or-one | `dataScope` `TENANT` or `UNIVERSE`; `{nnnnnn}` is the one in the table's create migration | ADR-012 |
| `openapi` | `KernelOpenApiGenerator` | The OpenAPI 3.1 document of the entity's routes, the start route of an `API`-triggered saga included; a route whose route-policy requirement demands an identity declares the `bearerAuth` scheme, 401, and 403 where it demands scopes. | `openapi/{kebab(E)}-api.yaml` | zero-or-one | `@ExerisDomain(restApi = true)`, the default | — |
| `client` | `KernelClientGenerator` | The typed service-to-service HTTP client of the entity's routes. | `{base}/client/{E}Client.java` | zero-or-one | `@ExerisDomain(internalClient = true)`; refused with `restApi = false` (`EXT-PROC-1035`) | ADR-034 |

### Main root, project scope

| Row | Generator | Artefact | Path template | Cardinality | Condition | ADR |
|---|---|---|---|---|---|---|
| `application` | `KernelApplicationGenerator` | The application's `main` entry point, which boots the kernel. | `{app}/Application.java` | one | at least one `@ExerisDomain`, or a standalone `@Saga` | — |
| `runtime-components` | `KernelApplicationGenerator` | The composition root that constructs every generated component. | `{app}/RuntimeComponents.java` | one | at least one `@ExerisDomain`, or a standalone `@Saga` | ADR-070 |
| `runtime-lifecycle` | `KernelApplicationGenerator` | The lifecycle that registers the routes and subscriptions once the kernel is up, including the choreography subscription of an `EVENT`-triggered saga (ADR-113). | `{app}/RuntimeLifecycle.java` | one | at least one `@ExerisDomain`, or a standalone `@Saga` | ADR-070 |
| `generated-route-policy` | `KernelApplicationGenerator` | The generated half of the route policy the application binds: a table mirroring the router's matching, answering each declared route's requirement (nearest declaration wins, any-of over permissions; the start route of an `API`-triggered saga takes its entity's) and abstaining on every other route; with no declaration anywhere it holds no row (ADR-105). | `{app}/GeneratedRoutePolicy.java` | one | at least one `@ExerisDomain`, or a standalone `@Saga` | ADR-105 |
| `foreign-key-migration` | `KernelApplicationGenerator` | The Flyway migration adding every foreign key between the build's tables. | `db/migration/V3000000__foreign_keys.sql` | zero-or-one | a `MANY_TO_ONE` relationship whose target is an entity of the same build | — |
| `cap-manifest` | `CodegenPipeline` | The resolved capability graph and its composition stamp. | `cap-manifest.json` | zero-or-one | at least one `@CapabilityModule` | ADR-024 |
| `peer-client` | `KernelPeerClientGenerator` | The typed HTTP client of one entity a peer's contract publishes, which takes the peer's authority and names no resolver. | `{app}/peers/{peer}/{E}Client.java` | fixed-set | a peer declared in `peers`, once per entity of its contract with `restApi = true`, whatever the producer's `internalClient` is | ADR-048 |
| `peer-event-subscriber` | `KernelPeerEventSubscriberGenerator` | The subscriber of the events of one peer entity that the consumer lists, which registers the producer's own name, ordinal and topic, decodes the payload and calls a method the application overrides. | `{app}/peers/{peer}/{E}EventSubscriber.java` | fixed-set | a peer declared in `peers` with `events`: one per peer entity with at least one listed event | ADR-115 |
| `peer-type` | `KernelPeerTypeGenerator` | The record of one entity, and the enum, of a peer's contract. | `{app}/peers/{peer}/{E}.java` | fixed-set | a peer declared in `peers`: a record per entity with `restApi = true` and per entity such a record or the payload of a listed event refers to, an enum per enum of the contract | ADR-048 |

### Test root, project scope

| Row | Generator | Artefact | Path template | Cardinality | Condition | ADR |
|---|---|---|---|---|---|---|
| `test-support` | `KernelTestSupportGenerator` | The recording doubles of the kernel SPIs that the generated tests use. | `{app}/testsupport/Recording{HttpExchange,Persistence,Flow,RequestBody,EventEngine,StreamExchange}.java` | fixed-set | at least one `@ExerisDomain`, or a standalone `@Saga` | ADR-058 |
| `application-test` | `KernelApplicationTestGenerator` | The generated tests of the route policy the application binds. | `{app}/ApplicationRoutePolicyTest.java` | one | at least one `@ExerisDomain` | ADR-058 |

### Test root, entity scope

| Row | Generator | Artefact | Path template | Cardinality | Condition | ADR |
|---|---|---|---|---|---|---|
| `handler-test` | `KernelHandlerTestGenerator` | The generated tests of the entity's handler. | `{base}/handler/{E}HandlerTest.java` | zero-or-one | `@ExerisDomain(restApi = true)`, the default | ADR-058 |
| `service-test` | `KernelServiceTestGenerator` | The generated tests of the entity's service. | `{base}/service/{E}ServiceTest.java` | one | every entity | ADR-058 |
| `repository-test` | `KernelRepositoryTestGenerator` | The generated tests of the entity's repository. | `{base}/repository/{E}RepositoryTest.java` | one | every entity | ADR-058 |
| `saga-flow-test` | `KernelSagaTestGenerator` | The generated tests of the saga's flow definition. | `{base}/saga/{Flow}Test.java` | zero-or-one | `@Saga`, on an entity or on a standalone type with no `@ExerisDomain` | ADR-058 |

### Integration test root, project scope

| Row | Generator | Artefact | Path template | Cardinality | Condition | ADR |
|---|---|---|---|---|---|---|
| `integration-test-support` | `KernelIntegrationSupportGenerator` | The class that boots the generated application once per test JVM, on in-memory H2 or, for a build with a tenant-partitioned entity, on PostgreSQL, and the HTTP helper the integration tests send their requests through. | `{app}/testsupport/{ApplicationUnderTest,IntegrationHttp}.java` | fixed-set | no entity with graph metadata or a `@Blob` field, no `@CapabilityModule`, and every tenant-partitioned entity with routes declaring access on them; otherwise nothing is written (`EXT-GEN-3105`) | ADR-058 |
| `integration-test-tokens` | `KernelIntegrationSupportGenerator` | The RSA key pair made at test runtime, its JWKS document, and the RS256 tokens the integration tests present. | `{app}/testsupport/IntegrationTokens.java` | zero-or-one | as `integration-test-support`, and some route demands a verified identity (ADR-105) | ADR-058 |
| `route-policy-integration-test` | `KernelRoutePolicyIntegrationTestGenerator` | The integration test of the route policy the booted application binds: 401, 403 and admission per declared requirement. | `{app}/GeneratedRoutePolicyIT.java` | zero-or-one | as `integration-test-support`, and some route demands a verified identity (ADR-105) | ADR-058 |
| `row-level-security-integration-test` | `KernelRowLevelSecurityIntegrationTestGenerator` | The integration test of the row-level security of the PostgreSQL the application boots on: the role, the forced policies and what a session sees per tenant setting. | `{app}/RowLevelSecurityIT.java` | zero-or-one | as `integration-test-support`, and some entity is tenant-partitioned | ADR-058 |

### Integration test root, entity scope

| Row | Generator | Artefact | Path template | Cardinality | Condition | ADR |
|---|---|---|---|---|---|---|
| `crud-integration-test` | `KernelCrudIntegrationTestGenerator` | The integration test of the entity's CRUD routes on the booted application. | `{base}/handler/{E}CrudIT.java` | zero-or-one | `@ExerisDomain(restApi = true)`, the default, when `integration-test-support` is written | ADR-058 |
| `tenant-isolation-integration-test` | `KernelTenantIsolationIntegrationTestGenerator` | The integration test of the isolation of two tenants on the entity's routes of the application booted on PostgreSQL. | `{base}/handler/{E}TenantIsolationIT.java` | zero-or-one | `@ExerisDomain(restApi = true)` on a tenant-partitioned entity whose create body can be synthesized, when `integration-test-support` is written | ADR-058 |

## Ambiguous rows

The four rows of the `handler/` package overlap. `BeaconStreamHandler.java` is the stream handler
of `Beacon`, the per-action stream handler of an entity `Bea` with an action `con`, or the handler of
an entity named `BeaconStream`; `stream-handler` and `action-stream-handler` have the same pattern.
`BeaconSpectateStreamHandler.java` is the spectate handler of `Beacon`, and also matches the three
wider rows: the stream handler of an entity `BeaconSpectate`, the per-action stream handler of
`Beacon`'s action `spectate`, or the handler of an entity `BeaconSpectateStream`. The narrowest row
comes first, then the two stream rows, then `handler`, so the first match of a spectate handler is
`spectate-stream-handler`, that of any other stream handler is `stream-handler`, and a tool that
holds the entity and action names tells them apart.

Two rows of the `repository/` package overlap the same way. `OrderReferenceNotFoundException.java`
is the reference refusal of `Order`, or the not-found exception of an entity named `OrderReference`.
`reference-not-found-exception` is the narrower row and comes first.

The peer rows share a directory shape with each other and, for one peer name, with `client`.
`peers/billing/InvoiceClient.java` is the client of the peer entity `Invoice`, or the record of a peer
entity named `InvoiceClient`; `peer-client` is the narrower row and comes first. A peer declared
under the name `client` writes `peers/client/InvoiceClient.java`, which `client` matches as well.
A peer declared under the name `event` writes `peers/event/InvoiceEventSubscriber.java`, which
`event-subscriber` matches as well; `peers/billing/InvoiceEventSubscriber.java` is the subscriber of the
peer entity `Invoice`, or the record of a peer entity named `InvoiceEventSubscriber`, and
`peer-event-subscriber` is the narrower row and comes first.

| Row | Ambiguous with |
|---|---|
| `spectate-stream-handler` | `stream-handler`, `action-stream-handler`, `handler` |
| `stream-handler` | `spectate-stream-handler`, `action-stream-handler`, `handler` |
| `action-stream-handler` | `spectate-stream-handler`, `stream-handler`, `handler` |
| `handler` | `spectate-stream-handler`, `stream-handler`, `action-stream-handler` |
| `reference-not-found-exception` | `not-found-exception` |
| `not-found-exception` | `reference-not-found-exception` |
| `event-subscriber` | `peer-event-subscriber` |
| `client` | `peer-client` |
| `peer-client` | `client`, `peer-type` |
| `peer-event-subscriber` | `event-subscriber`, `peer-type` |
| `peer-type` | `peer-client`, `peer-event-subscriber` |

## Retired rows

A retired row names a path shape the pipeline does not write, and its `id` is never used again.
Retiring one moves its row here, with the release that retired it and the row that replaces it.

None yet.

## TypeScript generators

This section is descriptive. ADR-097 reserves `outputRoot: ts` for machine-readable rows that
`@exeris/codegen-ts` will publish; the JSON carries none yet, and nothing here is held to a run's
output. `generator-catalogue.spec.ts` in `exeris-codegen-ts` fails when a `src/generators/**/*-gen.ts`
file has no row in the table below, or a row names a file that does not exist. A changed path or
condition is kept current by the change that makes it.

**Output root.** `outputPath` in the config file (`exeris-codegen.json`), or `--output`, defaulting
to `src/app/generated`. The CLI (`src/index.ts`) writes every file `buildGeneratedFiles` returns
under that root and records in the root's `.exeris-codegen-manifest` every path it owns: a file it
wrote, found unchanged, or kept as a seed. A file it skipped because it was not proven its own is not
recorded. A seed (`overwritable: false`) is written when absent and then kept unless `--overwrite`.

**How generators are invoked.** `orchestrator.ts` (`buildGeneratedFiles`) composes the run.
Per-entity and per-view output, the type surface and the peer trees are composed relative to an app
tree, then prefixed with `src/app/`. `app-structure-gen.ts` writes the project scaffold around it, at
paths relative to the output root. A contracts-only run has peers and no entity, enum or view: it
drops the `src/app/` prefix, so peer trees land at `peers/{peer}/…`, and it writes no scaffold. With
`scaffold: false` (`--no-scaffold`) the tree is written at the output root with no `src/app/`
prefix and no scaffold; the barrel is written as `index.ts`, the view routes as `view.routes.ts`,
and under `render: 'ssg'` the view server routes as `view.routes.server.ts`.

The `generate*` keys below are configuration keys, set off by the matching `--no-zod`,
`--no-services`, `--no-forms`, `--no-lists`, `--no-details`, `--no-stores`, `--no-sagas` and
`--no-events` options; each defaults to true. `generateTests` (`--tests`) defaults to false.
`{kebab(E)}` is as above; `{kebab(V)}` is the same rule over a view's `name`, and `{peer}` is a peer's
declared name.

<!-- catalogue:ts:begin -->
| Generator | Output path (relative to the output root) | Emitted when | Scope |
|---|---|---|---|
| `api/type-gen.ts` | `src/app/types/{kebab(E)}.types.ts`; `src/app/schemas/{kebab(E)}.schema.ts`; `src/app/types/index.ts`; `src/app/schemas/index.ts` | `{kebab(E)}.types.ts` for every entity. `TypeGenerator.generateAggregate`, once when at least one entity or enum is loaded: `{kebab(E)}.schema.ts` per entity and `schemas/index.ts` under `generateZod` (the barrel only with at least one entity), and `types/index.ts` always. | entity (types, schemas); project (barrels) |
| `api/enum-module-gen.ts` | `src/app/types/enums.ts` | At least one entity or enum is loaded; written even with no enum, so the barrels' re-export resolves. Its Zod enum schemas follow `generateZod`. Also called by `peer-type-gen.ts` for each peer's tree. | project |
| `api/peer-type-gen.ts` | `src/app/peers/{peer}/types/enums.ts`; `src/app/peers/{peer}/types/{kebab(E)}.types.ts`; `src/app/peers/{peer}/schemas/{kebab(E)}.schema.ts`; `src/app/peers/{peer}/client/page.ts`; `src/app/peers/{peer}/client/{kebab(E)}.client.ts`; `src/app/peers/{peer}/index.ts` | Once per peer declared by `--peer {peer}=<path>`, `--peer {peer}=mvn:<groupId>:<artifactId>:<version>` or `peers` in the config (a directory, a `.jar` or a Maven coordinate); `schemas/…` under `generateZod`; `client/…` under `generateServices`, for each entity with `restApi` true and not in a contracts-only run. | project (one tree per peer) |
| `angular/service-gen.ts` | `src/app/services/{kebab(E)}.service.ts` | `generateServices`; every entity with `restApi` not `false`. | entity |
| `angular/stream-client-gen.ts` | `src/app/services/{kebab(E)}.stream.ts`; `src/app/services/streams.index.ts` | `generateServices`, `restApi` not `false`, `realTimeApi` true, and the entity is not tenant-partitioned (`hasLiveViewClient`). The client opens the live view `GET {base}/stream` and the spectate stream `GET {base}/{id}/stream`, each with a native `EventSource`, except a route whose route-requirement row demands identity (`authenticated` or `anyScope`, ADR-105): that one is opened with `fetch` and `Authorization: Bearer <AuthService.token()>`, with the same class, members, named-event handling and reconnect. The barrel is written once when any entity qualifies. | entity (client); project (barrel) |
| `angular/action-stream-client-gen.ts` | `src/app/services/{kebab(E)}.action-streams.ts`; `src/app/services/stream-types.ts`; `src/app/services/action-streams.index.ts` | `generateServices`, `restApi` not `false`, at least one action with `streaming` true, whatever the data scope of the entity (`hasActionStreamClients`); a tenant-partitioned entity's client documents that its stream answers `stream-error` until the route policy binds the storage context. A client whose action route's route-requirement row demands identity (`authenticated` or `anyScope`, ADR-105) injects `AuthService` and sends `Authorization: Bearer <AuthService.token()>` on its `POST`; any other client sends no header. `stream-types.ts` and the barrel are written once when any entity qualifies. | entity (client); project (shared module, barrel) |
| `angular/form-gen.ts` | `src/app/components/{kebab(E)}-form.component.ts` | `generateForms`, `restApi` not `false`, and `uiMetadata.createForm` or `uiMetadata.editForm` is not `false`. The form lays its fields out in the entity's `@Tab` tabs (`uiMetadata.tabs`, by `order`) and, inside a tab or without tabs, in its `@UIGroup` sections (`uiMetadata.groups`, by `order`); fields no group names follow the groups. | entity |
| `angular/list-gen.ts` | `src/app/components/{kebab(E)}-list.component.ts` | `generateLists`, `restApi` not `false`, and `uiMetadata.listView` is not `false`. | entity |
| `angular/detail-gen.ts` | `src/app/components/{kebab(E)}-detail.component.ts` | `generateDetails`, `restApi` not `false`, and `uiMetadata.detailView` is not `false`. The detail view lays its fields out in tabs and sections as the form does. | entity |
| `angular/store-gen.ts` | `src/app/stores/{kebab(E)}.store.ts` | `generateStores`; every entity with `restApi` not `false`. | entity |
| `angular/saga-gen.ts` | `src/app/sagas/{kebab(E)}.saga.ts` | `generateSagas`, and `sagaMetadata` is present. A standalone saga (`standaloneSaga` true) is written this file and no other of the entity files. | entity |
| `angular/event-gen.ts` | `src/app/events/{kebab(E)}.events.ts`; `src/app/events/event-bus.service.ts` | `generateEvents`, the config key `eventBusEndpoint` is set, and `events` is non-empty. The bus is written once when any entity qualifies, with `eventBusEndpoint` as its endpoint; without the key neither file is written. Each interface and member carries a TSDoc comment naming its source. The frame members come from the feed the application connects to the bus, which takes them from the kernel's event descriptor: `id` from `EventDescriptor.toEventUuid()`, `aggregateId` from `toStreamUuid()`, `aggregateType` from the entity name, `eventType` from the `@DomainEvent` name. The feed sends unnamed frames, because the bus reads `onmessage`. A payload interface declares the components of the Java payload record, the JSON the generated publisher sends, and no other member; the comment names the record as the publisher declares it, and for an event with no payload fields says the payload is empty and names no record. The `EventBusService` methods document their parameters with `@param`. | entity (handler); project (bus) |
| `angular/sitemap-gen.ts` | `src/sitemap.xml`; `src/robots.txt` | `render: 'ssg'` with `scaffold` on and `sitemap: true`, which needs `siteUrl` (an absolute `http(s)` URL; a run without it fails with `SitemapConfigError` and writes nothing). `sitemap.xml` lists the prerendered `PAGE` views, sorted and without `lastmod`, as `siteUrl` plus the route path; `robots.txt` allows every crawler and names the sitemap. A parameterised page, a page that reads entity data, a non-`PAGE` view, an entity route and the `''` redirect are not listed; with no page to list `sitemap.xml` is omitted and `robots.txt` has no `Sitemap` line. Both are generator-owned, not seeds, and `angular.json` gets an asset entry for each. | project |
| `angular/spec-gen.ts` | `src/app/schemas/{kebab(E)}.schema.spec.ts`; `src/app/services/{kebab(E)}.service.spec.ts`; `src/app/stores/{kebab(E)}.store.spec.ts`; `src/app/components/{kebab(E)}-form.component.spec.ts`; `src/app/core/route-guards.spec.ts`; `src/app/core/auth.interceptor.spec.ts` | `generateTests`; the schema spec also needs `generateZod`, the service spec `generateServices`, the store spec `generateStores` and `generateServices`, the form spec `generateForms` and `generateServices` and a form page; each of these for every entity, except that the service, store and form specs are written only for an entity with `restApi` not `false`. The guards spec and the interceptor spec, once each, when `guard-gen.ts` and `auth-interceptor-gen.ts` emit (`demandsIdentity`); with `scaffold: false` both are written at the tree root. | entity; project (guards and interceptor specs) |
| `angular/http-error-gen.ts` | `src/app/core/http-error.ts` | An entity with `restApi` not `false` is loaded and at least one of `generateDetails`, `generateLists`, `generateForms`, `generateStores` is on, or `generateSagas` is on and an entity or a standalone saga has a saga machine (`needsHttpErrorHelper`). | project |
| `angular/auth-interceptor-gen.ts` | `src/app/core/auth.interceptor.ts`; `src/app/core/auth.service.ts` | Some route demands identity: a route-requirement row (`contract/route-policy.json` shape, ADR-105) of kind `authenticated` or `anyScope` (`demandsIdentity`). Rows come from the entities' and actions' `@RouteAccess` and `permissions`. When emitted, `app.config.ts` registers the interceptor through `provideHttpClient(withInterceptors([authInterceptor]))`; it sends `Authorization: Bearer <AuthService.token()>` on requests under `apiBasePath`. `auth.service.ts` is a seed (the `guard-gen.ts` template). With `scaffold: false` both are written at the tree root and the consumer registers the interceptor. | project |
| `angular/guard-gen.ts` | `src/app/core/route-guards.ts`; `src/app/core/auth.service.ts` | Some route demands identity (`demandsIdentity`, as for `auth-interceptor-gen.ts`). `route-guards.ts` is generated and declares the functional guards `requireAuthenticated` and `requireAnyPermission(...permissions)` (any-of) over `AuthService`; a refusal returns `false`. `auth.service.ts` is the seed the interceptor and the guards read. It emits no permission constant: a guard checks only the names a route declares (ADR-105 obligations 21 and 22). With `scaffold: false` both are written at the tree root. | project |
| `angular/view-gen.ts` | `src/app/pages/{kebab(V)}.component.ts`; `src/app/pages/{kebab(V)}.route.ts` | One component per `view_*.json` in the metadata directory, and a route file for each `PAGE` view only: a `SECTION`, `COMPONENT` or `FRAGMENT` view has no route and is never prerendered. The component's root is `<div class="exeris-page">`; the document's `<main>` is in a shell component. A `SECTION` view carries no title heading. The `@Block(props)` of a HERO, CARD, IMAGE, RICH_TEXT or NAV block is a JSON object checked against the Zod schemas of `angular/block-props-schema.ts`, the source of the published `schemas/block-props.schema.json` (`angular/view-blocks.ts`) and written into the page as HTML; props that fail it fail the run. A page with a `routerLink` imports `RouterLink`. The component behind a CUSTOM block is the `customBlocks` entry for its customType, or, with none, the one file in `customBlocksDir` whose `selector` literal is the kebab-cased customType; the CLI resolves it (`custom-blocks.ts`) before composition and the generator reads no file. | per view |
| `angular/layout-gen.ts` | `src/app/layouts/{kebab(L)}.layout.ts`; `src/app/view-main.component.ts` (`scaffold: false`) | One layout component per distinct `@View.layout` value among the `PAGE` and `SECTION` views. It places each `SECTION` view of that layout in the `header`, `nav`, `aside` or `footer` slot its one region names, around `<main><router-outlet /></main>`, the document's only `<main>`. A `SECTION` with another slot, more than one region, or a slot another `SECTION` of the layout fills fails generation with `ViewGenerationError`; a `SECTION` with no layout is emitted as a component and placed nowhere. `view-main.component.ts` (`ViewMainComponent`, `<main><router-outlet /></main>`) is written with `scaffold: false` when a `PAGE` view without a layout, or the not-found view without one, is routed. | project |
| `angular/view-routes-gen.ts` | `view.routes.ts`; `view.routes.server.ts` | `view.routes.ts` when `scaffold: false` and at least one view is loaded: every `PAGE` view's route, as the `viewRoutes` array (an empty-path parent per layout, then an empty-path parent whose component is `ViewMainComponent` and whose children are the `PAGE` views without a layout), and `notFoundRoutes` (the `**` route to the `PAGE` view routed at `404`, inside its layout or `ViewMainComponent`, or `[]`), for the consumer's own routes file, which spreads `notFoundRoutes` last. With the scaffold off no default page, `exeris-postbuild.mjs` or `404.html` is written. `view.routes.server.ts` under `render: 'ssg'` with `scaffold: false` and at least one view loaded: the view routes' `ServerRoute[]` prerender list as `viewServerRoutes` for the consumer's server routes file. With the scaffold on, `app.routes.generated.ts` and `app.routes.server.generated.ts` carry the routes instead. | project |
| `angular/app-structure-gen.ts` | `package.json`; `angular.json`; `tsconfig.json`; `tsconfig.app.json`; `tsconfig.spec.json`; `.postcssrc.json`; `proxy.conf.js`; `src/styles.css`; `src/index.html`; `src/favicon.ico`; `src/main.ts`; `src/environments/environment.ts`; `src/environments/environment.development.ts`; `src/app/app.config.ts`; `src/app/app.component.ts`; `src/app/app.routes.ts`; `src/app/app.routes.generated.ts`; `src/app/shell/app-shell.component.ts`; `src/app/shell/not-found.component.ts`; `src/app/index.ts`; `src/main.server.ts`; `src/app/app.config.server.ts`; `src/app/app.routes.server.ts`; `src/app/app.routes.server.generated.ts`; `exeris-postbuild.mjs` | Every run that is not contracts-only, with `scaffold` on (the default). Every file except `src/favicon.ico`, the barrel `src/app/index.ts` and the owned files below is a seed. The owned files are rewritten on every run and enter the manifest and the pruner like every other generated file: `src/app/app.routes.generated.ts` (exports `generatedRoutes`, a parent per layout whose children are the `PAGE` views declaring it, then the entity routes and the `PAGE` views without a layout as the children of `AppShellComponent`, and `notFoundRoutes`, the `**` route inside `AppShellComponent`, or inside the layout the not-found view declares: to the component of the `PAGE` view routed at `404` (two such views fail generation with `ViewGenerationError`), or, with no such view, to the default page, which is also routed at `404`), `src/app/shell/not-found.component.ts` (`NotFoundComponent`, the default not-found page, written only when no `PAGE` view is routed at `404`), `src/app/shell/app-shell.component.ts` (`AppShellComponent`: the header, the sidebar, which lists the entity pages and the `PAGE` views without a layout, and the `<main>` that holds the router outlet) and, under `render: 'ssg'`, `src/app/app.routes.server.generated.ts` (exports `generatedServerRoutes`, the prerendered view paths and `404`) and `exeris-postbuild.mjs` (reads `outputPath` from `angular.json` and copies `<browser>/404/index.html` to `<browser>/404.html`; `package.json` runs it as `ng build && node exeris-postbuild.mjs`). The not-found view is left out of the sidebar and of the `''` redirect. The seeds `app.routes.ts`, `app.routes.server.ts` and `app.component.ts` only compose them: `app.routes.ts` is the landing redirect, `...generatedRoutes`, the consumer's own routes and `...notFoundRoutes`; `app.routes.server.ts` is the root `Prerender` entry when the app has a redirect, `...generatedServerRoutes` and the `**` `Client` entry; `app.component.ts` is `<router-outlet />`. A view added to the metadata is therefore routed, linked in the sidebar and prerendered without `--overwrite`. A run that keeps an `app.routes.ts` which does not import `app.routes.generated` prints a warning naming the migration step. `tsconfig.spec.json` only under `generateTests`. `src/main.server.ts`, `src/app/app.config.server.ts`, `src/app/app.routes.server.ts` and `src/app/app.routes.server.generated.ts` only under `render: 'ssg'` (`--render ssg`), which also adds the static prerender options to `angular.json`, `@angular/ssr` and `@angular/platform-server` to `package.json`, the server entry to `tsconfig.app.json` and client hydration to `app.config.ts`; with `scaffold: false` the scaffold emits no server files (`view.routes.server.ts` comes from `view-routes-gen.ts`). `proxy.conf.js` only when the app has a backend: at least one entity with `restApi` not `false`, or an emitted file that imports `@angular/common/http`; it has one rule per path of such an entity (`apiBasePath` followed by the path the emitted services call), sorted, each forwarding to the kernel application except a request whose `Accept` includes `text/html`, which gets `index.html`, and `package.json` starts `ng serve --proxy-config proxy.conf.js`. `proxy.conf.json` is not emitted; an existing one stays a seed and is kept. `src/app/index.ts` only when at least one entity or enum is loaded; with `scaffold: false` the same barrel is written as `index.ts`. In `app.routes.generated.ts` an entity page carries `canActivate` from the route-requirement row of the backend route it calls first (list `GET {base}`, detail `GET {base}/{id}`, create `POST {base}`, edit `PUT {base}/{id}`): `[requireAuthenticated]` for `authenticated`, `[requireAnyPermission(...)]` over the row's scopes for `anyScope`, none for `permitAll` or no row. The sidebar in `shell/app-shell.component.ts` links every entity with a list page and every `PAGE` view without a layout, except the not-found view; when some entity carries `@NavMenu` (`navMenu`), an entity marked `hidden` gets no link, `label` and `icon` replace the default text and icon, and the links are grouped by `group` (groups by `groupOrder`, links by `order`), links outside any group first. A declared `@NavMenu` or `@Tab` icon that is a Material icon name (lowercase letters, digits and underscores) renders in the `material-symbols-outlined` class; when an emitted template names that class, `package.json` lists `material-symbols` and `src/styles.css` imports its outlined font. | project |
| `api/enum-gen.ts` | none in a CLI run | Not invoked by `orchestrator.ts`; registered only by `registerAllGenerators`, which no production path calls. `src/app/types/enums.ts` comes from `enum-module-gen.ts`. | none |
| `api/query-builder-gen.ts` | none in a CLI run | Not invoked by `orchestrator.ts`; registered only by `registerAllGenerators`. | none |
| `angular/landing-gen.ts` | none in a CLI run | Not invoked by `orchestrator.ts`; registered only by `registerAllGenerators`. | none |
<!-- catalogue:ts:end -->

The three generators with no CLI output stay in the table so that the guard holds the whole
`*-gen.ts` set. No path in a CLI manifest maps to them: a `queries/`, `guards/` or
`features/pitch-deck/` path in an output tree was not written by this version of the CLI.
