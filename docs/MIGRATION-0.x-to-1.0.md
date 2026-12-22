---
title: "Migration: 0.x → 1.0"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-10-14
---

# Migration: 0.x → 1.0

This document describes one-time differences downstream consumers will see when they regenerate against the `exeris-tooling` 0.x lineage that includes the [ADR-015](adr/ADR-015-codegen-emission-strategy.md) emission-strategy migration. Skim this once per consumer; nothing here is recurring.

> **Scope:** generated code shape only. Domain metadata, annotation processor input, and runtime SPI surfaces are unchanged. This is purely an output-formatting note.

---

## Why the diff exists

The Kernel generator suite (11 `Kernel*Generator` classes in `exeris-codegen-java`) used to emit all output by hand via `StringBuilder.append(...)`. ADR-015 migrated:

- the 9 Java-emitting generators to **JavaPoet** (Palantir's fork, `com.palantir.javapoet:javapoet:0.15.0`)
- `KernelFlywayGenerator` to **Java text blocks + `String.join`** for SQL emission

JavaPoet is a deterministic pretty-printer; the prior emission was ad-hoc. Regenerating the same domain entity against the new tooling produces semantically identical Java that is **formatted differently**. The compile-gate (`KernelCodegenCompileTest`) and the JMH/runtime contracts are unchanged.

---

## What changes in regenerated Java sources

The first regen against ADR-015-migrated tooling will produce a one-time large diff. Every delta below falls into one of these buckets — none of them are semantic regressions.

### Imports
- **Sorted alphabetically.** Square's JavaPoet (and Palantir's fork) emit imports in alphabetical order. The prior emission order matched the order each `import` line was hand-written.
- **Dead imports dropped.** JavaPoet only emits an import when a `$T` substitution actually references that type. Imports that the StringBuilder code wrote but never used (e.g., `SagaDefinition`, `StepAction`, `Function` in the saga generator) disappear from the output.

### Banner / section comments
- **Section banners (`// ═══...`) dropped.** JavaPoet has no comment passthrough at the field-/method-separator level. Sections that used to be visually divided are now identifiable by member ordering only.

### Whitespace
- **Blank lines between fields.** JavaPoet inserts a blank line between consecutive fields. Hand-rolled output sometimes packed them.
- **Blank line before nested types.** JavaPoet emits all nested types after methods, separated by a blank line.
- **One-liner getter expansion.** Hand-rolled `public X getX() { return x; }` becomes
  ```java
  public X getX() {
      return x;
  }
  ```
  This affects, in particular, the `CompositionRoot.java` getters (≈18 of them).

### Records
- **Record components on a wrapped line.** JavaPoet emits record components on a wrapped multi-component line:
  ```java
  public record State(UUID sagaId, UUID entityId, UUID tenantId, String currentStep,
          Instant startedAt, Map<String, Object> stepData) { ... }
  ```
  Hand-rolled output put each component on its own line.

### Nested-type position
- **Nested types emitted after methods.** Hand-rolled output sometimes placed the nested `record State` before methods. JavaPoet emits all nested types after methods.

### File ordering
- **Generated file count is unchanged.** Each generator still emits the same set of files (`OrderHandler.java`, `OrderRepository.java`, etc.).

---

## What changes in regenerated SQL

`KernelFlywayGenerator` was migrated to text blocks **with byte-equivalence preservation as an explicit requirement**. The golden-snapshot test (`KernelFlywayGeneratorTest`) pins this — for any of the eight metadata-flag combinations the tests cover, the SQL output is bit-for-bit identical to what 0.x emitted.

If you see SQL diffs in the migration **body**, please open an issue — that is a regression, not the expected migration shape.

### Flyway migration filenames are now deterministic (one-time rename)

The Flyway migration **filename** changed from a wall-clock version
(`V<System.currentTimeMillis()>__create_<table>.sql`) to a deterministic one
(`V<tier><fqn-hash>__create_<table>.sql`) so regeneration is byte-identical
(hard-constraint #3). Tenant-scoped tables tier above unscoped ones, so the
`tenants` table is always created before tables that `REFERENCES tenants(id)` —
the `tenants` table is pinned to tier 1 regardless of its flags, so the ordering
holds even if a `Tenant` entity is mistakenly marked tenant-scoped. (The
within-tier discriminator is a 1,000,000-bucket FQN hash; at well under ~1,000
entities per tier a collision is negligible, and would surface as a loud Flyway
"more than one migration with version N" — rename a colliding class if it ever
happens.)

**One-time action for apps that committed generated migrations:** the first
regen against this train writes the new deterministic filename and leaves the
old timestamped file orphaned. Delete the old `V<digits>__create_*.sql` files in
the same commit — otherwise Flyway sees two migrations for the same table. The
SQL *content* is unchanged, so this is a rename, not a schema change.

---

## What does NOT change

| Surface | Status |
|---|---|
| `@ExerisDomain`, `@DomainEvent`, `@Saga`, etc. annotation contracts | Unchanged |
| `DomainMetadata` AST (input to generators) | Unchanged |
| Annotation processor (`exeris-processor`) output | Unchanged |
| Runtime SPIs (`KernelBootstrap`, `EventStore`, `SagaEngine`, `Http3Router`) | Unchanged |
| Generated SQL migration **body** | Byte-equivalent (the **filename** is now deterministic — see above) |
| Generated OpenAPI YAML | Byte-equivalent (`KernelOpenApiGenerator` already used Swagger model objects + Jackson YAMLMapper — no migration needed) |
| Generated TypeScript / Angular (`exeris-codegen-ts`) | Out of scope for ADR-015 |

---

## Recommended migration step

Run regen once against the new tooling. Expect a single large diff in your generated-source tree that touches every `Kernel*` artifact. Skim it for the buckets above. After landing the regen commit, future regens are stable again — JavaPoet's output is deterministic.

If your repository commits generated sources, add the regen as its own commit so the formatting diff stays cleanly separable from feature work.

---

## ADR-034 — `KernelWebClient` facade rename

> **Out-of-band:** this is a runtime FQN change in the kernel side (broader scope than ADR-015's output-formatting story). It is noted here because the lockstep update on the tooling side lives in this repo (`KernelClientGenerator`'s `WEB_CLIENT` / `WEB_CLIENT_EXCEPTION` constants — see [ADR-034 link stub](adr/ADR-034.link.md)).

Effective at the ADR-034 kernel landing (kernel-side PRs A and B), the tier-neutral HTTP client facade moves:

| Surface | Before | After |
|---|---|---|
| Class | `ExerisWebClient` | `KernelWebClient` |
| Package | `eu.exeris.kernel.transport.http3.client` | `eu.exeris.kernel.core.http.client` |
| Nested exception | `ExerisWebClient.WebClientException` | `KernelWebClient.WebClientException` |

The facade is **tier-neutral by design** — the name no longer encodes a Community / Enterprise (or H1 / H2 / H3 transport) decision, which is now an internal Kernel-runtime detail. ADR-034 supersedes ADR-026.

### Who is affected

- **Manually-written HTTP clients in downstream user code** that imported the old FQN: update the import to `eu.exeris.kernel.core.http.client.KernelWebClient` (and `KernelWebClient.WebClientException` for the nested exception). No method signatures change.
- **Generated `*Client.java`** under `src/main/generated/java/…`: `KernelClientGenerator` is **parked** in this `exeris-tooling` train — no released artifact emits client code yet. When the generator unparks (blocked on a higher-level convenience SPI OR an `HttpEntityCodec<T>` collaborator — see `KernelGeneratorStrategy` parked-section Javadoc), the emitted FQN is already correct for ADR-034.
- **Bypass callers** that drive `HttpClientEngine.send(HttpRequest) → HttpResponse` directly: no migration needed (the SPI surface is unchanged; ADR-034 §Alternatives A documents why the typed API does not live on the engine SPI itself).

### What does NOT change in this train

| Surface | Status |
|---|---|
| `HttpClientEngine` SPI (`send(HttpRequest) → HttpResponse`) | Unchanged |
| `HttpRequest` / `HttpResponse` records (incl. `LoanedBuffer` body) | Unchanged |
| Generator registration (`KernelClientGenerator` still parked) | Unchanged |
| Generated SQL / OpenAPI / Angular / TypeScript | Unaffected |

---

## `exeris-codegen-ts` — single-target collapse (kernel-only)

The TypeScript emitter dropped the residual multi-backend abstraction so it
matches the Java side's single-target story (hard-constraint #1: Exeris kernel
only). This narrows the package's published surface (`exeris-codegen-ts`
re-exports `./core/backend-strategy` via `src/core/index.ts`).

**Breaking (pre-1.0, semver-permitted at 0.x):**

| Removed / narrowed export | Change |
|---|---|
| `BackendType` | Narrowed from `'KERNEL' \| 'SPRING' \| 'QUARKUS' \| 'MICRONAUT' \| 'VANILLA'` to `'KERNEL'` |
| `SpringStrategy` | Class removed |
| `QuarkusStrategy` | Class removed |
| `MicronautStrategy` | Class removed |
| `VanillaStrategy` | Class removed |

**Who is affected**

- **Config files / scripts** that set `"backend": "SPRING"` (or another
  non-kernel value) in `exeris-codegen.json`, or pass `--backend SPRING` on the
  CLI: the zod config parse now **throws** on the next run
  (`Invalid enum value. Expected 'KERNEL', received 'SPRING'`) rather than
  silently ignoring it. Remove the `backend` key (the default is `'KERNEL'`) or
  set it explicitly to `'KERNEL'`.
- **Code importing the removed strategy classes / non-kernel `BackendType`
  members** from `@exeris/codegen-ts`: drop the import — only `KernelStrategy`
  remains, and it is auto-registered.

**What does NOT change**

The `BackendStrategy` interface, the strategy registry, and the
`backend` / `supportedBackends` plumbing remain (now single-valued); generated
Angular/TypeScript output is byte-identical for the kernel target.

---

## 0.6.0 train — regeneration and build-behavior deltas

One-time notes for consumers moving from a 0.5.x regen to 0.6.0. As everywhere in this
document: annotation contracts and `DomainMetadata` are unchanged; these are output and
build-behavior deltas.

### Dependency floor (hard)

Regenerated code binds kernel-0.10 SPI surfaces (`HttpExchange.pathParams()`,
`PersistenceStatement.bindInstant` / `RowCursor.getInstant`, the ADR-043 streaming SPI, the
3-arg `EventTypeSpec.ofPersistent(name, ordinal, topic)`, the ADR-046 codec registry). The
tooling BOM pins **released `eu.exeris:exeris-kernel-*:0.10.0` and `eu.exeris:exeris-sdk-*:0.8.0`**
— a downstream app on an older kernel will not compile the regenerated tree.

### Schema deltas in regenerated migrations

- **T8:** FK indexes for every `MANY_TO_ONE` relationship + indexes for `filterable` fields
  (new `CREATE INDEX` statements), and `findBy<Rel>Id` / `findBy<Field>` finders on the
  Repository/Service pair.
- **T10:** `CHECK` constraints derived from `@Validation` bounds land in the DDL.
- Both appear on first regen as new statements in the deterministic migration files —
  additive, but review them like any schema change before applying to a live database.

### Build-behavior changes (T18 — two-pass safety)

- `mvn clean compile` on a metadata-less tree **no longer silently wipes** a committed
  `src/main/generated` tree: the run fails with `EmptyMetadataException` and a recipe.
  Seed metadata first (`mvn compile -Dexeris.codegen.skip=true`), or opt into a genuine
  teardown with `-Dexeris.codegen.allowEmpty=true`.
- New goal **`exeris:verify-capabilities`** (default phase `process-classes`): bind it
  alongside `exeris:generate` and a capability-graph failure at `generate-sources` (which by
  construction sees the *previous* build's `capability_*.json`) degrades to a WARNING, with
  the fail-closed verdict delivered against fresh metadata after `compile`. Unbound, the
  historical fail-fast behavior is unchanged.

### Regenerated Angular app (v22)

The emitted frontend is Angular v22 (`@angular/build` builder, `rxResource` detail fetch,
ui-kit token utilities, configurable `--app-name`): **Node 22+** is the floor for building
the *generated* app. The generator package itself runs on Node 18+ up to 0.11 and needs
Node 22.12 from 0.12.0.

### Emitted event publishers

- Payloads are **codec-resolved** (ADR-046) — no longer `EventPayload.empty()`; redaction
  (`sensitiveFields`) happens before encode; unresolvable codec falls back to the empty
  payload with a producer-side JFR event.
- `@DomainEvent.topic` now lands on the per-type `EventTypeSpec` (ADR-050) — broker
  bindings honour it on publish and subscribe; the in-memory bus treats it as advisory.

### Building the tooling reactor itself

`maven-enforcer` now fails fast unless Maven runs on **exactly JDK 26** (preview
compilation pins the release) with Maven 3.9+ (D1). This guards contributors building
*this* repo; downstream apps are unaffected beyond the JDK 26 requirement they already had
for running the processor/plugin.

> **Superseded in the 0.7.0 train** — the floor is now `[25,)` and no preview flag is used.
> See "JDK floor drops 26 → 25 LTS" below; this paragraph describes 0.6.0 as shipped.

---

## 0.7.0 train — regeneration deltas

Same framing as the 0.6.0 section: annotation contracts and `DomainMetadata` are unchanged;
what changes is what the emitters produce from them.

### The tooling coordinate you depend on is now a release, not a SNAPSHOT

`v0.5.0` and `v0.6.0` were tagged with the reactor POM still reading `0.5.0-SNAPSHOT` /
`0.6.0-SNAPSHOT`, so the only way to consume a tagged tooling release was a snapshot coordinate that
could change underneath you. From `v0.7.0` the tag carries the final version: `eu.exeris.tooling:*`
is **`0.7.0`**.

If your build pins `0.6.0-SNAPSHOT` (typically on `exeris-codegen-maven-plugin`), move it to `0.7.0`.
Nothing else changes with it — this is a coordinate fix, not an API change — but a snapshot pin will
keep resolving to whatever was last installed locally rather than to anything this train describes.

### Dependency floor (hard)

The BOM moves to released **`eu.exeris:exeris-sdk-*:0.10.0` and `eu.exeris:exeris-kernel-*:0.11.0`**.

Two things ride along that a version bump does not usually carry.

**The metadata schema stamp moves `0.9.0` → `0.10.0`.** SDK 0.10.0 bumps `SchemaVersion.CURRENT`, and
the processor stamps it by reading `BaselineTrust.current(...)` rather than the compile-time constant,
so regenerated `exeris-metadata/*.json` carries the new value with no tooling change. Per ADR-042 a
pre-0.10.0 baseline reads back as `SCHEMA_VERSION_SKEW` — cross-shape baselines are refused rather
than assumed compatible — so **re-run codegen once after upgrading**. Nothing in tooling reads a
baseline for skew today; the refusal is the SDK `-io` reader's, and it is the thing to expect if you
hold an older `.json` tree.

**Kernel 0.11.0 ships two lines, and this BOM pins the default one.** `eu.exeris:*:0.11.0` is JDK 25
LTS, class-file major 69, and requires no `--enable-preview` from you (kernel ADR-066); a second line
publishes the same kernel under `eu.exeris.preview:*:0.11.0` for JDK 28 EA with Valhalla `value
record`. Generated code is **identical** against either — of the 46 kernel types the emitters name,
only `EventBus` (javadoc) and `MemoryStats` (the `value` modifier, transparent to a consumer) differ —
so this is a build choice on your side, not a codegen variant. Note that 0.11.0 is also what makes an
LTS toolchain reachable at all: 0.10.2 was major 70 and `exeris-kernel-core` carried preview-stamped
classes, which JDK 25 refuses outright.

### JDK floor drops 26 → 25 LTS — a widening, and it may remove work from your build

Tooling now compiles at `--release 25` and publishes class-file **major 69**, with no
`--enable-preview` anywhere (kernel ADR-066, SDK ADR-069). The `maven-enforcer` range moves from
exactly `[26,27)` to open-ended `[25,)`.

For you this only ever adds toolchains: anything that built on JDK 26 still does, and JDK 25 LTS
becomes usable where a major-70 artifact was refused outright. `exeris-codegen-maven-plugin`'s
classes load into Maven's own JVM, so this floor is the real constraint on which JDK your Maven can
run — that is what previously stopped an LTS-only shop from running the processor at all.

**Two things you can now delete**, if you added them only for us: any `--enable-preview` you were
passing to build against preview-stamped kernel classes, and any JDK-26 pin in CI. Neither is
required by anything this repo publishes. If your own code uses preview features, keep your flags —
they were never ours to remove.

### `@Relationship(relationshipType = …)` is honoured — review your schema diff

Until now the processor read an attribute named `type`, which `@Relationship` does not have
(it declares `relationshipType`), so **every** relationship reached the generators as
`MANY_TO_ONE`. Since the Flyway, repository, service and FK-constraint emitters all gate on
`MANY_TO_ONE`, the non-owning side of a relationship was getting artefacts that belong to the
owning side. After the fix a regenerated tree **loses**, for every relationship declared
`ONE_TO_MANY` / `MANY_TO_MANY` / `ONE_TO_ONE`:

- the `<rel>_id` column in that entity's `CREATE TABLE`,
- its `CREATE INDEX`,
- its `ALTER TABLE … ADD CONSTRAINT … FOREIGN KEY` in `V3000000__foreign_keys`,
- the `findBy<Rel>Id` finder on the Repository/Service pair.

**This is a removal from generated DDL, so it needs a decision, not just a regen.** Flyway
validates checksums of migrations that were already applied: if the affected `CREATE TABLE`
file has been applied to a live database, do **not** silently commit the regenerated version —
either keep the old file and drop the column with a new hand-written migration, or repair the
checksum, per your Flyway policy. A database that never ran the old file simply gets the
correct schema.

`@Relationship(cascadeDelete = …)` / `cascadeUpdate` are extracted for the first time in the
same change: `cascadeDelete` now emits `ON DELETE CASCADE` (previously every generated FK was
`RESTRICT` regardless of the annotation). `cascadeUpdate` alone does not change the delete
policy.

### An entity field named `id` no longer breaks generation

A filterable field named `id` emitted a second `findById(UUID)` on the repository and the service,
colliding with the built-in primary-key lookup (`method findById(UUID) is already defined`). It was
easy to hit without meaning to: the processor records a field with no `@Field` annotation via
`FieldMetadata.simple(...)`, which sets `filterable(true)` — so a plain `private UUID id;` on an
entity was enough to make the whole generated tree uncompilable. The finder that shadows the
primary-key lookup is now skipped. Nothing to do on your side; if you had worked around it by
annotating or renaming the field, that workaround is no longer needed.

### Entities with collection fields now generate at all

A field whose type is a collection (`List<Tag> tags`) crashed the pipeline with
`IllegalArgumentException: not a valid name: List<…`. The repository emitter recognised only
the short spelling `List<`, while the processor records the type as javac renders it —
fully qualified, `java.util.List<…>`. Nothing to do on your side; entities that previously
could not be generated now can.

### Generated code no longer depends on SLF4J

Generated repositories, services, handlers, event publishers, event handlers, graph sync, sagas and
the application bootstrap logged through `org.slf4j.Logger`. They now log through
`java.lang.System.Logger` ([ADR-060](adr/ADR-060-generated-code-logging-facade.md)).

**Why it mattered:** `slf4j-api` is not a dependency of `exeris-kernel-spi` or `exeris-kernel-core` —
it reached an application only through the driver tier (`exeris-kernel-community` pulls it). Since
tooling emits no `pom.xml`, a consumer on a different driver set could end up with generated code
that does not compile, against a requirement no document carried.

**What you need to do:**

- If you declared `org.slf4j:slf4j-api` **only** because generated code needed it, you can drop it.
- If you want these log records in your SLF4J (or Log4j) backend, put a `System.LoggerFinder`
  provider on the classpath — `org.slf4j:slf4j-jdk-platform-logging` is the SLF4J one. **Without a
  provider the records go to `java.util.logging` instead**, so a configuration that previously showed
  them will look silent. This is the only user-visible behaviour change; the messages and their
  levels are unchanged.

Message *syntax* in the emitted source changes with the facade — `{}` becomes `{0}`, `{1}`, … because
`System.Logger` formats with `MessageFormat` — but rendered output is the same. Regenerate and commit;
there is nothing to hand-edit.

### Versioned entities with a `Long` version field no longer fail on first save

If an entity is `@ExerisDomain(versioned = true)` and declares its version field as the **wrapper**
`Long` rather than the primitive `long`, the previously generated repository threw
`NullPointerException` on the first `save()` of a freshly constructed entity — the bind unboxed a
null. `update()` unboxed the same way.

Both now read through a boxed local and default a null to `0`, so a wrapper-typed field behaves
exactly like the primitive it shadows. Regenerate; there is nothing to hand-edit and no API change.
Entities that already declared `long` are unaffected in behaviour and in emitted semantics.

### Generated tests (opt-in, new)

`exeris:generate` gains `-Dexeris.tests=true`. It is **off by default**, because turning it on adds
two hard requirements to your build — tooling emits no `pom.xml`, so what the generated tests import
is a contract on you:

```xml
<dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><scope>test</scope></dependency>
<dependency><groupId>org.assertj</groupId><artifactId>assertj-core</artifactId><scope>test</scope></dependency>
```

…and nothing else: no mocking framework is imposed, because the doubles are emitted rather than
mocked (ADR-058).

Output goes to a **separate root**, `src/test/generated/java` (`-Dexeris.testOutputDir`), registered
as a *test* compile source root and carrying its own generated-output manifest — pruning one tree
can never touch the other. Commit it like the main generated tree.

What is emitted so far, per entity: `<Entity>HandlerTest`, `<Entity>ServiceTest` and
`<Entity>RepositoryTest` — plus `<Saga>FlowTest` for each entity that declares a `@Saga` — and four
shared doubles under `<basePackage>.testsupport`: `RecordingHttpExchange`, `RecordingPersistence`,
`RecordingFlow` and `RecordingRequestBody`.

The handler test covers every status the handler owes the router on the bodyless CRUD routes, and
the guard paths of `handleCreate` / `handleUpdate` — a missing body, and a malformed path id — each
also asserting the service was never reached.

It also covers the `@Validation` guards past a successful decode, for any entity whose fields carry
enforceable rules. Those cases bind `RecordingRequestBody` into two kernel `ScopedValue` slots
(`HttpKernelProviders.HTTP_REQUEST_BODY_DECODER_REGISTRY` and `KernelProviders.MEMORY_ALLOCATOR`)
and run the handler inside that scope. **This adds nothing to your build**: both slots and the SPI
types behind them come from `exeris-kernel-spi`, which your generated main code already compiles
against. No driver, no bootstrap, no port, no engine — the tests stay in-process, and the
JUnit + AssertJ contract above is unchanged.

Each rule gets a case that violates it, and each *bounded* rule also gets one sitting exactly on the
boundary and expecting `201 CREATED`, because `min` / `max` / `minLength` / `maxLength` are
inclusive. Every entity with rules additionally gets an all-rules-satisfied accept case. If you are
wondering why the accepts are there: every failure past the body guard answers `400`, the same
status a rejection does, so `201` is the only outcome that proves the request was decoded at all.

Two cases are deliberately not emitted. A field with a `pattern` gets no length or numeric cases
(and if it is also `required`, the entity gets no validation cases at all) — a regex has no
synthesizable member, so nothing can build a valid baseline for the other fields to be tested
against. Floating-point `min` / `max` are skipped too: the bound is a `long`, the comparison
promotes, and a boundary probe that is only approximately on the boundary tests nothing.

The service test covers the delegation contract: which repository method each call reaches (the
`delete` → `deleteById` rename included), that `save` / `update` hand back the *repository's* result
rather than the argument they were given, and one case per T8 finder. Its repository double
subclasses the generated repository with a null `TransactionalExecutor`, so no database, driver or
transaction is involved.

The repository test covers the one invariant no compile check reaches: that the parameter indices
the INSERT binds and the column indices `mapRow` reads are the same layout. It proves that by
saving an entity against `RecordingPersistence`, replaying the recorded binds back as the query
result, and comparing the loaded entity column for column — plus the id fill-in, the WHERE-clause
id, an empty result, the two zero-rows-affected rejections, and `count()`. It deliberately asserts
**no SQL text**: the test and the repository come from the same metadata, so that check could never
fail. No database or driver is involved.

One consequence worth knowing: for an entity with a collection field, the generated repository test
initialises the repository class, whose static Jackson mapper is constructed then. That is not a new
requirement — such an entity's generated *main* code already imports Jackson.

The saga test covers what the compiler cannot: that the transition chain spans exactly the steps
that were registered, that `initialize()` is idempotent, and that `schedule()` hands the scheduler
the plan `initialize()` built rather than compiling its own. No scheduler thread and no engine
lifecycle are involved.

Nothing is emitted, and nothing changes, unless you set the flag.

If you had already turned the flag on, expect new `<Entity>ServiceTest` and
`<Entity>RepositoryTest` files per entity, a `<Saga>FlowTest` per saga, new `RecordingPersistence`,
`RecordingFlow` and `RecordingRequestBody` doubles, the regenerated
`<Entity>HandlerTest` to gain three test methods plus its `@Validation` cases, and the emitted
`RecordingHttpExchange` to gain `post(...)` / `put(...)` factories in both bodyless and
body-carrying forms.

### Composed applications drive the boot conductor

A build that also carries `@CapabilityModule` metadata now emits a `CompositionConductor`
call site into `Application.run()`, inside the `KernelBootstrap.boot(...)` callback. Two
consequences for such a build:

- add `eu.exeris:exeris-sdk-composition-runtime` to the app's **compile** classpath — the emitted
  `Application` imports `CompositionConductor`, so the generated tree does not compile without it
  (Maven's default `compile` scope also puts it on the runtime classpath). *(Corrected 2026-09-26:
  this line said "runtime classpath"; the failure it prevents is a `javac` error — T30.)*
- make `cap-manifest.json` reachable at runtime. The default is the `exeris.capManifest`
  system property, falling back to `cap-manifest.json` in the working directory — the build
  writes the manifest at the codegen output root, which is a *source* root and never on the
  classpath. Override `protected Path capManifest()` to resolve it any other way.

A build with no capability metadata is unaffected: it emits byte-identically to 0.6.0, down
to the absent import.

### `@ExerisDomain.tenantScoped` is deprecated — a build warning, not a break

ADR-059 makes `@ExerisDomain.dataScope` (`GLOBAL` / `TENANT` / `UNIVERSE`) the canonical
expression of an entity's data-scope tier. `tenantScoped` is `@Deprecated(forRemoval = true)`
in SDK 0.10.0 and stays readable for the whole 0.10.x line — removal is a 1.0.0 item.

What this train changes for an existing build:

- **Nothing in the output.** An entity that declares only `tenantScoped` resolves through
  the fallback (`true → TENANT`, `false → GLOBAL`), which is exactly what the boolean always
  meant. Emitted SQL, column layouts and Flyway versions are byte-identical — asserted by
  `KernelFlywayGeneratorTest.deprecatedBooleanStillDrivesTheSameOutput`.
- **One warning per entity that still declares it**, naming the tier it resolved to. Builds
  running `-Werror` need the migration now rather than at 1.0.0.
- **A new error** if an entity declares both and they disagree (`dataScope = GLOBAL` with
  `tenantScoped = true`, or any pairing with `UNIVERSE` — no boolean value can express the
  third tier). Declare the tier once.

Migrating is a mechanical rewrite: `tenantScoped = true` → `dataScope = DataScope.TENANT`,
`tenantScoped = false` → drop the attribute (`GLOBAL` is the default). Note that moving an
entity *between* tiers — in either direction, and whichever attribute expresses it — changes
its `migrationVersion` discriminator, which Flyway sees as a new migration rather than an edit
to the existing one. That has always been true of a `tenantScoped` flip; it is worth restating
because a one-word enum change makes it easier to do without noticing.

`UNIVERSE` is accepted and **reserved**: it currently fails closed to the `TENANT` shape
(owner column, owner index, owner-pinned RLS policy — UNIVERSE minus the cross-tenant
read-widen) with a warning saying so. Do not declare it expecting cross-tenant reads yet.
(As of the 0.8.0 train the tier is refused outright at the declaration.)

## 0.8.0 train — regeneration deltas

### Dependency floor (hard)

The BOM moves to released **`eu.exeris:exeris-sdk-*:0.11.0`**. The kernel pin does not move — it
stays at `0.11.0`, both lines and all the notes from the 0.7.0 train still apply.

**The metadata schema stamp moves `0.10.0` → `0.11.0`.** SDK 0.11.0 bumps `SchemaVersion.CURRENT`
for two reserved AST components: `FieldMetadata.blob` and `ActionMetadata.schedule`, the twins of
`@Blob` and `@Schedule` (SDK ADR-072). Nothing in this train populates them — the processor extracts
neither annotation and no generator consumes either carrier — but the schema names the shape rather
than its population, so the stamp moves anyway and a pre-`0.11.0` baseline reads back as
`SCHEMA_VERSION_SKEW`. **Re-run codegen once after upgrading**, exactly as at the previous bump. As
before, the refusal is the SDK `-io` reader's; nothing in tooling reads a baseline for skew today.

**Nothing else in emitted output changes.** The rest of the SDK delta is additive record components
(`DomainEventMetadata` grows `trigger` / `actionName` / `fieldName`, alongside the two above) plus
one narrowing on the annotation surface: `@Action.path` is now `default` rather than `required`.
`path` stays registered inert (T44), so the only difference you can observe is under
`-Aexeris.strict`, where an action that never sets it no longer draws the "set but no code generator
consumes it" warning.

### A third bootstrap file, and `RuntimeLifecycle`'s constructor changed (ADR-070)

Regeneration now emits `RuntimeComponents.java` next to `Application.java` and
`RuntimeLifecycle.java`. It owns the construction of every generated repository, service, handler
and SSE stream handler; `RuntimeLifecycle` takes it as its second constructor argument and no longer
calls `new` on a generated type.

**If you only regenerate, there is nothing to do** — all three files are generated and change
together. Two cases need action:

- **You hand-wrote something that constructs `RuntimeLifecycle` directly** (a custom launcher, a
  test harness). `new RuntimeLifecycle(handlerSlot, transactionalExecutor)` becomes
  `new RuntimeLifecycle(handlerSlot, new RuntimeComponents(transactionalExecutor))`.
- **You forked a generated file to install your own service.** That was the only way to do it
  before; it is no longer necessary and the fork can be dropped. Subclass `RuntimeComponents`,
  override the one `create*` factory, and return the subclass from
  `Application#components(TransactionalExecutor)`:

  ```java
  class MyComponents extends RuntimeComponents {
      MyComponents(TransactionalExecutor tx) { super(tx); }

      @Override protected OrderService createOrderService() {
          return new MyOrderService(orderRepository(),
                  new OrderEventPublisher(KernelProviders.eventEngine()));
      }
  }

  class MyApplication extends Application {
      @Override protected RuntimeComponents components(TransactionalExecutor tx) {
          return new MyComponents(tx);
      }

      public static void main(String[] args) { new MyApplication().run(); }
  }
  ```

**Point your launcher at the subclass.** The generated `Application.main()` does
`new Application().run()` — it is not polymorphic, so running it ignores your overrides silently.
Give the subclass its own `main`, as above.

Two properties worth knowing rather than rediscovering: every factory runs inside the
`KernelBootstrap.boot(...)` callback, so a body may resolve any bound provider
(`KernelProviders.flowEngine()`, `eventEngine()`, …); and `configureRoutes(HttpRouter.Builder)` is
called after every generated route and before `build()`, so a hand-written route can add to the
routing table but never displace a generated one.


### `dataScope = UNIVERSE` is now refused at the declaration (T29)

A `UNIVERSE` declaration used to compile with a warning and emit the `TENANT` shape. It now fails the
build with a processor **ERROR** on the annotated type.

This is not a policy change — `UNIVERSE` never delivered cross-tenant read-widening from this
pipeline, and still does not. What changed is where you find out. On the entity `UNIVERSE` actually
describes — a shared-world row, which by definition has no tenant property — the emitted repository
bound `entity.getTenantId()`, so the build failed anyway, with `cannot find symbol` inside a
generated file you are told not to edit, pointing at a getter nobody asked you to write.

**If you declared `UNIVERSE` and your entity has no tenant property:** your build was already
failing. It now fails at the declaration with a message that says why.

**If you declared `UNIVERSE` and your entity does have a tenant property:** your build worked and was
silently giving you the `TENANT` shape. Change the declaration to `dataScope = DataScope.TENANT`,
which is what you were getting. Emitted output is byte-identical.

There is no way to obtain cross-tenant read-widening from this build yet. An emitted RLS policy
names a PostgreSQL session variable, and on the pinned `0.11.0` line the shared-scope one is named
only inside the Community driver — not in SPI, Core or the TCK — so there is nothing contracted to
emit against. Kernel 0.12 promotes it to a constant on `ConnectionInterceptor`.

### An unbound `MemoryAllocator` now answers 5xx instead of 400 (T43)

Regenerated handlers bound-check `KernelProviders.MEMORY_ALLOCATOR` before building the request
decoding context. If it is unbound, the request fails with a server-side `IllegalStateException`
naming the wiring, rather than an `IllegalArgumentException("Invalid request body")` that the call
site mapped to **400 Bad Request**.

Nothing works that did not work before — the request failed either way. What changes is who the
response blames. If you have monitoring or tests that treat `POST`/`PUT` 400s as client errors, a
deployment with this fault will now show up as a 5xx, which is where it belongs: the body has not
been read at the point the failure occurs.

> **Superseded later in the same train.** The bound-check described above is gone, together with the
> per-request read it protected — see *"Generated handlers take a `MemoryAllocator`"* below. The
> fault it reported can no longer reach a request at all; it fails the boot instead.

### A tenant-scoped repository now stamps the tenant it writes (T36)

`save` and `update` on a repository generated for a tenant-partitioned entity fill an absent tenant
from the ambient `StorageContext` before binding it, the same way `save` has always filled an absent
`id`. A tenant the caller *did* set is left alone.

This is a fix, not a new requirement. Nothing upstream ever supplied the value: the generated handler
decodes a request body straight into the entity, and the generated Angular form treats the tenant as
a system field it never sends. So every create — and every update built from a request body rather
than from a read — bound `null`, and the RLS policy this pipeline's own migration installs refused
the row. The failure surfaced as a row-level-security violation, which reads as an attempted
cross-tenant write rather than as the missing default it was.

**If you were working around it** by setting the tenant on the entity before calling the repository —
in a service, an interceptor, or a hand-written route — nothing breaks: a value you set is kept.
The workaround is now redundant, not wrong.

**Two new failure modes, both deployment faults, both `IllegalStateException` → 5xx:** the bound
context carries no isolation key (that is the system/global scope, which has no owner to stamp), or
it carries one that is not a UUID. The second was already fatal one layer down — the generated RLS
predicate casts the session key `::uuid` — it just failed at the database instead of at the write.

**Regenerated tests:** a tenant-partitioned entity's `<Entity>RepositoryTest` now binds a tenant
around each write and gains two cases (`saveStampsTheActingTenantWhenTheCallerLeftItUnset`,
`saveKeepsATenantTheCallerSet`). The scaffold uses `KernelProviders` and `ImmutableStorageContext`,
both already compile-time requirements of the repository under test — the ADR-058 "JUnit 5 and
AssertJ and nothing else" contract is unchanged.

### `-Aexeris.strict` now reports `@Action.path` and `@ExerisDomain.apiVersion` (D5)

Only if you pass `-Aexeris.strict`. A default build is unchanged and stays silent, and nothing about
what the compiler *produces* changes either way.

Both attributes have been registered inert since the flag shipped, but the audit is driven by a
per-annotation call site and `@Action` and `@ExerisDomain` had none — so a strict build never
reported them. It does now. Expect one new warning per `@ExerisDomain(apiVersion = …)` and one per
`@Action(path = …)`.

Both are safe to delete from your sources: neither is read by any generator, `apiVersion` reaches no
emitted route or document, and `path` no longer has to be written at all now that SDK 0.11.0 has
given it a default.

### `-Aexeris.strict` now reports `@Blob` and `@Schedule` (D6)

Only if you pass `-Aexeris.strict`, and again nothing about what the compiler produces changes.

Both annotations shipped in SDK 0.11.0 and are **reserved**: no processor extracts them and no
generator consumes them, so a field or method carrying one is emitted exactly as if it were absent.
Strict mode now says so. Before this change it could not have, even with the entries registered —
the inert-annotation sweep only inspected type-level annotations, and `@Blob` is `@Target(FIELD)`,
`@Schedule` is `@Target(METHOD)`.

Expect one warning per `@Blob` field and one per `@Schedule` method. Each names why the annotation is
inert and what keeps it so — `@Blob` on tooling alone (no extraction and no generator; kernel 0.12
boots the `storage` subsystem, opt-in through `storage.blob.provider`), `@Schedule` on the identity
a declared job runs as. See
[`adr/ADR-072.link.md`](adr/ADR-072.link.md).

**Not** a signal to remove them from your sources: unlike `@Action.path`, these are a reserved
surface you are meant to be able to declare against. The warning tells you the build does nothing
with it *yet*.

### Generated handlers now publish domain events, and take the publisher as an argument (T48)

`<Entity>Handler`'s constructor gains a second parameter, `<Entity>EventPublisher`, for every entity
that declares a `@DomainEvent`. `RuntimeComponents` supplies it and gains a
`create<Entity>EventPublisher()` factory alongside the ones it already had, so the wiring is the
seam's, not yours — **unless you construct a handler by hand**, in which case that call site needs
the extra argument.

**What starts happening:** an event whose `trigger` is `CREATE`, `UPDATE`, `DELETE` or `ACTION` is
now published by the handler method that satisfies it, after the mutation and before the response.
Before this change the emitted publisher existed and nothing called it, so a declared
`@Action` → `@DomainEvent` → saga chain returned `200` and did nothing.

**What still publishes nothing:** an event with no `trigger`, and the `FIELD_CHANGED`,
`STATE_TRANSITION`, `SCHEDULED`, `MANUAL` and `SNAPSHOT` triggers. Each needs a source of truth the
handler does not have.

**Two behaviours worth knowing before you rely on it.** The publish runs *after* the commit — the
transaction boundary is in the repository, below the service — so a crash between the two loses the
event; `FLAG_PERSISTENT` makes delivery durable once published, not the publish itself. And
publishing is coupled to the HTTP transport: a saga or a scheduled job calling the service directly
publishes nothing. ADR-070's seam is where you install a publishing service of your own if you need
that today.

**Two smaller shape changes ride along.** `<Entity>EventPublisher` is no longer `final`, so that a
consumer overriding `create<Entity>EventPublisher()` can decorate the default by calling `super`
rather than only replacing it. And a `DELETE`-triggered event that carries a payload makes
`handleDelete` read the aggregate before deleting it, emitted only when such an event exists.

**No delete publishes an event for a row that was not there.** Not because of a guard — because the
generated repository's `deleteById` already throws when the delete affects no rows, and the service
delegates straight to it. A `DELETE` on an unknown id, including a retried one, leaves the handler
through its 5xx catch and never reaches the publish. That behaviour predates this change; it is
stated here because the publish call now depends on it.

**Regenerated tests:** a new project-wide double, `RecordingEventEngine`, joins
`RecordingHttpExchange` / `RecordingPersistence` / `RecordingFlow` / `RecordingRequestBody` under
`<basePackage>.testsupport`; the emitted handler test routes construction through one `newHandler`
helper; and the emitted stub service now fills an absent id on `save`, matching what the real
repository does. The ADR-058 "JUnit 5 and AssertJ and nothing else" contract is unchanged.

See [`adr/ADR-075-generated-event-publisher-caller.md`](adr/ADR-075-generated-event-publisher-caller.md).

### `PUT` and `DELETE` against an absent id now answer `404`, not `500` (D7)

**This changes the status codes your deployed API returns.** Read it before regenerating in front of
a live client.

| Request | Before | Now |
|---|---|---|
| `DELETE /{path}/{unknown-id}` | `500` | `404` |
| `PUT /{path}/{unknown-id}`, entity **not** `versioned` | `500` | `404` |
| `PUT /{path}/{id}` with a stale version, entity `versioned` | `500` | `409` |
| `PUT /{path}/{unknown-id}`, entity `versioned` | `500` | `409` |
| `POST /{path}/{id}/actions/{name}` where the row vanished mid-request | `500` | `404` / `409` as above |

Nothing else moves: a row that *was* there still answers `204` / `200` exactly as before, and a
genuine infrastructure failure still answers `500`.

**New emitted types.** Per entity, in the generated **repository** package:
`<Entity>NotFoundException` always, and `<Entity>VersionConflictException` when the entity is
`versioned`. Both extend `RuntimeException` and expose the id through `id()`. They are how the fact
crosses the layer boundary — it used to travel only as a message substring, which the handler's
single `catch (RuntimeException)` could not read.

> A versioned `PUT` answers `409` for a **missing** row too. That is deliberate: the emitted
> statement matches on `id` and on the expected version together, so a zero row count cannot say
> which of the two missed. `409` — *your write did not apply, re-read and retry* — is true of both;
> `404` would be a lie about one. See ADR-076 for why the extra query that would split them is not
> worth its cost.

**Client impact.** If your client treats `5xx` as retryable and `4xx` as terminal, a delete of an
already-deleted row stops being retried — which is the point. If it treats any non-`2xx` from `PUT`
as fatal, a `409` is now the signal to re-read and retry rather than to page someone.

**Regenerated OpenAPI:** every operation now declares `500`, and a versioned entity's write routes
declare `409`. The spec previously declared `404` on every operation and `500` on none — it named
the one status the handler could not give, and omitted the one it did.

**Regenerated tests:** `Stub<Entity>Service` carries a `boolean rowExists = true` field and throws
the rejection type from `delete` / `update` when it is false, so the double has the failure mode the
real service has. The existing delete case is unchanged in behaviour (the flag defaults to "the row
is there"); one new case, `handleDeleteRespondsNotFoundWhenNoRowMatched`, covers the other branch.
The emitted repository test now asserts the exception **type** rather than
`hasMessageContaining("not found")`. ADR-058's "JUnit 5 and AssertJ and nothing else" is unchanged.

**If you have hand-written code catching the old shape:** a `catch (RuntimeException e)` around a
generated `update` / `delete` still catches these — they are subclasses. Code that matched on
`e.getMessage().contains("not found")` should switch to `instanceof <Entity>NotFoundException`.

See [`adr/ADR-076-write-rejection-status.md`](adr/ADR-076-write-rejection-status.md).

### New goal `exeris:verify-runtime` — bind it, or it does nothing (T50)

**Action required to get the check.** Like `exeris:verify-capabilities`, this goal is inert
until you bind it. Add the execution alongside the ones you already have:

```xml
<execution>
  <id>exeris-verify-runtime</id>
  <goals><goal>verify-runtime</goal></goals>
</execution>
```

Default phase is `process-classes` — the same phase, and for the same reason, as
`verify-capabilities`: it reads the metadata the annotation processor emitted during `compile`.

**What it catches.** The generated `Application.main()` boots the kernel by subsystem *name*,
and every provider behind those names is discovered through `ServiceLoader` from a runtime driver
artefact. Tooling emits no `pom.xml`, so nothing in your build declared that dependency and
nothing verified it — the first sign was a bootstrap error at start-up naming a subsystem, when
the missing thing was a jar.

Measured against the published artefacts: `exeris-kernel-core-0.11.0.jar` carries **zero**
`META-INF/services` entries, and `BootstrapSelector` selects by name from
`ServiceLoader<SubsystemProvider>` — so an application on SPI + Core alone has no name that can
resolve at all.

**What it requires**, derived from what the pipeline emitted into *your* project — not from the
`subsystems()` string, which you are free to override:

| SPI | Required when |
|---|---|
| `eu.exeris.kernel.spi.bootstrap.SubsystemProvider` | always |
| `eu.exeris.kernel.spi.persistence.PersistenceProvider` | always (a repository per entity) |
| `eu.exeris.kernel.spi.http.HttpProvider` | always (a handler per entity) |
| `eu.exeris.kernel.spi.events.EventProvider` | some entity declares a `@DomainEvent` |
| `eu.exeris.kernel.spi.graph.GraphProvider` | some entity carries graph metadata |
| `eu.exeris.kernel.spi.flow.FlowProvider` | some entity declares a saga |

Crypto is **not** required, though the default `subsystems()` names it — no emitted artefact
uses it.

**How to satisfy it.** Add a runtime driver to the module that runs the generated application:
`eu.exeris:exeris-kernel-community` in the open-core tree. Enterprise and third-party
drivers register the same SPIs and satisfy the check equally.

**Opt-out.** `-Dexeris.verifyRuntime.skip=true` degrades the verdict to a WARNING — intended for a
module that *generates* code another module runs, and so has no driver on its own runtime
classpath by design. `-Dexeris.codegen.skip=true` skips it along with the rest of the pipeline.

> **What a pass does not prove:** that the registered provider supplies a particular subsystem
> name, satisfies a version range, or starts. Answering any of those means running the provider,
> which a build-time gate deliberately does not do. The check is a `META-INF/services` resource
> scan of the resolved **runtime** classpath — it loads no class of yours.

See [`adr/ADR-078-runtime-driver-gate.md`](adr/ADR-078-runtime-driver-gate.md).

### The regenerated OpenAPI no longer claims authentication (D8, ADR-079)

**What changed.** The emitted spec attached a `bearerAuth` (JWT) requirement to every operation and
declared `401` on every operation. It no longer declares either, and the `securitySchemes` block is
gone from both the per-entity and the aggregate document.

**Why, in one measurement.** The kernel — not the emitted handler — answers `401`, so the absence of
`UNAUTHORIZED` in the emitters proves nothing on its own. What proves it is the dispatch path:
`CommunityHttpRequestProcessor` reads `HttpKernelProviders.httpRoutePolicy()`, a `ScopedValue` slot
**your application** binds; with nothing bound every route resolves to `RouteRequirement.permitAll()`,
and a permit-all route is admitted *without running the `SecurityInterceptor`* — no token is read and
no identity is bound. No emitter binds `HTTP_ROUTE_POLICY`, so every generated route is permit-all
and the `401` the spec promised was unreachable.

> **Read this as a document catching up with the code, not as a capability being withdrawn.** The
> generated API was never authenticating requests. What changed is that the spec stops saying it
> was.

**Response sets are now per operation.** One set used to serve every route shape:

| Route | Now declares | Was |
|---|---|---|
| `GET` collection | `200`, `500` | `200`, `400`, `401`, `404`, `500` |
| `POST` collection | `201`, `400`, `500` | `201`, `400`, `401`, `404`, `500` |
| `GET /{id}` | `200`, `400`, `404`, `500` | + `401` |
| `PUT /{id}` unversioned | `200`, `400`, `404`, `500` | + `401` |
| `PUT /{id}` versioned | `200`, `400`, `409`, `500` | + `401`, + `404` |
| `DELETE /{id}` | `204`, `400`, `404`, `500` | + `401` |
| `POST /{id}/actions/…` | `200`, `400`, `404`, `500` (+ `409` versioned) | + `401` |

The versioned `PUT` row is the one behavioural correction beyond the removals: ADR-076's emitted
catch raises the conflict *instead of* the not-found, and the spec now says so.

**Client impact.** A client generated from the new spec stops emitting an `Authorization` header
and stops modelling a `401` branch. If you generate clients from this document and your deployment
*does* front the app with identity, keep the old header handling — the spec now under-describes
your deployment, which is the safe direction, and the accurate fix is T53 (renumbered from T51 on
2026-09-01 — the dog-food log had already minted T51 for a different finding).

**Regenerated handlers:** the tenant-guard log message changed. It told you to "install the kernel
`SecurityInterceptor` ahead of this router", which is inoperative at kernel 0.11 — the interceptor
is already inside the dispatcher and runs only for a route whose requirement is not `permitAll()`.
It now names the operative step: bind `HttpKernelProviders.HTTP_ROUTE_POLICY`, or bind
`KernelProviders.STORAGE_CONTEXT` around the dispatch. Behaviour is unchanged; only the text is.

**If you want the security block back:** that needs a route policy the application actually binds,
which needs a declaration surface and a binding seam — neither exists today. Tracked as T53, scoped
in ADR-079.

See [`adr/ADR-079-emitted-openapi-authentication-claim.md`](adr/ADR-079-emitted-openapi-authentication-claim.md).

### The regenerated OpenAPI is ~90% smaller, with the same content (D9)

**What changed.** The spec was written by a hand-configured `ObjectMapper`, which serialises every
unset field of the swagger model. One entity with two fields and one action emitted **1664 lines,
1479 of them `: null`** (`contact: null`, `externalDocs: null`, `callbacks: null`, and ~30 nulls
inside every schema). It is now written by swagger's own `Yaml31.mapper()`: **167 lines**, no nulls.

**It was also invalid, not just noisy.** `exampleSetFlag` — swagger-model bookkeeping, not an
OpenAPI field — was emitted into every media-type object, and OpenAPI 3.1's schema rejects unknown
properties there. A strict validator was entitled to fail the old document. `NON_NULL` alone would
not have fixed that; the library's own mapper does.

**Expect a large diff on first regeneration, and a style change.** Arrays now use swagger's
canonical indentation (`- url:` at the parent's indent rather than indented under it). Content is
unchanged: the emitted document is parsed back with `OpenAPIV3Parser` in the test suite, which
asserts zero messages and the same paths and schemas.

**Action required:** none, unless you diff generated files in review — in which case regenerate in
its own commit so the shrink does not bury the change you are actually reviewing.

**If you post-process the spec:** a step that relied on a key always being present (even as `null`)
now has to handle its absence, which is what every OpenAPI reader already does.

### An entity whose name the emitted app already uses now compiles (T40)

**Who is affected:** two groups, both of whom have a generated frontend that does **not** build today.

**1. An entity named after something an emitted module binds.** `Component`, `Page`, `PageRequest`,
`Observable`, `Injectable`, `HttpClient`, `Validators`, `Routes`, `Subject` and 14 more — 23 in
all, listed as `RESERVED_MODULE_IDENTIFIERS` in `src/models/model-naming.ts`. The emitted form and list
components imported the name twice, once from a framework package and once from the entity's own
service.

Such an entity's **type** is now emitted as `<Entity>Model` — `ComponentModel`,
`ComponentModelCreate`, `ComponentModelUpdate`. Everything else keeps the entity's own name: the
service class stays `ComponentService`, the files stay `component.service.ts` /
`component-form.component.ts`, and the routes stay `/components`. Only the TypeScript type is
renamed, because only the TypeScript type collided.

**2. An entity whose name ends in `Entity`.** The types module used to declare `Customer` for a
`CustomerEntity` domain while every other emitted file imported `CustomerEntity` from it. The
suffix strip is gone: the type is now declared as `CustomerEntity`, matching what the importers
already asked for.

**Action required:** none for an ordinary entity — emitted output is byte-identical, verified by
diffing a full generated app. If you are in either group above, regenerate; your app compiles for
the first time, and any hand-written code that referenced the emitted type should use the name the
types module now declares.

### `exeris-codegen-ts` drops `templatesDir` and the `handlebars` dependency (D11)

**What changed.** The package shipped three Handlebars templates (`entity.service`, `form.component`,
`list.component`), a `templatesDir` config key, and a `handlebars` runtime dependency. Nothing in
the package ever called `Handlebars.compile`: the generators build their output with string
assembly, `resolveTemplatesPath` had no callers, and the templates had drifted away from the
generators they shadowed. All of it is deleted.

**Action required:** none. Emitted output is byte-identical. If your config sets `templatesDir`, the
schema strips unknown keys, so the build keeps working — the key did nothing before and does
nothing now, with one fewer place to look for the reason.

**If you installed the package and audit your dependency tree:** `handlebars` is gone from
`exeris-codegen-ts`'s runtime dependencies.

### Generated handlers take a `MemoryAllocator`, and `create<Entity>Handler()` changed with them (T43-follow-up)

**What changed.** `<Entity>Handler`'s constructor gained a `MemoryAllocator` parameter, between the
service and the event publisher. `RuntimeComponents.create<Entity>Handler()` resolves
`KernelProviders.MEMORY_ALLOCATOR` and passes it in.

**Why.** A handler resolves the providers it needs where their bindings are live, at composition
time, and holds them. The allocator is a boot-scoped provider like the event engine, and resolving it
in the factory puts a wiring fault at boot, with the composition on the stack. Kernel 0.12 also binds
`MEMORY_ALLOCATOR` around every request and stream it dispatches, so a per-request read would find
it there; the generated handler does not depend on that binding. The emitted handler's constructor Javadoc
states the same reason, so a committed (L1) tree shows a Javadoc-only diff in each `<Entity>Handler`.

**Action required — only if you override the factory.** If your `RuntimeComponents` subclass
overrides `create<Entity>Handler()`, the `new <Entity>Handler(...)` call inside it needs the extra
argument; `super.create<Entity>Handler()` needs nothing. Everything else regenerates.

**Behaviour change worth knowing:** every handler now resolves the allocator at composition time,
including entities whose routes never decode a body. An unwired allocator therefore fails the
**boot**, for every entity, instead of the first body-carrying request against one entity. That is
the point of the change — a wiring fault belongs at boot with the composition on the stack — but a
boot failure that used to be a runtime 5xx can read as a regression if you do not know why.

### A repeated `@SagaStep` now contributes its steps (T56, was S2)

**What changed.** `@SagaStep` is `@Repeatable`. Repeating it on one method used to contribute
**nothing** — `javac` replaces the repeats with the synthesised container, and the processor looked
up the exact annotation type. The steps were dropped silently and the emitted flow was short.

**Action required:** none, but **check your emitted flow if you wrote repeated steps.** It gains the
steps it should always have had, which changes the generated orchestrator's transition chain. A saga
already in flight resumes against a plan whose step list has changed — kernel ADR-062 makes that a
drain-before-deploy situation, not a hot swap.

### `@Saga(version = …)` reaches the metadata (T55, was S1; processor half)

`SagaMetadata.version` reported `1` for every saga regardless of what the annotation said. It now
carries the declared value. **No emitted Java changes**: `FlowDefinitionBuilder` has no `version`
setter on kernel 0.11.0, so the generator still emits no version. If you read the metadata JSON
directly, the field stops contradicting your source.

### `@GraphEdge` now reaches the emitted graph sync, and a repeat on one field is refused (T57, was S3)

**What changed.** `GraphMetadata.edges` was a hardcoded empty list, so every generated graph-sync
artefact carried zero edges whatever the entity declared. Edges are now extracted, and
`<Entity>GraphSync` emits one `GraphEdgeDescriptor` constant and one `upsertEdge` call per declared
edge.

**Action required if you declared `@GraphEdge`:** your regenerated graph sync starts writing edges
it never wrote. That is the intended behaviour, and it is new traffic against your graph engine.

**Breaking, narrowly:** two `@GraphEdge` on one field are now a **compile error**, naming the field.
`GraphEdgeMetadata.name` is both the edge's identity and the source of the entity getter, so the
shape cannot be carried — previously it compiled and the edges vanished. Declare each edge on its
own field.

**Target labels:** an edge with `target = Foo.class` but no `targetLabel` now resolves to `Foo`
rather than the generator's `"Node"` fallback. Precedence is `targetLabel` → `target` simple name →
`targetName`.

### `-Aexeris.strict` reports eleven more annotations (C0, net of T57)

**What changed.** Strict mode audited only *extracted-but-unconsumed* attributes, driven from the
extraction call sites — so an annotation the processor never reads could not produce a warning by
any path. It now also reports every SDK annotation the processor does not read.

**Action required:** none, and only if you pass `-Aexeris.strict`, which is opt-in. Expect new
warnings for `@Derived`, `@EventHandler`, `@GraphProperty`, `@GraphQuery`, `@NavMenu`,
`@Projection`, `@QueryParam`, `@Rule`, `@SagaTransition`, `@Tab` and `@UIGroup` — eleven, each saying
whether it is reserved (design-gated, AST carriers exist) or simply unbuilt; the warning text carries
the difference.

C0 itself opened sixteen: twelve annotations plus four `@Repeatable` containers, which report under
their member's name. T57 then extracted `@GraphEdge` later in the same train, and its container went
quiet with it — so eleven is what a 0.8.0 consumer actually sees. An SDK annotation with no
registered reason still reports, with a generic one; that is what makes the audit complete rather
than a list somebody has to remember to extend.

### `exeris-codegen-ts`: three config flags now do what they said (0.8.0)

`generateDetails`, `generateEvents` and `generateSagas` all defaulted to `true` and were read by
nothing. A regenerated app now gains, per entity: a detail component plus the `{plural}/:id` and
`{plural}/:id/edit` routes the emitted list already linked to; a domain-event handler and the shared
`events/event-bus.service.ts`; and a saga state machine for any entity declaring `@Saga`. All are
exported from the app barrel. Turn any of them off with `--no-details` / `--no-events` /
`--no-sagas`, which now also do what they said.

**The emitted saga state machine carries no transport, deliberately.** It used to call
`/api/v1/sagas/<entity>/{start,cancel,retry,status}` and poll once a second. No layer of this stack
serves that contract — no emitted route, no OpenAPI path, and no per-execution handle in the kernel
flow SPI — so the machine now tracks a run and takes its updates from your code:
`begin(entityId, executionId)`, `applyStatus(snapshot)`, `failToStart` / `cancelling` / `retrying` /
`reset`.

**`$localize` is gone from all emitted output.** The emitted app declares `"polyfills": []` and no
`@angular/localize`, so an emitted symbol requiring one was an undeclared requirement on your build.
Labels are plain strings. If you were relying on extraction from generated files, that surface never
compiled.

### `exeris-codegen-ts`: `--api-base` no longer defaults to `/api` on the CLI path (#191)

The config default became `''` in 0.7.0 so the emitted client requests exactly what the emitted
router serves — but commander's own default re-applied `/api` on every CLI run, so CLI-generated
services called `/api/orders` against a router serving `/orders`. **If you generate through the CLI
and your deployment really does sit behind a gateway at `/api`, pass `--api-base /api` explicitly.**
Otherwise your regenerated services stop prefixing.

### `exeris-codegen-ts`: peer DTOs, and an opt-in test surface (T42, T2)

`--peer <name=path>` emits a self-contained `peers/<name>/` tree from a peer's contract artifact —
its own types, schemas, enum module and barrel, never merged with your app's. Additive; nothing
changes if you pass no peer.

`--tests` (off by default) emits a schema spec and a service spec per entity, plus a `test` target on
`@angular/build:unit-test`, a `tsconfig.spec.json`, and the `vitest` + `jsdom` devDependencies the
runner cannot start without. Specs are excluded from `tsconfig.app.json`, so a production build never
requires them.

---

## 0.9.0 train — regeneration deltas

### Dependency floor (hard)

*(Replaced 2026-09-26. This entry first said "Neither pin moves in this train"; B0 moved both.)*

The BOM moves to **`eu.exeris:exeris-sdk-*:0.12.0`** and **`eu.exeris:exeris-kernel-*:0.12.0`**,
both final releases on Maven Central. Nothing is built from source. A local repository that holds
an SDK or kernel `0.12.0` installed or fetched before the release keeps serving it; delete
`~/.m2/repository/eu/exeris/exeris-sdk*` and `~/.m2/repository/eu/exeris/exeris-kernel*` once.

**The metadata schema stamp moves `0.11.0` → `0.12.0`.** SDK 0.12 moves `SchemaVersion.CURRENT`, so
a baseline stamped `0.11.0` reads as schema skew (ADR-042). Re-run codegen once after upgrading.
Otherwise the emitted metadata JSON changes only for a `UNIVERSE` entity. SDK 0.12's
`SystemFieldsMetadata.sharedScopeField` is filled only there (T29 slice B, below) and is omitted when
null, so every `GLOBAL` and `TENANT` entity's JSON is byte-identical.

**Two regeneration deltas come from the pins, and both depend on what you declare:**
- A saga with `@Saga(version = n)`, `n > 1`, now emits `DEFINITION_VERSION` and
  `builder.version(DEFINITION_VERSION)`. Your plan is registered as `(name, n)` rather than
  `(name, 1)`, so instances parked before the upgrade resume only if version 1 is still hosted, or
  through a registered migration (kernel ADR-064). Sagas without a version regenerate
  byte-identical, because the call is emitted only for a version other than 1. So an engine whose
  builder keeps the throwing `default` of `version(int)` is reached only by a saga that asked for a
  version. A declared version below 1 now fails generation.
- With `exeris.tests` on, `RecordingFlow` gains `definitionVersion` and overrides `version(int)` and
  `definitionVersion()`.

**Kernel 0.12 changes what a CLIENT-mode `HttpConfig(bindHost, port, …)` means (ADR-074):** it is no
longer dialled. Address the peer with `KernelWebClient.withAuthority("host:port")` or the
`http.client.defaultAuthority` key, or an unaddressed request is refused at its first call. The
emitted `*Client` Javadoc now shows this, and every emitted `*Client` changes by Javadoc only.

**`dataScope = UNIVERSE` is no longer refused outright.** See the T29 slice B entry below. B0 first
reworded the refusal to name the missing `@SharedScope` read. Slice B, later in the same train,
replaced the refusal with precise checks at the declaration.

### A missing request-body decoder now answers 500 and says so (T52)

Regenerated handlers gain a private `respondDecoderUnavailable(HttpExchange, IllegalStateException)`
and call it from every body-parsing site. Before, an `IllegalStateException` out of `parseBody` — no
decoder registered for the request's content type — escaped the handler: the kernel's own fallback
answered a bare 500 with nothing logged, so a misconfigured
`HttpKernelProviders.HTTP_REQUEST_BODY_DECODER_REGISTRY` looked identical to a crash in your service.

**The status is unchanged and deliberately so** (ADR-036 §2): a missing decoder is a deployment
fault, not a client error, and is never downgraded to 400. What changes is that the response is now
the handler's own and the cause reaches your log at `ERROR`, naming the registry.

**If you only regenerate, there is nothing to do.** If you asserted on the old behaviour — an
unlogged 500 — that assertion now sees a logged one.

### A body that fails to decode server-side now answers 500, not 400 (kernel ADR-083)

Regenerated handlers ask the kernel whose fault a failed decode is, through
`eu.exeris.kernel.spi.exceptions.FaultOrigin.classify`, instead of answering every decode failure
`400`. Only a failure the kernel classifies `FaultOrigin.CALLER` is the caller's — in kernel 0.12 that
is `RequestBodyDecodeException`, which the decoder SPI requires for a malformed body. Everything else
the decoder throws is a server-side fault: a kernel exception left at `FaultOrigin.SYSTEM` (an
allocation failure inside the decoder, say), a driver exception, or a JDK exception such as a
`NullPointerException` or an `IllegalArgumentException`.

| Failure while decoding the body | Before | After |
|---|---|---|
| Malformed body (`RequestBodyDecodeException`, `CALLER`) | 400 | **400**, unchanged |
| No body | 400 | **400**, unchanged |
| No decoder registry bound, or no decoder for the content-type | 500 | **500**, unchanged |
| Any other failure inside the decoder | 400 | **500**, logged at `ERROR` |

Regenerated handlers gain a private `respondDecodeFailed(HttpExchange, RuntimeException)` beside
`respondDecoderUnavailable`, called from every body-parsing site. It logs the cause and answers 500
with no body; the log message carries no request data. The emitted handler now imports
`eu.exeris.kernel.spi.exceptions.FaultOrigin`, so it needs `exeris-kernel-spi` 0.12 or later, which
the dependency floor above already sets.

**If you only regenerate, there is nothing to do.** If you wrote a decoder that signals a malformed
body with anything other than `RequestBodyDecodeException`, that body is now answered 500: throw
`RequestBodyDecodeException.malformedBody(...)` instead, as the `HttpRequestBodyDecoder` contract
requires. With `exeris.tests` on, the generated `<Entity>HandlerTest` gains four cases: a malformed body
(`RequestBodyDecodeException`, 400), a `SYSTEM` kernel exception (500), a JDK exception (500) and no
decoder registry bound (500). `RecordingRequestBody` gains a `failure` field that the decode throws
when it is set.

### A primitive `boolean` field now renders as a checkbox (T20d)

Three sites in `form-gen` tested the literal type name `java.lang.Boolean`, so a field declared
`boolean` missed all three: it rendered as a **text input**, seeded with `''`, and was then cast as
if it held a boolean. All three now go through `DslMapper.mapType(field.type).tsType`, which is the
DTO type the rest of the pipeline already agrees on.

**Regenerated forms change for every primitive-`boolean` field**: input type `checkbox`, and the
control seeds `false` rather than `''` — a checkbox has no empty state, so the seed is the fix, not
the cast. A boxed `Boolean` field is unaffected; it was already correct.

### `RuntimeComponents` gains a `decorate` hook, and refuses one combination at boot (T49, ADR-070)

`RuntimeComponents` now has `public HttpHandler decorate(HttpRouter router) { return router; }`, and
`RuntimeLifecycle` puts `components.decorate(router)` in the handler slot rather than the router
itself. Override it to wrap the whole router once — a per-request scope, a tracing span, a
request-id filter — instead of copying the generated bootstrap to get at the publish site.

**A generated app that both wraps and streams now refuses to start.** The kernel resolves a stream
only through `handler instanceof HttpRouter`, so any wrapper erases the type and every `streamRoute`
registers and then never matches, silently. If your domain declares `realTimeApi` or any
`@Action(streaming = true)`, `decorate` must return the router it was given; returning anything else
throws `IllegalStateException` at boot with that explanation. This is a tooling guard over a kernel
limitation, and it goes away when a stream can be resolved through a delegable interface.

**Correction, 2026-09-26 — no stream route resolves on a real boot of the generated app, decorated or
not (T23, reopened).** Returning the router unchanged does not make streams work. The kernel is bound
to the forwarding handler `Application.run()` installs, never to what `decorate` returns, and it
resolves a stream only when that handler is an `HttpRouter`. A streaming request therefore falls
through to respond-once dispatch: a `realTimeApi` `GET <base>/stream` lands on the `<base>/{id}`
route with `stream` as the id and answers `400`. Regenerating does not change this, and no emitted
setting does; the fix is kernel-side (K9 in the dog-food log). The refusal above still fires; on the
generated boot it protects nothing.

**Superseded later in the same train — the refusal is gone (T23 slice B1, K9).** See "Stream routes
resolve on a real boot; `Application` binds an edge handler" and "`decorate` must resolve streams
in a streaming app; `configureRoutes` takes stream routes" below.

### `exeris-codegen-ts`: `GraphEdgeMetadata` and `GraphMetadata` change shape (#208)

Two exported TypeScript types are realigned onto the records they mirror. `GraphEdgeMetadata` was
`name` / `targetEntity` / `edgeType` / `direction`; it is now `name` / `targetLabel?` /
`relationType?`. `GraphMetadata` gains `properties` and `queries`, which it had been dropping
silently.

**`direction` is gone rather than renamed.** `@GraphEdge.direction` has no component on the metadata
record, so no document has ever carried it; the old schema supplied a `'OUTGOING'` default for every
edge regardless.

**No generated output changes** — no TypeScript generator reads `graphMetadata` yet. This matters
only if your own code imports those types from the package.

### `exeris-codegen-ts`: `environment.apiUrl` stops announcing `/api` (#209)

`resolveApiSettings` used `config.apiBasePath || clientConfig.baseUrl || '/api'`. `apiBasePath`
defaults to `''`, which is falsy, so the default fell through to the KERNEL strategy's `/api` and
every emitted `environment.ts` published a prefix the services beside it never requested. It now
publishes `config.apiBasePath` and nothing else.

**Nothing in the emitted tree imports `environment`**, so this changes a file that used to
contradict its siblings and now does not. If your own code reads `environment.apiUrl`, it now
matches what the generated services actually call.

Separately, `createGeneratorContext` filled `apiBasePath` with `/api` when a caller omitted it,
contradicting the schema default. **Only programmatic callers are affected** — the CLI and config
paths always pass a resolved value.

### `exeris-codegen-ts`: `environment.apiVersion` is deprecated (T38)

The emitted `environment.ts` and `environment.development.ts` still carry `apiVersion: 'v1'`, now
marked `@deprecated`. No emitted service, store or client reads it, because none of them requests a
version segment, and SDK 0.12.0 deprecates `@ExerisDomain.apiVersion` for removal. **0.10.0 stops
emitting the key.** If your own code reads `environment.apiVersion`, your editor now shows the read
as deprecated; remove it before 0.10.0, when the regenerated `environment.development.ts` stops
carrying it. `environment.ts` is written only when it is absent, so an existing app keeps the key
there until you delete it.

### `exeris-codegen-ts`: the app barrel gains a Stores section (#210)

`src/app/index.ts` now exports `<Entity>Store` and the `<Entity>StoreState` type for every visible
entity, gated on `generateStores` like every other section. Previously a store was reachable only by
its internal path, `./stores/<kebab>.store`.

Additive: no existing export changes name, path or kind. The `<Model>Filter` type still comes from
the service alone — the store file declares its own, and exporting both would make the name
ambiguous, which TypeScript resolves by dropping it without a diagnostic.

### `exeris-codegen-ts`: `systemFields` overrides reach the front end (#211)

Four of the ten `SystemFieldsMetadata` keys did not exist on the TypeScript side: the schema
declared `idField` and `deletedAtField` where the record serialises `primaryKeyField` and
`softDeleteTimestampField`, and declared nothing at all for `softDeleteField` / `softDeletedByField`.
Zod strips unknown keys, so all four values were discarded in silence.

**If your entity declares `@ExerisDomain(softDeleteField = …, softDeleteTimestampField = …,
softDeletedByField = …)`, the regenerated create and update schemas now omit those columns.** They
are server-owned — `KernelFlywayGenerator` maps all three — and were previously client-writable.

**`@ExerisDomain.primaryKeyField` is the exception, and it now says so.** Nothing in the pipeline
honours it: the schema emits `id UUID PRIMARY KEY` unconditionally, the repository identifies rows
through `WHERE id = ?`, and every by-id handler binds `{id}`. The emitted Angular app therefore uses
`id` for identity, as it always has in practice. Under `-Aexeris.strict` the attribute now draws the
"set but no code generator consumes it" warning, so setting it is no longer silent. Renaming a
primary key end to end is a change across the SQL, the repository and the route template together,
and is not available in this train.

### `annotation.system.*` on a field now names the column (C1)

Nine of the ten field-level system annotations — `@TenantId`, `@Version`, `@SoftDelete`,
`@SoftDeleteTimestamp`, `@SoftDeletedBy`, `@AuditCreatedAt`, `@AuditCreatedBy`, `@AuditUpdatedAt`,
`@AuditUpdatedBy` — are extracted. Until now only `@ExerisDomain`'s override attributes named those
fields, so annotating a field had no effect on emitted output.

**If your entity carries any of the nine on a field whose name is not the canonical one, the
regenerated schema and repository change with it.** `@AuditCreatedAt private Instant bornAt` on an
`audited` entity emits `born_at` where it emitted `created_at`. **That is a column rename in a
Flyway migration** — review the generated migration before applying it to a database that already
has the old column.

**They rename a column; they do not add one.** Whether the audit, soft-delete and version columns
exist is still decided by `@ExerisDomain(audited = …, softDelete = …, versioned = …)`. Annotating a
field on an entity that sets none of those flags still emits nothing.

**Two shapes are now refused at `javac`**, both previously accepted and silently mis-compiled: the
same annotation on two fields (the metadata record holds one field name per role), and an
`@ExerisDomain` override naming a different field than the annotation does.

**`@PrimaryKey` is unchanged and still has no effect.** Nothing in the pipeline honours
`primaryKeyField` — the schema emits `id UUID PRIMARY KEY`, the repository identifies rows through
`WHERE id = ?`, and every by-id handler binds `{id}`. Under `-Aexeris.strict` it still draws a
never-read warning, now with that reason.

**`-Aexeris.strict` gets 19 new attribute warnings**, one per attribute the nine annotations carry
and no generator reads (`@TenantId.autoPopulate`, `@Version.useForETag`,
`@SoftDelete.retentionPeriod`, …). Setting any of them changes no emitted output; the warning says
so rather than letting the extraction hide it.

### Stream routes resolve on a real boot; `Application` binds an edge handler (T23, ADR-070)

`Application.run()` no longer binds a forwarding lambda. It binds
`RuntimeLifecycle.edgeHandler(handlerSlot)`, a named class that forwards every request to the handler
slot and implements kernel 0.12's `StreamRouteResolver`, delegating stream resolution to the slot as
well. `RuntimeLifecycle.run()` registers every generated stream route on the router it composes,
beside the respond-once routes.

**Regenerated diff:** `Application`, `RuntimeLifecycle` and `RuntimeComponents` change. Every EV1
live-view `<Entity>StreamHandler` (an entity with `realTimeApi` and a `@DomainEvent`) gains an
`EventEngine` constructor parameter. `RuntimeLifecycle` gains a static `edgeHandler(...)` and a
private nested class, `EdgeHandler`. Its constructor is still `(handlerSlot, components)`.

**If you only regenerate, streams now work.** `GET <base>/stream` opens an SSE stream instead of
answering `400`. A stream opened while the application is still composing is answered `503`, like
any other request.

**Hand-rolled launchers** (a copied `Application.run()`, a dev server, an integration harness) bind
the edge handler and share the slot:

    var handlerSlot = new AtomicReference<HttpHandler>();
    ScopedValue.where(HttpKernelProviders.HTTP_SERVER_HANDLER,
            RuntimeLifecycle.edgeHandler(handlerSlot)).call(() -> {
        KernelBootstrap.builder().selector(selector).build().boot(() ->
                new RuntimeLifecycle(handlerSlot, components).run());
        return null;
    });

A launcher that binds its own forwarding lambda still compiles and serves no stream: the kernel
resolves a stream only through a bound handler that implements `StreamRouteResolver`. A launcher that
binds what `run()` puts in the slot gets streams too.

### `decorate` must resolve streams in a streaming app; `configureRoutes` takes stream routes (K9, ADR-070)

Kernel 0.12 resolves a stream through `StreamRouteResolver` on the bound handler, which a wrapper
can implement by delegating. The generated application publishes exactly what `decorate` returns,
so if the router serves any stream route — your domain declares `realTimeApi` or any
`@Action(streaming = true)`, or your `configureRoutes` registers a `streamRoute` — and you override
`decorate`:

- **Returning the router** (the default) needs nothing.
- **A wrapper that implements `StreamRouteResolver`** resolves every stream route, and what it binds
  around the stream handler it returns is bound for that stream. Each generated stream route is
  probed through it at boot; one it answers `null` for fails the boot with `IllegalStateException`
  naming the wrapper's class and the route. This is how a tenant bound in
  `decorate` reaches a live view. The emitted `decorate` Javadoc shows the shape: delegate
  `resolveStream` to the router, and wrap the `HttpStreamHandler` of a hit. `resolveStream` itself
  runs before route authorization and outside every binding, so decide from the method and path
  alone. Bind only immutable values around a stream; the binding lives as long as the stream does.
- **Any other wrapper, a lambda included, now fails the boot** with `IllegalStateException`
  naming its class. Implement `StreamRouteResolver` on it as above. The check asks the built router
  `servesStreams()`, so it applies to an application whose only streams come from `configureRoutes`
  as much as to one with generated stream routes.

An application whose router serves no stream route accepts any wrapper, as before.

**A `streamRoute` registered in `configureRoutes` now resolves**, with its path parameters, while
`decorate` returns the router or a resolver. One registered at a method and path a generated stream
route already serves fails the boot from the kernel: `HttpRouter.Builder#streamRoute` throws
`IllegalArgumentException("a stream route is already registered for <METHOD> <path>")` as it is
registered, since generated stream routes are registered first. Serve it at another path, or
override the generated stream handler's factory instead. A stream at a concrete path under a
generated template, such as `POST /orders/42/actions/track`, is not refused: the kernel resolves an
exact path before a template, so it takes precedence for that one path and the generated route still
serves every other.

### Subscribers and saga flows are composed and started at boot (T48 slice C1, ADR-075 Amendment 2)

`RuntimeComponents` gains `create<Entity>EventSubscriber()` and `create<Flow>()`. The accessor is
the flow's class name, lower-camel. `RuntimeLifecycle.run()` builds every publisher, then calls
`initialize()` on every saga flow and `subscribe()` on every subscriber before it serves, and
`unsubscribe()` in reverse after shutdown. Install a saga or subscriber subclass by overriding its
factory, for example `createConstructionSagaFlow()` returning
`new ConstructionSaga(KernelProviders.flowEngine())`.

**A regenerated app now needs, at boot, the subsystems its domain uses:** `flow` for any `@Saga`,
and `events` for any `@DomainEvent`. Omitting one used to leave those artefacts silently unused. It
now fails the boot.

**Harnesses that compose outside a kernel boot** must now also bind `KernelProviders.EVENT_ENGINE`
and `FLOW_ENGINE`, or override every subscriber, flow and EV1 stream-handler factory. The
`RuntimeComponents` scope lists entry below has the full list.

### `Application.subsystems()` names only the subsystems the domain uses

The emitted `subsystems()` used to return `http,persistence,graph,flow,events,crypto` in every
application. It now returns `http`, `persistence` and `crypto`, plus:

| Name | Listed when |
|---|---|
| `graph` | some entity carries graph metadata (`@Graph`), so a `<Entity>GraphSync` is emitted |
| `flow` | some entity, or a standalone `@Saga`, declares a saga |
| `events` | some entity declares a `@DomainEvent` |

The order is fixed. An application with none of the three regenerates to
`return "http,persistence,crypto";`, and its kernel no longer starts a graph engine, a flow engine
with its snapshot store, or an event engine at boot. Nothing else changes: the generated code read
none of those engines, and the kernel still adds `memory` and every other dependency itself.

`exeris:verify-runtime` already required `GraphProvider`, `FlowProvider` and `EventProvider` only
under these conditions, so the driver it asks for is unchanged.

**If your own code reads an engine the domain does not** (for example `KernelProviders.graphEngine()`
in a hand-written component with no `@Graph` entity), add the name back in your `Application`
subclass:

```java
@Override
protected String subsystems() {
    return super.subsystems() + ",graph";
}
```

An override that returns a fixed string keeps working, and keeps booting exactly the names it
returns. Removing a name that generated code reads still fails the boot, in the factory that reads
it.

### Payload-bearing event publishers encode their payloads (T48 slice C1)

A publisher whose events carry `payloadFields` now takes the `EventPayloadCodecRegistry` at
construction. `RuntimeComponents` passes `KernelProviders.eventPayloadCodecRegistry().orElse(null)`
from inside the boot callback. Before, the publisher resolved the registry per publish on the
request thread, where the kernel binds none, and **every payload was published empty**. Subscribers
and SSE clients now receive the declared payload. The one-argument constructor remains, and
captures whatever registry is bound where it is called.

### `RuntimeComponents` lists the kernel scopes the generated code reads (T51)

`RuntimeComponents.COMPOSITION_SCOPES` lists what the generated factories read while composing;
`KernelBootstrap.boot(...)` binds them. `REQUEST_SCOPES` lists what the generated code reads while
serving a request: `HTTP_REQUEST_BODY_DECODER_REGISTRY`, which the kernel binds per request, and
`STORAGE_CONTEXT` for tenant-partitioned entities, which your deployment binds. Each list's Javadoc
names every reader.

This is additive, so there is nothing to do unless you compose outside a boot. If you do, bind
`COMPOSITION_SCOPES` (or override their readers) and supply `REQUEST_SCOPES` per request.

### `dataScope = UNIVERSE` is transcribed — it needs an owner and a `@SharedScope` field, and adds a V4 migration (T29 slice B)

A `UNIVERSE` declaration is no longer refused outright. It compiles when the entity names both
columns the tier needs:

    @ExerisDomain(module = "universe", path = "/presences", dataScope = ExerisDomain.DataScope.UNIVERSE)
    public class GalaxyPresence {
        @Field(label = "Owner")    @TenantId    private UUID ownerTenantId;  // writes stay pinned here
        @Field(label = "Universe") @SharedScope private UUID universeId;     // reads widen across this
    }

**A UNIVERSE row is owned** (kernel ADR-012 §4b.2). An entity with no owner field is still refused,
now with a message naming the missing field. That is the shape the 0.8.0 refusal called "a
shared-world row". Also refused:
- no `@SharedScope` field;
- a `@SharedScope` field that is not `UUID`/`String`;
- a `@SharedScope` field that is the owner field;
- a `@SharedScope` field that is `required`. The repository fills it, and `required` would make
  the handler answer 400 and the column `NOT NULL` first.

Rows that should belong to nobody (NPCs, neutral objects) need a designated system owner tenant.

**What is emitted:**
- the CREATE migration — byte-identical to what `dataScope = TENANT` emits (owner column, owner
  index, `FORCE ROW LEVEL SECURITY`, owner-pinned `<table>_tenant_policy`);
- a **new** migration `V4<nnnnnn>__shared_scope_<table>.sql` (same six digits as the CREATE): an
  index on the shared-scope column and one additive `FOR SELECT` policy,
  `<col> = NULLIF(current_setting('exeris.shared_scope', true), '')` (cast `::uuid` for a UUID
  column). It widens reads only — a partition-mate can read a row, never update or delete it;
- a repository that fills an absent shared-scope field from the bound `StorageContext` on
  save/update.

**Byte-stable** for every GLOBAL and TENANT entity. A `@SharedScope` marker on a non-UNIVERSE entity
now draws a warning and is ignored.

**Existing databases:**
- **TENANT → UNIVERSE:** the CREATE migration is unchanged and V4 applies forward. If the
  `@SharedScope` field is new, the CREATE migration gains a column — as with any added field, the
  generator emits no `ALTER`: add the column by hand (`ALTER TABLE <t> ADD COLUMN <col> UUID`) and
  `flyway repair`, or declare the field before the first migration.
- **GLOBAL → UNIVERSE:** the CREATE migration moves from tier `V1…` to `V2…` and the V1 file is
  pruned; Flyway reports V1 missing and the V2 `CREATE POLICY` fails on the absent owner column. Use
  a fresh database or a hand-written migration (same limitation as GLOBAL → TENANT).
- **UNIVERSE → TENANT:** V4 is pruned, its policy stays in the database — drop it by hand:
  `DROP POLICY IF EXISTS <table>_shared_scope_policy ON <table>;`.
- **Detached (L2) apps:** hand-write the V4 migration from the shape above.

**Runtime prerequisite (not emitted):** a request widens only if its `StorageContext` carries a
shared-scope key. That key comes from the kernel's `SecurityInterceptor` on a non-`permitAll` route
with `IdentityStorageMapping` shared-scope enforcement (claim `x-exeris-shared-scope`), or from a
deployment wrapper. Without one, reads are owner-only and new rows are owner-private, so it fails
closed.

### A write naming another tenant now answers `400`, and an update no longer writes the owner (T36)

On a tenant-partitioned entity (TENANT and UNIVERSE), while a tenant is bound:
- a `POST`, `PUT` or action whose entity names a **different** tenant is refused by the repository
  with `<Entity>TenantMismatchException` and answered **400**. It used to reach the database and,
  under RLS, come back as a **500**; on a bypassing role or a non-RLS engine it used to succeed;
- on a UNIVERSE entity, a row tagged with a different shared scope than the bound one is refused the
  same way (`<Entity>SharedScopeMismatchException`, 400).

With **no** tenant bound, nothing changes: the owner you set is written and row-level security
decides.

**The owner column is no longer in the `UPDATE … SET` list**, so an update cannot move a row to
another tenant. If you relied on `update(...)` to re-own a row, do it with a hand-written statement.
An entity with nothing else to update emits `UPDATE … SET id = id WHERE id = ?` (a field-less GLOBAL
entity emitted an invalid empty `SET` list before).

**Contract changes:** the emitted OpenAPI marks the owner (and a UNIVERSE entity's shared-scope
field) `readOnly: true` and removes them from `…CreateDto` / `…UpdateDto`. On the TypeScript side:
- An owner named by a `systemFields` block (a `@TenantId` field, or `tenantIdField`) is omitted
  from the `…Create` type and schema, as before.
- A tenant-partitioned entity with no `systemFields` block keeps `tenantId` in its `…Create` and
  `…Update` types and its create schema for one more release, marked `@deprecated`. **0.10.0
  omits it.** Stop setting it on create and update calls.
- A UNIVERSE entity's shared-scope field is omitted from the `…Create` type and schema. 0.8.0
  refuses a UNIVERSE declaration, so no app built on it has the field to set.

Sending the bound tenant anyway is harmless; sending another one is now a 400.

**Regenerated code:** one new type per tenant-partitioned entity, and two per UNIVERSE entity with a
`@SharedScope` field, in the `.repository` package. Generated repository tests replace
`saveKeepsATenantTheCallerSet` with four cases (accepted / refused / unbound / update never writes
the owner). Generated handler tests of tenant-partitioned entities now dispatch with a tenant bound
(they failed with 500 on every case before) and gain the 400 cases.

**Database role:** the remaining isolation still rests on RLS. Connect as `NOSUPERUSER NOBYPASSRLS`,
not as the table owner (or keep tables `FORCE`d, as the generated migrations do).

### Generated clients update with the verb the server serves (T58, PATCH/PUT parity)

- **TypeScript service:** `update(id, data)` now sends `PUT {base}/{id}`. It sent `PATCH`, which no
  generated server answered. `softDelete(id)` now sends `DELETE {base}/{id}`, which on a
  `@SoftDelete` entity is the archive. `restore(id)` on `<Entity>Service` and `<Entity>Store` is
  deprecated. It PATCHed a route nothing serves, so it always failed. Now it fails without a
  request: the service's Observable errors and the store sets its error and rejects, each with a
  message that says why. **0.10.0 stops emitting it.** There is no generated replacement, because
  nothing on the server un-sets the soft-delete flag, so remove the call.
- **Emitted service spec:** asserts `PUT` for update, and adds an archive case for soft-delete
  entities.
- **Java `*Client`:** `update(id, entity)` now sends `PUT {base}/{id}` through
  `KernelWebClient.put` (kernel 0.12), matching the generated router and the TS service. It sent
  `PATCH`, which no generated server answered. A serving application that added a
  `PATCH {base}/{id}` route to reach the generated server can remove it.
- A hand-written TS client that copied the generated `PATCH` should switch to `PUT`.

### An explicit-UUID foreign key without `@Field` no longer emits its finder twice

A `MANY_TO_ONE` relationship declared on a UUID field with no `@Field`
(`@Relationship(targetEntity = Customer.class) private UUID customerId;`) emitted
`findByCustomerId(UUID)` twice in the generated repository and service — once because the processor
records a field without `@Field` as filterable, once as the relationship's foreign-key finder — and
the generated tree did not compile (`method findByCustomerId(UUID) is already defined`). The finder is
emitted once, over the same `customer_id` column. Regenerate; no code change.

### `exeris-codegen-ts`: the edit route edits, and a routed form navigates

The emitted app routes `/<plural>/:id/edit` to `<Entity>FormComponent`, but the form had no input
for the `:id` parameter. On that route it opened empty in create mode, and submitting it POSTed a
new row. The regenerated `<entity>-form.component.ts` changes as follows:

- **New `id` input** (`input<string | undefined>()`), which `withComponentInputBinding()` fills from
  `:id`. When it is set, the form loads the entity through `rxResource` and `service.findById`,
  and shows a loading state and a retryable error while it does.
- **Edit mode also follows the route.** `editMode` is true when `id` is set or `mode` is `'edit'`.
  The entity it edits (`current`) is the `entity` input when a host supplies one, and otherwise
  the loaded entity. `update` sends `current.id`. Submit is disabled in edit mode until an entity
  is present, so the form never overwrites a row it has not read.
- **Save and cancel navigate when the form is the routed page.** A form counts as routed when its
  `ActivatedRoute.component` is the form itself. After a save it goes to `/<plural>/<id>`. Cancel
  goes back to that detail page when editing, and to `/<plural>` when creating. The form still
  emits `saved` and `cancelled` in every case. Embedded in a host's template, the form sees the
  host's route, so it does not navigate, and `[mode]` / `[entity]` bindings work as before.

`app.routes.ts` is unchanged, so an existing app picks this up by regenerating only the form
component. A domain entity named `ActivatedRoute` now takes the `ActivatedRouteModel` type name,
like any entity whose name the emitted app already imports.

### `exeris-codegen-ts`: a versioned entity's update carries its version

On an `@ExerisDomain(versioned = true)` entity, the generated repository reads the version in the
`PUT` body as the version the edit was loaded at, and answers `409` when the row has moved on. The
emitted front end never sent it, so the server read it as `0`: the first update of a row succeeded
and every later one was refused.

**For a versioned entity only**, regeneration changes three things. Unversioned entities emit
byte-for-byte what they did.

- **`<Entity>Update` requires the version field** (named by `systemFields.versionField`, else
  `version`), typed as the entity declares it:
  `export type OrderUpdate = Partial<OrderCreate> & { version: number | null };`.
  `OrderUpdateSchema` gains the same key through `.extend(…)`. `<Entity>Create` is unchanged, because
  the server owns the initial version. **A call site that builds an `<Entity>Update` by hand no longer
  compiles until it passes the version of the row it loaded.**
- **The edit form sends the version it loaded** with the update. The field is never a form control;
  before this, a version field renamed through `systemFields.versionField` rendered as an editable
  input.
- **A `409` on update shows a conflict message with a Reload button**, which fetches the row as it
  now stands and resets the form to it, including its current version.

### `exeris-codegen-ts`: the detail view's system panel follows `audited`, `versioned` and `systemFields`

The generated repository stamps `createdAt` / `updatedAt` on every row of an
`@ExerisDomain(audited = true)` entity (named by `systemFields.createdAtField` / `updatedAtField`,
else the defaults), whether or not the entity declares them as fields. The emitted detail view keyed
its "System Information" panel on declared field names instead, so an audited entity that inherits
its stamps showed neither.

- **The panel shows the stamps on every audited entity**, under the `systemFields` names. A stamp
  the entity does not declare is read through a typed cast (`systemInfo`), because the
  `<Entity>` interface carries only declared fields. **It shows the version on a versioned
  entity**, named by `systemFields.versionField`, else `version`. The id row is unchanged. An entity
  that is neither audited nor versioned still shows a declared `createdAt` / `updatedAt` as before,
  and a panel with the id alone when it declares neither.
- **The form, the detail field table and the default list columns share one system-field set**:
  the `systemFields` block, plus the audit stamps on `audited`, the version on `versioned`, the
  soft-delete flag on `softDelete`, and `tenantId`. An entity **without** a `systemFields` block
  keeps the conventional names (`version`, `createdAt`, `updatedAt`, `createdBy`, `updatedBy`,
  `deleted`, `deletedAt`, `tenantId`): its form, field table and list columns regenerate
  unchanged, except that the default list columns now leave out a field named `deleted`, as the form
  and the field table already did.
- **An entity with a `systemFields` block now hides what the block names, and only that.** The
  soft-delete fields it names (`softDeleteField`, `softDeleteTimestampField`, `softDeletedByField`)
  leave the form, the detail field table and the default list columns: they were rendered as
  editable controls although the create and update DTOs omit them. Conversely, a field the block
  does **not** name is an ordinary field and appears in the form, the detail view and the default
  list columns. A block the processor writes names every key but the soft-delete trio, so in
  practice this reaches a field named `deletedAt`, or `deleted` on an entity without `softDelete`.
  The form still leaves out `createdAt`, `updatedAt`, `version` and `deleted` under any name
  mapping, as the create DTO does.

### `exeris-codegen-ts`: a UUID foreign key links to its target

A `MANY_TO_ONE` relationship whose field is a `java.util.UUID` (`@Relationship UUID customerId`)
now renders as a `routerLink` to the target's detail page, `/<plural>/<id>`, in the list cell and
the detail row. The link text is the id; the target is not fetched. The plural is the route
table's own (`DslMapper.routePlural`), and a qualified `targetEntity` resolves by its simple name.

- **Only when the target is generated in the same app.** A target that is not among the loaded
  domains has no route, and its field renders as plain text.
- **Only when detail views are generated.** With `generateDetails: false` there is no detail route
  to link to, and every foreign key renders as plain text.
- **An empty foreign key renders as before**, as does every entity-typed relationship field and
  every `ONE_TO_ONE`, `ONE_TO_MANY` and `MANY_TO_MANY` relationship.
- **The detail component changes only for an entity with such a link.** Its `FieldDisplay`
  interface gains `link?: string`, the linked row's `DISPLAY_FIELDS` entry carries
  `link: '/<plural>'`, and the row template wraps its value switch in
  `@if (field.link && …) { <a [routerLink]> } @else { … }`. Both components already import
  `RouterModule`, so no import changes.
- **`generateList` and `generateDetail` take an optional third argument**, the loaded domains
  (default: the entity alone, which links nothing). A caller of these helpers that wants links
  passes the full domain list; the orchestrator and the generator registry already do.

### `exeris-codegen-ts`: the detail view has sections, related-record links, action buttons and typed dates

`Compatibility impact: breaking (ADR-092)` for every emitted `<entity>-detail.component.ts`; TS only
— no Java artefact, no OpenAPI path and no `DomainMetadata` key changes. Field-level `@UI`,
`@UIGroup` and `@Tab` stay unread, so sections and tabs declared there do not appear; they arrive
with the `@View` field facet.

- **Sections.** The field table is a section headed **Details** (`aria-labelledby="details-title"`),
  and the system panel's heading is an `<h2 id="system-title">` in place of an unlabelled `<h3>`.
- **Related records.** For each `ONE_TO_MANY` relationship, in declaration order, whose target is
  generated in the same app with a list page (`generateLists` on, `@UI(listView)` not `false`), a
  **Related records** section links to the target's list (`data-testid="related-<relationship>"`).
  When the target filters on a `MANY_TO_ONE` back to this entity, the section also lists this
  record's children through the list route (*the list, store, picker and related-records panels use
  the list route's query* below). `MANY_TO_MANY` gets no link: the generated backend keeps no join
  table for it.
- **Action buttons.** Each `@Action` that is not `streaming` and declares no `@ActionParam` gets a
  button in the header (`data-testid="action-<kebab-name>"`) calling the service method of the same
  name. A success reloads the record; a failure shows in its own alert (`data-testid="action-error"`).
  An action with parameters is still reached only through the service.
- **Display types.** The detail view resolves them by one rule set, documented in
  `field-render.ts`:
  - **enum** — an explicit `enumType`, else a type naming an enum the app's enum module declares
    (qualified type by qualified name, simple type by simple name). A type merely named like an enum
    (`…Status`, `…Type`, `…Role`, `…State`) and declared by no enum now renders as text; before, it
    imported a symbol `types/enums.ts` did not export and the component did not compile. The
    processor never writes `enumType`, so an enum whose name carries none of those suffixes
    (`com.shop.Priority`) used to render its raw constant; it now renders its display name.
  - **boolean** — `boolean`, `Boolean` and `java.lang.Boolean` alike (`Yes` / `No`); the qualified
    wrapper used to render `true` / `false`.
  - **date** — `LocalDate`, or `format: 'date'`: rendered with `DatePipe` `'mediumDate'`, which reads
    `yyyy-MM-dd` as that calendar day. `new Date(...).toLocaleDateString()` read it as midnight UTC,
    so west of Greenwich it showed the day before.
  - **date-time** — `Instant`, `LocalDateTime`, `OffsetDateTime`, `ZonedDateTime`, or
    `format: 'datetime'`: `DatePipe` `'medium'`. `OffsetDateTime` and `ZonedDateTime` used to be text.
  - **number** — every type whose DTO type is `number` (`int`, `long`, `double`, `float` and their
    wrappers). `BigDecimal` stays text.
- **`generateDetail` takes an optional fourth argument**, the app's enums (default none). A caller
  of the helper that wants enum display names passes them; the orchestrator does.

**What to do.** Regenerate. Code or end-to-end tests that read the system panel's `<h3>`, a date
rendered by `toLocaleDateString()` / `toLocaleString()`, or an enum-suffixed non-enum type's import
must follow the new output. A link that should open only one record's children needs a filtering
list endpoint on the server first.

### `exeris-codegen-ts`: failed requests show a message per status, and delete no longer uses `alert()`

The generated handler answers a failed request with a status and no body: `400` for malformed or
rejected input, `404` for an absent row, `409` for a stale version, `500` for anything the server
could not complete. The emitted front end showed the raw `HttpErrorResponse` text instead, and a
failed delete opened a browser `alert()`.

An app with at least one visible entity now gets one more file, **`src/app/core/http-error.ts`**,
exporting `httpErrorMessage(err, { entity?, action? })` and the `HttpErrorAction` /
`HttpErrorContext` types. It maps status `0` (server unreachable), `400`, `404`, `409` and `5xx` to
a fixed English sentence, and any other failure to a generic one; it never shows the error's own
text. A zero-entity app emits exactly what it did. Every emitted error display goes through it:

- **Detail:** the load error, and a failed delete, which now shows a `role="alert"` banner
  (`deleteError` signal, `data-testid="delete-error"`) instead of `alert()`.
- **List:** the page-load error, and a failed delete, shown the same way.
- **Form:** the by-id load error, and the submit error, which is now rendered
  (`data-testid="submit-error"`); before this the `error` signal was set and never shown. A
  versioned entity's `409` still shows the conflict message first.
- **Store:** `error()` carries the mapped message. The private `extractErrorMessage` now takes the
  action.
- **Saga:** the public `extractErrorMessage(err)` returns the mapped message, so a string fed to
  `failToStart` reads the same way.

A domain entity named `HttpErrorResponse` or `HttpErrorAction` now takes the `…Model` type name.
Code that matched on the old raw messages (`'Failed to load data'`, `'An error occurred'`,
`'An unknown error occurred'`) has to match on the new sentences or, better, on the status.

### `exeris-codegen-ts`: SSE stream clients for every stream route the backend serves

The generated kernel application serves `GET {base}/stream` for an `@ExerisDomain(realTimeApi = true)`
entity and `POST {base}/{id}/actions/{kebab}` as a stream for each `@Action(streaming = true)`. The
emitted front end now has a client for each, whenever services are generated (`generateServices`,
the default) and the entity is `GLOBAL`. An app with neither emits exactly what it did.

- **No stream client for a tenant-partitioned entity** (`dataScope` `TENANT` or `UNIVERSE`, or the
  deprecated `tenantScoped: true`). The generated stream routes carry no tenant guard and the
  live-view producer subscribes to the event bus unfiltered, so such a stream would deliver every
  tenant's events to every subscriber. The clients are emitted once the server guards the route.
  A streaming action on such an entity therefore has no front-end entry point at all: it has no
  stream client, and no service method either (below).

- **`src/app/services/<entity>.stream.ts`** — `<Entity>StreamClient` for a `realTimeApi` entity,
  plus `services/streams.index.ts`. `stream()` returns `Observable<MessageEvent<string>>` over a
  native `EventSource` (`withCredentials: true`). Every frame the handler sends is named, so the
  client registers one listener per `@DomainEvent` name (`STREAM_EVENT_TYPES`; the entity name +
  `Event` for a blank name); `type` is the event name and `data` the payload JSON. The
  `keep-alive` heartbeat is not delivered, so an entity with no `@DomainEvent` gets a stream that
  emits nothing. A server-side close is followed by the browser's own reconnect; the Observable
  errors only when the `EventSource` gives up (`readyState` `CLOSED`).
- **`src/app/services/<entity>.action-streams.ts`** — one `<Entity><Action>StreamClient` per
  streaming action, plus `services/stream-types.ts` (the shared `StreamFrame { event, data }`) and
  `services/action-streams.index.ts`. `stream(id)` opens the route with `fetch` (`POST`,
  `credentials: 'include'`, no body) and emits each parsed frame, the heartbeat included; a field
  value loses exactly one leading space, so payload whitespace is kept.
- **The app barrel** (`src/app/index.ts`) gains an `// SSE stream clients` section re-exporting
  whichever of the two sub-barrels exist.
- **A streaming action loses its service method.** The kernel serves that path as a stream only,
  so `<Entity>Service.<action>(id, …)` is no longer emitted for it; call the action stream client
  instead. Non-streaming actions are unchanged.

### `exeris-codegen-ts`: `FieldMetadata` and `UIMetadata` declare what the processor writes

Two exported TypeScript types are realigned onto the SDK records they mirror.

- `FieldMetadata` loses `inList`, `inDetail`, `order`, `ui` and `dependencies`. None is a component
  of the SDK `FieldMetadata` record, so no metadata document has carried one; the schema supplied
  `inList: true` / `inDetail: true` defaults that no generator read. The form no longer sorts on
  `order`, which was always absent, so fields stay in declaration order as before; a computed field's
  dependencies are `computedFrom` alone.
- `UIMetadata` loses `listColumns`, `searchFields`, `filterFields` and `formLayout`, which no record
  declares, and gains the seven `@UI` view switches the processor writes: `listView`, `detailView`,
  `createForm`, `editForm`, `searchable`, `filterable`, `exportable` (all optional). The list page's
  columns are the first five visible non-system fields, which is what every real build already got.

**The schema change alone changes no generated output.** What the view switches do is the entry
[*the entity-level `@UI` view switches take effect*](#exeris-codegen-ts-the-entity-level-ui-view-switches-take-effect).
This matters only if your own code builds metadata by hand with the removed keys, or imports these
types from the package: Zod now strips the removed keys.

### `exeris-codegen-ts`: emitted headers no longer carry a version (one-time rewrite)

Emitted file headers carried hard-coded package versions (`v0.2.0`, `v0.3.0`, `v0.4.0`), none of
them the package's version. Under ADR-092 an emitted header carries no value that changes per
release, so a release that changes no emitter regenerates byte-identical output. Compatibility
impact: `none (ADR-092)`. Regenerating once produces this diff, and nothing else from this change:

- **The header line of every emitted `.ts` file that had one** changes from
  ` * Generated by @exeris/codegen-ts vX.Y.Z` to ` * Generated by @exeris/codegen-ts`.
- **`app.component.ts`** loses the `v0.1.0` badge beside the application title in its header bar.
- **The pitch-deck landing template** (`pitch-deck.component.html`, emitted only for an entity named
  `ExerisPitchDeck`) footer reads `Built with Exeris` instead of `Built with Exeris Generator v1.3`.

No type, route, selector or `data-testid` changes, so no hand-written code is affected. If you
committed the emitted app, commit the regenerated headers as a change of their own to keep the
diff of a later release readable. The `exeris-gen --version` flag now prints the package's own
version from its `package.json`.

### `exeris-codegen-ts`: nested metadata types declare what the processor writes

Five exported TypeScript types are realigned onto the SDK records they mirror, so the keys a real
build writes are no longer stripped on parse.

- `SagaStepMetadata`: `action`, `compensatingAction` and `retries` become `command`, `compensation`
  and `maxRetries`, and `service` is added. **The emitted saga state machine now carries each step's
  compensation**: a step declared with `@SagaStep(compensation = "releaseStock")` is emitted with
  `compensatingAction: 'releaseStock'` where it used to get `undefined`, because the key the
  generator read never arrived. The emitted `SagaStep` interface keeps its `compensatingAction`
  member.
- `ActionMetadata` loses `path`, `returnType` and `requiresAuth`, none of them a component of the
  SDK record, and gains `methodName`, `resultType`, `producesEvents` and `routeAccess` (all optional).
- `DomainEventMetadata` loses `displayName`, `payloadType` and `fields`, and gains `topic` and
  `aggregateType` (optional).
- `EventSourcedMetadata.snapshotInterval` becomes `snapshotEvery`.
- `InternalApiMetadata` loses `hidden`. No annotation sets it, and the processor writes it `false`
  for every entity, so every `internalApi.hidden` check the generators made skipped nothing in a real
  build. The checks are removed. **No generated output changes for metadata the processor wrote**;
  metadata built by hand with `internalApi: { hidden: true }` now emits that entity like any other.

Nothing else in the regenerated app changes. This matters to your own code only if it builds
metadata by hand with the renamed or removed keys, or imports these types from the package: Zod now
strips the removed keys.

### `@View`: wrong attributes on STATIC/NONE bindings are diagnosed

`@Bind(source = STATIC)` or `NONE` carrying `ref`, `path`, `expression` or `language` now produces a
compiler warning at the `@Bind` and a wrong-attribute comment in the emitted template. It used to
produce a `TODO(@View G1)` or `TODO(@View G2)` marker. Authored text belongs in `@Block(props)`; to
bind data use `source = ENTITY`, `PROJECTION` or `ACTION`. `TODO(@View G2)` is no longer emitted at
all.

### `exeris-codegen-ts`: an app without a backend no longer gets backend wiring

An app whose metadata declares no visible entity — only `@View` pages with authored (`STATIC` /
`NONE`) content, or nothing at all — has no API to call, and its scaffold no longer pretends it has
one. The scaffold now wires a backend piece only when the app has an API: a visible entity, or an
emitted file that imports `@angular/common/http`. **An app with a visible entity emits exactly what
it did**, whichever client emitters are on.

A regenerated backend-less app no longer gets:

- `provideHttpClient()` and its import in `src/app/app.config.ts`; the router and
  `provideZonelessChangeDetection()` stay;
- `proxy.conf.json`, and `--proxy-config proxy.conf.json` in the `start` script (now `ng serve`);
- `apiUrl` and the deprecated `apiVersion` in `src/environments/environment*.ts`, which keep
  `production`;
- `zod`, `@angular/cdk` and `@angular/forms` in `package.json`, each of which returns as soon as an
  emitted file imports it (an `@ExerisEnum` emitted with its Zod schema keeps `zod`, and so does a
  peer contract);
- the `types/` and `schemas/` barrels and the empty enum module; with an enum, `types/enums.ts`,
  `types/index.ts` and an app barrel exporting only the enums are emitted, and no empty section;
- `src/app/index.ts`, when there is neither an entity nor an enum to re-export;
- a `redirectTo: ''` route pointing at itself, when there is no entity and no `PAGE` view.

`@angular/common`, `@angular/router`, `rxjs` (a peer dependency of `@angular/core`), `tslib` and
the ui-kit stay. The CLI does not replace an existing file without `--overwrite`, so an
existing app keeps its `package.json`, `app.config.ts` and environments until you regenerate with
it. Files the run no longer produces — `proxy.conf.json` and the empty barrels — are pruned when the
output tree carries the generation manifest from an earlier run. If your own code uses `HttpClient`
in a backend-less app, add `provideHttpClient()` to `app.config.ts` yourself.

### `exeris-codegen-ts`: the app depends on `@exeris/ui-kit` from the public npm registry

**Breaking:** an emitted dependency is renamed and two emitted files are no longer produced.

The UI kit moved from GitHub Packages (`@exeris-systems/ui-kit` 0.1.x) to the public npm registry as
`@exeris/ui-kit` 0.2.0, which supports Tailwind CSS v4 only and no longer exports the v3
`tailwind.preset.js`. The regenerated app changes as follows:

- **`package.json`:** the dependency is `"@exeris/ui-kit": "^0.2.0"` in place of
  `"@exeris-systems/ui-kit": "^0.1.0"`.
- **`src/styles.css`:** imports `@exeris/ui-kit/theme` in place of `@exeris-systems/ui-kit/theme`,
  still after `@import "tailwindcss"`. `angular.json` keeps listing only `src/styles.css`; the
  kit's CSS belongs in that global stylesheet, because a kit file listed in the `styles` array is
  compiled without Tailwind and fails.
- **`.npmrc` is no longer emitted.** It only pointed the `@exeris-systems` scope at GitHub Packages.
  Installing the app needs no GitHub token and no `read:packages` scope, locally or in CI.
- **`tailwind.config.js` is no longer emitted.** Tailwind v4 never reads it, and the preset it
  imported is gone from the kit: loading it fails with `ERR_PACKAGE_PATH_NOT_EXPORTED`. The v4
  setup is `.postcssrc.json` (`@tailwindcss/postcss`) plus the imports in `src/styles.css`, both
  unchanged.

On regeneration, an output tree that carries the generation manifest from an earlier run has its
`.npmrc` and `tailwind.config.js` **deleted**, as is every file a run no longer produces. The
pruner does not look at content, so a line you added to that `.npmrc` (another registry, a token
reference) goes with it; move it to your user `~/.npmrc` or re-create the project file after
regenerating. A tree without a manifest keeps both files: delete `tailwind.config.js`, and drop
the `@exeris-systems:registry` line from `.npmrc`. `package.json` and `styles.css` are replaced only
with `--overwrite`, as before; without it, rename the dependency and the import by hand. A CI
step that appended a GitHub Packages token for the install can be removed.

### `exeris-codegen-ts`: the app imports the kit's component classes, and rich text is typeset

**Additive (ADR-092):** the regenerated app looks different in three ways and, with rich text, gains
one devDependency. The list, detail and form components are unchanged; no TypeScript surface changes.

- **`src/styles.css`** imports `@exeris/ui-kit/styles`, the `.exeris-*` component classes, after
  `@import "tailwindcss"` and `@import "@exeris/ui-kit/theme"` — the order the kit's README gives.
  The theme entry has to come first: it points the `dark:` variant at the `.dark` class, and the
  component layer compiled without it follows the operating system's dark setting instead. The
  classes are plain CSS in the `components` layer, so Tailwind emits them without an `@source`.
  Every `.exeris-*` class the kit defines is now available to your own markup too.
- **A `CARD` block of a `@View`** renders `class="exeris-card p-4"`. It used to repeat a utility
  stack beside an `exeris-card` class that the stylesheet never defined. The kit's card carries its
  own surface, border, radius and shadow; the padding stays `p-4`. The other blocks'
  `exeris-<block>` names (`exeris-hero`, `exeris-grid`, …) are not kit classes and still style
  nothing; the utilities beside them carry the look.
- **Rich text is typeset.** A `RICH_TEXT` block of a `@View` has always carried
  `prose dark:prose-invert`, but the app did not install `@tailwindcss/typography`, so those
  classes styled nothing. An app whose templates use a `prose` class now lists
  `"@tailwindcss/typography": "^0.5.20"` in `devDependencies`, beside `tailwindcss`, and
  `styles.css` loads it with `@plugin "@tailwindcss/typography";` after the three imports. An app
  with no such block gets neither line, and its output is unchanged.

The app shell header's bare `shadow` is now `shadow-sm`, its v4 name; it draws the same shadow.
`package.json` and `styles.css` are replaced only with `--overwrite`; without it, add the
`@import "@exeris/ui-kit/styles";` line after the theme import by hand, and, in an app with rich
text, the typography dependency and its `@plugin` line after the imports.

### `exeris-codegen-ts`: list, detail and form components use the kit's component classes

**None (ADR-092):** only class attributes change. Styling classes are outside the emitted surface,
and the `@exeris/ui-kit` dependency moves from `^0.2.0` to `^0.2.1`, a patch. Every control,
column, panel and action still renders, every `data-testid` is unchanged, and no input, output,
route or TypeScript type changes. The components look different:

- **Form controls have borders.** A text, number or date input is `exeris-input`, an enum select
  `exeris-select`, a checkbox `exeris-checkbox`, each label `exeris-label`. The controls used to
  name only a border colour; Tailwind v4's preflight resets borders to zero and v4 has no forms
  plugin, so they rendered without one. The kit's field classes carry their own border, padding,
  focus ring and dark colours. A field the form reports invalid also carries `exeris-input-error`,
  and its message is `exeris-error-text` (red, where it used to be grey). A computed field's
  "Computed from" note is `exeris-help-text`.
- **The list** puts its table in an `exeris-card` and makes it an `exeris-table`: the table class
  sets the header and cell padding, type, colours, dividers and row hover, so `<thead>`, `<tbody>`
  and the cells carry no classes of their own beyond a numeric column's `text-right`. The search
  box is `exeris-input pl-10`, each filter `exeris-input` or `exeris-select` (full width on a
  narrow screen, `sm:w-auto` beside the search box), the page-size selector `exeris-select w-auto`.
  "New" is `exeris-btn exeris-btn-primary`; View, Edit and the row actions are
  `exeris-btn exeris-btn-ghost exeris-btn-sm`, Delete is `exeris-btn exeris-btn-danger exeris-btn-sm`,
  Previous and Next are `exeris-btn exeris-btn-secondary`. A boolean "Yes" is
  `exeris-badge exeris-badge-success`; "No" is an `exeris-badge` on the kit's neutral surface. Enum
  badges keep their per-constant palette.
- **The detail view's** Details, Related records and System Information sections are each an
  `exeris-card` with an `exeris-card-header` heading; the related list and the system grid are
  `exeris-card-body`. Edit is the primary button, the action buttons secondary, Delete danger.
- **Error and conflict panels** are `exeris-alert exeris-alert-danger` (load, delete, action and
  submit errors) and `exeris-alert exeris-alert-warning` (the edit conflict). "Try again" and
  "Reload" are `exeris-btn exeris-btn-secondary exeris-btn-sm`; the form's Cancel and submit buttons
  are the secondary and primary buttons.

The loading skeletons' bare `rounded`, a deprecated v3 alias in v4, is now `rounded-sm`, the same
radius; the detail sections' bare `shadow` gives way to the card's.

**Restyling.** Override a class in `src/styles.css`, after the imports — for example
`.exeris-input { border-radius: 0; }` or `.exeris-btn-primary { background-color: …; }`. The kit
declares its classes in `@layer components`, and unlayered CSS takes precedence over any layer, so
the override applies without `!important` and without editing a generated file. A utility written
beside a kit class in the markup also wins, which is how `pl-10` makes room for the search icon.
Re-pointing an `--exeris-*` property (`--exeris-primary`, `--exeris-border`, …) re-themes every
class that reads it.

The components are replaced on regeneration as before. `package.json` is replaced only with
`--overwrite`; without it, raise `@exeris/ui-kit` to `^0.2.1` by hand: 0.2.1 is the release whose
field classes draw their borders and rings on Tailwind v4.

### Compile-classpath requirements are named in the emitted Javadoc (T30)

The regenerated `Application.java` Javadoc separates compile requirements from runtime-only ones and
names each by coordinate. Compile: `eu.exeris:exeris-kernel-spi` and `-core`, plus
`eu.exeris:exeris-sdk-composition-runtime` in a composed build. Runtime only: a kernel driver
(`eu.exeris:exeris-kernel-community` by default) and your JDBC driver. It also says that
`eu.exeris.tooling:exeris-app-starter` declares all of them except the JDBC driver, and that
generated tests need JUnit 5 and AssertJ at test scope.

If an entity has a `List<X>` field, its repository imports Jackson 3. Declare
`tools.jackson.core:jackson-databind` at compile scope: the Community driver brings it only
transitively, and a runtime-scoped driver does not reach `javac`. Such a repository's Javadoc says
so, and the `Application` Javadoc names Jackson 3 only when a repository in the tree imports it.

A committed `Application.java` (L1) shows a Javadoc-only diff. No code change.

### Generation no longer depends on the JVM locale

Tables, columns and OpenAPI file names are lower-cased with `Locale.ROOT`. A build
that ran under a locale such as `tr-TR` and committed `ınvoices`-style names will regenerate them
with a plain `i`, new migration file names included. Rename the applied migrations or keep the old
output. A route for an entity without a declared `path` comes from the SDK's `effectivePath()`,
which SDK 0.12 also lower-cases with `Locale.ROOT`.

### `@ExerisDomain.apiVersion` no longer reaches the metadata (T38)

SDK 0.12.0 deprecates the attribute for removal at 1.0.0, with no replacement: no emitted route,
document or client ever carried a version segment. The processor no longer reads it, and SDK 0.12.0
fills no default for it, so the metadata JSON carries no `apiVersion`. No generator read it, so no
emitted file changes.

A source that still sets it compiles with javac's `[removal]` warning, and under `-Aexeris.strict`
with the inert-attribute warning as well. Delete it. A versioned route is spelled in `path`
(`path = "/v2/orders"`).

### `@RouteAccess(PUBLIC)` beside `permissions` is a compile error

SDK 0.12.0 adds `@RouteAccess(Level.PUBLIC | AUTHENTICATED)` on an entity or on an `@Action` method;
the method-level declaration overrides the entity's. A public route runs with no principal bound, so
a permission on it can never be satisfied. The processor now refuses the pair with an `[Exeris]`
error in three shapes:

- `@RouteAccess(PUBLIC)` on the entity and a non-empty `@ExerisDomain(permissions = …)`;
- `@RouteAccess(PUBLIC)` on an action method and a non-empty `@Action(permissions = …)`;
- a non-empty `@Action(permissions = …)` on a method with no `@RouteAccess` of its own, under an
  entity declared `@RouteAccess(PUBLIC)`. The method inherits PUBLIC.

To fix one, drop the permissions, or declare `@RouteAccess(AUTHENTICATED)` on that element. In the
third shape, declare it on the method. A source that never uses `@RouteAccess` is unaffected.

The annotation is not compiled into a route policy yet. Every generated route is registered as
if it were absent, the metadata JSON carries no `routeAccess`, and no emitted file changes. Under
`-Aexeris.strict` each occurrence, on an entity or a method, draws the inert-annotation warning.
The transcription onto the kernel's `HttpRoutePolicy` is T53, tracked in `ROADMAP.md`.

### A `@GraphEdge` beside a hand-written `@GraphEdges` is a compile error

A field may carry one graph edge. The processor already refused two `@GraphEdge` on one field, but
it counted the direct annotation and a hand-written `@GraphEdges` container separately, so

```java
@GraphEdge(type = "DIRECT")
@GraphEdges({@GraphEdge(type = "CONTAINED")})
private UUID mixed;
```

compiled, and generation then failed with `Duplicate edge names`. The two are now counted together,
and this declaration draws the same `[Exeris] EXT-PROC-1013: @GraphEdge is declared 2 times on field 'mixed'` error
at the field. To fix it, declare each edge on its own field.

### `-Aexeris.strict` now reports four `@Saga` / `@SagaStep` attributes

Only if you pass `-Aexeris.strict`. A default build is unchanged and stays silent, and nothing about
what the compiler produces changes either way.

The attribute audit is driven by a per-annotation call site, and `@Saga` and `@SagaStep` had none, so
a strict build said nothing about any of their attributes. They are now audited on both paths a saga
takes: a standalone `@Saga` class and an `@ExerisDomain` entity carrying `@Saga`. Four attributes are
registered as read by no generator:

- `@Saga.description` and `@SagaStep.description`: neither reaches emitted code.
- `@SagaStep.service` and `@SagaStep.command`: the emitted step method is a skeleton that logs and
  returns `CONTINUE` for you to override. It does not dispatch the named command to the named
  service. **Both are required by the SDK, so expect two warnings per saga step.** You cannot remove
  them from your source to quiet the warning. The warning tells you the step does nothing until you
  override it.

`@SagaStep.parallel` and `@SagaStep.timeout` are also read by no generator, but they are left
unreported on purpose: the kernel's flow model has no way to express concurrent steps or a per-step
deadline, so the linear chain the generator emits is the only correct output. The flow-level
`@Saga.timeout` and `version` are honoured and do not warn. `@Saga.maxRetries` reaches the compiled
plan and does not warn either, but the kernel does not retry a failed step.
`@SagaStep.compensation` does not warn, because it adds the step's compensation method.

### `-Aexeris.strict` now reports `@UI`, `@Tab`, `@UIGroup` and the `@Field` attributes nothing honours

Only if you pass `-Aexeris.strict`. A default build is unchanged and stays silent, and no emitted
file changes. A strict build that also passes `-Werror` now **fails** on each of the following until
the source changes.

- **`@UI` on a field** — warned as never read. The processor reads `@UI` on a type only, so a
  field-level `@UI` reaches no metadata and the field renders from `@Field` alone. A field's
  presentation facet arrives with `@View`'s field facet.
- **`@UI` on a type** — one warning per attribute set that nothing honours: `exportable` (it
  reaches `UIMetadata` and nothing exports), and every attribute the processor does not read off a
  type — `icon`, `label`, `pluralLabel`, `description`, the four titles, `color`, and any
  field-presentation attribute written on the type. The six view switches draw no warning: they
  decide what the TS emitter writes (see the next entry).
- **`@Tab`, `@UIGroup`** — warned as never read, with a reason that no longer claims `@UI` is
  extracted per field.
- **`@Field` attributes** — one warning per attribute set:
  - not extracted at all: `labelKey`, `descriptionKey`, `inList`, `inDetail`, `order`, `ui`,
    `validation`, `defaultValue`, `cssClass`, `group`, `sensitive`, `encrypted`, `maskPattern`,
    `writeOnly`, `compositeUnique`;
  - extracted but read by no generator: `indexed` (the schema indexes a `searchable`, `filterable`
    or `unique` field and no other).

  `@Field.inUpdate` draws no warning: the emitted form reads it (see "the form's controls follow
  the field's type" below).

**What to do.** Remove the attribute or annotation, or keep it knowing it has no effect in this
tooling version. Two cases have a working alternative:

- `@Field(validation = @Validation(…))`: move the rules to a standalone `@Validation` on the same
  field. That one is read and reaches the emitted constraints.
- `@Field(indexed = true)`: mark the field `searchable`, `filterable` or `unique` if one of those
  is true of it.

`sensitive`, `encrypted`, `maskPattern` and `writeOnly` deserve a look before they are dismissed. The
field is stored, returned and rendered exactly as an unmarked field, so data protection that relies
on them does not exist in generated code. A field-level `@UI` can stay in place knowing it has no
effect until the `@View` field facet lands; the same holds for the other presentation attributes
(`inList`, `inDetail`, `order`, `cssClass`, `group`, `@Tab`, `@UIGroup`), which nothing reads in
this tooling version.

### `exeris-codegen-ts`: the entity-level `@UI` view switches take effect

`Compatibility impact: breaking (ADR-092)` for an entity that sets a switch to `false`; no change for
any other. The switches are presentation only and TS only: the generated Java application serves
every CRUD route of the entity whatever they say, and its OpenAPI document is unchanged.

A type-level `@UI` used to change nothing the front emitted. A regenerated app now honours
`listView`, `detailView`, `createForm`, `editForm` and `filterable`. `searchable` changes nothing:
the list has no search box (see *the list, store, picker and related-records panels use the list
route's query* below). An unset attribute
on a present `@UI` reads as `true`, and an entity without `@UI` keeps every page, so **an app that
sets no switch to `false` regenerates byte-identical**. With a switch off:

- **`listView = false`** — no `<entity>-list.component.ts`, no list route, no sidebar link and no
  `<Entity>ListComponent` export. The root redirect goes to the first entity that has a list (or to
  the first `PAGE` view, as before). The detail page's delete and the routed form's exits return to
  the app root instead of the missing list.
- **`detailView = false`** — no `<entity>-detail.component.ts`, no `:id` route and no
  `<Entity>DetailComponent` export. Nothing links to the missing page: the list row loses its
  **View** link (`action-view-<id>`), a `MANY_TO_ONE` UUID foreign key to the entity renders as text
  in other entities' lists and detail views (no `link-<field>`), and the routed form returns to the
  list after a save and on cancel instead of opening the saved row.
- **`createForm = false`** — no `new` route; the list loses its **New** button (`action-create`) and
  the empty state's call to create one.
- **`editForm = false`** — no `:id/edit` route; the list row and the detail page lose **Edit**
  (`action-edit-<id>`).
- **both form switches off** — no `<entity>-form.component.ts` and no `<Entity>FormComponent`
  export. With either on, the form component is emitted and serves the remaining route.
- **`filterable = false`** — the list has no filter control (`filter-<field>`), whatever the fields'
  own `filterable` says. The service, the store and the generated `<Model>Filter` type keep the
  filter parameters.

`exportable` stays unread: nothing exports on either side.

**What to do.** Nothing, unless a switch is `false` somewhere. Then: code or end-to-end tests that
navigate to a removed route, import a removed component or select a removed `data-testid` must
change, or the switch must be set back to `true`. A link you write by hand to an entity whose
detail page is off has no route to open. `generateDetail()`, the package's exported convenience,
now returns `GeneratedFile | null`, `null` for an entity whose detail view is off.

### `exeris-codegen-ts`: lists render each column by its type, and offer row actions

`Compatibility impact: breaking (ADR-092)` for every regenerated `<entity>-list.component.ts`.
Paging, sorting and filtering go through the list route; *the list, store, picker and
related-records panels use the list route's query* below describes them. The regenerated list:

- **Renders each column by its type.** Every boolean type (`boolean`, `Boolean`,
  `java.lang.Boolean`) gets the Yes/No badge, not only `Boolean`. A field whose type is an enum the
  processor emitted gets a badge with the constant's display name, coloured from a fixed six-tone
  palette in declaration order. Integers, decimals and `BigDecimal` / `BigInteger` render through
  the `number` pipe; they, currency and percent columns are right-aligned. `LocalDateTime`,
  `OffsetDateTime`, `ZonedDateTime` and `java.util.Date` render with their time (`date:'medium'`),
  as `Instant` does; `LocalDate` stays `date:'mediumDate'`.
- **Sorts by a sortable column's header.** The header holds a button (`sort-<field>`) that toggles
  ascending and descending and sets `aria-sort`. With no column sorted the rows come in the route's
  id order; the old initial sort on `id`, descending, is gone.
- **Offers a row button for each `@Action`** that is not streaming and takes no parameters
  (`action-<kebab-name>-<id>`). It calls the service's action method and reloads; a failure shows in
  `action-error`. An action with parameters stays on the service, because the list has nowhere to
  collect its input.
- The old `data`, `filter` and `searchSubject` members and the `onFilterChange` method are gone,
  and with them the `FormsModule`, `CommonModule` and `rxjs` imports. Only the pipes the columns use
  are imported.

**What to do.** Regenerate. Code or tests that read a removed member (`data`, `filter`,
`searchSubject`, `onFilterChange`) or rely on the initial `id` sort must change.

### `exeris-codegen-ts`: emitted forms are Signal Forms (ADR-093)

`Compatibility impact: breaking (ADR-092)` for every entity with a form. TS only: the request the
form sends (the `…Create` / `…Update` DTO, the version on update) and the statuses it handles are
unchanged, and nothing on the Java side moves.

Each `<entity>-form.component.ts` is rebuilt on `@angular/forms/signals` instead of Reactive Forms.
It imports `form`, `FormField`, `submit` and the validators its fields declare, and nothing from
`@angular/forms`. The component holds its value in a private `formModel` signal typed by a
module-local `<Entity>FormModel` interface. `form` is now a `FieldTree` built on that signal, each
control is bound with `[formField]`, and the `<form>` submits through `submit()`. The selector,
inputs, outputs, routes, labels, messages, classes and every `data-testid` stay as they were.

**What behaves differently:**
- A number control now holds `number | null`, blank being `null`, where it used to hold a string that
  the submit handler converted. A declared default is seeded as a number when it reads as one, and
  as blank otherwise. A `BigDecimal` / `BigInteger` control still holds a string.
- A value the browser cannot parse in a number or date input marks the field invalid with
  "Invalid format.". Before, it reached the model as an empty value.
- A computed field shows the value of a `computed<Field>` signal fed by the controls it depends on,
  and stays out of the submitted DTO. Its `compute<Field>` stub is unchanged. Before, its input was
  bound to a control the form did not declare, so it failed at runtime. A camelCase computed field
  now gets valid member names (`computedFullName`).

**What to do.** Regenerate. Hand-written code that touches the emitted form's API has to change:
- `component.form.value`, `.getRawValue()`, `.controls`, `.get('x')`: read `component.form().value()`
  or `component.form.x().value()`.
- `patchValue`, `setValue`, `reset(value)`: write the field's value signal,
  `component.form.x().value.set(…)`, or call `component.form().reset(value)`.
- `form.invalid`, `markAllAsTouched()`: `component.form().invalid()`, `component.form().markAsTouched()`.
- A subclass of an emitted form, or a template that wraps it with `formControlName` or
  `[formGroup]`, must be rewritten against the `FieldTree`. Reactive Forms directives do not bind
  to it.
- Tests that set a control by `formControlName` or select errors by Reactive keys: the error kinds
  are now `minLength` and `maxLength` (not `minlength` / `maxlength`). The `data-testid`s are unchanged.

### `exeris-codegen-ts`: the form's controls follow the field's type, and `inUpdate = false` fixes a field in edit

`Compatibility impact: breaking (ADR-092)`, for an entity whose form has a field of a type listed
below or a field with `@Field(inUpdate = false)`. The form's shape is ADR-093's and is unchanged:
the selector, inputs, outputs, routes, labels, messages and every `data-testid` stay as they were,
and so do the `…Create` / `…Update` DTOs and the requests the form sends. TS only: the Java update
handler accepts every field whatever `inUpdate` says, as it did.

The form now picks each control by the rules the list and the detail view use. What a regenerated
form renders differently, for unchanged metadata:

| Field type | Before | After |
|---|---|---|
| a primitive number (`int`, `long`, `double`, `float`) or a simple-named wrapper (`Long`, `Integer`, …) | text input, value held as `number \| null` | `type="number"` input, `inputmode="decimal"` |
| `LocalDate` written without its package | text input | `type="date"` input |
| `LocalDateTime` written without its package | text input | `type="datetime-local"` input |
| a `String` with `format = "date"` / `"datetime"` | text input | `type="date"` / `type="datetime-local"` input |
| `java.time.Instant` | `type="datetime-local"` input | text input holding the ISO-8601 value |
| `OffsetDateTime`, `ZonedDateTime` | text input | text input (unchanged) |
| `BigDecimal` / `BigInteger` | text input | text input with `inputmode="decimal"` / `"numeric"`; still a string, never coerced |
| a type naming an enum the processor emitted, written without its package | text input | `<select>` over the enum's constants |
| a qualified type that is not an emitted enum (a record, a value object) | `<select>` importing a symbol `types/enums` does not export | text input |
| an `enumType` naming an enum the processor did not emit | `<select>` importing a symbol `types/enums` does not export | text input |

The two `<select>` rows that become text inputs describe forms that did not compile: the select
imported a name the enum module does not declare.

An `Instant`, `OffsetDateTime` or `ZonedDateTime` keeps a text input because its value names a zone
or an offset (`2026-10-04T08:15:00Z`), and a `datetime-local` input holds a value with neither: the
browser blanks such a value when the edit form loads it, and a value typed into it reaches the server
with no zone. The text input holds the value exactly as the DTO carries it, so an untouched field is
sent back unchanged.

**`@Field(inUpdate = false)`.** In create mode the field is a control as before, governed by
`inCreate`. In edit mode its control is disabled through a Signal Forms `disabled` rule bound to the
form's `editMode()`; a disabled field is not validated, so a required field the edit cannot change
never blocks the save. The form imports `disabled` from `@angular/forms/signals` when it has such a field.

**The edit payload is the loaded record with the form's values over it** (`{ ...current, ...data }`).
The generated server's update writes every domain column of the row, and the form offers no control
for a read-only, hidden or create-only field, so an edit sent the model alone and cleared those
columns. They keep their stored value; an `inUpdate = false` field is sent as loaded. The record is
sent without the fields the server owns (the key, the owner, the audit and soft-delete fields), which
the update never writes. Code that reads the update request on the server sees every domain field of
the record, not only the form's controls.

**What to do.** Regenerate. Then:
- End-to-end tests that type into an `Instant` field through a date-time picker: type the ISO-8601
  value into the text input instead.
- End-to-end tests or hand-written code that change an `inUpdate = false` field in the edit form: the
  control is disabled there, and `component.form.<field>().disabled()` is `true` while editing.
  Change the field through the create form, or drop `inUpdate = false` if it should stay editable.
- A field whose `<select>` disappears: the processor emits an enum for every `@ExerisDomain` field
  whose Java type is an `enum`, so a field typed as one keeps its select. Hand-written metadata
  passes the enum beside the entities (`enum_*.json`); any other type is a text input.

### `exeris-codegen-ts`: a many-to-one foreign key is picked from its target's records

`Compatibility impact: breaking (ADR-092)`, for an entity with a `MANY_TO_ONE` relationship whose
local field is a UUID and whose target is in the same generation with its service generated. The
control changes type for unchanged metadata: the form rendered a text input for the id, and now
renders a `<select>` of the target's records. Its `id`, `data-testid` (`field-<name>`), `[formField]`
binding, kit classes, validators and the value it holds (the target's id, a string) are unchanged, and
so are the DTOs and the requests the form sends. TS only: the Java side does not read `displayField`.

- The options come from the target's service `findAll()`, loaded once when the form is created; an
  option's value is the record's `id` and its label the value of `@Relationship.displayField` on the
  target, or the id when the target declares no such field or the value is empty.
- An optional key has an empty `—` option; a required key has a disabled `Select...` placeholder and
  keeps its `required` validator.
- A value the loaded records do not contain — while they load, or a record the list does not return —
  stays an option showing the id, so editing a record never blanks its foreign key.
- The form injects the target's service (`<Target>Service`). A form embedded in a host, or rendered
  in a test, needs that service resolvable as it needs its own; the generated services are
  `providedIn: 'root'`.
- Without the target's service (`--no-services`), or for a target outside the generation or one
  declaring no `id`, the field stays a text input.

**What to do.** Regenerate. End-to-end tests that type an id into the field select an option
instead (`selectOption` by value or label); a test backend answers the target's list route.

### `exeris-codegen-ts`: the list, store, picker and related-records panels use the list route's query

`Compatibility impact: breaking (ADR-096), shape per ADR-092` for every regenerated list, store, service, query builder
and types module, and for the detail view and form of an entity with a `ONE_TO_MANY` or a picked
foreign key. It is the front's half of
[ADR-096](adr/ADR-096-generated-list-route-query-and-page-envelope.md): the generated list route
(*The list route pages, sorts and filters on the server* below) pages, sorts and filters on the
server, answers `{content, totalElements, totalPages, size, number, first, last}`, has no search,
and refuses with `400` a parameter it does not read.

- **No search.** The list's search box (`search-input`) is gone, and so are `searchQuery` and
  `onSearch`. `search` is gone from the service's and the types module's `<Model>Filter`, the store
  (`setSearch`, `filteredEntities`, `filteredCount`) and the query builder (`search()`).
  `@Field(searchable = true)` still indexes the column; `@UI(searchable)` changes nothing.
- **Equality filters, on the route's properties only.** A filter is offered for a field the route
  filters on: one marked filterable whose type is a UUID, `String`, `long`, `int`, `short`, `byte`,
  `boolean`, `float`, `double`, `BigDecimal`, `LocalDate` or an enum, never a system field (primary key, owning tenant,
  shared-scope field, audit, version and soft-delete fields) or a field named `page`, `size` or
  `sort`, plus `<base>Id` for every `MANY_TO_ONE`. A boolean is a Yes/No select, an emitted enum a
  select of its constants, a `LocalDate` a `date` input, and every other filter a text input applied
  on Enter or when it loses focus (numbers with a numeric keyboard). The from/to day range and the
  min/max number range are gone: `filter-<field>-from`, `filter-<field>-to`, `filter-<field>-min` and
  `filter-<field>-max` no longer exist, and a `LocalDate` or number filter is `filter-<field>`. An
  `Instant` or `LocalDateTime` field has no filter. The service's `<Model>Filter` holds exactly
  these keys, typed as the values they send.
- **Server-side paging and sorting.** The list reads one page at a time through an `rxResource`
  keyed on `currentPage`, `pageSize`, `sortField`, `sortDirection` and the filter signals; the
  members `rows`, `filtered` and `sorted` and the in-browser comparator are gone, `items`,
  `totalElements`, `totalPages` and `page` come from the envelope, and `ngOnInit` is gone. A sort
  header (`sort-<field>`) appears only for a column the route sorts on — a field of a scalar,
  `Instant`, `LocalDateTime`, `OffsetDateTime`, `ZonedDateTime` or `LocalDate` type or an enum, never
  a `List`, a parameterised, array or unstorable type, or a system field — and sorting or filtering
  returns to the first page. `<Model>SortField` names exactly those keys: TypeScript that named a key
  of another type (which the route refused with `400`) no longer compiles. The page size offers 10, 20, 25, 50 or
  100 rows (20 by default). The service's `findAll` takes `PageRequest & { sort?: <Model>SortField }`
  and sends `sort` only when one is set; `<Model>SortField` names the sort keys. The store sorts by
  nothing until `setSort` (it sorted by `id` descending, which the route refuses), reads the envelope
  and holds `setPageSize` within 1..100.
- **The picker asks for 100 rows.** A foreign-key `<select>` lists the first page of 100 of the
  target's records — the most the route serves. A target with more rows offers its first 100; the
  value the control holds stays an option.
- **Related-records panels list the children.** In the detail view, a `ONE_TO_MANY` whose target has
  a `MANY_TO_ONE` back to the entity (the one `mappedBy` names, else the only one) lists the first ten
  children through `findAll({ size: 10 }, { <base>Id: <id> })`, labelled by
  `@Relationship.displayField` when the target declares it and linking to their detail pages
  (`related-<relationship>-rows`, `related-<relationship>-<id>`). The "View all" link keeps
  `related-<relationship>`. The detail view injects the target's service. A `ONE_TO_MANY` without
  such a back-reference keeps the link alone.

**What to do.** Regenerate the front from the same release as the server: a list regenerated
earlier sends `search` and gets `400`. End-to-end tests that select `search-input` or a
`-from` / `-to` / `-min` / `-max` filter must use `filter-<field>` with one value, and a test backend
must answer the list route with the page envelope and honour `page`, `size`, `sort` and the filters.
Code that called the store's `setSearch` or read `filteredEntities` / `filteredCount` reads
`entities` and sets a filter instead.

### SDK 0.12.0 needs no source change for S6

`SystemFieldsMetadata`, `DomainMetadata` and `ActionMetadata` keep their 0.11.0 constructors. Code
that builds `SystemFieldsMetadata` positionally may switch to `SystemFieldsMetadata.builder()`.

### Default table names and Angular routes follow the English plural (T6)

A table used to be the snake-cased entity name plus "s". It now comes from the SDK's
`DomainMetadata.effectiveTableName()`, the snake-cased `pluralName()`:

| Entity name ends in | Rule | Example (old → new) |
|---|---|---|
| `s`, `x`, `z`, `ch`, `sh` | `+es` | `boxs` → `boxes`, `statuss` → `statuses`, `addresss` → `addresses`, `branchs` → `branches` |
| consonant + `y` | `y` → `ies` | `colonys` → `colonies`, `technologys` → `technologies`, `reassemblys` → `reassemblies` |
| anything else, vowel + `y` included | `+s` | `orders`, `construction_orders`, `keys` — unchanged |

Every entity whose plural is a plain "s" keeps its table and its migration file byte-for-byte. For
an entity that moves, the repository's SQL, the `CREATE TABLE`, the migration file name
(`V…__create_colonies.sql`; the version number does not change), the foreign keys that point at
it, a UNIVERSE entity's shared-scope migration and a graph-sync node descriptor all name the new
table. On an existing database that table does not exist yet.

In 0.9.0 the processor warned once for each such entity, with the value that keeps the old name
(0.10.0 retires the warning; see "`EXT-PROC-1104` is retired" in the [0.10.0 train](#0100-train--regeneration-deltas)):

    warning: [Exeris] EXT-PROC-1104: Colony: default table changes from 'colonys' to 'colonies'; set @ExerisDomain(tableName = "colonys") to keep the existing table and migration

To keep the existing table and the migration that created it, set the attribute:

    @ExerisDomain(module = "empire", path = "/colonies", tableName = "colonys")

The processor reads `@ExerisDomain.tableName` (SDK 0.12.0) into `DomainMetadata.tableName`; in
0.9.0 an entity that set it drew no warning. The value is trimmed and lower-cased. It is also how
an irregular or pre-existing table is named (`tableName = "people"`). A blank value derives the
name.

The warning is not behind a flag, and it also fires in a project that never had the old table, for
example for a new `Box` or `Status` entity. A build compiled with `-Werror` fails on it. Set
`tableName` to either name to silence it (`"boxes"` takes the new one). 0.10.0 removes the warning.

Taking the new name on an existing database is a schema change of its own. The regenerated
`CREATE` migration keeps its version but changes its description and its content, and Flyway's
validation rejects both for an applied migration. It takes renaming the table
(`ALTER TABLE colonys RENAME TO colonies`) and repairing the schema history (`flyway repair`), so
keep the old name through `tableName` unless the database is disposable.

`exeris-codegen-ts` takes the same plural (`DslMapper.pluralName`). The Angular route segments,
sidebar links, default redirect, nav labels and list-page titles move: `colonys` → `colonies`,
`address` → `addresses`, `news` → `newses`. A name that is already plural gets a second ending,
because the rule is the SDK's and knows no irregular nouns. Bookmarks to the old client-side
routes stop resolving. Server routes do not move, because `@ExerisDomain.path` is required; only
a service or stream client built from metadata with no `path` falls back to the derived segment,
and that fallback now matches the SDK's `effectivePath()`.

### Kernel 0.12: a generated client verifies the TLS server it calls (`crypto.tls.client.trustFile`)

No emitted file changes. On kernel 0.12 the Community TLS client verifies the server's certificate
chain against the PEM file named by `crypto.tls.client.trustFile`, else against OpenSSL's default
trust, and checks the certificate's subject alternative names against the host it dialled (kernel
ADR-074 Amendment A1). A generated `*Client` whose peer presents a self-signed or private-CA
certificate now fails the handshake with `EX-NET-2001` before any request byte is sent.

**What to do:** set `crypto.tls.client.trustFile` to a PEM file holding that CA. A file that is not
readable is refused with `EX-NET-2002`. No setting keeps TLS and skips verification. Generated code
sets neither key, so this is deployment configuration only.

### Kernel 0.12: a public request that reaches persistence without a tenant is recorded (`UnscopedRequestSession`)

No emitted file changes, and nothing starts failing. Kernel 0.12 emits the JFR event
`eu.exeris.kernel.security.UnscopedRequestSession` (fields `method`, `path`, `readOnly`) once for
every `permitAll()` request whose persistence session was opened for a storage context that declares
no tenant. The event type is enabled by default.

The emitted application binds no `HttpRoutePolicy` (ADR-079), so the kernel treats every generated
route as `permitAll()`. A tenant-scoped handler refuses a request with no `STORAGE_CONTEXT` before it
reaches the repository, so it records nothing. A `GLOBAL` entity's handler does not refuse, so
**every request to a `GLOBAL` entity's route that reaches its repository records one event.** Stream
routes and `LONG_RUNNING` routes are not covered.

**To stop a route being reported**, do one of:
- bind an `HttpRoutePolicy` (`HttpKernelProviders.HTTP_ROUTE_POLICY`) that requires
  `authenticated()` for it;
- bind a `KernelProviders.STORAGE_CONTEXT` that carries a tenant around its handler;
- disable the event type in your JFR settings, which hides it for every route.

### Kernel 0.12: no stream route is served over HTTP/2

No emitted file changes. The kernel resolves a stream route only on its HTTP/1.1 path; an `h2`
request to a stream route is served respond-once instead. The Community default for
`http.maxVersion` is `HTTP_2`, so a browser `EventSource` against TLS that the kernel terminates
negotiates `h2` and does not stream. This reaches every generated stream route: a `realTimeApi`
`GET <base>/stream` and every `@Action(streaming = true)` route.

**What to do:** terminate TLS upstream of the kernel, or, without TLS, set
`http.maxVersion=HTTP_1_1`. Under kernel-terminated TLS the ALPN selection does not honour
`http.maxVersion` (exeris-systems/exeris-kernel#533), so that key is not a workaround there. The
Enterprise HTTP engine serves no stream route at all.

### Kernel 0.12: `StreamMatch` moved from `HttpRouter` into the SPI

Kernel 0.11's nested `eu.exeris.kernel.core.http.routing.HttpRouter.StreamMatch` is now the
top-level record `eu.exeris.kernel.spi.http.StreamMatch` (`preview`, `@since 0.12`), and
`HttpRouter#resolveStream(HttpMethod, String)` returns it. Generated code names neither, so no
emitted file changes.

**What to do:** hand-written code that names `HttpRouter.StreamMatch` changes its import to
`eu.exeris.kernel.spi.http.StreamMatch`. Code that calls `HttpRouter#resolveStream` without naming
the type compiles unchanged, but must be recompiled against kernel 0.12: the method's return type
changed, so a class compiled against 0.11 fails to link.

### An application can build on a published parent and starter (ADR-091)

0.9.0 publishes three POMs for an application's build: `eu.exeris.tooling:exeris-app-bom`,
`exeris-app-parent` and `exeris-app-starter` (type `pom`). The parent runs the processor, binds
`exeris:generate`, `exeris:verify-capabilities` and `exeris:verify-runtime`, and puts the generated
migrations and OpenAPI on the classpath. The starter carries the dependencies the generated code
imports, plus the community driver at runtime. The BOM names the kernel and SDK versions this release
was tested against.

**Opt-in; nothing changes if you keep your own build.** Generated code is unchanged, and no generator
writes a build file. To adopt it, replace your hand-written dependencies and plugin configuration with
the parent and the starter, or import the BOM and copy the build block (README, "Quick start"). Keep
your JDBC driver and logging backend: the starter declares neither. The parent carries Exeris's own
`url`, `licenses`, `developers`, `scm` and `description`, so declare yours, or blank them as the README
shows, or your effective POM inherits them.

**A hand-written build should check one thing it may be missing.** The plugin registers
`src/main/generated/java` as a source root only, so the generated `db/migration/*.sql` and
`openapi/*.yaml` are not on your classpath unless you declare a `<resource>` for them. The parent
does; the README shows the entry.

### `exeris-codegen-ts`: a run with only peers emits contracts, not an Angular app

A `generate` run whose input has peers (`--peer`) and no local entity, enum or view emits the peer
contracts alone: each peer tree is written at the output root, `<output>/peers/<name>/…`, and no
app scaffold (`package.json`, `angular.json`, `index.html`, `main.ts`, styles, environments) is
emitted. The consumer of such a run need not be an Angular app — a static site can import the
contract types directly.

A run with at least one local entity, enum or view is unchanged: peer trees stay under
`src/app/peers/<name>/` beside the app.

**To migrate a contracts-only consumer:** point `--output` at the directory that should hold
`peers/`, and import from `<output>/peers/<name>`. Regeneration removes the scaffold files an
earlier run wrote there, if the output tree carries the generator's manifest.

### `@Action(streaming = true)` now warns that its route does not run the action

Every build now reports one warning per streaming action, without `-Aexeris.strict`:

```
[Exeris] EXT-PROC-1107: @Action(streaming = true) on "<name>": the generated stream route keeps
the connection open with keep-alives but does not run the action, so calling it changes nothing. The per-action
stream driver is tracked in ROADMAP.md (EV1-stream).
```

This reports what the generated code already did. A streaming action gets a stream route only
(`POST <base>/{id}/actions/<kebab>`), and the handler behind it sends four `keep-alive` frames and
closes. It never calls the entity method, so nothing is loaded, persisted or published, and no
respond-once route exists for the action either. The emitted handler's Javadoc and comments now say
so; its code is unchanged.

**If the action must change the domain, drop `streaming = true`** — it is then served as an ordinary
action that runs, persists and publishes its `ACTION`-triggered `@DomainEvent`s. A client that
needs to watch the result can subscribe to the entity's live view (`@ExerisDomain(realTimeApi =
true)`), which streams those events. A build that treats warnings as errors fails on this warning
until the attribute is removed.

### `realTimeApi = true` on a `TENANT` or `UNIVERSE` entity is a compile error (T59)

`@ExerisDomain(realTimeApi = true)` on an entity whose rows have an owning tenant — `dataScope`
`TENANT` or `UNIVERSE`, or the deprecated `tenantScoped = true` — now fails the build at the
annotation:

```
[Exeris] EXT-PROC-1014: @ExerisDomain(realTimeApi = true) on a DataScope.TENANT entity: the generated
live view forwards every <Entity> event on the bus to every subscriber, and kernel events carry no
tenant to filter on, so each tenant would receive every other tenant's events. …
```

Until 0.9.0 such an entity compiled, and its generated `GET {base}/stream` subscribed to the
entity's `@DomainEvent`s with no filter and no tenant guard: a subscriber bound to one tenant
received the events, and payloads, published for every other tenant. An entity with no
`@DomainEvent` streamed keep-alives only, and is refused as well, because declaring an event later
would start that feed.

**If the rows are not tenant-owned,** declare `dataScope = DataScope.GLOBAL`. That is a schema
change, not only a stream change: a `GLOBAL` entity is emitted with no owner column, no row-level
security policy and no tenant guard on its routes.

**Otherwise, drop `realTimeApi`.** `GET {base}/stream`, `<Entity>StreamHandler` and its `create…`
factory on `RuntimeComponents` are then no longer emitted; remove any override of that factory and
any reference to the class. The generated front end is unchanged: it already emitted no stream
client for a tenant-partitioned entity. A live view for these entities, with a tenant guard
and an isolation key on stream events, is scheduled for 0.10.0.

`@Action(streaming = true)` on a tenant-partitioned entity is not refused. Its stream route sends
keep-alives only and reads nothing (`EXT-PROC-1107`, above).

The check runs in the annotation processor. Metadata JSON that reaches `exeris:generate` without
passing through the processor is not checked.

### `OffsetDateTime` and `ZonedDateTime` fields persist; a `Map`, `Set`, `Optional` or `BigInteger` field is refused (`EXT-GEN-3003`)

**`OffsetDateTime` and `ZonedDateTime` entity fields now generate a repository that compiles.**
Before, the repository wrote them through `toString()` and read them back through
`OffsetDateTime.valueOf(String)` / `ZonedDateTime.valueOf(String)`, which do not exist, so an entity
with such a field did not compile. The migration already declared the column `TIMESTAMPTZ`, and is
unchanged. The regenerated repository:
- writes the value's instant (`bindInstant(value.toInstant())`, `NULL` for `null`);
- reads it back with `getInstant` as `OffsetDateTime.ofInstant(v, ZoneOffset.UTC)` /
  `ZonedDateTime.ofInstant(v, ZoneOffset.UTC)`;
- binds a `findBy<Field>` finder's argument the same way, so the finder matches on the instant: the
  same instant written at another offset finds the row.
- offers the field as a list-route sort key, ordered by instant, and not as a filter — the rule for
  `Instant` and `LocalDateTime` (ADR-096 Amendment 1).

**The instant is what is stored; the offset or zone is not.** A value written as
`2026-10-04T10:00+02:00`, or in `Europe/Warsaw`, reads back as `2026-10-04T08:00Z`. If the offset or
zone matters to your domain, store it in a field of its own (a `String` zone id, say). The emitted
OpenAPI now gives a `ZonedDateTime` property `format: date-time`, as it did for `OffsetDateTime`.

**A field whose type the repository cannot store and read back now fails `exeris:generate`** before
anything is written, naming every such field:

```
[ERROR] Failed to execute goal …: [Exeris] EXT-GEN-3003: The generated repository cannot store and read back this entity field:
  com.shop.domain.Product.attributes : java.util.Map<java.lang.String,java.lang.String> (a parameterised type other than List<…>)
```

The refused types are a parameterised type other than `List<…>` (`Map`, `Set`, `Optional`, …), which
failed generation before inside JavaPoet with an `IllegalArgumentException` that named no field, and
`BigInteger`, whose repository did not compile. Declare the field as a `List<…>`, which is stored as a
JSON column, or as a supported scalar; use `BigDecimal` in place of `BigInteger`. `CodegenMain`
prints the same message and exits with status 1.

Every entity that generated before generates byte-identically: the change reaches only fields of
these types, which either did not compile or did not generate.

The check runs in the code-generation pipeline, not the annotation processor, so the annotated
source compiles and the build fails at `exeris:generate`.

### Field types are stored correctly on PostgreSQL; `List` fields lose their finder; more types are refused (`EXT-GEN-3003`)

`Compatibility impact: breaking (ADR-015, ADR-096)` for the generated Java: a `List` field's
`findBy<Field>` is no longer emitted, wrapper-typed fields read a SQL `NULL` back as `null`, and the
refusal of `EXT-GEN-3003` covers more types. The emitted migrations are unchanged.

**What now works on PostgreSQL.** Measured against PostgreSQL 16 with the pgjdbc default
(`stringtype=varchar`), through the emitted repository over the emitted migration. Before, every one
of these failed; H2, which converts a string parameter silently, passed them all:

| Field type | Before | Now |
|---|---|---|
| `BigDecimal`, `LocalDate` | `save`, `update`, `findBy<Field>` and the list filter fail: `42804` (column is `numeric` / `date`, expression is `character varying`) and `42883` (no `=` operator) | the value is still bound as text, and every placeholder it fills is cast to the column type the migration declares: `CAST(? AS DECIMAL(19,4))`, `CAST(? AS DATE)` |
| `Short`, `Byte`, `Float` | bound as text into `SMALLINT` / `REAL`: the same `42804` / `42883` on every write and finder | `bindShort` (a `Byte` through `shortValue()`) and `bindFloat`; read back through `getShort` / `getFloat` |
| `short`, `byte`, `float` (primitive) | generation failed inside JavaPoet | generate, bound and read as their wrappers are |
| `Instant`, `LocalDateTime` finder | compared the argument's `toString()` with the `TIMESTAMPTZ` column: `42883` | binds the instant, as `save` does (`LocalDateTime` at `ZoneOffset.UTC`) |
| `Long`, `Integer`, `Boolean`, `Double` holding `null` | `save` and `update` threw `NullPointerException` unboxing it | bind SQL `NULL` |

Reading a non-NULL value was already right for all of them. A `BigDecimal` reads back with the column's scale
(`12.34` stored in `DECIMAL(19,4)` reads as `12.3400`), as it did before.

**Wrapper fields and `NULL`.** A field declared as a wrapper — `Long`, `Integer`, `Short`, `Byte`,
`Boolean`, `Float`, `Double` — now reads a SQL `NULL` back as `null`: the repository asks
`RowCursor.isNull` before the typed accessor, which cannot report a `NULL`. Before, the read went
straight to the accessor, which the community driver answers on a `NULL` column with a
`NullPointerException`. A primitive field is bound and read as before; declare a wrapper if the
column can hold `NULL`.

**`List` fields have no finder.** A `List<…>` field is stored as JSON text, and its
`findBy<Field>(List<…>)` compared `List.toString()` (`[a, b]`) with that text (`["a","b"]`), so it
never returned a row. It is no longer emitted, on the repository or on the generated service. A
call to it stops compiling; the list route already refused a `List` filter. Filter such rows in the
caller, or keep the value you need to match on in a scalar field of its own.

**`Short`, `Byte` and `Float` are list-route sort keys and filters**, parsed with
`Short.parseShort`, `Byte.parseByte` and `Float.parseFloat` (ADR-096 Amendment 2). The OpenAPI
document gives a `Short` or `Byte` property `type: integer, format: int32`. It also gives the
fully qualified `java.lang.Float` and `java.lang.Double` — the spelling the processor writes —
`type: number` with their format, where it gave `type: string` before.

**More types are refused.** `EXT-GEN-3003` now also refuses, before anything is written, a field of
these types:

- `LocalTime`, `OffsetTime`, `Duration`, `Period`, `Year`, `YearMonth`, `MonthDay`, `ZoneId`,
  `ZoneOffset`, `java.util.Date`, `Currency`, `Locale`, `URI`, `URL`, `Object`, `Character` — the
  repository read each back through `X.valueOf(String)`, which none of them has, so the generated
  repository did not compile;
- `char` and any array (`byte[]`, …) — generation failed inside JavaPoet, naming no field, or
  emitted a repository that did not compile;
- a `List` whose element type is not a plain type — `List<Map<String, String>>`, `List<List<X>>`,
  `List<Optional<X>>`, `List<X[]>`, a wildcard — generation failed inside JavaPoet reading the
  JSON column back, naming no field. The refusal reads "a List element must be a plain type".

Each of these failed before, so no entity that generated a compiling repository is newly refused.
The refusal is the Java pipeline's: the TypeScript emitter types these fields, and a build that
refuses one fails at `exeris:generate`, so no application ships with one tree generated and the
other refused.
Declare a time of day or a duration as a `String` (or as a supported scalar such as a `Long` of
seconds). A type of your own with a static `valueOf(String)`, `java.sql.Date` / `Time` /
`Timestamp`, and the enums `DayOfWeek` and `Month` are kept: they are stored through `toString()`
and read back through `valueOf(String)` as before, and are neither sort keys nor filters. A type of
your own **without** such a method still generates a repository that does not compile — generation
sees the type's name, not the type, so it cannot tell. An enum is never refused, even one named like
a refused type, once the pipeline has resolved it (it does for every enum the processor emitted);
metadata handed to a generator directly must set the field's `enumType` for that.

**Regenerating** changes the repository of every entity with a field of a type named above (the
casts, the typed binds, the `NULL` guards, the finder binds), its `<Entity>ListQuery` where a
`Short`, `Byte` or `Float` field becomes a parameter, and its service where a `List` finder goes.
No migration changes: the cast reads the column type the migration already declares.

### Every diagnostic carries a stable identifier (D4)

Every message the annotation processor prints, every warning the code-generation pipeline logs, and
every failure or warning an `exeris:*` goal raises now carries an identifier between the `[Exeris]`
prefix and the text ([ADR-095](adr/ADR-095-stable-diagnostic-identifiers.md)):

```
[Exeris] EXT-PROC-1101: @ExerisDomain.tenantScoped is deprecated for removal in SDK 1.0.0; …
[ERROR] Failed to execute goal …: [Exeris] EXT-PLUG-2001: Refusing to wipe the committed generated tree: …
[Exeris] EXT-GEN-3101: No domain or capability metadata found in …
```

Nothing about what the compiler or the generator produces changes, and no diagnostic changes
severity. What changes is the text: processor messages gain the identifier after `[Exeris] `, and
plugin and pipeline messages, which carried no prefix at all, gain `[Exeris] ` and the identifier. A
plugin failure that wraps an exception (a `CapabilityGraphException`, a cap-tier Wall violation, the
empty-metadata refusal) keeps the exception's message unchanged after the identifier. A plugin I/O
failure (`EXT-PLUG-2002`, `2003`, `2101`, `2202`, `2204`, `2301`) now ends with its cause, which
before showed only under `mvn -e`.

**If a tool, CI step or test matches on diagnostic text, match on the identifier instead.** The text
after it is written for a person and may be reworded in any release; the identifier is stable. The
regular expression `\[Exeris\] (EXT-[A-Z]+-\d{4}): ` finds one anywhere in a line. A check anchored at
the start of a plugin message (`startsWith("Refusing to wipe")`, `^Cap-tier Wall`) no longer matches
and must move to the identifier; a substring check of the text still matches. The full list, with
what each one means and what to do about it, is [`docs/diagnostics.md`](diagnostics.md).

The identifiers live in a new artefact, `eu.exeris.tooling:exeris-diagnostics`, which
`exeris-processor`, `exeris-codegen-java` and `exeris-codegen-maven-plugin` depend on. It has no
dependencies of its own and arrives transitively: an `annotationProcessorPaths` entry for
`exeris-processor` resolves it with the processor, so neither `exeris-app-parent` nor a hand-written
build declares it. A build that lists the processor's jars on the processor path by hand, rather than
by coordinate, adds `exeris-diagnostics` to that list.

### `eu.exeris.tooling.codegen.java.dsl` is removed

No build step ran its six classes, so generated output is unchanged. ADR-015 records `exeris-codegen-java` as internal tooling with no downstream Maven consumers; code that nevertheless called them from the jar no longer compiles, and there is no replacement.

### The list route pages, sorts and filters on the server, and answers a page envelope

`Compatibility impact: breaking (ADR-015, ADR-096)` for the generated Java: the list route's response shape
changes from a JSON array to an envelope, its query string is now read, and the generated client's
`findAll` changes signature.

**The wire.** `GET {base}` reads its query string and answers one page:

| Parameter | Meaning | Default | Refused with `400` when |
|---|---|---|---|
| `page` | zero-based page index | `0` | negative, or not an integer |
| `size` | page size | `20` | below `1`, above `100`, or not an integer |
| `sort` | `<property>,asc` or `<property>,desc` (a bare `<property>` sorts ascending) | `id` order | the property is not sortable, or the direction is neither `asc` nor `desc` |
| `<property>` | equality filter, one per filterable property; `<base>Id=<uuid>` for every `MANY_TO_ONE` | none | the value does not parse as the property's type (a boolean is exactly `true` or `false`; an enum is a constant's name; a date is `yyyy-MM-dd`) |

Any other parameter name, and any parameter given twice, is refused with `400` as well — a mistyped
filter is an error rather than an unfiltered answer. The response is

```json
{ "content": [ … ], "totalElements": 42, "totalPages": 3, "size": 20, "number": 0, "first": true, "last": false }
```

the members the generated Angular service reads as `Page<T>`. Before, the route read no parameter
and answered every row as a bare array.

**Which properties.** A field is sortable with `@Field(sortable = true)` and filterable with
`@Field(filterable = true)`. A field that carries **no** `@Field` is recorded by the processor as
both, so check the entity's `<Entity>ListQuery.SORTABLE` and its `Filter` record after
regenerating. System fields are never either, with or without `@Field`: the primary key, the owning
tenant, the shared-scope field, the audit fields (created and updated at and by), the version and
the soft-delete fields, under their declared or canonical names, for each role the entity's flags
switch on. A `List` field is neither; an `Instant`, `LocalDateTime`, `OffsetDateTime` or
`ZonedDateTime` field is sortable, by instant, but not filterable (equality on an instant matches
nothing a person types); a field named `page`, `size` or
`sort` is sortable but never a filter. An enum field is both, when the processor emitted the enum —
which it does for every `@ExerisDomain` field whose Java type is an `enum`; hand-written metadata
passes the enum beside the entities (`enum_*.json`). `Short`, `Byte` and `Float` fields are both
(ADR-096 Amendment 2). A field of any other type — a record, or a type merely named like an enum —
is neither; a `Map`, `Set`, `BigInteger`, `LocalTime`, `Duration`, `char` or array field, or a
`List` of a parameterised type, fails generation (`EXT-GEN-3003`, above). Rows that tie on the sort column are ordered by `id`, so a
row does not move between pages. Where `NULL` values sort is the database's default. See ADR-096.

**New emitted types.** Per entity, in the generated **repository** package:
`<Entity>ListQuery` — the parsed query, with `parse(String rawQuery)`, `of(page, size)`,
`toQueryString()`, the `DEFAULT_SIZE` / `MAX_SIZE` / `SORTABLE` constants and a nested `Filter`
record — and `<Entity>Page`, the envelope record. They are plain JDK types and add no dependency to
your build.

**Generated Java.**

- `<Entity>Repository` gains `findPage(<Entity>ListQuery)`: a `COUNT(*)` and a
  `… ORDER BY <column> <dir>, id LIMIT ? OFFSET ?` with the same `WHERE`, run in one
  `executor.query`. The soft-delete predicate is applied as `findAll` applies it; tenant and
  shared-scope visibility stays with row-level security exactly as on `findAll` — nothing binds a
  tenant. Every filter value, the limit and the offset are bound; the sort column comes from a fixed
  table in the repository. `findAll()` is unchanged and still returns every row.
- `<Entity>Service` gains `findPage(<Entity>ListQuery)`; `findAll()` stays.
- `<Entity>Handler.handleGetAll` parses the query (`400` with no body for anything it refuses,
  before the service is reached) and responds with the page. A tenant-scoped entity's tenant guard
  still runs first.
- `<Entity>Client`: `findAll()` returning `List<Entity>` is **removed**, and `findAll(int page,
  int size)` now returns `<Entity>Page`. `findAll(<Entity>ListQuery)` sends sort and filters too.
  The no-argument form is removed rather than kept, because it could only have returned the first
  page while its name and type said "everything": a call site now fails to compile instead of
  silently reading twenty rows.
- The OpenAPI list operation declares `page`, `size`, `sort` (an enum of the entity's sortable
  `<property>,<dir>` values, absent when nothing is sortable) and one typed parameter per filter,
  answers `200` with the `<Entity>Page` schema (new under `components.schemas`) and declares `400`
  (ADR-079, Amendment 1).
- Generated tests (`exeris.tests`): `Stub<Entity>Service` overrides `findPage` instead of `findAll`
  and records the query (`listQuery`); its `all` field is gone. `handleGetAll` has cases for the
  default page, page and size, a sort and a filter where the entity has them, and four `400`s. The
  service and repository tests gain a `findPage` case each.

**What to do.**

1. Regenerate. Code that calls the generated client's `findAll()` must page: `findAll(0,
   <Entity>ListQuery.MAX_SIZE)` and follow `last()`, or pass an `<Entity>ListQuery`.
2. A hand-written client of `GET {base}` must read `content` instead of the array, and page with
   `page` / `size` — the default page is twenty rows. One that sends a parameter the route does not
   read now gets `400`.
3. A subclass of the generated service that overrides `findAll()` to change what the list route
   returns must override `findPage` instead; the handler no longer calls `findAll()`.
4. **Regenerate the Angular front end from the same release.** A list that loads the collection
   once and pages in the browser would now hold only the first twenty rows; the `exeris-codegen-ts`
   list sends its page, sort and filters to this route instead.

**If you ran `exeris:detach`.** The generated tree is yours, and nothing regenerates it. The old
array-returning route keeps working for your own front end; to adopt the paged route, regenerate
into a scratch directory and port `<Entity>ListQuery`, `<Entity>Page`, the repository's `findPage`,
`sortColumn` and `bindListFilter`, the service's `findPage` and the handler's `handleGetAll` and
`rawQuery` by hand. A front end regenerated by 0.9.0 expects the envelope and the parameters above.

The query names, the size bounds and the envelope members are pinned in
`exeris-e2e-tests/src/test/resources/contract/list-query.json`, which both builds test against.

### `@exeris/codegen-ts` installs from npmjs, at the tooling version

From 0.9.0 the front-end generator is published to npmjs as `@exeris/codegen-ts`, by the same
release tag as the `eu.exeris.tooling` Maven artefacts and at the same version (ADR-092). Install it
from the public registry and pin it to the tooling version your Maven build uses:

```bash
npm install --save-dev @exeris/codegen-ts@0.9.0
npx exeris-gen generate --input <metadata dir> --output <app dir>
```

No `.npmrc` entry or token is needed for it; drop any `npm link`, `file:` or Git dependency on a
checkout of this repository. Each version carries npm provenance naming the workflow run that
published it (`npm audit signatures` checks it). This concerns the generator only: how the
generated app resolves the UI kit is unchanged.

The package is the `exeris-gen` command line and nothing else: it exports no library API, and
`import '@exeris/codegen-ts'` fails with `ERR_PACKAGE_PATH_NOT_EXPORTED`. Before, the same import
resolved to the CLI entry point and ran it.

---

## 0.10.0 train — regeneration deltas

### Maven coordinates move to the `eu.exeris` group

From 0.10.0 every tooling artefact is published under the groupId **`eu.exeris`**, the group the
kernel (`eu.exeris:exeris-kernel-*`) and the SDK (`eu.exeris:exeris-sdk-*`) already publish under.
The artifactIds do not change, and none of them collides with a kernel or SDK artifactId.

| 0.9.0 and earlier | 0.10.0 and later |
|---|---|
| `eu.exeris.tooling:exeris-tooling-root` | `eu.exeris:exeris-tooling-root` |
| `eu.exeris.tooling:exeris-tooling-parent` | `eu.exeris:exeris-tooling-parent` |
| `eu.exeris.tooling:exeris-tooling-bom` | `eu.exeris:exeris-tooling-bom` |
| `eu.exeris.tooling:exeris-diagnostics` | `eu.exeris:exeris-diagnostics` |
| `eu.exeris.tooling:exeris-codegen-core` | `eu.exeris:exeris-codegen-core` |
| `eu.exeris.tooling:exeris-processor` | `eu.exeris:exeris-processor` |
| `eu.exeris.tooling:exeris-codegen-java` | `eu.exeris:exeris-codegen-java` |
| `eu.exeris.tooling:exeris-codegen-maven-plugin` | `eu.exeris:exeris-codegen-maven-plugin` |
| `eu.exeris.tooling:exeris-app-bom` | `eu.exeris:exeris-app-bom` |
| `eu.exeris.tooling:exeris-app-parent` | `eu.exeris:exeris-app-parent` |
| `eu.exeris.tooling:exeris-app-starter` | `eu.exeris:exeris-app-starter` |

**0.9.0 and every earlier release stay where they are**, under `eu.exeris.tooling`, and no
relocation POM points from the old group to the new one. A build that keeps the old groupId and
raises the version to 0.10.0 fails to resolve: the coordinate does not exist.

**What to do:** when you move to 0.10.0, replace `eu.exeris.tooling` with `eu.exeris` in every
`<groupId>` that names a tooling artefact:

- the `<parent>` of an application on `exeris-app-parent`;
- the `exeris-app-bom` import in `<dependencyManagement>`;
- the `exeris-app-starter` dependency;
- the `exeris-processor` entry in `maven-compiler-plugin`'s `<annotationProcessorPaths>`;
- the `exeris-codegen-maven-plugin` declaration in `<build><plugins>` or `<pluginManagement>`;
- any other dependency on a tooling artefact, such as `exeris-codegen-java` or `exeris-diagnostics`.

`mvn exeris:generate` and the other `exeris:*` goals resolve as before when the plugin is declared in
the POM, under either route of the README's quick start. A command line that names the plugin in
full (`mvn eu.exeris.tooling:exeris-codegen-maven-plugin:<version>:generate`) and a `<pluginGroup>`
entry for `eu.exeris.tooling` in `settings.xml` name the old group and change with it. A cache, a
repository-manager proxy rule or a dependency-update tool that matches on `eu.exeris.tooling` matches
nothing from 0.10.0.

**Java packages do not change.** The classes stay in `eu.exeris.tooling.*`
(`eu.exeris.tooling.diagnostics.DiagnosticId`, `eu.exeris.tooling.codegen.*`, …): an import, a
`-Aexeris.*` processor option or a diagnostic identifier is unaffected. Generated code changes in one
Javadoc line: the generated `Application` names the starter as `eu.exeris:exeris-app-starter`.
`@exeris/codegen-ts` keeps its npm name and still versions in lockstep with the Maven artefacts.

### `EXT-PROC-1104` is retired

The processor prints no warning for an entity whose derived default table differs from the
snake-cased class name plus "s" (0.9.0's `EXT-PROC-1104`, T6). Nothing changes in generated code or
in the table an entity gets: `effectiveTableName()` names it, and `@ExerisDomain(tableName = …)`
overrides it, as in 0.9.0. A `tableName` set only to silence the warning can stay. The identifier is
listed under *Retired identifiers* in [`diagnostics.md`](diagnostics.md) and is never reused.

### An `@ExerisDomain` type without its primary key field is a compile error (`EXT-PROC-1015`)

From 0.10.0 the annotation processor refuses an `@ExerisDomain` type that declares no field named
by its primary key, at the annotation. The key is `id` unless `@ExerisDomain(primaryKeyField = …)`
names another field:

```
[Exeris] EXT-PROC-1015: @ExerisDomain type 'Workspace' declares no field 'id', its primary key. The
generated schema, repository and Angular model identify a row by the primary key, which is 'id'
unless primaryKeyField names another field. Declare 'private UUID id;' with its getter and setter.
```

Every generated artefact identifies a row by that field: the migration's `id UUID PRIMARY KEY`, the
repository's `WHERE id = ?`, the `getId()` and `setId(...)` calls in the generated handlers and
services, and the list, detail, form and store the TypeScript generator emits. Through 0.9.0 an entity without the field passed the processor, and the
failure surfaced downstream: in the generated repository and handler, which call accessors the
entity does not have, and at `ng build` of the generated Angular app, with
`TS2339: Property 'id' does not exist on type '<Entity>'`.

**What to do:** declare the key on the entity, with its accessors:

```java
private UUID id;

public UUID getId() { return id; }
public void setId(UUID id) { this.id = id; }
```

A field inherited from a superclass satisfies the check. An entity that names its key with
`primaryKeyField` declares that field instead, as a `UUID` (the step on `primaryKeyField` below). A
build that compiled on 0.9.0 and declares `id` is unaffected; its emitted output is
byte-identical.

**An `id` inherited from a superclass** passes the check, but the processor records only the
fields the entity type declares itself, so the generated Angular model of such an entity still has
no `id` and `ng build` still reports TS2339 until the TypeScript generator always emits it (release
plan wave S2). Declaring `id` on the entity itself avoids both.

The check runs in the annotation processor. Metadata JSON that reaches `exeris:generate` without
passing through the processor is not checked.

### Code examples in generated Javadoc are `{@snippet}` blocks

Regeneration rewrites the code examples in the Javadoc of the generated `Application`,
`RuntimeComponents` and `<Entity>Client` from `<pre>{@code … }</pre>` to `{@snippet : … }`. The
example text inside is unchanged, and so are the API and the behaviour. Expect a two-line diff per
example in a committed generated tree. `{@snippet}` needs a `javadoc` from JDK 18 or later, below
the JDK 25 the generated code already requires.

### `GraphMetadata.queries` is absent from the metadata, as `properties` is

An `@Graph` entity's metadata JSON carries no `queries` key from 0.10.0; through 0.9.0 it carried
`"queries" : [ ]`. The processor extracts neither `@GraphQuery` nor `@GraphProperty`, and an empty
list claimed the entity declares no queries. Both components are written `null`, and
`@JsonInclude(NON_NULL)` keeps them off the wire: absent means "not carried", `[]` means "carried,
and there are none".

Generated Java and TypeScript are unchanged: no generator reads either component.

**If you read the metadata JSON yourself,** treat an absent `queries` as unknown, not as an empty
list.

### The `CodegenMain` command line refuses arguments it does not know

This affects a script that runs `eu.exeris.tooling.codegen.java.CodegenMain` directly; a build that
generates through `exeris:generate` is unaffected, and so is generated code. From 0.10.0 the same
class is the `Main-Class` of the new `eu.exeris:exeris-codegen-cli` jar (ADR-097).

| | 0.9.0 and earlier | 0.10.0 and later |
|---|---|---|
| An unknown `--switch`, a positional argument | ignored | argument error, nothing generated |
| `--metadata-dir` / `--output-dir` / `--base-package` without `=<value>` | ignored | argument error |
| Exit status for invalid arguments | `1` | `2` |
| Exit status for a refused or failed run | `1` | `1` |
| A failed or refused run other than `EXT-GEN-3003` | `EXT-GEN-3001`, through the JDK logger | the event's identifier, printed on `stderr` |
| Version in the start-up log line | always `v0.1.0` | the jar's `Implementation-Version`, or `unknown` |

From 0.10.0 the empty-metadata refusal prints `EXT-PLUG-2001` and an unresolved capability graph
`EXT-PLUG-2201`, the identifiers `exeris:generate` prints for the same events; an I/O failure keeps
`EXT-GEN-3001` ([diagnostics](diagnostics.md)).

**What to do:** drop any argument the command line does not list (run it with no arguments to see the
list), pass every value as `--switch=value`, and treat exit status `2` as a usage error where a script
checked for `1`. The new switches are `--tests` with `--test-output-dir=<path>` (ADR-058's test root),
`--allow-empty` and `--print-catalogue`.

### The auto-detected base package no longer depends on the filesystem (`EXT-GEN-3104`)

When `exeris.basePackage` (`--base-package` on the command line) is not set, generation picks the
package for `Application`, `RuntimeComponents`, `RuntimeLifecycle` and the generated `testsupport`
package itself. Up to 0.9.0 it took the package of whichever entity the metadata directory happened to
list first, with `.domain` removed. Directory listing order is the filesystem's: on ext4 it differs
between machines, so with entities in several packages a developer and CI could generate the bootstrap
into different packages from the same sources.

From 0.10.0 the metadata is read in order of fully-qualified entity name, and the base package is the
package of the first entity in that order, with `.domain` removed. With more than one entity package
and no `exeris.basePackage`, `exeris:generate` logs the `EXT-GEN-3104` warning naming the packages
and the one chosen.

**Single-package applications** generate into the same package as before. Their `RuntimeComponents`
and `RuntimeLifecycle` list the entities in name order now, where they followed the directory listing,
so the first regeneration may reorder their members and statements once. The reordering changes no
behaviour: every publisher is still built before any subscriber subscribes, and the kernel router
resolves an exact path before a template whatever the registration order.

**Applications with entities in several packages and no `exeris.basePackage`** get the first package
in qualified-name order (`com.shop.billing` before `com.shop.order`), which may differ from the one a
given filesystem produced before. If it does, the bootstrap and the generated `testsupport` package
move: the regeneration prunes the old files, which the previous run's manifest owns, but a subclass of
`Application` or `RuntimeComponents`, an import of a `testsupport` double, and a main class named in
the POM, a jar manifest or a container entry point keep the old package.

**What to do:** set the package explicitly, to the one your application already uses:

```xml
<properties>
  <exeris.basePackage>com.shop.order</exeris.basePackage>
</properties>
```

An explicit base package is used as given and silences the warning. A detached application that no
longer runs `exeris:generate` is unaffected.

### `exeris:generate` names a dependency the generated code imports and the build does not declare (`EXT-PLUG-2004`)

After it writes the generated tree, `exeris:generate` checks this module's dependencies for every
artefact the generated code imports, and logs the `EXT-PLUG-2004` warning naming each one that is
missing by `groupId:artifactId` ([diagnostics](diagnostics.md)):

| Artefact | Imported when | Classpath |
|---|---|---|
| `eu.exeris:exeris-kernel-spi`, `eu.exeris:exeris-kernel-core` | always | compile |
| `eu.exeris:exeris-sdk-composition-runtime` | the build has a `@CapabilityModule` | compile |
| `tools.jackson.core:jackson-databind` | an entity has a `List<X>` field | compile |
| `org.junit.jupiter:junit-jupiter-api`, `org.assertj:assertj-core` | `exeris.tests=true` | test |

A missing compile artefact still fails the build at `compile`, as before; the warning printed ahead of
the `javac` error names the jar where `javac` names a package. A build on `eu.exeris:exeris-app-starter`
declares every compile artefact in the table and prints nothing. A dependency at runtime scope does not
count for the compile classpath, so Jackson 3 reached only through the runtime-scoped Community driver
is reported.

The goal now asks Maven to collect this module's dependency graph (coordinates only, nothing is
downloaded), so a build that cannot resolve its own dependency POMs fails at `generate-sources` instead
of at `compile`. The check does not run with `exeris.codegen.skip=true` or
`exeris.addCompileSourceRoot=false`, where another module compiles the generated tree.

**What to do:** nothing for a build that compiles. For a build that does not, add each artefact the
warning lists, the compile ones at compile scope (or depend on `exeris-app-starter`, type `pom`) and
JUnit 5 and AssertJ at test scope.

### `exeris-app-bom` manages Jackson 3 at 3.2.3

`exeris-app-bom`, and through it `exeris-app-parent` and `exeris-app-starter`, now manage
`tools.jackson.core:jackson-databind` at 3.2.3, the version `exeris-kernel-bom` and `exeris-sdk-bom`
0.12.0 manage. 0.9.0 managed 3.2.2, which takes precedence over the kernel's and SDK's own version and
keeps an application on a release affected by GHSA-cxp5-3px4-pw24 and GHSA-wv8q-qhhj-9h54. Generated
code is unchanged.

**What to do:** on 0.10.0, nothing. On 0.9.0, set `<jackson3.version>3.2.3</jackson3.version>` in an
application whose parent is `exeris-app-parent`; an application that imports `exeris-app-bom` declares
`tools.jackson.core:jackson-databind` at 3.2.3 in its own `<dependencyManagement>`, which takes
precedence over the import.

### The OpenAPI document gives every schema its type and defines each action's request schema

Regeneration rewrites `openapi/<entity>-api.yaml`. Through 0.9.0 no schema in it carried a `type`:
entity, DTO and page properties, list-query parameters and path parameters were written with their
`format` and constraints only, and a filter on a `String`, enum or `boolean` property came out as
`schema: {}`. Every schema now carries its OpenAPI 3.1 `type`: `object` for the entity, DTO, page
and request schemas, `array` for the page's `content`, and `string`, `integer`, `number` or
`boolean` for each property and query parameter.

An action that declares `@ActionParam` parameters had its request body reference
`#/components/schemas/<Entity><Action>Request`, a schema the document did not define. The document
now defines it: an `object` with one property per parameter, in declaration order, with the
parameter's type and format. No property is listed as `required`, because no emitted handler
checks that a parameter is present.

Generated Java and TypeScript are unchanged. No public Java API changes.

**If you generate a client or validate requests from the document,** regenerate from the new
document. A tool that treated an untyped schema as "any value" now applies the declared type, and a
tool that failed on the unresolved action reference now resolves it.

### The composed Application holds its conductor in an unnamed resource

Regeneration rewrites `Application.java` of a composed build. Its boot block declared the
`CompositionConductor` as a named try-with-resources variable that the body never used, so
`javac -Xlint:try` reported `compiler.warn.try.resource.not.referenced` and a consumer building with
`-Xlint:try -Werror` could not compile the application. The resource is now the unnamed variable
`_`, which `-Xlint:try` does not report.

The emitted statement changes from `try (CompositionConductor conductor = ...)` to
`try (CompositionConductor _ = ...)`. The conductor still starts before the lifecycle runs and
closes after it returns; there is no behaviour change. No public Java API changes, and generated
TypeScript is unchanged.

**If you build with `-Xlint:try -Werror`,** regenerate; the warning no longer appears.

### `-Aexeris.strict` reports the `@DomainEvent` attributes no generator consumes

Through 0.9.0 the strict audit skipped `@DomainEvent`: an attribute set on it was never reported,
whichever annotation form carried it. A build with `-Aexeris.strict` now warns, with diagnostic
`EXT-PROC-1201`, on each `@DomainEvent` attribute that no generator reads, on a class-level event
and on an event declared as a nested class.

The attributes generators read, and which stay silent, are `name`, `trigger`, `topic`, `action`,
`includeFields`, `excludeFields` and `sensitiveFields`. Every other attribute is reported, among
them `description` and `field`, which reach the metadata JSON but no emitter, and the messaging,
schema, retention, outbox and monitoring attributes, which the processor does not read.

Generated Java and TypeScript, the metadata JSON and the default build are unchanged. No public
Java API changes.

**If your build treats warnings as errors under `-Aexeris.strict`,** remove the reported attribute
from the event, or leave strict mode off for that build. Nothing else changes.

### `@ExerisDomain(primaryKeyField)` renames the primary key, and the key must be a `UUID` (`EXT-PROC-1018`, `EXT-PROC-1019`)

From 0.10.0 the generated code identifies a row by the field `@ExerisDomain(primaryKeyField = …)`
names, and by `id` when the attribute is absent ([ADR-104](adr/ADR-104-declared-primary-key-uuid-only.md)).
For `primaryKeyField = "invoiceNo"`:

- the migration declares `invoice_no UUID PRIMARY KEY DEFAULT gen_random_uuid()`;
- the repository selects, updates and deletes `WHERE invoice_no = ?`, closes every list
  `ORDER BY` with `invoice_no`, and fills a new row's key through `setInvoiceNo(UUID.randomUUID())`;
- the handler, which passes the key to the event publisher as the stream id, the graph sync and the
  generated tests call `getInvoiceNo()` and `setInvoiceNo(...)`;
- a `MANY_TO_ONE` into the entity references `invoices(invoice_no)`; the referencing column keeps its
  name, such as `invoice_id`;
- the OpenAPI entity schema carries the key as `invoiceNo`, and the create and update schemas omit it.

The route variable stays `{id}` (`/invoices/{id}`), and so do the generated `findById`,
`deleteById` and `UUID id` parameter names: they name the URL segment and the operation, not the
field. An entity that does not set `primaryKeyField` regenerates byte-identically.

**An application that already sets `primaryKeyField`** to something other than `id` gets a changed
`CREATE TABLE` migration for that entity: the key column moves from `id` to the named field's
column. Flyway refuses a changed migration that a database has already applied (checksum
mismatch). Before regenerating, decide per entity:

- if no database has applied the entity's migration, regenerate and keep the new migration;
- if one has, either remove `primaryKeyField` to keep `id` as the key, or write the
  `ALTER TABLE … RENAME COLUMN` migration yourself and keep the applied `CREATE TABLE` file
  unchanged (for example with `exeris:detach`). The generator writes only `CREATE TABLE`.

Two new refusals come with the switch, both at the `@ExerisDomain` type:

- `EXT-PROC-1018`: the key field, `id` included, is not a `java.util.UUID`. The kernel identifies an
  entity's event stream and graph node by a UUID. An entity that declared `Long id` or `String id`
  compiled through the processor before and failed in the generated repository at
  `setId(UUID.randomUUID())`; it now fails at the declaration. Declare the key as `UUID` and keep any
  other identifier, such as an order number, as an ordinary unique field.
- `EXT-PROC-1019`: the entity sets `primaryKeyField` to a name other than `id` and also declares a
  field `id`, its own or inherited. Honouring the rename would move an existing key column without a
  diagnostic. Drop `primaryKeyField` to keep `id` as the key; if no database has applied the
  migration, rename or remove the field `id` instead.

`EXT-PROC-1015` now names the effective key: an entity with `primaryKeyField = "invoiceNo"` that
declares no field `invoiceNo` is refused with that name. `-Aexeris.strict` no longer reports
`@ExerisDomain.primaryKeyField` as having no effect. The field-level `@PrimaryKey` marker is still
not read and is still reported by `-Aexeris.strict`; name the key with `primaryKeyField`.

See [the diagnostic reference](diagnostics.md) for every identifier.

### A streaming action runs and streams the events it triggers; `EXT-PROC-1107` is retired

Through 0.9.0, `POST {base}/{id}/actions/{kebab}` for an `@Action(streaming = true)` sent four
`keep-alive` frames and closed without calling the entity method, and the processor said so on
every build (`EXT-PROC-1107`). From 0.10.0 the generated `<Entity><Action>StreamHandler` runs the
action (ADR-044 Amendment 2), in this order:

1. on a `TENANT` or `UNIVERSE` entity, the tenant guard: no bound `STORAGE_CONTEXT` is refused;
2. the path `id`, then the `@ActionParam` body when the action declares one;
3. `findById(id)` under row-level security;
4. a subscription to each `@DomainEvent` whose trigger is `ACTION` and whose `action` names this
   action, forwarding only events published under this row's id;
5. the entity method, `service.update`, and the publish calls, as the respond-once action route
   runs them;
6. one frame per forwarded event, named by the `@DomainEvent` name, carrying the encoded payload.

The stream closes once every triggered event has arrived, or 30 seconds after the action ran. An
action that triggers no event closes as soon as it has run. Because the `200` response head is
written before the handler runs, every refusal is one frame named `stream-error` whose data is a
problem object, for example `{"type":"about:blank","title":"Not Found","status":404}`, with the
status the respond-once action route answers: `400` for a malformed id, a body the caller got wrong
or a write naming another tenant, `404` for a row that is absent or not visible, `409` for a version
conflict, `500` for the tenant guard and any other failure. The `EXT-PROC-1107` warning is gone and
listed under *Retired identifiers* in [`diagnostics.md`](diagnostics.md).

The handler emits no frame named by `@Action.streamEventType`: that frame carries the action's
return value, and the generators do not know its type until exeris-sdk#191 lands. The TypeScript
client reads the attribute, so `-Aexeris.strict` does not report it as inert.

Two invocations on the same row at the same time publish under the same stream id, and kernel
events carry no correlation id, so each stream can receive the other's event frames.

**A `TENANT` or `UNIVERSE` entity's streaming action is refused at runtime until the application
binds a route policy.** The kernel binds `STORAGE_CONTEXT` only on a route whose policy is not
`permitAll()`, and the generated application binds none, so the guard sends `stream-error` with
`500` on every call. The generated TypeScript emits no per-action stream client for these entities.

**What to do:**

- An override of `RuntimeComponents.create<Entity><Action>StreamHandler()` constructs the handler
  with the new constructor: the entity's service, then the `MemoryAllocator` when the action has an
  `@ActionParam`, then the entity's publisher and the `EventEngine` when the action triggers an
  event — the arguments the generated factory passes.
- A client of the stream reads event frames by their `@DomainEvent` names, treats `stream-error` as
  the failure, and the end of the stream as completion. The generated TypeScript client delivers
  every named frame already.
- A `@DomainEvent` named `stream-error` or `keep-alive` is now a compile error
  (`EXT-PROC-1016`): rename the event. A streaming action whose `streamEventType` — or, when that is
  blank, whose action name — is `stream-error`, `keep-alive`, or the name of an event the action
  triggers is a compile error too (`EXT-PROC-1017`): set `streamEventType` to another name.

The checks run in the annotation processor. Metadata JSON that reaches `exeris:generate` without
passing through the processor is not checked.

### An update no longer writes the audit and soft-delete columns from the request body

`Compatibility impact: breaking (ADR-090)`, for a client that sets a creation stamp, an author or a
soft-delete flag through `PUT {base}/{id}`.

The generated `PUT {base}/{id}` still replaces every domain field with the body's value. The
columns the server owns now keep their stored value, whatever the body says
([ADR-090, Amendment 1](adr/ADR-090-reject-mismatched-tenant.md)):

- the key and a tenant-partitioned entity's owner, as before;
- on an `audited` entity, the creation stamp and the fields marked `@AuditCreatedBy` and
  `@AuditUpdatedBy`;
- on a `softDelete` entity, the soft-delete flag and the fields marked `@SoftDeleteTimestamp` and
  `@SoftDeletedBy`;
- any field a `systemFields` role names for one of those roles.

The update stamp and the version are still set by the server: `updatedAt` is `Instant.now()`, and
a versioned entity's version is the expected version from the body plus one. A UNIVERSE entity's
shared-scope field is still written from the body, as ADR-090 decides.

After regenerating:

- the repository's `UPDATE` lists fewer columns. For an audited, soft-deleted, versioned entity
  `UPDATE orders SET order_number = ?, created_at = ?, updated_at = ?, deleted = ?, version = ? WHERE id = ? AND version = ?`
  becomes `UPDATE orders SET order_number = ?, updated_at = ?, version = ? WHERE id = ? AND version = ? AND deleted = false`;
- `update` reads the kept columns back in the same transaction, through a new private
  `readStoredColumns` method, so the entity it returns, and the `PUT` response, carry the stored
  creation stamp, author, owner and soft-delete flag rather than the body's;
- a `PUT` against a soft-deleted row answers `404`, or `409` on a versioned entity, like a `PUT`
  against a missing row; it no longer writes the row or clears its soft-delete flag;
- the OpenAPI `<Entity>UpdateDto` leaves out the audit and soft-delete fields. It keeps the version;
- the generated `RecordingPersistence` gains `writeBinds`, the binds of the last write, and the
  generated `<Entity>RepositoryTest` reads the update's binds from it.

**What to do:** a client that corrected a creation stamp or an author through `PUT`, or restored a
soft-deleted row by sending `deleted: false`, can no longer do so through the generated route. Write
such a change through your own route or repository method. The generated TypeScript `<Entity>Update`
type still carries these fields; the server ignores them.

### The generated `Application` binds a route policy and gains three hooks

The generated `Application` binds `HttpKernelProviders.HTTP_ROUTE_POLICY` beside the server handler,
and a new generated file, `GeneratedRoutePolicy`, sits in the base package next to it. The policy
declines every route, so each route answers as it did before: it is public, and its handler runs
without a principal.

`Application` gains three `protected` methods:

- `routePolicy()` returns `HttpRoutePolicy.firstDeclared(List.of(applicationPolicy(),
  GeneratedRoutePolicy.INSTANCE), unmatchedRoutes())`.
- `applicationPolicy()` is your own route rules. It is asked first and abstains on every route by
  default.
- `unmatchedRoutes()` is the answer for a route no policy describes. It returns `permitAll()` by
  default, so an undeclared route is public.

A subclass that overrides a requirement-bearing `applicationPolicy()` must also put `security` in
`subsystems()`, or the route answers `401`.

If you edited the generated `Application` to bind an `HTTP_ROUTE_POLICY` of your own, regeneration
rewrites that file and drops the binding. Move the policy into an `applicationPolicy()` override in
a subclass of `Application` and start the subclass from its own `main`. An `Application` you
detached (`exeris:detach`) is yours and is not rewritten; add the generated binding by hand, or move
your policy into the same override.

### A `realTimeApi` entity serves `GET {base}/{id}/stream`; `message`, `open` and `error` are reserved frame names

From 0.10.0 an `@ExerisDomain(realTimeApi = true)` entity gets a second stream route beside the
live view `GET {base}/stream`: `GET {base}/{id}/stream` streams the events of one row (ADR-044
Amendment 2). The generated `<Entity>SpectateStreamHandler`:

1. reads the path `id`;
2. loads the row with `findById(id)`;
3. subscribes to each of the entity's `@DomainEvent`s, forwarding only the events published under
   this row's id — the id the generated create, update, delete and action routes publish under;
4. sends each forwarded event as a frame named by its `@DomainEvent` name, and a `keep-alive` frame
   after 15 seconds without one, until the client disconnects. There is no deadline.

An entity with no `@DomainEvent` gets the route too: it checks the row and sends `keep-alive`
frames. Because the `200` response head is written before the handler runs, a refusal is one frame
named `stream-error` whose data is a problem object with the status the by-id `GET` answers: `400`
for a malformed id, `404` for a row that is absent or not visible, `500` for any other failure. The
stream then closes. Row visibility is checked once, when the stream opens. The emitted OpenAPI
document describes the route as a `text/event-stream` response. The live view and the spectate route
do not shadow each other: a path placeholder matches exactly one segment.

The generated TypeScript opens the route through `spectate(id)` on the entity's `<Entity>StreamClient`;
the stream route contract lists it under `routes`.

**What to do:**

- A `RuntimeComponents` subclass gains `create<Entity>SpectateStreamHandler()`; its constructor takes
  the entity's service, then the `EventEngine` when the entity declares an event. Nothing changes for
  code that does not override it.
- A hand-written `GET` stream route of the shape `{base}/{x}/stream`, registered in
  `configureRoutes`, no longer serves: spelled `{base}/{id}/stream` it fails the boot, because the
  router admits one stream route per method and path; under another placeholder name it is never
  reached, because the generated template is registered first. Remove it, or move it to another path.
- A `@DomainEvent` named `message`, `open` or `error` is now a compile error (`EXT-PROC-1016`): a
  browser `EventSource` dispatches these event types itself, so a client built on it could not tell
  the event from the connection's own. Rename the event. A streaming action whose `streamEventType`,
  or, when that is blank, whose action name, is one of them is a compile error too
  (`EXT-PROC-1017`): set `streamEventType` to another name. The names match case-sensitively, so
  `Error` or `OrderOpened` are not affected.
- A `realTimeApi` entity that also declares a streaming action named `spectate` fails generation:
  both stream handlers would be named `<Entity>SpectateStreamHandler`. Rename the action.

The name checks run in the annotation processor. Metadata JSON that reaches `exeris:generate`
without passing through the processor is not checked for them.

### A PUT no longer writes read-only fields, and the update schema lists the shared scope and the version

`Compatibility impact: breaking (ADR-090)`, for a client that sets a field marked
`@Field(readOnly = true)` through `PUT {base}/{id}`.

A read-only field is one the client does not set
([ADR-090, Amendment 2](adr/ADR-090-reject-mismatched-tenant.md)). The generated
`PUT {base}/{id}` keeps its stored value; an action whose entity method changes it still stores the
change. An entity with a read-only field gets a second update for that:

- `<Entity>Repository#updateFromRequest` and `<Entity>Service#updateFromRequest`, which the `PUT`
  handler calls. Its `UPDATE … SET` list leaves the read-only fields out, and it reads their stored
  value back, through a private `readStoredRequestColumns`, so the `PUT` response carries the stored
  value rather than the body's;
- `update`, which the action routes call, as before. It writes the read-only fields, and keeps the
  server-owned columns as every update does.

An entity without a read-only field has `update` alone. A field that also plays a system role keeps
that role's rule: a read-only version is still matched and incremented, and a read-only shared scope
is still written.

After regenerating:

- for an entity with a read-only `status`, the `PUT` writes
  `UPDATE orders SET order_number = ? WHERE id = ?` and an action writes
  `UPDATE orders SET order_number = ?, status = ? WHERE id = ?`;
- `handleUpdate` validates only the fields the update body carries. A `required` read-only field, or
  a required server-owned one, no longer answers `400` to a `PUT` that leaves it out; `handleCreate`
  still validates every field;
- the OpenAPI `<Entity>UpdateDto` now lists a UNIVERSE entity's shared-scope field, which the update
  writes from the body, and, on a versioned entity, the version field, `integer`/`int64`, under the
  name the `systemFields` block gives it, also when the entity declares no such field. It still
  leaves out read-only fields.

**What to do:** a client that set a read-only field through `PUT` must write it through an action or
a route of your own. Code of your own that applies a client's values to an entity with read-only
fields should call `updateFromRequest`; code that applies a domain change calls `update`. A client
generated from the OpenAPI document sends the shared scope and the expected version in the update
body.

### A POST validates the fields its schema lists, a PUT leaves inUpdate = false fields as stored, and the entity schema lists the version

`Compatibility impact: breaking (ADR-090)`, for a client that sets a field marked
`@Field(inUpdate = false)` through `PUT {base}/{id}`, and for code that creates a row with a
`required` read-only field left null, which now fails in the repository; additive for a `POST` that omits a `required` field its
schema does not list.

The create and update routes each validate the fields their published body lists
([ADR-090, Amendment 3](adr/ADR-090-reject-mismatched-tenant.md)):

- `handleCreate` no longer answers `400` for a `required` field that `<Entity>CreateDto` leaves out:
  a read-only field, a field marked `@Field(inCreate = false)`, the key, the owner and a UNIVERSE
  entity's shared scope. The insert still writes the entity it is handed; which values of it a
  `POST` body can set is [the step on the create body](#a-post-ignores-the-audit-version-and-soft-delete-fields-and-the-entity-schema-lists-createdat-and-updatedat-only-for-an-audited-entity).
- A field marked `@Field(inUpdate = false)` is treated as a read-only field on `PUT`: it is out of
  `<Entity>UpdateDto`, out of `updateFromRequest`'s `UPDATE ... SET` list, read back so the response
  carries the stored value, and not validated. An action whose entity method changes it still stores
  the change, through `update`. An entity with such a field gets `updateFromRequest` on its
  repository and service, as an entity with a read-only field does.
- A field marked `@Field(inCreate = false)` is out of `<Entity>CreateDto` and still in
  `<Entity>UpdateDto`.
- The entity schema of a versioned entity that declares no version field lists the version,
  `integer`/`int64` and `readOnly`, under the name the `systemFields` block gives it.

- A plain domain field of a reference type that is both `required` and `readOnly` is one the server
  sets before the row is written. The repository's `save` throws an `IllegalStateException`
  (`Cannot create <Entity>: field '<field>' is required and read-only, ...`) when it is still null,
  which the handler logs and answers with `500`, instead of the database's `NOT NULL` violation. A
  system-role field and a primitive are not checked. The generated repository test gains a
  `save<Field>LeftNull` case per such field.
- The metadata loader reads a field without `inCreate` / `inUpdate` keys as `true`, the `@Field`
  default; hand-written metadata JSON no longer drops those fields from the create and update bodies.

**What to do:** set a `required` read-only field in your own service (`MyTicketService extends
TicketService`, overriding `save`) before it reaches the repository. A client that set an `inUpdate = false` field through `PUT` must write it
through an action or a route of your own. Code of your own that applies a client's values to such an entity
should call `updateFromRequest`; code that applies a domain change calls `update`. A client generated
from the OpenAPI document gains the `version` property on the entity type.

### The live view writes keep-alive frames during quiet periods

`Compatibility impact: additive`, for a client of `GET {base}/stream` on an entity that declares a
`@DomainEvent`.

The generated `<Entity>StreamHandler` of such an entity writes a `keep-alive` frame, with empty
data, after each 15 seconds without an event. A client that disconnects while the entity is quiet
is noticed by the failed write of the next frame, which ends the stream and releases its event-bus
subscriptions and its thread; until now the stream was released only when the next event was
written. The handler declares a `KEEPALIVE_INTERVAL_MILLIS` constant for the interval.

After regenerating:

- `keep-alive` is a reserved frame name ([ADR-044](adr/ADR-044-tooling-sse-stream-emitter-shape.md)).
  A native `EventSource` does not deliver a named frame to `onmessage`, and a client that registers
  a listener per event name receives nothing for it;
- a client that reads the stream with a parser that rejects an event it does not know must accept
  `keep-alive`.

**What to do:** nothing, unless a client or a proxy treats every frame as a domain event.

### A POST ignores the audit, version and soft-delete fields, and the entity schema lists createdAt and updatedAt only for an audited entity

`Compatibility impact: breaking (ADR-090)`, for a client that sets an audit, version or soft-delete
field through `POST {base}`; additive otherwise.

A create is server-owned the way a `PUT` is
([ADR-090, Amendment 4](adr/ADR-090-reject-mismatched-tenant.md)):

- `<Entity>CreateDto` and the create route's validation leave out the audit fields (created and
  updated at and by), the version and the soft-delete fields (flag, time and actor), under the names
  the `systemFields` block gives them, besides the key, the owner, a UNIVERSE entity's shared scope,
  the read-only fields and the `inCreate = false` fields.
- `handleCreate` sets those properties back to the server's initial values before the service sees
  the entity: times and actors `null`, the version `0`, the soft-delete flag `false`. The repository
  stamps `createdAt` and `updatedAt` with the current time, as it did.
- The entity schema of the OpenAPI document lists `createdAt` and `updatedAt` for an audited entity,
  under their role names and `readOnly`; an entity that is not audited and declares no such field no
  longer has them.

**What to do:** set an author, or any other value the body can no longer carry, in your own service
(`MyNoteService extends NoteService`, overriding `save`) before it reaches the repository; the value
is kept. A client generated from the OpenAPI document loses `createdAt` and `updatedAt` on the entity
type of an entity that is not audited.

### A write naming a missing row through a relationship answers 422, and a delete of a still-referenced row answers 409

`Compatibility impact: breaking (ADR-076)`, for a client that branches on the `500` a foreign-key
violation used to answer; additive otherwise.

A foreign-key violation is the caller's to correct, so it no longer falls into the handler's `500`
([ADR-076, Amendment 1](adr/ADR-076-write-rejection-status.md)):

- `POST`, `PUT` and a respond-once action whose `MANY_TO_ONE` field names a row that does not exist
  answer `422` with a problem object (`type`, `title`, `status`, `detail`) whose `field` member names
  the relationship. A streaming action reports it as a `stream-error` frame with status `422`.
- `DELETE` of a row other rows still reference answers `409`. A soft-deleted entity's delete keeps
  the row, so it is never refused this way.
- The generated repository raises `<Entity>ReferenceNotFoundException` (carrying `relation()`) and
  `<Entity>StillReferencedException` (carrying `id()`), in the repository package beside
  `<Entity>NotFoundException`. They are emitted only where a foreign key of the build can produce
  them: the first for an entity that references an entity of the build, the second for an entity
  some entity of the build references and whose delete removes the row.
- The OpenAPI document declares `422` on those writes and `409` on that delete.

**What to do:** a client that retried or reported a `500` on these requests reads the new statuses
instead; a `409` on `DELETE` means "remove or repoint the referencing rows first", not a version
conflict. Code of your own that caught `RuntimeException` around `save`, `update` or `deleteById` to
detect a constraint violation can catch the typed exceptions. A foreign key you declared yourself,
outside the generated migration, is not attributed to a relationship: a write violating it still
answers `500`.

### The OpenAPI document describes a streaming action and the live view as event streams

`Compatibility impact: additive`. The document now matches the routes the application already
serves; no route changes.

Regenerating changes `openapi/<entity>-api.yaml` for an entity with an
`@Action(streaming = true)` or with `realTimeApi = true`:

- `POST {base}/{id}/actions/{kebab}` of a streaming action answers only `200` with a
  `text/event-stream` body. It no longer declares the respond-once `200` "Action result" and the
  `400`, `404`, `409` and `500` responses, which the route never sent: the stream handler writes
  the `200` head before it runs, and every refusal is one `stream-error` frame whose data is a
  problem object with the status the respond-once action route answers. The description names the
  frames: one per `@DomainEvent` the action triggers, then the stream closes. The request body is
  the action's request schema, as before.
- `GET {base}/stream`, the live view, is described for the first time: operation `stream<Entity>`,
  `200` `text/event-stream`, one frame per `@DomainEvent` of the entity and a `keep-alive` frame
  while the stream is quiet.
- `GET {base}/{id}/stream`, the spectate route, names the entity's events in its description.

**What to do:** nothing, unless a client was generated from the OpenAPI document. Such a client
called a streaming action as a JSON request and expected a JSON result; regenerate it, and read the
action's response as a server-sent event stream.

### The route policy decides on the path without its query string, and on HEAD as GET

`Compatibility impact: additive` (ADR-105): the emitted `Application.routePolicy()` now matches its
documented contract, and a rule that never matched a request with a query string now does.

`Application.routePolicy()` folds `applicationPolicy()`, `GeneratedRoutePolicy` and
`unmatchedRoutes()` as before, then hands each of them the request path with any query string removed
and a `HEAD` request as `GET`. The router serves a `HEAD` request from the `GET` route when none is
registered for `HEAD`, so a `GET` rule now governs both. A new private `pathWithoutQuery(String)`
helper is emitted beside it.

- An exact-path rule such as `path.equals("/reports")` in `applicationPolicy()` refuses
  `GET /reports?x=1` and `HEAD /reports` as it refuses `GET /reports`.
- A rule written for `HEAD` alone is not consulted: `HEAD` is asked as `GET`.

**What to do:** regenerate; `Application.java` changes. An application that overrides
`routePolicy()` answers for the request as the kernel hands it and normalises the path and method
itself.

### `exeris-codegen-ts`: `restore()` is removed from a soft-delete entity's service and store (T58)

`<Entity>Service` and `<Entity>Store` of a `@SoftDelete` entity no longer have `restore(id)`. In
0.9.0 it was deprecated and sent no request: the service's Observable errored and the store set its
error and rejected, because nothing on the generated server un-sets the soft-delete flag. The service
also drops the `throwError` import that only `restore` used. `softDelete(id)` on the service and
`archive(id)` on the store are unchanged: they call `DELETE {base}/{id}`, which on a `@SoftDelete`
entity is the archive.

**What to do:** remove every call to `restore(...)`; the TypeScript compiler names each one. There is
no generated replacement. An app that needs to restore an archived row writes the route and the
repository statement by hand.

### `exeris-codegen-ts`: a tenant-partitioned entity's DTOs omit `tenantId` (T36)

A tenant-partitioned (TENANT or UNIVERSE) entity with no `systemFields` block no longer has
`tenantId` in its `<Entity>Create` and `<Entity>Update` types or in its `<Entity>CreateSchema`; the
`<Entity>` type and `<Entity>Schema` keep it. 0.9.0 kept it there, marked `@deprecated`. The server
owns it: the generated repository stamps the bound tenant, answers 400 to another one and never
updates it, and the emitted OpenAPI marks it `readOnly` and leaves it out of `…CreateDto` and
`…UpdateDto` (ADR-090). The TypeScript DTOs now say the same. Peer DTOs (`peers/<peer>/…`) follow the
same rule.

The DTOs omit exactly the field the OpenAPI marks `readOnly`: on a TENANT or UNIVERSE entity, the
`systemFields.tenantIdField` it names, else `tenantId`, with or without a block. A GLOBAL entity has
no owner, so a field it declares as `tenantId` is an ordinary field and stays in its DTOs. That
includes a GLOBAL entity with a `systemFields` block, which the processor writes for any system-field
override and always with `tenantIdField = "tenantId"`: 0.9.0 omitted such an entity's `tenantId` from
the `…Create` and `…Update` types and the create schema while its OpenAPI accepted it, and 0.10.0
puts it back.

**What to do:** on a tenant-partitioned entity, stop setting `tenantId` on the objects you pass to
`create` and `update`. A literal that still sets it fails to compile (an excess property), and
`CreateSchema.parse` strips it. On a GLOBAL entity with a block and a declared `tenantId` field, the
field is back in `…Create`; if it is required, a create call that does not set it fails to compile.

### `exeris-codegen-ts`: the environments carry no `apiVersion` (T38)

The emitted `environment.development.ts` no longer carries `apiVersion`, and a newly written
`environment.ts` does not either. No emitted service, store or client reads it, and no generated
route has a version segment. `ClientConfig`, the shape the KERNEL strategy's `getClientConfig()`
returns, loses the field with it.

**What to do:** remove any read of `environment.apiVersion` from your own code. `environment.ts` is
written only when it is absent, so an existing app keeps the key there until you delete it; the key
is harmless, but nothing reads it.

### `exeris-codegen-ts`: a computed form field shows the loaded value, and has no compute stub

`Compatibility impact: breaking (ADR-092)`, for an entity with a `@Field(computed = true)` field. TS
only: the Java side does not read `computed` or `computedFrom`.

The metadata names a computed field's dependencies (`computedFrom`) and no formula, so the emitted
`<Entity>FormComponent` computes nothing. It has no `compute<Name>()` method, the stub whose body
was a `TODO` and `return null`. Its `computed<Name>` signal reads the loaded entity,
`computed(() => this.current()?.<name> ?? null)`, so in edit mode the read-only field shows the
value the server returned, and on create it is empty. The input, its `data-testid`
(`field-<name>`), the `(Auto)` label and the "Computed from:" note are unchanged, and the field
stays out of the form model and the submitted DTO.

**What to do.** Regenerate (L1). A component that edited the stub to compute in the browser loses
the edit, since regeneration overwrites it; move the computation to the server, where the entity
sets the field. **If you ran `exeris:detach` (L2),** the component is yours and keeps its copy of
the stub and any edit to it.

### `exeris-codegen-ts`: the output manifest names project-root files without `./`

`@exeris/codegen-ts` records every file it owns in `.exeris-codegen-manifest`, in the same form as
the Java manifest: relative, forward slashes, no `.` or `..` segment. Up to 0.9.0 the project-root
scaffold files were recorded as `./package.json`, `./angular.json`, `./tsconfig.json`,
`./tsconfig.app.json`, `./tsconfig.spec.json`, `./.postcssrc.json` and `./proxy.conf.json`; from
0.10.0 they are recorded as `package.json`, `angular.json`, and so on, and sort among the other
entries by that name.

**What to do:** nothing beyond committing the result. The first regeneration rewrites
`.exeris-codegen-manifest` without the `./` prefix. An entry from the previous manifest is read in
the same canonical form before orphans are computed, so `./package.json` and `package.json` name the
same file and no file is deleted. No emitted file changes.

### `exeris-codegen-ts`: a file the manifest owns is rewritten on regeneration

Up to 0.9.0 `exeris-gen generate` skipped every file that already existed unless `--overwrite` was
passed, so a page, component or service whose metadata changed kept its old content. From 0.10.0
the previous run's `.exeris-codegen-manifest` decides:

- a file the manifest records is rewritten when its content differs, without `--overwrite`;
- a seed file, written once for you to edit, is written when absent and kept otherwise. The seed
  files are `package.json`, `angular.json`, `tsconfig.json`, `tsconfig.app.json`,
  `tsconfig.spec.json`, `.postcssrc.json`, `proxy.conf.js`, `src/main.ts`, `src/index.html`,
  `src/styles.css`, `src/environments/environment.ts`, `src/environments/environment.development.ts`,
  `src/app/app.config.ts`, `src/app/app.component.ts`, `src/app/app.routes.ts` and the auth service
  template `core/auth.service.ts`. A seed file the run no longer generates, such as an existing
  `proxy.conf.json`, is kept and dropped from the manifest, never deleted;
- an existing file the manifest does not record, a symbolic link, or a path reached through a link
  below the output root is never replaced or deleted without `--overwrite`, and is not recorded.
  `--overwrite` replaces a link at the path itself, never its target, and never writes through a
  linked directory;
- a missing or empty metadata directory generates and deletes nothing; a missing one fails the run.
  Up to 0.9.0 it deleted every file the previous run had generated.

`--overwrite` replaces every differing file, seeds and unrecorded files included, and records it as
owned. `--dry-run` lists what each file would get (create, rewrite, unchanged, keep, skip) and every
file the run would prune or release.

The manifest gains a second header line, `# ownership: written`. A manifest without it, written by
0.9.x or earlier, also recorded files those releases skipped because they existed, so on the first
0.10.0 run an entry of it is owned only when the file already holds what the run generates, starts
with the header the generator writes (the `Generated by @exeris/codegen-ts` provenance line or the
do-not-edit notice, within the first 10 lines), or is a seed file. Every file 0.9.x generated,
except the seed files and `favicon.ico`, carries that header, so its 0.10.0 changes are written on
the first run, and one the run no longer generates is deleted. A hand-written file at a generated
path has no header: it is kept as it is and dropped from the manifest, whether the run still
generates that path or not. A file you copied from generated output and edited still carries the
header, so it is treated as generated: rewritten, or deleted when the path is no longer generated.

**What to do:** first run `exeris-gen generate --dry-run`. It lists what each file would get
(`Would create`, `Would rewrite`, `Would keep`, `Would skip`) and every file it would delete
(`Would prune`) or keep and stop owning (`Would release`), and changes nothing. Before the real
run, move out of the output directory any file listed as `Would rewrite` or `Would prune` that you
want to keep, and stop generating it (remove its view or entity, or turn its generator off); a
file the generator still produces is created again at its old path. Then regenerate. Files
reported as skipped are ones the manifest did not prove to be the generator's, such as a file you
wrote at a generated path; keep them, or pass `--overwrite` to replace them (it replaces seed files
too). Commit the result, `.exeris-codegen-manifest` included: it is what marks a file as the
generator's on the next run.

### `exeris-codegen-ts`: a `@View` CUSTOM block imports its component through `customBlocks`, and a LIST renders `<li>`

`Compatibility impact: breaking (ADR-092)`, for an app with a `@View` that uses a CUSTOM or a LIST
block. TS only: the Java side emits no `@View` page.

A CUSTOM block emits the element its `customType` names, and the page component it sits in did not
import the component behind that element, so `ng build` failed with NG8001. The new config key
`customBlocks` maps each `customType`, exactly as the IR writes it, to the module the page imports
from and the exported class it imports:

```json
{
  "customBlocks": {
    "StarRating": { "import": "../blocks/star-rating.component", "symbol": "StarRatingComponent" }
  }
}
```

The page imports each mapped class once and lists it in its component `imports`, ordered by class
name. `import` is written verbatim into `src/app/pages/<view>.component.ts`, so a relative specifier
resolves from there. The component's selector is the kebab-cased `customType`, as before.

A block's `@Block(props)` is parsed as JSON and becomes a field of the page, `blockProps1`,
`blockProps2`, … in template order, bound as `[props]="blockProps<N>"`. The component declares an
input named `props`. A block without props gets no binding.

Generation now fails when a view has a CUSTOM block whose `customType` has no entry, that declares
no `customType`, or whose props are not valid JSON; the message names the view and the block's place
in it. It also fails when `customBlocks` maps one class name (`symbol`) from two different modules;
that message names the view, the class and both modules.

A LIST block's `<ul>` now holds `<li>` items: each child is wrapped in one, and a LIST bound to an
entity collection emits one `<li>` per row inside its `@for`. Authored text on a LIST is an item too.

**What to do.** Add a `customBlocks` entry for every `customType` your views use, give each
component an input named `props` if its block declares props, and regenerate (L1). A stylesheet or
test that selected a LIST child as a direct child of the `<ul>` now selects it inside the `<li>`.
**If you ran `exeris:detach` (L2),** the pages are yours and keep their markup.

### `exeris-codegen-ts`: `npm start` proxies the entity paths through `proxy.conf.js`

The scaffold of an app with a backend writes `proxy.conf.js` in place of `proxy.conf.json`, and
`package.json` starts `ng serve --proxy-config proxy.conf.js`. The emitted services call
`apiBasePath` followed by the entity path (`/orders` by default), and the single `/api` rule in
`proxy.conf.json` matched none of those requests, so `npm start` reached no backend.

`proxy.conf.js` has one rule per entity path, each forwarding to `http://localhost:8443`. An
entity's API path is also its page route, so every rule has a `bypass`: a request whose `Accept`
header includes `text/html` is a browser navigation, and the dev server answers it with
`index.html`. A deep link or a refresh on `/orders` loads the app, and the list page's `HttpClient`
call to `/orders` reaches the kernel application.

**What to do.** Both files are seeds, so a regeneration (L1) writes `proxy.conf.js` and keeps the
`package.json` and `proxy.conf.json` you have; the run says so when it writes the proxy beside a
kept `package.json`. Change the `start` script to `ng serve --proxy-config proxy.conf.js`, move
any change you made to `proxy.conf.json`, such as the target port, into `proxy.conf.js`, and delete
`proxy.conf.json`. The generator no longer owns it and does not delete it. `proxy.conf.js` is kept
on later runs too, so an entity added afterwards needs its rule added by hand, or the file deleted
so the next run writes it with every entity. **If you ran `exeris:detach` (L2),** the scaffold is
yours: adopt `proxy.conf.js` from a fresh generation if you want the bypass.

### `exeris-codegen-ts`: an `inCreate = false` field is editable in the edit form, and the relationship picker leaves out the edited record and reports a failed load

`Compatibility impact: breaking (ADR-092)`, for an entity with a `@Field(inCreate = false)` field
whose `inUpdate` is left `true`, and additive for a form with a relationship picker. TS only: the
Java side already reads `inCreate` and `inUpdate`.

The emitted `<Entity>FormComponent` changes in three ways:

- A field with `inCreate = false` and `inUpdate = true` (the `@Field` default, and what
  `validateOn = UPDATE` resolves to) has a control in edit mode only, inside
  `@if (editMode())`. Its form-model member is seeded from the loaded record, a
  `disabled(path.<name>, { when: () => !this.editMode() })` rule keeps a required one from
  blocking a create, the create payload lists the other members and leaves it out, and an edit
  sends it. Such a field used to have no control in either mode, so an edit always sent back the
  stored value. A field with `inCreate = false` and `inUpdate = false` still has no control.
- A picker for a `MANY_TO_ONE` to the entity itself (`Tag.parentId`) leaves out the option whose
  value is the edited record's id while the form edits.
- Each picker has a `<field>OptionsError` signal, and a failed options request shows its message
  after the select (`role="alert"`, `data-testid="options-error-<field>"`), worded by
  `httpErrorMessage` with the target's plural noun and the `load` action.

**What to do.** Regenerate (L1). A field that is meant to be set only by the server, and that
declares `@Field(inCreate = false)` alone, now gets an edit control and an edit sends the user's
value; declare `@Field(inCreate = false, inUpdate = false)`, or `readOnly = true`, to keep it out of
both forms. An end-to-end test that fills the create form is unaffected, since the new control is
not rendered there; one that fills the edit form sees one more field. **If you ran
`exeris:detach` (L2),** the component is yours and keeps its earlier shape.

### `exeris-codegen-ts`: `<Entity>Update` is the whole record, not a partial create DTO

`Compatibility impact: breaking (ADR-092)`, for code that calls a generated service's or store's
`update` with an object it builds itself.

The generated server's update is a full replacement. Its `PUT {base}/{id}` handler decodes the body
into the whole entity and checks it with the same rules as a create, and the repository's `UPDATE`
writes every domain column but the server-owned and the read-only ones, which keep their stored
value. A domain property the body leaves out is stored as null. 0.9.0 typed the body as
`Partial<<Entity>Create>`, so a call such as `update(id, { title })` compiled and nulled every other
column.

`<Entity>Update` is now the entity record without its key (the path carries it) and without the
fields the update does not take from the body: the server-owned fields, among them the owner of a
TENANT or UNIVERSE entity, and the `@Field(readOnly = true)` fields (the step "`<Entity>Update`
omits every field the server owns" lists them). A versioned
entity's update also requires the version, as in 0.9.0:

```ts
// a GLOBAL, unversioned entity
export type OrderUpdate = Omit<Order, 'id'>;
// a TENANT entity, versioned, that declares `version` as a Long
export type TicketUpdate = Omit<Ticket, 'id' | 'tenantId'> & { version: number | null };
```

`<Entity>UpdateSchema` follows it: `<Entity>Schema.omit({ id: true, … })`, with `.extend({ version })`
on a versioned entity, in place of `<Entity>CreateSchema.partial()`. Required fields are required,
and so is a UNIVERSE entity's shared scope; a read-only field is not part of the body. Peer DTOs (`peers/<peer>/…`)
follow the same rule.

The emitted edit form already sent the loaded record with the form's values over it, so the values
it sends are unchanged.

**What to do:** build an update body from the record you loaded, then change what you mean to
change: `service.update(id, { ...loaded, title })`. A call that passes only some fields fails to
compile when the entity has a required field it leaves out; where every field is optional it still
compiles, and still nulls what it leaves out, so check those calls by hand.
`<Entity>UpdateSchema.parse` now refuses a body without a required field.

### `exeris-codegen-ts`: the emitted model, views and store identify a row by the key `primaryKeyField` names, and always carry it

`Compatibility impact: breaking (ADR-104)`, for an application whose metadata sets
`systemFields.primaryKeyField` to a name other than `id`, and for code that reads the key of such an
entity's rows.

From 0.10.0 the emitted TypeScript identifies a row by the field `@ExerisDomain(primaryKeyField = …)`
names, and by `id` when the attribute is absent or blank, the same rule as the generated Java
([ADR-104](adr/ADR-104-declared-primary-key-uuid-only.md)). For `primaryKeyField = "invoiceNo"`:

- the entity type carries the key as `invoiceNo?: string`, and `InvoiceCreate`,
  `InvoiceCreateSchema`, `InvoiceUpdate` (`Omit<Invoice, 'invoiceNo'>`) and `InvoiceUpdateSchema`
  leave it out;
- the list tracks, links and deletes by `item.invoiceNo`, the detail view's system panel and title
  read `entity()?.invoiceNo`, the form dispatches its update on `current.invoiceNo`, and the store
  matches `e.invoiceNo === id` in its lookups, updates and deletes;
- a `@View` collection bound to the entity is tracked by `invoiceNo`;
- a foreign-key `<select>` into the entity is valued by `invoiceNo`. A form whose selects point at
  targets with different keys passes each target's key to its `pickerOptions` helper.

The route variable stays `:id` (`/invoices/:id`, `/invoices/:id/edit`), and so do the service's and
the store's `findById(id)`, `update(id, …)`, `delete(id)` and `loadById(id)`: they name the URL
segment, which carries the key's value. An entity that does not set `primaryKeyField` regenerates
byte-identically.

The entity type and schema now always carry the key. The processor records an entity's own fields
only, so an entity whose key is inherited from a superclass got a model without it, and the emitted
list, detail, form and store failed `ng build` with `TS2339: Property 'id' does not exist`. The key
is now the model's first property, an optional UUID string like a declared one, whether or not the
metadata lists it.

**What to do.** Regenerate. Code of your own that reads the key of a renamed-key entity's rows as
`row.id` reads the named property instead; a URL you build from such a row takes its value, as in
`['/invoices', invoice.invoiceNo]`. The Java side of the same change, with the two new processor
refusals, is in the Maven step for `primaryKeyField`.

### `exeris-codegen-ts`: `<Entity>Update` omits every field the server owns

`Compatibility impact: breaking (ADR-090)`, for code that calls a generated service's or
store's `update` with an object it builds itself and sets one of the omitted properties.

A field marked `@Field(readOnly = true)` is one the client does not set (ADR-090 Amendment 2): a
`PUT` leaves its stored value as it is and the response carries it, while an action whose entity
method changes it still stores the change. `<Entity>Update` and `<Entity>UpdateSchema` leave out the
read-only fields as they leave out the server-owned ones. A read-only field that plays a system
role keeps that role's rule: a read-only version is still required, and a read-only shared scope is
still sent.

The generated server's `PUT {base}/{id}` never writes these columns from the body, and its response
carries the stored values (ADR-090 Amendment 1): the key, the owner of a TENANT or UNIVERSE entity,
`createdAt`, `createdBy`, `updatedBy`, the soft-delete flag, `deletedAt` and `deletedBy`, and every
field a `systemFields` role names, under the name the block gives it. The server sets `updatedAt` and
the version itself. `<Entity>Update` and `<Entity>UpdateSchema` now leave all of them out, the
properties the Java `<Entity>UpdateDto` leaves out. A versioned entity's update still requires the
version, the value the edit was loaded at, and a UNIVERSE entity's shared scope stays, because the
update writes it from the body.

```ts
// an audited, soft-delete, versioned TENANT entity
export type TicketUpdate = Omit<Ticket, 'id' | 'tenantId' | 'createdAt' | 'createdBy' | 'deleted' | 'deletedAt' | 'deletedBy' | 'updatedAt' | 'updatedBy'> & { version: number | null };
```

`<Entity>UpdateSchema` omits the same keys. The emitted edit form builds its request from the loaded
record with those properties taken out, so the request no longer carries them either; the form
offers no control for a read-only field.

A soft-delete entity's `PUT` to a row that is soft-deleted answers `404`, or `409` when the entity is
versioned, as a read of that row does.

**What to do:** where you build an update body from a loaded record, take the omitted properties out
of it before the call; the same holds for a read-only field. TypeScript refuses a literal that names one, but an object with those
properties arriving through a spread still compiles, and the server ignores them:
`const { id, createdAt, ...rest } = loaded; service.update(id, { ...rest, title })`. A call that
sets one of them in a literal fails to compile; remove the property.

### `exeris-codegen-ts`: the create and update types follow the Java bodies

`Compatibility impact: breaking (ADR-090)`, for code that builds a `<Entity>Update` that names an
`inUpdate = false` property, or a `<Entity>Create` that names a property the create type used to
carry or to drop.

The generated server's `PUT` treats a field marked `@Field(inUpdate = false)` as it treats a
read-only one: the stored value stays and the response carries it (ADR-090 Amendment 3).
`<Entity>Update` and `<Entity>UpdateSchema` leave the field out, and the emitted edit form leaves it
out of the request: its control, disabled while the form edits, is taken out of the values the body
is built from. An action whose entity method changes the field still stores the change.

The create body is the fields the server does not set (ADR-090 Amendment 4). `<Entity>Create` and
`<Entity>CreateSchema` list the properties the Java `<Entity>CreateDto` lists: every declared field
except

- the key, the owner of a TENANT or UNIVERSE entity and a UNIVERSE entity's shared scope;
- the audit stamps of an audited entity, the version of a versioned one and the soft-delete fields
  of a soft-delete one, under the names the entity's `systemFields` block gives them;
- every name a `systemFields` block declares, whatever the entity's data scope;
- the read-only fields and the fields marked `inCreate = false`.

`<Entity>CreateSchema` omitted only the system-role names, so it listed a read-only or
`inCreate = false` field the `<Entity>Create` type already left out. A field named `active`,
`onboardingStatus`, `onboardingStartedAt`, `onboardingCompletedAt`, `hierarchyLevel` or
`parentTenantId` is in `<Entity>Create` like any other declared field that plays no role; the type
no longer drops it by name.

A versioned entity that declares no version field gets an optional `version` (or the name
`systemFields.versionField` gives it) on `<Entity>` and `<Entity>Schema`, and an audited one that
declares no stamps gets optional `createdAt` and `updatedAt` (under the names the block gives them),
the properties the Java entity schema lists. `<Entity>Update` still requires the version and leaves
the stamps out; `<Entity>Create` carries none of them.

**What to do:** remove an `inUpdate = false` property from an update body you build, and read it from
the response. Where you build a `<Entity>Create` with a field that is now a property of no create
body, remove it, and set a field that plays a system role through the server. A `<Entity>Create`
that named a field only because it is called `active` or `hierarchyLevel` still compiles. TypeScript
refuses an update literal that names an omitted property, but an object arriving through a spread
still compiles and the server ignores the property.

### `exeris-codegen-ts`: the event bus takes its endpoint from the consumer

`Compatibility impact: breaking (ADR-044)`, for code that imports `EventBusService`, `DomainEvent` or
an `<Entity>EventHandler` from the generated tree.

`EventBusService` used to open an `EventSource` on `/api/v1/events/stream`, a path no generated
server route serves: a feed across every entity and every tenant is not generated (ADR-044
Amendment 2). The service now connects to the URL the new `eventBusEndpoint` configuration key names,
and without the key the event surface is not emitted: no `events/event-bus.service.ts`, no
`events/<entity>.events.ts` (each handler injects the bus), and none of their exports in the app
barrel. No emitted file contains the old path.

**What to do:** where the app uses the bus or an event handler, set `eventBusEndpoint` in
`exeris-codegen.json` to the URL of the feed your server runs, then regenerate:

```json
{ "eventBusEndpoint": "/orders/events" }
```

The key is file-only; it has no CLI flag. An app that never imported the bus needs no change: its
regeneration removes the files it never used. A
single entity's live view is the generated `<entity>.stream.ts` client.

### `exeris-codegen-ts`: a streaming action on a tenant-partitioned entity gets its stream client

`Compatibility impact: additive`.

A streaming action (`@Action(streaming = true)`) on a tenant-partitioned entity (`dataScope`
`TENANT` or `UNIVERSE`, or the deprecated `tenantScoped: true`) had no front-end entry point: no
stream client and no service method. The per-action stream route now runs a tenant guard, reads the
row through row-level security before the stream opens and filters the events by stream id
(ADR-044 Amendment 2), so the regeneration emits `src/app/services/<entity>.action-streams.ts` and
its export in `services/action-streams.index.ts` for such an entity, in the shape a `GLOBAL`
entity's client has. The streaming action still has no service method.

Until a route policy binds a requirement that is not permit-all, the server binds no storage
context for the stream, and the tenant guard answers the stream with a `stream-error` frame (status
500). The client is correct; the stream opens usefully once route authorization binds that context.

The live view (`<entity>.stream.ts`) and the spectate stream stay `GLOBAL`-only: the events they
forward carry no isolation key.

**What to do:** nothing. An app that wrote its own client for such an action can switch to the
generated one.

### `exeris-codegen-ts`: an absent `inCreate` or `inUpdate` reads as false

`Compatibility impact: breaking (ADR-090)`, for code that builds a `<Entity>Create` that names a
`@Field(inCreate = false)` property, or a `<Entity>Update` that names a `@Field(inUpdate = false)`
property, of an entity read from processor metadata.

The processor's metadata omits a `false` flag, so a field marked `inCreate = false` or
`inUpdate = false` reached the TypeScript generators as a field without the key, which they read as
`true` (ADR-090 Amendment 5). The generated `<Entity>Create`, `<Entity>CreateSchema` and the create
form offered the `inCreate = false` field, and `<Entity>Update`, `<Entity>UpdateSchema` and the edit
form's request offered the `inUpdate = false` one, although the Java bodies leave them out. They now
leave them out. The Java output is unchanged.

A hand-written metadata file, for the generators or for `exeris:generate`, reads a field without the
keys as left out of both bodies in the Java and the TypeScript emitters alike: name
`"inCreate": true, "inUpdate": true` for a field the bodies offer.

**What to do:** remove an `inCreate = false` property from a create body you build, and an
`inUpdate = false` property from an update body. Where a metadata file is written by hand, add
`"inCreate": true, "inUpdate": true` to each field the create and update bodies offer.

### `exeris-codegen-ts`: the error message names a still-referenced delete and a missing related record

`Compatibility impact: additive`, for an app that shows the generated `httpErrorMessage` text.

The generated server answers a delete of a row other rows still reference with `409`, and a write
whose relationship names a row that does not exist with `422`
([ADR-076, Amendment 1](adr/ADR-076-write-rejection-status.md)). `core/http-error.ts` now says
so: a `409` on a delete reads "… is still referenced by other records. Remove or change them first."
instead of the version-conflict text, and a `422` reads "… refers to a related record that does not
exist." in place of the generic "(status 422)". The helper still reads no response body.

**What to do:** nothing; regenerate to pick up the wording. A test of your own that pinned the old
text for these statuses needs the new one.

---

## Reference

- [ADR-015 — Codegen emission strategy](adr/ADR-015-codegen-emission-strategy.md)
- ADR-015 Amendment 1 — switch to Palantir's JavaPoet fork (same document)
- [ADR-034 link stub — `KernelWebClient` facade rename](adr/ADR-034.link.md) (authoritative copy kernel-side)
- [ADR-059 link stub — `DataScope` supersedes `tenantScoped`](adr/ADR-059.link.md) (authoritative copy SDK-side)
- [ADR-070 — Open the generated composition root: `RuntimeComponents`](adr/ADR-070-generated-composition-root-seam.md)
- [ADR-075 — The generated event publisher is invoked from the generated handler](adr/ADR-075-generated-event-publisher-caller.md)
- [ADR-076 — A write against a row that is not there answers 404, not 500](adr/ADR-076-write-rejection-status.md)
- [ADR-078 — The build fails when the generated application has no driver to run on](adr/ADR-078-runtime-driver-gate.md)
- [ADR-079 — The emitted OpenAPI describes no authentication](adr/ADR-079-emitted-openapi-authentication-claim.md)
- [ADR-091 — Publish an opt-in application starter, so a consumer does not hand-write its build](adr/ADR-091-opt-in-application-starter.md)
- [ADR-093 — Emitted forms are Angular Signal Forms](adr/ADR-093-emitted-forms-are-signal-forms.md)

## 0.11.0 train — regeneration deltas

### `exeris-app-bom` pins SDK 0.13.0 and kernel 0.13.0

`exeris.sdk.version` and `exeris.kernel.version` in `exeris-app-bom` are `0.13.0`, the versions this
release's suites ran against. An application on `exeris-app-parent` or importing the BOM moves to
both on its next build.

After regenerating, every `exeris-metadata/<entity>.json` writes both `inCreate` and `inUpdate`
on every field, a `false` included, and its `schemaVersion` is `0.13.0`. The generated code does not
change for either: both loaders already read an absent flag as `false`.

The SDK's `pluralName()` counts an uppercase vowel before a trailing `y` as a vowel, so an entity
named like `Ay` without an explicit `path` is served under `/ays`, where it was `/aies`. The
generated frontend follows it.

Kernel 0.13.0 asks an `HttpRoutePolicy` about a request's path without its query string, and about
a `HEAD` request as the `GET` route that serves it. An application that binds its own policy and
matched on a query string, or on `HEAD`, adjusts that policy.

Kernel 0.13.0 refuses an event published under a tenant's bound storage context unless that tenant's
isolation key is registered with the event engine (`EX-EVENT-6009`, reason
`unregistered-isolation-key`). The generated publishers publish under the request's context, so an
application with a `TENANT` entity that publishes events registers every tenant key before the first
request is served, with an ordinal it keeps for the life of the deployment, for example in its
`RuntimeComponents` subclass, which runs inside the boot scope:

```java
@Override
public HttpHandler decorate(HttpRouter router) {
    IsolationKeyRegistry isolation = KernelProviders.eventEngine().isolationRegistry();
    isolation.register(IsolationKeySpec.of(tenantKey, ordinal));
    return super.decorate(router);
}
```

Without it, a generated `@Action` that publishes answers 500 for every tenant-bound request, and a
streaming one sends a `stream-error` frame. The kernel's `MIGRATION.md` (0.12.x → 0.13) has the full
step.

### An entity's static and transient fields are not entity fields

The processor skips an `@ExerisDomain` class's `static` and `transient` fields, so a constant such
as `public static final String CHARGING = "CHARGING";` reaches neither the metadata nor the migration,
DTOs, OpenAPI or TypeScript model. Before, it became a column, and the generated repository called
accessors that did not exist, so the application did not compile. `@Field` on such a field is
reported as warning `EXT-PROC-1108` and has no effect.

After regenerating, a migration, DTO or TypeScript model that carried such a field no longer does. A
field meant to be persisted is declared as an instance field without `transient`.

### The Java writer refuses an output path outside the output directory

`exeris-codegen-core`'s `OutputWriter` resolves every file it writes, claims or prunes against the
output directory and refuses one that lands outside it. A package name with an empty, `.` or `..`
segment or a path separator, and a class name with a path separator, are refused before anything is
written; the build fails with an `IOException` naming the path. An empty package name is the
default package and writes at the output root, as before.

Metadata written by the annotation processor holds Java identifiers and is unaffected. Metadata
authored by hand or by another tool uses Java identifiers for entity and package names.

### A parameter of an `@Action` method without `@ActionParam` or `@QueryParam` is refused

The processor refuses a parameter of an `@Action` method that carries neither `@ActionParam` nor
`@QueryParam`, with the compile error `EXT-PROC-1020` naming the entity, the method and the parameter.
Before, an unannotated parameter was dropped: the generated handler called the method with fewer
arguments, and the application either failed to compile or called another overload with fewer
parameters, without a warning.

Annotate every parameter of an `@Action` method with `@ActionParam(label = "...")` to bind it from the
request body, or with `@QueryParam("key")` to bind it from the request query string. A zero-argument
`@Action` that delegated to an unannotated overload to work around the drop can call it with
annotated parameters instead.

### Field-level `@PrimaryKey` names the entity's primary key

The annotation processor reads the field-level `@PrimaryKey` marker into
`SystemFieldsMetadata.primaryKeyField`, matching the SDK's source-model reader. Until 0.11.0 the
marker had no effect on emitted code and `-Aexeris.strict` reported it as unread.

#### Refused strategies

The marker accepts `strategy = Strategy.UUID` (the default) and `Strategy.UUID_DATABASE`. The
strategies `SEQUENCE`, `IDENTITY` and `NONE` are refused at build time with the compile error
`EXT-PROC-1021`, naming the entity, the field and the strategy. All primary keys in the Exeris
ecosystem are UUIDs ([ADR-104](adr/ADR-104-declared-primary-key-uuid-only.md)).

#### Unintended key renames

A project that annotated a field with `@PrimaryKey` before 0.11.0 while relying on an `id` field, or
on a field other than the intended key, now has that annotated field resolved as the entity's
primary key. Check the generated metadata (`target/classes/exeris-metadata/<Entity>.json`) or the
`CREATE TABLE` migration to confirm the effective key matches the intended column. If an entity
declares both a marked key and a field `id`, the processor refuses the declaration with `EXT-PROC-1019`.

### The metadata carries `graph.properties` and `ui.groups`

The processor reads `@GraphProperty` (on fields of a `@Graph` type) into `graphMetadata.properties`,
`[]` when the type declares none, and `@UIGroup` into `uiMetadata.groups`, in the shape the SDK 0.13
reader reads. `-Aexeris.strict` reports neither as unread; it reports `@UIGroup.columns`,
`cssClass` and `visibleWhen` as having no effect.

After regenerating, `target/classes/exeris-metadata/<Entity>.json` carries the two lists. No
generated Java or TypeScript file changes: the graph sync and the generated forms read them in
later 0.11.0 rows.

### Generated tenant policy raises on absent tenant and pins shared scope on write

Regenerating the application emits a forward Flyway migration for each tenant-partitioned table
(`KernelTenantPolicyMigrationGenerator`): `V5<nnnnnn>__tenant_policy_<table>.sql`.
A `GLOBAL` entity gets no such file, and on H2, where the migrations' row-level security does not run,
nothing changes.

The initial CREATE table migration (`V1...` or `V2...`) remains byte-identical, so databases that have
already applied it do not suffer Flyway checksum verification errors. On application startup, Flyway
applies the tier 5 migration forward:

1. **Absent tenant raises instead of returning empty results:** The tenant policy's `USING` and
   `WITH CHECK` expressions drop `NULLIF`, using the unguarded cast
   `current_setting('exeris.tenant_id', true)::uuid`. When a connection executes without a tenant
   bound to the session, the kernel publishes `exeris.tenant_id` as `''`. The unguarded `::uuid`
   cast raises PostgreSQL error `22P02` (`invalid input syntax for type uuid: ""`), which the kernel
   reports as `EX-PERS-5003`. Unbound reads fail closed and loudly instead of silently returning an
   empty result (kernel ADR-012 §4c.3).
2. **Write check pins the shared-scope tag:** For `@ExerisDomain(dataScope = UNIVERSE)` tables
   carrying a `@SharedScope` column, `WITH CHECK` also pins the tag:
   - On `UUID` scope columns: `AND (shared_scope IS NULL OR shared_scope = NULLIF(current_setting('exeris.shared_scope', true), '')::uuid)`
   - On `TEXT`/`VARCHAR` scope columns: `AND COALESCE(shared_scope, '') IN ('', current_setting('exeris.shared_scope', true))`
   An `INSERT` or `UPDATE` tagging a scope the session does not publish is refused by PostgreSQL with
   SQLSTATE `42501` (`insufficient_privilege`). Un-sharing a row (`NULL` or `''`) remains admitted
   (kernel ADR-012 §4c.2).

The forward `V5...` migration is generated under `src/main/generated/`, committed with the rest of
the tree, and applied by Flyway at boot; no hand-written SQL is needed.

Code that reads a tenant-partitioned table with no tenant bound, such as a scheduled job that ran
outside a request, got an empty result before and gets `EX-PERS-5003` after the migration. Bind the
tenant's `StorageContext` around that work, or read the rows it needs through a request that carries
the tenant.

### `exeris-app-bom` pins SDK 0.13.2 and kernel 0.13.1

`exeris.sdk.version` in `exeris-app-bom` is `0.13.2` and `exeris.kernel.version` is `0.13.1`. Neither
release changes an SPI type or the shape of the metadata, so regenerating changes no generated file.

Kernel 0.13.1's Community security provider reads its verification keys from configuration:
`security.jwks.uri`, `security.jwt.issuer` and `security.jwt.audience`, all three or none. On kernel
0.13.0 the Community provider held no key, so every route the generated route policy marks as
requiring identity answered `401` for every token. An application on the Community driver whose
routes demand identity sets the three keys; with none set it keeps denying every token, and any
other combination fails the boot with `EX-BOOT-0002`. The kernel's `docs/subsystems/security.md`
describes the keys.

### A `@QueryParam` action parameter is read from the query string

A parameter of a respond-once `@Action` method that carries `@QueryParam` is bound from the request's
query string, under its query key (the annotation's `value`, else the parameter's name), and
converted to its declared type. A missing required value, or one that does not convert, answers
`400`; `required` and `defaultValue` are honoured. An action whose parameters all carry `@QueryParam`
decodes no request body. The generated OpenAPI document declares each such parameter `in: query`.

Two shapes are refused at compile time:

- a `@QueryParam` parameter whose type has no conversion from text (`EXT-PROC-1022`). Accepted types
  are the primitives and their boxes, `String`, `BigDecimal`, `UUID`, `LocalDate`, `LocalDateTime`,
  `Instant`, `OffsetDateTime` and enums; a collection or another type is bound from the body with
  `@ActionParam` alone;
- a `@QueryParam` parameter on an `@Action(streaming = true)` method (`EXT-PROC-1023`): a streaming
  action reads its parameters from the request body only.

A parameter that already carried both `@ActionParam` and `@QueryParam` was bound from the request
body, because `@QueryParam` was not read. After regenerating it is bound from the query string: the
generated handler reads it there, the OpenAPI document declares it `in: query`, and the TypeScript
client sends it as a query parameter. A caller that posts it in the body, rather than through the
generated client, moves it to the query string, or drops `@QueryParam` to keep it in the body.

`@ActionParam(name)` must be a Java name (`EXT-PROC-1024`), because the generated record, handler and
client use it as an identifier.

### The metadata carries each action's label as its `displayName`

The processor writes `@Action.label` into the action's `displayName`, as the SDK's source-model reader
reads it. After regenerating, every action in `target/classes/exeris-metadata/<Entity>.json` carries
`displayName`. No generated Java or TypeScript file changes: the emitted action controls are labelled
from the action's name.

### The metadata carries each action's return type as `resultType`

The processor extracts each `@Action` method's return type into `ActionMetadata.resultType`, matching
the shape the SDK's source-model reader extracts (fully qualified, nested types joined by `.`, generic
arguments joined by `,` with no space, primitives as keywords, `void` for void, type variables by
simple name, and type-use annotations stripped).

After regenerating, every action in `target/classes/exeris-metadata/<Entity>.json` carries `resultType`.
No generated Java or TypeScript file changes: the action route continues answering with the updated
aggregate on both sides.

### Generated handler tests for actions, versioning, and soft delete

When test generation is enabled (`-Dexeris.tests=true`), generated `{E}HandlerTest` suites include test cases covering:
- `@Action` routes: respond-once success (200 OK with updated entity), missing aggregate row (404 Not Found), undecodable request body (400 Bad Request), version conflict on versioned entities (409 Conflict), and missing required query parameter (400 Bad Request).
- Versioned entities: stale update requests (`PUT`) answering 409 Conflict.
- Soft-delete entities: read and update requests on soft-deleted rows answering 404 Not Found, and exclusion of soft-deleted rows from list queries.

Applications with test generation disabled (the default) are unaffected. Applications with test generation enabled will see additional test cases executed in their test phase.

### Graph sync emits edge direction and weight, and node properties

The processor writes the eight `GraphEdgeMetadata` components SDK 0.13 adds, each only when the
source declares it. A field may now carry more than one `@GraphEdge`: each edge is named after the
field and its relation type (`relatedId` + `SIMILAR_TO` → `relatedIdSimilarTo`) and shares the
field. `EXT-PROC-1013`, which refused that declaration, is retired: the constant
`DiagnosticId.GRAPH_EDGE_REPEATED_ON_FIELD` leaves `exeris-diagnostics`, and the number is never
allocated again. Code that referenced the constant drops the reference; there is no replacement.

A regenerated `*GraphSync`:

- declares a `GraphEdgeDescriptor` with the edge's direction, `bidirectional` flag and static
  weight when any of them is declared, and the `create(...)` form otherwise;
- passes the `weightField` value as the `upsertEdge` weight, else the static weight, else `1.0`;
- on an entity with `@GraphProperty` fields, lists their names in `NODE_DESCRIPTOR` and passes their
  values to `upsertNode` as a UTF-8 JSON object in a buffer from a `MemoryAllocator`. Its
  constructor takes that allocator as a second argument:

```java
new ArticleGraphSync(graphEngine, allocator)
```

An entity without `@GraphProperty` keeps the one-argument constructor and passes `null` properties.

### Sagas: the compensation hook takes the declared name, step order is checked, triggers are read

**Compensation.** The generated saga flow names each step's compensation hook after
`@SagaStep.compensation` and registers it: `builder.step("reserveStock", this::reserveStock,
this::releaseStock)` with `protected FlowOutcome releaseStock(FlowContext context)`, where it emitted a
`compensateReserveStock` stub. A subclass that overrode `compensate<Step>` renames its override to the
declared name. The `@Saga` host type must declare that method, with no parameter or one `FlowContext`
parameter; otherwise `javac` fails with `EXT-PROC-1025`. Two steps may name one compensation method,
which is emitted once and registered for both; a compensation naming a step fails with `EXT-PROC-1029`.

**Step order.** `@SagaStep.order` runs 1..N without a gap, and a value is shared only by steps that are
all `parallel = true`. A saga numbered from 0 fails with `EXT-PROC-1028`, a gap with `EXT-PROC-1027`, and
a shared order among sequential steps with `EXT-PROC-1026`. Renumber from 1.

**Trigger.** `@Saga.trigger` is written to `SagaMetadata.trigger` (type by constant name, `schedule`,
`source`/`sourceName`, `topic`). The deprecated constants `SCHEDULE`, `HTTP` and `COMMAND` are read as
`SCHEDULED`, `API` and `MANUAL` with the warning `EXT-PROC-1109`. No emitter reads the trigger yet, and
`-Aexeris.strict` reports it, together with the seven `@Saga` compensation attributes that are now written
to `SagaMetadata` and read by no emitter.

**Retries and timeout.** A declared `maxRetries = 0` emits `MAX_RETRIES = 0`, where it emitted 3. A
`@Saga` without `timeout` keeps the SDK default `PT30M`.

### `@Schedule` is refused at build time

The processor refuses `@Schedule`, on whatever element it is declared, with the compile error `EXT-PROC-1030`.
At 1.0 the kernel issues no service principal (kernel ADR-057 Amendment A1), so a declared background
job is refused whatever its action requires: with no principal bound, role and permission requirements
cannot be satisfied. A source with `@Schedule` no longer compiles.

Remove `@Schedule`. Schedule the work outside the generated application (for example
via an external scheduler or orchestrator) until the kernel issues a service principal.

### The metadata carries `navMenu` and `tabs`

The processor reads `@NavMenu` (on an entity class) into `DomainMetadata.navMenu` and `@Tab` (on
entity fields) into `uiMetadata.tabs`, matching the SDK 0.13 reader. Both leave the unread pass of
`-Aexeris.strict`; unconsumed attributes are reported as having no effect.

After regenerating, `target/classes/exeris-metadata/<Entity>.json` carries the two facets. No Java
output changes.

### Declared route access becomes the generated route policy

The processor writes `@RouteAccess` and `permissions`, on the entity and on each action, into the
metadata, and the generated `GeneratedRoutePolicy` compiles them into the kernel route policy
(ADR-105). Every route of an entity carries the entity's requirement; an action that declares its
own replaces it on that action's route:

| The entity or action declares | The route requires |
| --- | --- |
| `@RouteAccess(PUBLIC)` | nothing (`permitAll()`) |
| a non-empty `permissions` | an identity holding any one of them |
| `@RouteAccess(AUTHENTICATED)`, no `permissions` | an identity |
| nothing, and neither does its entity | whatever `Application.unmatchedRoutes()` answers, `permitAll()` unless overridden |

An application that declares no access anywhere regenerates byte-identically and every route stays
public. Once a route demands an identity, `Application.subsystems()` lists `security`, and a
request without a valid bearer token answers `401` on it (`403` when the token lacks the scopes).
Without a security provider on the classpath such a route answers `401` to everyone: add the kernel
security provider, `eu.exeris:exeris-kernel-community` in the open-core tree, and configure
`security.jwks.uri`, `security.jwt.issuer` and `security.jwt.audience`.

A route the application adds in `configureRoutes` and that a generated template also matches is
answered by the generated row unless `applicationPolicy()` answers for it first.

Under `-Aexeris.strict`, `@RouteAccess` and the `permissions` attributes no longer report as having
no effect.

### `@Blob` is extracted into domain metadata

The processor extracts `@Blob` (`eu.exeris.sdk.annotation.Blob`) on entity fields into
`FieldMetadata.blob()` (`BlobMetadata`), matching the SDK reader (ADR-042). A `@Blob` field is
admitted into metadata whether or not it carries `@Field`, recording its optional `container`
(blank normalised to `null`) and declared `contentTypes` in declaration order. Dedicated routes
for `@Blob` fields arrive in the same release (ADR-108).

Two invalid declarations are now refused at build time:

- `EXT-PROC-1031`: `@Blob` on a field of an entity whose `dataScope` is `GLOBAL` (SDK ADR-072
  obligation 30). Global scope leaves `StorageContext.isolationKey` empty, and the kernel blob
  store terminally denies blob operations without an isolation key. To fix, declare
  `dataScope = TENANT` or `UNIVERSE` on the entity, or remove `@Blob` from the field.
- `EXT-PROC-1032`: `@Blob` on a field whose type is not `eu.exeris.kernel.spi.storage.blob.BlobRef`.
  The generated application serves `@Blob` fields on dedicated routes backed by the kernel blob
  store. To fix, declare `private BlobRef <fieldName>;` on the field, or remove `@Blob`.

Under `-Aexeris.strict`, `@Blob` no longer reports as an inert or unread annotation.

**Where it applies.** Only to sources that declare `@Blob`; every other entity extracts exactly as
before. **What breaks.** A build whose `@Blob` sits on a `GLOBAL` entity or on a field of another
type, which compiled before because the annotation was inert, now fails with one of the two errors
above. Fix the declaration as each error says. The bytes of a field that was a column before are
not migrated: the generated application no longer stores them in the row (see
[A `@Blob` field is served on its own routes and is no longer a column](#a-blob-field-is-served-on-its-own-routes-and-is-no-longer-a-column)).

### A `@Blob` field is served on its own routes and is no longer a column

A field whose metadata carries the `@Blob` facet, declared as the kernel's `BlobRef`, keeps its
bytes in the kernel's blob store (ADR-108). For each such field `f` of an entity at `{base}` the
generated application serves:

| Route | Answers |
| --- | --- |
| `PUT {base}/{id}/blobs/f` | stores the raw body under its `Content-Type`: `204`; `400` for an empty body, `415` for a media type outside a non-empty `contentTypes`, `404` for an absent row |
| `GET {base}/{id}/blobs/f` | the stored bytes with their stored `Content-Type`; `404` for an absent row or object |
| `HEAD {base}/{id}/blobs/f` | no body, the stored object's `Content-Type` and `Content-Length`; `404` as for `GET` |
| `DELETE {base}/{id}/blobs/f` | `204` whether or not an object was stored; `404` for an absent row |

The object's key is `<id>/f` in the field's `@Blob.container`, or in the entity's table name when
none is declared, so a second upload replaces the first. A hard delete of the row deletes its
objects afterwards, logging a failed object delete at warning level without failing the request; a
soft delete keeps them. Every route carries the entity's route requirement.

This is breaking for an entity that already declared such a field:

- The field is no column. The generated migration, repository, finders, list filters and sort
  properties leave it out; a table created by an earlier migration keeps its column, which nothing
  reads or writes any more. Drop it with a migration of your own when you are ready.
- The field is out of the create and update bodies and their OpenAPI schemas. A value a body names
  is reset to `null` before the service sees it, and the entity's JSON always carries the field as
  `null`; read the descriptor with `HEAD` on the field's route.
- `<Entity>Handler` takes a `BlobStore` as its last constructor argument, and
  `RuntimeComponents.create<Entity>Handler()` passes `KernelProviders.BLOB_STORE.get()`, which
  `COMPOSITION_SCOPES` lists. An override of that factory passes a store too.
- `Application.subsystems()` lists `storage`, and `exeris:verify-runtime` requires a
  `BlobStorageProvider`. Configure `storage.blob.provider` (and `storage.blob.location`): without a
  provider the kernel binds no store and the composition fails at boot. The open-core drivers are in
  `eu.exeris:exeris-kernel-community`.

Uploads are bounded by the kernel's `maxRequestBodyBytes`; there is no multipart and no signed-URL
redirect. An application without a `@Blob` field regenerates byte-identically.

### The OpenAPI document declares bearer security on the routes that demand an identity

The emitted `openapi/<entity>-api.yaml` states the requirement the generated `GeneratedRoutePolicy`
binds for each route (ADR-079 Amendment 2, ADR-105). An operation whose route demands an identity
carries its own `security`, and its response set gains the statuses the kernel answers at the edge,
before the handler runs:

| The route requires | `security` on the operation | Added responses |
| --- | --- | --- |
| an identity (`@RouteAccess(AUTHENTICATED)`) | `[{ bearerAuth: [] }]` | `401` |
| any one of `permissions` `s1`, …, `sn` | `[{ bearerAuth: [s1] }, …, { bearerAuth: [sn] }]`, in declaration order | `401`, `403` |
| nothing (`@RouteAccess(PUBLIC)`), or no declaration | none | none |

An action route, streaming or not, takes its action's declaration when it has one, and its
entity's otherwise; the collection, item, `@Blob` field, live-view and spectate routes take the
entity's. Neither added response has a
body. A document with such an operation declares
`components.securitySchemes.bearerAuth: { type: http, scheme: bearer }`; no document sets a
root-level `security`.

This applies only to an application that declares access. One that declares none regenerates a
byte-identical document, and every operation stays unauthenticated.

For a consumer of the document, a client generator fed it sends an `Authorization: Bearer`
header on the secured operations and on no other, and a scoped operation's alternatives read as
"any one of these scopes", which is what the policy enforces. A tool that treated the document as
having no security, or that reads only a root-level `security`, sees the requirements on the
operations instead.

### An entity outside a `.domain` package, or without an accessor the generated code calls, is refused at build time

The generated application places an entity's repository, service, handler and event types in
sibling packages it derives by replacing the trailing `.domain` of the entity's package, and it
calls JavaBean accessors on the entity to bind, read, reset and validate its fields. Both were
assumed and never checked: an entity outside a `.domain` package failed generation with an
unidentified exception after the per-entity files were written, and a missing accessor surfaced as
a compile error in the generated sources. The processor now refuses both on the declaration:

- `EXT-PROC-1033`: an `@ExerisDomain` entity whose package does not end in `.domain`. To fix, move
  the entity into a package ending in `.domain`, such as `com.shop.order.domain`.
- `EXT-PROC-1034`: an `@ExerisDomain` entity without a public instance accessor the generated
  application calls. Every column needs a getter and a setter: the primary key, every field that
  is a column, and the owning tenant (`TENANT` and `UNIVERSE`), audit times, soft-delete flag and
  version the entity enables, whether or not it declares them as fields. A primitive `boolean`
  field and the soft-delete flag read as `is<Name>()`. A `@Blob` field needs a setter only, and a
  static or transient field needs nothing. The error sits on the field, or on the type when the
  entity declares no field for the property, and names the methods to add.

The code-generation pipeline refuses metadata whose package does not end in `.domain` with the same
`EXT-PROC-1033` before it writes anything, so `exeris:generate` and the `exeris-codegen-cli` jar
leave the generated tree as it was.

A build whose metadata feeds no generated kernel application, such as a conformance kit, passes
`-Aexeris.metadataOnly=true` to `javac`, which skips both refusals; the metadata written is the
same either way.

**Where it applies.** To every `@ExerisDomain` entity. **What breaks.** A build whose entity sits
outside a `.domain` package, which could not generate before, now fails at compile time with
`EXT-PROC-1033`. A build whose entity lacks an accessor, whose generated sources did not compile
before, now fails with `EXT-PROC-1034` on the entity instead. Lombok's `@Getter`, `@Setter`,
`@Data` and `@Value`, on the entity or on the field, count as the accessors they generate whichever
processor runs first; a non-`PUBLIC` access level, including `AccessLevel.NONE`, generates none the
check accepts, and `@Value` generates no setter. See [`docs/diagnostics.md`](diagnostics.md).

### A field typed as another entity is refused

The generated repository stores a reference to another entity as that entity's `UUID` key: an
explicit field such as `private UUID customerId;`, which `@Relationship(targetEntity =
Customer.class)` makes a foreign key (`customer_id`, constrained in the foreign-key migration). A
field typed as the referenced entity itself (`private Customer customer;`) has no column that holds
it. The repository emitted for such a field bound it with `toString()` and read it back with
`Customer.valueOf(String)`, which does not compile.

Code generation now refuses such a field with `EXT-GEN-3003` before it writes anything, the same
refusal an unstorable field type gets. The message names each field, the entity it references, and
the key field to declare instead:

```
com.shop.domain.Invoice.customer : com.shop.domain.Customer (a reference to the entity Customer,
which no column stores; hold its key instead: UUID customerId, with
@Relationship(targetEntity = Customer.class) for a foreign key)
```

A field is a reference when its type is an `@ExerisDomain` entity of the same build: by its
qualified name, or by its simple name when it is in the referencing entity's package. This applies
whether the field carries `@Relationship`, `@GraphEdge`, or neither. A `List` of entities has a
step of its own in this release: a `mappedBy` collection holds no column, and any other `List` of
entities is refused.

**Where it applies.** Only to entities that declare a field typed as another entity of the build,
or as themselves. Output for every other entity is byte-identical to the previous release.

**What breaks.** Nothing that compiled before. A build with such a field produced a generated tree
that `javac` rejected, and it now stops at code generation with the message above. To fix, replace
the field with the referenced entity's key:

```java
// before
@Relationship(targetEntity = Customer.class, displayField = "name",
        relationshipType = Relationship.RelationshipType.MANY_TO_ONE)
private Customer customer;

// after
@Relationship(targetEntity = Customer.class, displayField = "name",
        relationshipType = Relationship.RelationshipType.MANY_TO_ONE)
private UUID customerId;
```

The generated schema already named the column `customer_id` for both forms, so moving to the key
form does not rename it.

### `exeris-app-bom` pins SDK 0.13.3

`exeris.sdk.version` in `exeris-app-bom` is `0.13.3`; `exeris.kernel.version` stays `0.13.1`. SDK 0.13.3
changes no annotation, no SPI type and no metadata shape, so regenerating changes no generated file.

Its changes are in artefacts an application does not depend on. The `exeris-sdk-tck` corpus types its
`@Blob` fields `BlobRef`. The `exeris-sdk-examples` entities sit in `<scenario>.domain` packages and
declare JavaBean accessors, the layout EXT-PROC-1033 and EXT-PROC-1034 require of an entity a generated
application is built from, and reference another entity by its `UUID` key, which EXT-GEN-3003 requires.
The parity suite's `actionsAgree` compares each action's `displayName` as well; the processor writes it
from `@Action.label`, as the reader does, so the processor's binding of the kit passes unchanged.

### Graph sync synchronises edges, and a collection edge is a `List<UUID>`

A `@GraphEdge` field holds the key of the node it points at: a `UUID` for one edge, or a
`List<UUID>` for a collection edge. This is the same rule a reference follows elsewhere
(`EXT-GEN-3003`): the field holds the target's `UUID` key, not the target entity.

A regenerated `*GraphSync.syncToGraph(entity)` now synchronises each edge instead of only upserting
it. For each declared edge it:

1. reads the targets stored from the node along the edge's relation type, in one outgoing hop
   (`GraphSession.traverseBreadthFirst`). The hop is outgoing whatever direction the descriptor
   declares, because the sync writes every edge from source to target;
2. calls `deleteEdge` for each stored target the field no longer holds;
3. calls `upsertEdge` for each target it holds. For a `List<UUID>` that is one edge per distinct
   non-`null` key, in list order. Every element gets the edge's single weight: its `weightField`
   value, else its static weight, else `1.0`.

The same method serves a created and an updated entity, since a new node has no stored targets.
Edges of one entity that share a relation type are synchronised together, so a target that one of
them still holds is not deleted for another. `deleteFromGraph` is unchanged: `deleteNode` deletes
the node's edges with it.

**What changes in behaviour.** An update that changes a single edge's target now deletes the edge
to the old target. Before, the old edge stayed beside the new one. A field that is `null` now
deletes the edge it held. Before, the edge was left in place. Each edge sync costs one extra
traversal per relation type.

**What breaks.** Nothing that compiled before. A collection edge on a `List` of entities produced a
`*GraphSync` that `javac` rejected:

```java
@GraphEdge(type = "RELATED_TO", target = Product.class)
private List<Product> related;
```

Code generation now refuses it with `EXT-GEN-3003` before it writes anything, and names the field
to declare instead:

```
com.shop.domain.Product.related : java.util.List<com.shop.domain.Product> (a collection graph
edge to the entity Product, which no edge stores; hold the targets' keys instead: List<UUID>
relatedIds)
```

A `@GraphEdge` on a `List` of anything other than `UUID`, or on a single field that is not a
`UUID`, is refused the same way. To fix, hold the keys:

```java
@GraphEdge(type = "RELATED_TO", target = Product.class)
private List<UUID> relatedIds;
```

The `List<UUID>` is stored as a JSON column, like any other `List` field.

**Where it applies.** Only to entities with a `@GraphEdge`. Every other generated file is
byte-identical to the previous release.

### A system-field marker without its flag is an ordinary column

A system role is switched on by its `@ExerisDomain` flag, never by a field: the owning tenant by a
`TENANT` or `UNIVERSE` data scope, the audit times and actors by `audited = true`, the soft-delete
flag, time and actor by `softDelete = true`, the version by `versioned = true`. A field marked
`@Version`, `@AuditCreatedAt`, `@SoftDelete` or another system marker, or named after a role
(`version`, `createdAt`, `deleted`, `tenantId`, …), on an entity whose flag for that role is off is
an ordinary domain column. The repository already read and wrote it as one. The create-table
migration left it out, so the repository's first query named a column the table did not have.

A regenerated `V{tier}{nnnnnn}__create_{table}.sql` now declares that column from the field's type,
like any other field: `NOT NULL` when it is `required`, an index when it is `searchable`, `unique`
or `filterable`, a `CHECK` for its bounds. It carries no default, and the repository neither stamps
nor locks on it. For example, an entity with neither `versioned` nor `audited` that declares

```java
@Version private Long version;
@AuditCreatedAt private Instant createdAt;
```

gains, in its create-table migration:

```sql
    version BIGINT,
    created_at TIMESTAMPTZ
```

An entity whose flag is on is unchanged: the system column is declared once, as before.

**What breaks.** The create-table migration of an affected entity changes, so a database that has
already applied the earlier one fails Flyway's checksum validation. That database also lacks the
column, which the generated repository reads and writes. First decide what the marker meant:

- the role: set the flag with the marker (`versioned = true`, `audited = true`, …). The
  create-table migration then declares the system column, with its default, and the repository
  stamps or locks on it;
- an ordinary field: leave the entity as it is.

Then, on a database that applied the earlier migration, add the column with a forward migration of
your own, such as `ALTER TABLE customers ADD COLUMN version BIGINT;`, and run `flyway repair` to
accept the changed checksum. A database that has not applied it needs neither.

**Where it applies.** Only to entities that declare a field in a system role whose flag is off.
Every other generated file is byte-identical to the previous release.

### A system-field marker without its flag is a client-writable field

A field in a system role whose `@ExerisDomain` flag is off is an ordinary domain field in the
generated API as well as in the migration and the repository. That is a field marked `@Version`,
`@AuditCreatedAt`, `@SoftDelete` or another system marker, or named for a role in the entity's
`systemFields` (`version`, `createdAt`, `deleted`, `tenantId`, …), on an entity whose flag for that
role is off: `versioned`, `audited`, `softDelete`, or a `TENANT` or `UNIVERSE` data scope for the
owning tenant. The generated API left such a field out of the create and update request bodies,
never offered it as a sort key or a filter, and the repository's `UPDATE` never wrote it, so
nothing could set the column.

After regenerating, for every such field:

- the `<Entity>CreateDto` and `<Entity>UpdateDto` schemas of the OpenAPI document carry it, and the
  create and update handlers validate it by its `@Field` rules;
- the list route accepts it as a `sort` key when it is sortable and as a filter when it is
  filterable, like any other field of its type;
- the repository's `UPDATE` writes it from the entity, and the `updateFromRequest` statement keeps
  it only when it is `readOnly` or `inUpdate = false`.

For example, an entity with neither `versioned` nor `audited` that declares

```java
@Version private Long version;
@AuditCreatedAt private Instant createdAt;
```

now updates with `UPDATE customers SET name = ?, version = ?, created_at = ? WHERE id = ?`, and a
client may send `version` and `createdAt` in both bodies.

An entity whose flag is on is unchanged: the field stays server-owned, out of the bodies, the sort
keys and the filters.

**What breaks.** A client that relied on the server dropping such a field from a request body now
has the value it sends stored, and a `PUT` without it stores `null`. Decide what the marker meant:

- the role: set the flag with the marker (`versioned = true`, `audited = true`, …). The field is
  then server-owned again, and the repository stamps or locks on it;
- an ordinary field: send its value in the create and update bodies like any other field.

**Where it applies.** Only to entities that declare a field in a system role whose flag is off.

### Generated tests for the stream handlers and the route policy

When test generation is enabled (`-Dexeris.tests=true`), the regenerated test tree gains:

- In `{E}HandlerTest` of an entity with a stream handler, cases for the live view (`GET {base}/stream`), the spectate stream (`GET {base}/{id}/stream`) and each streaming action: the `stream-error` frame of a malformed id, an absent row, an undecodable body and a refused write; the frames of the events each stream forwards, and the spectate stream's filter on the row id; and the stream closed once with its subscriptions dropped.
- `ApplicationRoutePolicyTest` in the base package, beside `Application`: `routePolicy()` hands every policy it folds the path without its query string and a `HEAD` request as `GET`, `applicationPolicy()` answers ahead of the generated policy, and `unmatchedRoutes()` answers a route no policy describes, `permitAll()` by default. When an entity declares access, a further case asserts the generated policy answers that entity's routes through the fold.
- `RecordingStreamExchange` in the `testsupport` package, the stream exchange double these cases drive.

`RecordingEventEngine` in the `testsupport` package delivers a publish to the subscribers of the event's registered type, on the publishing thread, where it only recorded it, and returns a subscription token from `subscribe`, where it returned `null`. A test of your own that subscribes on it and publishes on it receives the event. No step is needed.

Applications with test generation disabled (the default) are unaffected. The new cases import only JUnit 5, AssertJ and the kernel SPI.

### A body-bound action parameter's `defaultValue` is applied

`@ActionParam(defaultValue = "...")` on a parameter bound from the request body is applied when the
body omits the member or sends it as `null`, as it already was for a `@QueryParam` parameter whose
key the query string omits. Before, nothing read it on the body path: a primitive member the body
omitted reached the entity method as `0` or `false`, and a reference member as `null`.

The generated action request record carries the default. A defaulted component is declared with its
boxed type, so that an omitted value is told apart from an explicit zero, and the record's compact
constructor sets the default when the component is `null`. For example,

```java
@Action(name = "issue", label = "Issue")
public void issue(
        @ActionParam(label = "Due in days", required = false, defaultValue = "30") int dueInDays) {
}
```

generates, in the entity's handler,

```java
public static record IssueRequest(Integer dueInDays) {
    public IssueRequest {
        if (dueInDays == null) {
            dueInDays = Integer.valueOf("30");
        }
    }
}
```

The default is converted from its text when the record is built, by the conversion the query path
applies. A default that does not convert to the parameter's type, such as `"soon"` for a `boolean`,
fails every request that omits the member, and the Community JSON decoder reports it as a malformed body:
`400`.

**What breaks.** A caller that omits a defaulted member, or sends `null`, now reaches the entity
method with the default instead of `0`, `false` or `null`. A caller that relied on the zero value
sends it explicitly. Code of your own that names a generated `<Action>Request` record sees the
defaulted component's accessor return the boxed type; a record without a `defaultValue` on any body
parameter is byte-identical to the previous release.

### A mappedBy collection holds no column, and any other List of entities is refused

A `List` field that `@Relationship(relationshipType = ONE_TO_MANY, mappedBy = "…")` declares is the
inverse side of the target's `MANY_TO_ONE`: its rows are the target's rows, held through the key
column `mappedBy` names. The generated code stored the field anyway, as a `VARCHAR(255)` JSON column
of the owner's table with an index on it, and bound and read it as JSON, so the collection was a
copy that no constraint, no tenant scope and no write of the target kept in step.

A regenerated tree now holds an inverse collection outside the owner's row:

- `V{tier}{nnnnnn}__create_{table}.sql` declares no column and no index for it;
- `{Entity}Repository` neither binds nor reads it. A repository whose only `List` field was the
  inverse no longer imports Jackson;
- `{Entity}Handler` resets it to `null` after decoding a create or an update, after the `@Blob`
  fields, so a value a client sends never reaches the service;
- the OpenAPI document declares it `readOnly`, an array or `null` with no `items` (the entity's own
  document defines no schema of the target), with the
  description `Always null: the rows are listed on GET /invoice-lines?invoiceId={id}`, and leaves it
  out of the create and update schemas. The rows are read from the target's list route with the
  back-reference's key filter, which every list route already serves;
- the processor requires its setter and no getter (`EXT-PROC-1034`), as for a `@Blob` field: the
  handlers reset it, and nothing generated reads it.

`mappedBy` is matched against the target's `MANY_TO_ONE` relationships back to the owner, by
relationship name, field name, or key base: `invoiceId` and `invoice` both name
`@Relationship(targetEntity = Invoice.class) UUID invoiceId`.

`cascadeDelete = true` on the collection side now sets `ON DELETE CASCADE` on the target's
foreign key, the constraint the back-reference holds, as `cascadeDelete` on the `MANY_TO_ONE`
side already did. For the SDK example `Invoice.lines`:

```sql
ALTER TABLE invoice_lines ADD CONSTRAINT fk_invoice_lines_invoice_id FOREIGN KEY (invoice_id) REFERENCES invoices(id) ON DELETE CASCADE;
```

A cascading constraint does not remove the children of a `softDelete` entity, since its delete
keeps the row.

Every other `List` whose element is an entity of the build is refused with `EXT-GEN-3003` before
anything is written: one without `@Relationship`, a `ONE_TO_MANY` without `mappedBy`, a
`MANY_TO_MANY`, and an inverse whose `mappedBy` names no `MANY_TO_ONE` of the target back to the
owner, whose target is no entity of the build, or whose element is not its `targetEntity`. The
message names the field and the remedy:

```
com.shop.domain.Invoice.lines : java.util.List<com.shop.domain.InvoiceLine> (a collection of the
entity InvoiceLine, which no column stores; read it from InvoiceLine's rows with
@Relationship(targetEntity = InvoiceLine.class, relationshipType = ONE_TO_MANY, mappedBy =
"invoiceId"), or hold their keys: List<UUID> invoiceLineIds)
```

A `List` of values that are not entities (`List<String>`, `List<UUID>`, a record) is unchanged: a
JSON column. A `MANY_TO_MANY` held as `List<UUID>` keys stays such a column. No join table is
emitted for it, and its `cascadeDelete` has no effect.

**What breaks.**

- The create-table migration of an entity with an inverse collection loses a column and an index,
  and the foreign-key migration `V3000000__foreign_keys.sql` changes when an inverse declares
  `cascadeDelete`. A database that has applied the earlier files fails Flyway's checksum
  validation. Either keep the earlier files and add a forward migration of your own, such as

  ```sql
  DROP INDEX IF EXISTS idx_invoices_lines;
  ALTER TABLE invoices DROP COLUMN lines;
  ALTER TABLE invoice_lines DROP CONSTRAINT fk_invoice_lines_invoice_id;
  ALTER TABLE invoice_lines ADD CONSTRAINT fk_invoice_lines_invoice_id FOREIGN KEY (invoice_id) REFERENCES invoices(id) ON DELETE CASCADE;
  ```

  or commit the regenerated files and run `flyway repair`, per your Flyway policy. A database that
  has not applied them needs neither.
- A client that sent the collection in a create or update body, or read it from a response, gets
  `null`: read the rows from the target's list route, `GET {target path}?{key}={id}`, and write
  them through the target's own routes.
- A build with a refused `List` of entities stops at code generation. Declare the target's key to
  the owner and make the field the inverse of it, or hold the targets' keys as `List<UUID>`.

**Where it applies.** Only to entities that declare a `List` of entities, and to the foreign-key
migration when an inverse declares `cascadeDelete`. Every other generated file is byte-identical to
the previous release.

### The generated application registers and calls the graph sync

A regenerated application wires each `@Graph` entity's `<Entity>GraphSync` itself
([ADR-070](adr/ADR-070-generated-composition-root-seam.md), Amendment 4). Before, the class was
generated and nothing built, registered or called it.

- `RuntimeComponents` gains `create<Entity>GraphSync()` and the memoised `<entity>GraphSync()` for
  every `@Graph` entity. The factory reads `GraphKernelProviders.GRAPH_ENGINE`, and
  `KernelProviders.MEMORY_ALLOCATOR` when the entity declares `@GraphProperty`. `GRAPH_ENGINE` is
  listed in `COMPOSITION_SCOPES`.
- `<Entity>GraphSync` gains `registerDescriptors()`, and `RuntimeLifecycle.run()` calls it for
  every graph entity before it builds anything else.
- For an entity whose `dataScope` is neither `TENANT` nor `UNIVERSE`, `<Entity>Service` takes the
  graph sync as a second constructor argument. `save`, `update` and `updateFromRequest` call
  `syncToGraph` on the entity the repository returned, and `delete` calls `deleteFromGraph`, hard
  or soft. Each call runs after the repository returns.

**What breaks.**

- The one-argument constructor `<Entity>Service(<Entity>Repository)` is gone for such an entity. A
  subclass passes the graph sync to `super`, and an override of `create<Entity>Service()` passes the
  accessor:

  ```java
  @Override
  protected ProductService createProductService() {
      return new MyProductService(productRepository(), productGraphSync());
  }
  ```

- A graph failure now fails the write route with `500`, after the row has committed. A client that
  retries a failed create writes a second row. To let the write stand instead, override
  `create<Entity>GraphSync()` and return a graph sync whose `syncToGraph` and `deleteFromGraph`
  catch:

  ```java
  @Override
  protected ProductGraphSync createProductGraphSync() {
      return new ProductGraphSync(GraphKernelProviders.GRAPH_ENGINE.get(), KernelProviders.MEMORY_ALLOCATOR.get()) {
          @Override
          public void syncToGraph(Product entity) {
              try {
                  super.syncToGraph(entity);
              } catch (RuntimeException e) {
                  // logged by the graph sync; the node catches up on the entity's next write
              }
          }

          @Override
          public void deleteFromGraph(UUID entityId) {
              try {
                  super.deleteFromGraph(entityId);
              } catch (RuntimeException e) {
                  // logged by the graph sync; the node stays until it is deleted again
              }
          }
      };
  }
  ```

  Drop the `MemoryAllocator` argument for an entity with no `@GraphProperty`, as its graph sync's
  constructor does.

- A graph failure after a delete has committed skips the route's later steps: the `DELETE` events
  are not published, and a retried `DELETE` answers `404`, so they are not published for that row.
  The handler of a hard-deleted entity with `@Blob` fields deletes the row's stored objects on that
  failure when the row is gone, so they are not orphaned. The override above, catching in
  `deleteFromGraph`, lets the route finish and publish.

**What changes in behaviour.**

- On PostgreSQL, the Community graph engine creates `graph_nodes` and one `<edge type>_edges` table
  per edge type at boot (`CREATE TABLE IF NOT EXISTS`), in the schema the application's role writes
  to. That role needs `CREATE` on the schema.
- Every create, update and delete of a synced entity pays the graph's round trips.
- A `syncToGraph` or `deleteFromGraph` call you added by hand, for example in a service subclass or
  after calling the service, now runs twice. The sync is idempotent, so remove the hand-written call.

**Where it applies.** Only to applications with a `@Graph` entity. A tenant-partitioned `@Graph`
entity's service is unchanged and its graph sync is not called, because the Community graph engine
cannot scope a traversal to the acting tenant on a request thread; the service's Javadoc says so.
Every file of an application without a `@Graph` entity is byte-identical to the previous release.

### The list route reads `search` over the searchable String fields

`GET {base}` reads one more query parameter, `search=<term>` (ADR-096 Amendment 4). A row matches
when any searchable column contains the term, compared case-insensitively, and the term combines
with the filters, the sort and the paging: `totalElements` counts the rows that match both. A term
is stripped of surrounding whitespace, a blank one is no search, and `%`, `_` and `\` in it match
only themselves.

A field is searchable when its type is `String` and it carries `@Field(searchable = true)`, or no
`@Field` at all, which the processor records as searchable. A system field is never searchable. An
entity with no searchable field answers `400` to a non-blank `search`, and every entity answers
`400` to a term longer than 100 characters or to `search` given twice.

A regenerated `<Entity>ListQuery` gains a last component `String search`, and the constants
`SEARCHABLE` and `MAX_SEARCH_LENGTH`. Its constructor without `search` remains, so code that builds
a query with five arguments compiles unchanged. `toQueryString()` writes the term, so the generated
client sends it. The generated repository's `findPage` appends the match to its `WHERE` and the
OpenAPI list operation declares `search` when the entity has a searchable field. The generated
handler and repository tests gain a search case or the refusal of one.

**What breaks.**

- A record pattern or deconstruction of `<Entity>ListQuery` names five components and no longer
  matches. Add the sixth, `String search`.
- `search` is reserved, like `page`, `size` and `sort`. An entity with a filterable field named
  `search` loses that equality filter: `?search=x` is now the text search, and the field's
  component leaves `<Entity>ListQuery.Filter`. Rename the field to keep filtering on it by equality.
- A request to an entity with nothing searchable that sent `search` was already refused as an
  unknown parameter and is still refused with `400`.

**Indexing.** The generated migration adds no index for the match: a substring match cannot use
the btree index a searchable column already has. On PostgreSQL, an application with enough rows to
need one adds a trigram index on the expression the predicate uses, in a migration of its own:

```sql
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX idx_customers_name_trgm ON customers USING gin (lower(name) gin_trgm_ops);
```

**Where it applies.** To every entity: each `<Entity>ListQuery` and repository changes. The
OpenAPI document changes only for an entity with a searchable field.

### Generated integration tests, opt-in

`exeris:generate` takes `-Dexeris.integrationTests=true` (`--integration-tests` with
`--integration-test-output-dir` on the command line) and writes integration tests into their own
root, `src/test/generated-it/java` (`exeris.integrationTestOutputDir`), with their own manifest.
They boot the generated `Application` once per test JVM on an in-memory H2 database in PostgreSQL
mode, apply the generated migrations to it, and call the routes over HTTP: per entity
`<Entity>CrudIT` (the CRUD round trip, `404`, `400`, the stale-version `409`, the foreign-key `422`
and `409`, the `@Validation` boundaries), and `GeneratedRoutePolicyIT` when a route demands an
identity (`401`, `403`, admission), with tokens verified against a key set the test serves on a
loopback port.

Nothing changes for an application that leaves the flag off, which is the default: it has no
`src/test/generated-it/java`, so `exeris-app-parent` binds no Failsafe, and an `*IT` class of its
own runs, or does not, as before. To turn it on:

- Add `com.h2database:h2` at `test` scope beside JUnit 5 and AssertJ. `exeris-app-bom` manages its
  version. `exeris:generate` warns with `EXT-PLUG-2004` when it is missing.
- Run them with Failsafe: `exeris-app-parent`'s `exeris-integration-tests` profile binds
  `maven-failsafe-plugin` when `src/test/generated-it/java` exists as the build starts. The build
  that first writes the directory compiles the integration tests; the builds after it run them. An
  application on README route 2 copies the profile from the README; one that moves the root with
  `exeris.integrationTestOutputDir` binds Failsafe itself. `mvn test` does not run them;
  `mvn verify` does.
- Keep the generated migrations on the test classpath, as `exeris-app-parent`'s `<resource>` entry
  does.
- Add `src/test/generated-it/** text eol=lf` to `.gitattributes` beside the other generated trees.

They are written only for an application whose entities are all `GLOBAL` and that has no graph
entity, no `@Blob` field and no `@CapabilityModule`. Any other application gets the warning
`EXT-GEN-3105`, naming the reason, and its integration-test root is left as it was.
`-Dexeris.it.application=<class>` boots a subclass of the generated `Application` in its place.

### A `List` field is a `TEXT` column

A `List<X>` field is stored as one JSON text value. The create-table migration declared its column
`VARCHAR(255)`, so the JSON of a list could not exceed 255 characters. A `UUID` key takes 39 of
them with its quotes and separator, so a `List<UUID>` held at most six keys. A
regenerated `V{tier}{nnnnnn}__create_{table}.sql` declares it `TEXT`, with no declared width:

```sql
    related_ids TEXT
```

`NOT NULL`, `UNIQUE` and an index on the column are emitted as before. The repository writes and
reads the value as it did, as a string.

An index still bounds the column. The migration indexes a field that is `searchable`, `unique` or
`filterable`, which a field without `@Field` is by default, and PostgreSQL refuses a B-tree entry
larger than a third of a page: 2,704 bytes with the default 8 kB page. A `List<UUID>` reaches it at
its 70th key. To hold longer lists, annotate the field `@Field`, whose `searchable`, `filterable`
and `unique` default to `false`, so the column gets no index; the repository neither finds, filters
nor sorts on a `List` column.

**What breaks.** The create-table migration of an entity with a `List` field changes, so a database
that has already applied the earlier one fails Flyway's checksum validation. On such a database,
widen each list column with a forward migration of your own, such as
`ALTER TABLE products ALTER COLUMN related_ids TYPE TEXT;`, and run `flyway repair` to accept the
changed checksum. A database that has not applied it needs neither.

**Where it applies.** Only to entities that declare a `List` field. Every other generated file is
byte-identical to the previous release.

### `exeris-codegen-ts`: an uppercase vowel before a trailing `y` counts as a vowel

The plural of an entity name ending in an uppercase vowel and `y` takes a plain `s`, as the SDK's
`pluralName()` does from 0.13.0: `Ay` becomes `Ays`, where it was `Aies`. For such an entity the
generated route path, the store and the list labels that use the plural change after regenerating,
and match the backend's routes. Hand-written code that names the old path, or imports the store or
route under the `Aies` name, renames it to the `Ays` one. An entity that sets an explicit `path`, and
every other name, is unchanged.

### `exeris-codegen-ts`: an output path outside the output directory is refused

The generator resolves every file it writes against the output directory and refuses one that lands
outside it, under `--overwrite` too, before it creates a directory or writes a byte. The metadata
schema holds `entityName` to a Java identifier and `packageName` to dotted Java identifiers or the
empty default package, letters of any script included, so a metadata file whose names carry `/`,
`\` or `..` is refused when it is read.

Metadata written by the annotation processor is unaffected. Metadata authored by hand or by another
tool uses Java identifiers for entity and package names.

### `exeris-codegen-ts`: a view route carries the view's name in its `data`

Each `@View` page's route (`pages/<kebab>.route.ts`) carries the view's declared name as
`data: { view: '<ViewName>' }`. After regenerating, every view route file gains that line; the path,
the title and the navigation are unchanged. Code that reads the active view from the path can read
`route.snapshot.data['view']` instead.

### `exeris-codegen-ts`: `render: 'ssg'` under `scaffold: false` emits `view.routes.server.ts`

Under `render: 'ssg'` with `scaffold: false`, the generator emits `view.routes.server.ts` next to
`view.routes.ts`. It exports `viewServerRoutes: ServerRoute[]`, listing each param-less `@View` route
that reads no entity data with `renderMode: RenderMode.Prerender`. The server entry, server config
and builder options stay owned by the application.

An existing application that configured `render: 'ssg'` without the scaffold and maintained a
hand-written prerender list can spread `...viewServerRoutes` into its `app.routes.server.ts` to keep
its prerendered routes in step with `@View` pages. An application under `render: 'csr'` (the default),
or one that generates the scaffold, is unaffected.

### `exeris-codegen-ts`: CUSTOM block props keep their literal types

A CUSTOM block's props field is emitted with a const assertion,
`protected readonly blockProps<N> = <JSON literal> as const;`, so its strings, numbers and booleans
keep their literal types, and a custom component whose `props` input declares a literal union
(`variant: 'primary' | 'secondary'`) type-checks under strict templates. After regenerating, every
`@View` page with CUSTOM block props carries `as const` on those fields.

An array in the props is readonly under the assertion. A custom component whose `props` input
declares an array member types it `readonly string[]` (or `ReadonlyArray<T>`); a mutable `string[]`
no longer accepts it. A view without CUSTOM blocks, or a block without props, is unchanged.

### `exeris-codegen-ts`: generated store and form specs under `generateTests`

When test generation is on (`generateTests: true` or `--tests`), the generator also emits
`stores/{entity}.store.spec.ts` for each entity when stores and services are generated, and
`components/{entity}-form.component.spec.ts` for each entity with a form page when forms and
services are generated. The store
spec exercises state transitions across CRUD operations and HTTP error status mappings (409 on
update vs delete, 422). The form spec exercises Signal Forms control inclusion and disabled state
across create and edit modes (`inCreate` / `inUpdate`), exclusion of server-owned and read-only
fields, and a required field that starts blank blocking form submission.

Apps with `generateTests` off (the default) are unaffected and their generated output stays byte-identical.
Apps with `generateTests` on receive the new spec files and execute them through `npm test`.

### `exeris-codegen-ts`: the generated service method sends `@QueryParam` action parameters via `HttpParams`

The generated Angular service method for an entity action now sends query parameters (`@QueryParam`)
via `HttpParams` under their declared query key. Parameters bound from the request body (`@ActionParam`)
continue to be sent in the JSON request body.

When an action declares only query parameters, the service sends an empty body object `{}` alongside
the query parameters.

### `exeris-codegen-ts`: generated create, edit and detail views lay fields out in their `@UIGroup` sections

The generated create/edit form component and detail view component lay fields out into their declared
`@UIGroup` sections when an entity's `uiMetadata.groups` is non-empty.

Groups render in `order` (ties broken by declaration order) with the group's label (or name when label
is omitted) as its heading, and description underneath when present. A group declared with
`collapsible: true` renders as a native `<details>` element with `<summary>` (open unless `collapsed: true`),
while non-collapsible groups render as `<section>`. Each section carries `data-testid="group-<name>"`.

Fields listed in a group render inside that group in the group's declared field order. Fields listed in a
group but not rendered by that view (such as fields with `inCreate = false` in a create form, or hidden
fields in a detail view) are skipped. Fields not assigned to any group continue to render after the groups
exactly as before. An entity without `@UIGroup` declarations regenerates byte-identically.

### `exeris-codegen-ts`: app shell sidebar renders `@NavMenu` and form/detail views render `@Tab` navigation

When at least one entity declares `navMenu`, the generated app shell sidebar organizes navigation items
by group (`navMenu.group`, ordered by `navMenu.groupOrder` then group name), with ungrouped entities
placed first in their existing layout. Within groups, items are sorted by `navMenu.order` then entity name.
Entity navigation labels fall back to `navMenu.label` when declared, and icons render via `navMenu.icon`
with `navMenu.groupIcon` displayed on group headers. Entities with `navMenu.hidden = true` are excluded from
sidebar navigation while preserving their underlying routes. When no entity declares `navMenu`, sidebar emission
remains byte-identical.

When an entity declares `uiMetadata.tabs`, the generated form and detail views render an accessible tab strip
(`role="tablist"`, `role="tab"` buttons with `aria-controls`/`aria-selected`, and `role="tabpanel"` with `[hidden]`).
Tabs are ordered by `order` then declaration order, displaying each tab's icon and label (falling back to its name).
Active tab state is held in a component `signal`, with the first tab active by default. Tab panels render the fields
listed in `fields`, with any `@UIGroup` sections restricted to member fields of that tab. Fields not belonging to any
tab render after the tab strip. Form controls remain within the single `<form>` element, preserving existing validation
and submission workflows. An entity without declared tabs regenerates byte-identically.

Not covered: nothing switches to the tab that holds an invalid field. While a field on another tab
is invalid, the submit button stays disabled and the field's error renders inside a hidden panel,
so the user has to open each tab to find it. The emitter reads only
`group`, `groupOrder`, `groupIcon`, `label`, `icon`, `order` and `hidden` of `@NavMenu`, and only
`name`, `label`, `icon`, `order` and the field placement of `@Tab`. The other attributes reach the
metadata and change nothing in the generated app: `parent`, `roles`, `permissions`, `badge`,
`badgeColor`, `tooltip`, `openInNewTab`, `routePath`, `queryParams`, `expanded` and `divider` of
`@NavMenu`, and `lazy`, `badgeField`, `badgeColor`, `disabled`, `disabledWhen`, `visibleWhen` and
`cssClass` of `@Tab`. `-Aexeris.strict` reports each of them where it is declared.

### `exeris-codegen-ts`: the bearer interceptor follows declared route access

`exeris-codegen-ts` derives each route's requirement from the same `@RouteAccess` and
`permissions` the generated route policy compiles (ADR-105), held to
`contract/route-policy.json`. When some route demands an identity, the generated app registers
the bearer `HttpInterceptorFn`, which adds `Authorization: Bearer <AuthService.token()>` to its
requests. An app whose routes demand no identity regenerates byte-identically.

### `exeris-codegen-ts`: @Blob fields are served on dedicated routes

A `@Blob` field is server-owned: the kernel application never fills it in the entity's JSON and
serves its bytes on the field's own routes (ADR-108). An entity without `@Blob` fields generates
exactly as before. For one with them, the generated TypeScript client:

1. Leaves `@Blob` fields out of the emitted entity interface, `<Entity>Create`, `<Entity>Update`,
   Zod schemas, form models, and list queries.
2. Emits `export interface BlobDescriptor { readonly contentType: string; readonly sizeBytes: number; }`
   once in the shared `types/index.ts` barrel.
3. Emits dedicated service methods per blob field: `upload<Field>(id, file)`, `download<Field>(id)`,
   `delete<Field>(id)`, and `stat<Field>(id)` (HEAD returning `BlobDescriptor | null`).
4. Generates a file input with `accept` attributes on the form, uploading selected files
   after a successful create or update before navigating.
5. In the detail view, fetches the descriptor with `stat<Field>` to display content type and
   size, and provides a download button saving the blob via an object URL.
6. Registers route requirements for `PUT`, `GET`, `DELETE {base}/{id}/blobs/{field}` matching the
   entity's access requirement.

**What breaks.** Code that read a `@Blob` field from an entity, or wrote it into a create or update
payload, no longer compiles, because the field is gone from those types. The server never stored a
value sent that way. Read the object with `stat<Field>` or `download<Field>`, and send it with
`upload<Field>` after the row exists.

### `exeris-codegen-ts`: route guards and identity-requiring stream clients follow declared route access

This step applies to an entity or action that declares access: `@RouteAccess(AUTHENTICATED)` or a
non-empty `permissions`, which the generated route policy compiles (ADR-105). An app whose entities
and actions declare no access, or only `@RouteAccess(PUBLIC)`, regenerates byte-identically.

When some route demands an identity, the generated tree gains `core/route-guards.ts`, a generated
file with two functional guards over `AuthService`: `requireAuthenticated`, and
`requireAnyPermission(...permissions)`, which admits a user holding any one of the names. A refused
navigation returns `false` and stays on the current page; no sign-in route is generated.

Each entity page is guarded by the requirement of the backend route it calls first: the list page
by `GET {base}`, the detail page by `GET {base}/{id}`, the create page by `POST {base}` and the edit
page by `PUT {base}/{id}`. An `AUTHENTICATED` entity's pages take `[requireAuthenticated]`, and an
entity with `permissions` takes `[requireAnyPermission(...)]` over its names in declaration order.

`app.routes.ts` and `auth.service.ts` are seeds, so regenerating an existing app does not add
`canActivate` to its routes. A newly generated app has the guards in place. In an existing app, add
the import and a `canActivate` entry to each page route of such an entity, for example:

```ts
import { requireAnyPermission, requireAuthenticated } from './core/route-guards';

  {
    path: 'invoices',
    loadComponent: () => import('./components/invoice-list.component')
      .then(m => m.InvoiceListComponent),
    title: 'Invoices - My App',
    canActivate: [requireAnyPermission('invoice:read', 'invoice:write')]
  },
  {
    path: 'products/:id',
    loadComponent: () => import('./components/product-detail.component')
      .then(m => m.ProductDetailComponent),
    title: 'Product - My App',
    canActivate: [requireAuthenticated]
  },
```

The guards call `AuthService.isAuthenticated()` and `AuthService.hasAnyPermission(string[])`, both
present in the seed. A consumer who rewrote `auth.service.ts` keeps both members, or the guards do
not compile.

The live-view client `services/<entity>.stream.ts` of a `realTimeApi` entity that declares access
opens `GET {base}/stream` and `GET {base}/{id}/stream` with `fetch` and
`Authorization: Bearer <AuthService.token()>` instead of a native `EventSource`, which cannot send
that header. The file is generated, so regenerating applies it. Its class, `STREAM_EVENT_TYPES`,
`stream()` and `spectate(id)` keep their types, named-event handling and reconnect behaviour.

A per-action stream client `services/<entity>.action-streams.ts` whose action route demands an
identity, by the entity's declaration or the action's own, sends
`Authorization: Bearer <AuthService.token()>` on its `POST` while a token is held. Its class and
`stream(id)` are unchanged. A client on a public or undeclared action route is unchanged.

Both kinds of client inject `AuthService` where they send the token, so code that constructs one
with `new` outside an injection context gets it through `inject()` or `TestBed` instead.

### `exeris-codegen-ts`: generated route guard and bearer interceptor specs under `generateTests`

When test generation is on (`generateTests: true` or `--tests`) and some route demands an
identity, so that `core/route-guards.ts` and `core/auth.interceptor.ts` are emitted, the generator
also emits `core/route-guards.spec.ts` and `core/auth.interceptor.spec.ts` beside them. The guards
spec runs `requireAuthenticated` and `requireAnyPermission(...)` against an `AuthService` double
and asserts each guard's answer and the permission names it asks about. The interceptor spec sends
requests through Angular's testing HTTP backend and asserts the `Authorization: Bearer` header on
a request under `apiBasePath` while a token is held, and its absence with no token, for another
host and for a protocol-relative URL.

Both specs provide their own `AuthService` double, so a completed `core/auth.service.ts` seed does
not change their outcome. Apps with `generateTests` off (the default), and apps with no route that
demands an identity, are unaffected and their generated output stays byte-identical. Apps with
`generateTests` on and such a route receive the two spec files and execute them through `npm test`.

### `exeris-codegen-ts`: a system-field marker without its flag is an ordinary field of the request types and the views

The generated TypeScript client follows the kernel application on a field in a system role whose
`@ExerisDomain` flag is off: a field the entity's `systemFields` names for the version, an audit
time or actor, a soft-delete field or the owning tenant, on an entity that is not `versioned`,
`audited`, `softDelete` or tenant-partitioned respectively. Such a field is an ordinary field of the
API, so for every one of them:

1. `<Entity>Create` and `<Entity>Update`, and their Zod schemas, carry it instead of omitting it.
2. The list query offers it as a sort key when it is sortable and as a filter when it is
   filterable: `<Entity>SortField` and `<Entity>Filter` gain it.
3. The form renders a control for it, the detail view lists it in its field table, and the list
   may pick it as a default column. The detail view's system panel no longer shows a declared
   `createdAt` or `updatedAt` of an entity that is not `audited`; the field table shows it instead.

A `tenantId` field of a `GLOBAL` entity, and a field named `createdAt`, `updatedAt`, `version` or
`deleted` on an entity whose flag for that role is off, count the same way: they were left out of
the form and the views by name, and are now ordinary fields.

The other way round, a `softDelete` entity's `deletedAt` and `deletedBy` and an `audited` entity's
`createdBy` and `updatedBy` are system fields under their declared or canonical names whether or
not a `systemFields` block names them. Where the form or the views showed such a field, they now
leave it out, as the request types already did.

An entity whose flag is on is otherwise unchanged, and so is an entity without such a field.

**What breaks.** A `<Entity>Create` or `<Entity>Update` built without the field no longer compiles
when the field is `required`; an optional one may stay absent, and the server then stores `null`.
Code that switched exhaustively over `<Entity>SortField` gains a case. A test that relied on the form
offering no `field-<name>` control for such a field, or on the field's row in the system panel,
follows the new layout. Where the field was meant to be server-owned, set the entity's flag for its
role and regenerate both sides.

### `exeris-codegen-ts`: a mappedBy collection leaves the entity types

A `List` field that a `ONE_TO_MANY` relationship with `mappedBy` declares is held by the target's
rows: the generated server answers it as `null` and takes it from neither request body. The
generated TypeScript client therefore leaves it out of the entity interface, `<Entity>Create`,
`<Entity>Update` and the Zod schemas, as it does a `@Blob` field. The type and the schema of the
target are no longer imported for it, and the list and the detail view show no field for it. Peer
DTOs follow the same rule.

The detail view's related-records panel is unchanged: it lists the rows through the target's
service, `findAll({ size: 10 }, { <key>: id })`, filtered by the back-reference that `mappedBy`
names. An entity without such a field generates exactly as before.

**What breaks.** Code that read the collection from an entity, or set it on a create or update
payload, no longer compiles, because the member is gone from those types. The server never
returned or stored a value there. Read the rows from the target's service with the key filter
instead, for example `invoiceLineService.findAll({ size: 20 }, { invoiceId: invoice.id })`.

### `exeris-codegen-ts`: the relationship picker searches a searchable target, and the service sends `search`

The list route reads `search` over an entity's searchable `String` fields (ADR-096 Amendment 4),
the fields marked `@Field(searchable = true)` and those without `@Field`.

`services/<entity>.service.ts` of an entity with a searchable field accepts a `search` term in the
first argument of `findAll`:

```ts
this.customerService.findAll({ size: 20, sort: 'name', search: 'kow' });
```

The service trims the term and sends it only when it is not blank. An entity with nothing
searchable keeps `findAll` without `search`, because the route would refuse it. `search` is a
reserved name, so a field named `search` is no longer a key of `<Model>Filter`.

The create and edit form's select for a `MANY_TO_ONE` foreign key whose target has a searchable
field gains a search box in front of it (`data-testid="field-<field>-search"`, at most 100
characters). Typing narrows the options: 250 ms after the last keystroke the form asks the target's
list route for the first 100 rows matching the term. The select keeps the options it holds while
the next term loads, and the value it holds stays an option, under the label it was chosen by,
whether or not a later term matches it. Its truncation hint reads "Showing the first 100 matches; type to
narrow." A select whose target has nothing searchable is unchanged and lists the target's first 100
rows.

The form, service and types are generated files, so regenerating applies the step. An end-to-end
test that drives such a select by its `data-testid` still finds it; a test that counts the
controls of a form, or the arguments of `findAll`'s request type, sees the additions.

### `exeris-codegen-ts`: a declared Material icon name renders as a glyph

The SDK documents `@NavMenu(icon, groupIcon)` and `@Tab(icon)` as Material icon names (`badge`,
`shopping_cart`). The generated sidebar, form tabs and detail tabs render a declared value that is
such a name, lowercase letters, digits and underscores only, through the Material Symbols font:

```html
<span class="material-symbols-outlined mr-3 text-xl" aria-hidden="true">badge</span>
```

The name is a ligature, so it renders as a glyph only with the font loaded, and `aria-hidden`
keeps a screen reader from reading it beside the label. Any other declared text, an emoji for
example, renders as itself, as before.

When an emitted template names that class, a newly generated app's `package.json` lists
`"material-symbols": "^0.48.0"` and its `src/styles.css` imports the font after the ui-kit entries:

```css
@import "@exeris/ui-kit/styles";
@import "material-symbols/outlined.css" layer(components);
```

The import goes into the `components` layer so that a utility on the same element, such as
`text-xl`, sizes the icon. The font file, `material-symbols-outlined.woff2` (4.0 MB), is fetched
when an icon first renders and is not part of the initial bundle.

**What to change.** `package.json`, `src/styles.css` and `src/app/app.component.ts` are seeds, so an
existing app keeps them on regeneration. Its sidebar keeps rendering the declared name as a word.
Its form and detail components are regenerated and name the class, and their tab icons render as a
word until the app loads the font. To render glyphs in both, add the dependency and the import above,
run `npm install`, and in `app.component.ts` give each declared icon's `<span>` the
`material-symbols-outlined` class and `aria-hidden="true"`, or delete the file and regenerate it.

**Where it applies.** Only to apps where some entity declares a Material icon name on `@NavMenu` or
`@Tab`. An app that declares none, or declares only emoji, regenerates byte-identically.

## 0.12.0 train — regeneration deltas

### The BOMs move to kernel 0.13.2 and Jackson 3.3.0

`exeris-app-bom` and `exeris-tooling-bom` pin `exeris.kernel.version` `0.13.2` and
`jackson3.version` `3.3.0`, the Jackson 3 line `exeris-kernel-bom` 0.13.2 manages. Kernel 0.13.2
changes no SPI type, so regenerated code is unchanged. A build that imports `exeris-app-bom` and
does not override either property resolves both; nothing else is required. A build that overrides
`jackson3.version` below `3.3.0` runs the kernel on a Jackson 3 older than the one it was released
on. A build that declares the PostgreSQL driver itself should use `42.7.14`, the version the
kernel BOM manages.

### exeris-initializr refuses input that scaffolds a project that does not build

`ProjectScaffoldRequest` throws `IllegalArgumentException` on construction, and the command line
exits `2` with `EXT-INIT-5001`, for each of these values. All of them were accepted before and gave
a project that did not build, a file that cannot be extracted on Windows, or an archive entry outside
its root:

| Value | Refused when |
| --- | --- |
| `entityName` | it is one of `ProjectScaffoldRequest.RESERVED_ENTITY_NAMES` (`UUID`, `Field`, `ExerisDomain`, `String`), which the entity template imports or uses to type its fields, or it is a Windows device name |
| `packageName` | its first segment is `java`, it holds `$`, which a shell expands in the README's run command, or one of its segments is a Windows device name; a groupId that derives a package under `java` is refused the same way |
| `artifactId` | it does not start with a letter or a digit, ends in a dot, or is longer than `ProjectScaffoldRequest.MAX_ARTIFACT_ID_LENGTH` (100) characters |
| `groupId`, `artifactId` | it is a Windows device name, or its part before the first dot is |
| `name` | it holds a character XML 1.0 forbids (such as U+FFFE or U+FFFF), a line separator (U+2028, U+2029) or a bidirectional override (U+202A to U+202E, U+2066 to U+2069) |

A Windows device name is `CON`, `PRN`, `AUX`, `NUL`, `COM1` to `COM9` and `LPT1` to `LPT9`, compared
without regard to case. `console` or `my-con` is not one.

`ZipArchiveGenerator.write` and `ProjectWriter.writeArchive` also refuse a `root` that ends in a dot
or a space, holds `:`, or is, before its first dot, a Windows device name. A root of `..` gave entries such as `../pom.xml`, which extract outside the
target directory; it ends in a dot and is refused.

Two emitted files change. `docker-compose.yml` writes the database name as a string:

```yaml
      POSTGRES_DB: "order_service"
```

and the README title is escaped for XML and HTML, so `Orders & Co` is written
`# Orders &amp; Co`.

This does not apply to a caller that only passes values the list above does not name, and it does
not change the project that an earlier version wrote. A caller that scaffolds on untrusted input can
show the entity rule from `RESERVED_ENTITY_NAMES`. A request whose derived package holds a device
name, such as artifactId `my-con`, is given an explicit `packageName` instead.

### Every backend publishes its contract in its jar, and `exeris:generate` takes `peers`

`exeris-app-parent` binds a fourth goal, `exeris:contract`, in `process-classes` after
`verify-capabilities` and `verify-runtime`. It writes `META-INF/exeris/contract/` under
`target/classes`, so the directory is in the backend's jar. A build gains these entries:

```
META-INF/exeris/contract/cap-manifest.json
META-INF/exeris/contract/Invoice.json              (one per @ExerisDomain entity)
META-INF/exeris/contract/enum_InvoiceStatus.json   (one per enum the processor wrote)
```

The entity and enum files are the processor's `exeris-metadata/` files, byte for byte. The
`view_*.json` and `capability_*.json` files are not published. `cap-manifest.json` is the resolved
capability graph of the build. A backend with no `@CapabilityModule` publishes the graph of the
empty composition, which is what a build with one entity and no capability module wrote:

```json
{
  "schemaVersion" : 2,
  "stamp" : {
    "validated" : true,
    "compositionVersion" : "0.0.0",
    "contentBinding" : "sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
  },
  "modules" : [ ],
  "resolutions" : [ ],
  "initOrder" : [ ],
  "warnings" : [ ]
}
```

`compositionVersion` is the composition version exactly as `exeris:generate` computes it: the value
of `-Dexeris.composition.version`, `0.0.0` when the build sets none, which is what a default build
publishes. A module with `pom` packaging has no jar and writes no contract. `exeris:generate` writes `cap-manifest.json` into the generated tree only for a build that
declares a capability module, as before, and a build without one emits byte-identically to 0.11.

A graph that does not resolve fails the goal with `EXT-PLUG-2401` and leaves the previous contract in
place. Skip the goal with `-Dexeris.contract.skip=true`, or all codegen goals with
`-Dexeris.codegen.skip=true`. The contract is as fresh as `target/classes/exeris-metadata/`, so a
release built with `clean` does not carry a deleted entity.

`exeris:generate` takes a `peers` parameter, the contracts of the backends this build consumes.
Each entry names the peer and gives a `path` (a contract directory, a directory holding
`META-INF/exeris/contract/`, or a `.jar`) or a `coordinate` (`groupId:artifactId:version`, resolved
through the Maven resolver and not added to the dependencies):

```xml
<peers>
  <peer><name>billing</name><coordinate>com.acme:billing-service:1.4.0</coordinate></peer>
</peers>
```

The goal reads each contract before it generates and refuses one that does not hold up, with
`EXT-PLUG-2006` naming the peer; a peer entity written against another metadata schema is the
warning `EXT-PLUG-2007`. Types and clients are generated from each peer, as [the peer
step](MIGRATION-0.x-to-1.0.md#exerisgenerate-writes-the-types-and-a-client-of-each-declared-peer)
of this release describes. A consumer in the same reactor as its producer lists the producer under
the plugin's `<dependencies>`, which orders the reactor; a `path` inside the reactor is refused. The
identifiers are in the [diagnostics reference](diagnostics.md).

This does not apply to an application that does not inherit `exeris-app-parent` and keeps its own
copy of the build block: it binds no `contract` execution and publishes no contract, until it adds
`<goal>contract</goal>` to its `process-classes` execution. It does not apply either to a build
that sets `exeris.contract.skip`, or to one that declares no `peers`, which sees no change in
`exeris:generate`. The jar of an application that inherits the parent gains the three kinds of entry
above, and a packaging step that lists the jar's content exactly sees them.

The TypeScript generator reads a directory that holds `META-INF/exeris/contract/` (a backend's
`target/classes`) as the contract it contains, through `peers[].path` in `exeris-codegen.json`. It
does not read a `.jar` or a Maven coordinate.

### `-Aexeris.strict` reports every attribute no generator reads

Under `-Aexeris.strict`, the processor warns, as `EXT-PROC-1201`, on each attribute below when the
source sets it explicitly, and as `EXT-PROC-1202` on `@InternalApi`. An attribute left at its default
is silent. Generated output does not change: each attribute listed already had no effect, and the
build now says so.

| Annotation | Reported attributes |
| --- | --- |
| `@InternalApi` | the annotation itself: the processor reads only its presence and no generator reads that |
| `@Validation` | `asyncValidator`, `customValidator`, `decimalMax`, `decimalMin`, `email`, `future`, `futureOrPresent`, `groups`, `message`, `negative`, `negativeOrZero`, `past`, `pastOrPresent`, `positive`, `positiveOrZero`, `url`, `uuid` |
| `@Relationship` | `allowCreate`, `allowInlineCreate`, `allowInlineEdit`, `autocompleteThreshold`, `cascadeUpdate`, `dependsOn`, `dependsOnField`, `display`, `displayFields`, `displayTemplate`, `fetchType`, `filter`, `icon`, `labelField`, `orderBy`, `required`, `searchFields`, `searchable` |
| `@Graph` | the attributes the disposition registry holds as unread, among them `idProperty`, `syncToGraph`, `similarityAlgorithm` and `graphName`; `nodeClass` is read |
| `@GraphEdge` | `description`, `inverseType`, `properties`, `propertyMappings`, `staticProperties`, `upsert`, `weighted` |
| `@View` | `titleKey` |
| `@Action`, `@ActionParam`, `@GraphProperty`, `@ExerisDomain`, `@Saga`, `@SagaStep`, `@UIGroup`, `@PrimaryKey` | the attributes the disposition registry holds as unread, for example `@Action.timeout`, `@ExerisDomain.cacheable`, `@SagaStep.parallel` and `@PrimaryKey.strategy` |

A warning reads, for example:

```text
EXT-PROC-1201: @View.titleKey is set but no code generator consumes it — it is carried into ViewMetadata and the TypeScript view generator does not read it, so the generated view ignores it. (reported because -Aexeris.strict is enabled)
```

`@ExerisDomain.module`, `@ActionParam.label` and `@SagaStep.order` are required and have no
default, so they are not reported. `@Action.roles` was reported before and its text now states that
the SDK removes it at 1.0; `@TenantId.exposeInApi` and `@SoftDelete.retentionPeriod` state the
coverage plan's proposed disposition.

`@SagaStep.parallel` and `@SagaStep.timeout` warn under strict as well: the emitted flow is a linear
chain with no per-step deadline, so neither changes it.

`@GraphEdge.bidirectional`, `direction`, `staticWeight` and `weightField` are not reported: they
reach the emitted `GraphEdgeDescriptor`. The node `field` facet of a `@View` is not reported
either, because the SDK has no attribute that sets it.

This does not apply to a build without `-Aexeris.strict`, which emits no warning for any of them. A
build that passes `-Werror` together with `-Aexeris.strict` fails on each reported attribute: delete
the attribute, or drop `-Aexeris.strict` for that compilation.

### A required body parameter an action request omits is answered 400

`@ActionParam(required)` and `@ActionParam(description)` reach the output. `required` defaults to
`true`, so an action parameter you did not mark `required = false` is required.

The handler of an action with body parameters, and the handler of a streaming action, refuse a
request whose decoded body lacks a required parameter. The refusal is the 400 a malformed body
already gets. For `@ActionParam(label = "Reason") String reason` on an `escalate` action:

```java
request = parseBody(exchange, EscalateRequest.class);
if (request.reason() == null) {
    throw new IllegalArgumentException("missing required body parameter: reason");
}
```

The OpenAPI request schema of the action (`<Entity><Action>Request`) lists those parameters under
`required`, and a member carries the `description` of its parameter:

```yaml
TicketEscalateRequest:
  type: object
  properties:
    reason:
      type: string
      description: Why the ticket is escalated
    level:
      type: string
  required:
  - reason
```

A request that used to reach the entity method with `null` for a required parameter now stops at the
handler. Send the value, or declare the parameter `@ActionParam(required = false)`.

This does not apply to a parameter of a primitive type, whose omitted value reads as its zero value
and cannot be told from one the caller sent; to a parameter with a `defaultValue`, which takes the
default when the body omits it; or to a query parameter, which was already refused when missing. The
Java signatures of the generated types do not change.

### The create-table migration indexes an indexed field and no List column

`@Field(indexed = true)` reaches the output. The create-table migration indexes the column, named
and ordered like the other indexes (source order, `idx_<table>_<column>`), once per column: a field
that is also searchable, unique or filterable keeps its single index. For
`@Field(label = "Sku", indexed = true) String sku` on a `Catalog` entity:

```sql
CREATE INDEX IF NOT EXISTS idx_catalogs_sku ON catalogs(sku);
```

A `List<X>` column is indexed no more. It is one JSON text value, the generated repository runs no
finder, filter, sort or search on it, and PostgreSQL refuses a B-tree entry over 2,704 bytes, so the
index only limited a `List<UUID>` to 69 keys. The line it had is gone, for a List field without
`@Field` (which was searchable and filterable by default) and for a List field that set
`searchable`, `filterable`, `unique` or `indexed`:

```sql
CREATE INDEX IF NOT EXISTS idx_products_related_ids ON products(related_ids);
```

A `unique` List field keeps `UNIQUE` on its column, and with it the index that constraint creates
and the 69-key limit.

**What breaks.** `V{tier}{nnnnnn}__create_{table}.sql` of an affected entity changes: a line is
added for an indexed field, or removed for a List column. A database that has applied the earlier
file fails Flyway's checksum validation. Nothing else in the file changes, and every other
generated file is byte-identical to the previous release.

On a database that applied the earlier migration:

- to keep the applied file, keep it unchanged (for example with `exeris:detach`); the schema
  then differs only in an index;
- to take the new file, run the index change yourself with a forward migration, such as
  `CREATE INDEX IF NOT EXISTS idx_catalogs_sku ON catalogs(sku);` for an indexed field, or
  `DROP INDEX IF EXISTS idx_products_related_ids;` for a List column, and run `flyway repair` to
  accept the changed checksum. Dropping the List index also lifts the 69-key limit, except on a
  `unique` List column, whose `UNIQUE` constraint keeps its own index and the limit.

A database that has not applied the file needs neither.

**Where it applies.** Only to an entity with a `@Field(indexed = true)` field that no other flag
indexes, or with a `List<X>` field. An entity with neither regenerates byte-identically.

### A saga and a saga step carry their description in the Javadoc of the flow

`@Saga.description` and `@SagaStep.description` reach the Javadoc of the emitted `<Saga>Flow` class
and of the step method. The description follows the first line as a paragraph. For
`@Saga(name = "OrderFulfilment", description = "Fulfils an order")` and a `reserve` step described as
`Holds stock`:

```java
/**
 * Generated saga skeleton for Order.
 * <p>Fulfils an order
 * <p>Subclass and override the {@code protected} step methods to
 ...
 */
public class OrderFulfilmentFlow {

    /**
     * Action for saga step {@code reserve}.
     * <p>Holds stock
     * <p>Default implementation logs and returns {@link FlowOutcome#CONTINUE};
     * override in a subclass to add real business logic.
     */
    protected FlowOutcome reserve(FlowContext context) {
```

The text is one line of Javadoc prose: whitespace collapses, and `&`, `<`, `>`, `@`, `{`, `}`, `\`
and a `/` after `*` are written as character references, so a description cannot close the comment
or open a tag. A description of `Holds stock */ for @author x` is written
`Holds stock *&#47; for &#64;author x`.

This does not apply to a saga or step without a description, whose Javadoc is as before, or to the
compensation method, whose Javadoc is unchanged. The strict audit no longer reports either
attribute as unread. No signature changes.

### `<Entity>Client` is generated only for `@ExerisDomain(internalClient = true)`

`internalClient` decides whether the client of an entity is written. It is `false` unless the
entity says otherwise, so an entity that does not write the attribute no longer has
`{base}/client/<Entity>Client.java`. For an `Order` entity that declares
`@ExerisDomain(module = "sales", path = "/orders", internalClient = true)`, the file is the one
the previous release wrote for every entity:

```java
package com.shop.client;

import com.shop.domain.Order;
import com.shop.repository.OrderListQuery;
import com.shop.repository.OrderPage;
import eu.exeris.kernel.core.http.client.KernelWebClient;
import java.util.Optional;
import java.util.UUID;

public class OrderClient {
    private static final String BASE_PATH = "/orders";

    private final KernelWebClient client;
```

No generated file imports a client, so nothing generated changes. Hand-written code that imports
one stops compiling. When no entity of the application declares `internalClient = true`, the
whole `client` package is gone and javac reports:

```text
error: package com.shop.client does not exist
import com.shop.client.OrderClient;
```

When some other entity keeps its client, the same import reports `cannot find symbol` with
`symbol: class OrderClient`.

**What to do.** Declare the attribute on each entity whose client your code uses; the client is
then written exactly as before:

```java
@ExerisDomain(module = "sales", path = "/orders", internalClient = true)
public class Order { /* ... */ }
```

The attribute gates the client and nothing else: the handler, the OpenAPI document and the
TypeScript service are written whatever it says. With `restApi = false` it is refused with
[`EXT-PROC-1035`](diagnostics.md), because the client calls routes that entity does not have.

**Where it does not apply.** An application that detached its generated sources (L2) keeps the
clients it committed; they stay until it removes them, and `internalClient` then decides only
what a later regeneration writes. An application whose code never imports a client has nothing to
change, and only loses the files.

### `exeris:generate` refuses metadata older than the entity sources

`exeris:generate` reads the metadata the previous `compile` wrote. After an entity source changes,
the tree it writes is therefore the entity's old shape. It now compares the `sourceDigest` each
metadata file carries with the entity's source file, and when they differ it fails before writing
anything:

```text
[ERROR] Failed to execute goal eu.exeris:exeris-codegen-maven-plugin:0.12.0:generate (exeris-generate) on project app: [Exeris] EXT-PLUG-2008: the metadata in target/classes/exeris-metadata was written before eu.exeris.fixture.stale.domain.Note last changed, and generating from it would write the old shape. Refresh it with `mvn compile -Dexeris.codegen.skip=true` (that compile may fail in the old generated code; the metadata is written regardless), then run the build again.
```

A build that passed before can fail now when the old generated tree still compiled against the
changed entity, for example after a field was added: the build passed, and the generated tree
lacked the field. A build whose old tree no longer compiled failed before as well, in `javac`
inside generated code, and now fails at `generate` with the cause named.

Run the two passes, without `clean` between them, then build as usual:

```bash
mvn compile -Dexeris.codegen.skip=true
mvn verify
```

The digest covers the whole text of the entity's file apart from line endings and trailing
whitespace, so a comment edit takes the two passes as well.

The refusal does not apply to a first build with no metadata, to metadata without a `sourceDigest`
or of another `schemaVersion`, to an entity whose file is not found in exactly one compile source
root, to a build run with `-Dexeris.codegen.skip=true`, or to an application that has run
`exeris:detach` and so no longer binds `exeris:generate`. See
[`EXT-PLUG-2008`](diagnostics.md).

### A saga's EVENT or API trigger starts it, and a SCHEDULED one, or an EVENT that names no event, is refused

`@Saga(trigger = @Saga.SagaTrigger(...))` reaches the generated application
([ADR-113](adr/ADR-113-saga-trigger-reaches-the-generated-application.md)). A saga whose trigger is
absent or `MANUAL` is generated exactly as before; read the steps below only for a saga that declares
`EVENT`, `API` or `SCHEDULED`.

**`EVENT`.** The flow subscribes to the one `@DomainEvent` of the build that the trigger names. A
trigger that sets `source` or `sourceName` names it by type: the simple name is read as an event name
is, `Event` appended unless it ends the name, so `source = OrderPlaced.class` and
`sourceName = "OrderPlacedEvent"` both name `OrderPlacedEvent`, and its `topic` is not read. A trigger
that sets neither and sets a `topic` names the event whose `@DomainEvent(topic = …)` equals it, compared
as an exact string; exactly one event of the build carries it. The subscription is by the event's type
name in both cases, and the topic is not passed to the bus.
`*SagaFlow` gains, for a saga `OrderFulfilment`:

```java
private static final String TRIGGER_EVENT_TYPE = "OrderPlacedEvent";

protected ChoreographyDecision onTrigger(EventDescriptor descriptor) {
    return new ChoreographyDecision.Start(initialize(),
            descriptor.streamIdHigh() ^ CORRELATION_MASK_MOST,
            descriptor.streamIdLow() ^ CORRELATION_MASK_LEAST);
}

public void registerTrigger(EventBus bus) {
    flowEngine.registerChoreographyMapper(this::onTrigger, List.of(TRIGGER_EVENT_TYPE), bus);
}
```

`RuntimeLifecycle.run()` calls `registerTrigger` straight after the saga's `initialize()`:

```java
components.orderFulfilmentFlow().initialize();
components.orderFulfilmentFlow().registerTrigger(KernelProviders.eventEngine().bus());
```

A subclass overrides `onTrigger` to return `ChoreographyDecision.Ignore` for an event that should
start nothing; the payload is not available there. Boot fails if the engine has no choreography.

**`API`.** The entity serves `POST {base}/{id}/saga`, registered after its action routes. The handler
answers `202` with `{"instanceId": "…", "correlationId": "…"}`, `404` for a row that is absent, `400`
for an id that is not a UUID, `503` when the flow engine refuses the start and `500` otherwise; it reads
no body. The route takes the entity's route-policy row and the entity's security in the OpenAPI
document, where it is the operation `start<DefinitionName>` with the response component
`<Entity>SagaStart`. `*SagaFlow` gains `public UUID start(UUID correlationId)`, and
`{E}Handler` takes the flow as its last constructor parameter, which `RuntimeComponents` passes:

```java
return new ShipmentHandler(shipmentService(), KernelProviders.MEMORY_ALLOCATOR.get(), shipmentDispatchFlow());
```

A hand-written override of `create<Entity>Handler()` of an entity that now declares an `API` trigger
must pass the flow as well; the compiler reports it.

**The instance id, for both.** An instance is keyed by the aggregate: the instance id is the
aggregate's id XOR a mask the generator computes from the definition name
(`UUID.nameUUIDFromBytes("exeris-saga:" + definitionName)`, without its version and variant bits),
emitted as `CORRELATION_MASK_MOST` and `CORRELATION_MASK_LEAST`. `*SagaFlow` gains
`public static UUID instanceId(UUID correlationId)` and `protected static UUID correlationId(FlowContext
context)`, which a step calls to learn its aggregate. A second start for an aggregate whose instance the
engine holds is the kernel's no-op, so a redelivered event or a retried `POST` starts nothing; with a
snapshot store bound, that holds for as long as the store retains the instance. Two definitions over
one aggregate get different instance ids.

**Refused.** The processor refuses, on the `@Saga`:

| Identifier | Declaration |
|---|---|
| `EXT-PROC-1036` | `type = SCHEDULED`, and the deprecated `SCHEDULE`, which is read as it. A scheduled start runs with no principal bound. |
| `EXT-PROC-1037` | `type = API` on a `@Saga` type without `@ExerisDomain`. |
| `EXT-PROC-1038` | `type = EVENT` with none of `source`, `sourceName` and `topic`. |

The code-generation pipeline refuses, before it writes anything, metadata whose trigger is `SCHEDULED`
(`EXT-PROC-1036`), and an `EVENT` source that matches no `@DomainEvent` of the build, or more than
one, and an `EVENT` topic that no `@DomainEvent` of the build carries, or that more than one carries
(`EXT-PROC-1038`; name the event by `sourceName` when two share a topic). An `API` trigger that sets `httpPath` or an `httpMethod` other than `POST`
warns with `EXT-PROC-1111`, because the route is fixed.

An `EVENT` trigger that sets only a `topic`, such as the ordering example of the SDK at v0.13.3
(`topic = "ordering.order.placed"` beside `@DomainEvent(name = "OrderPlaced", topic =
"ordering.order.placed")`), resolves to that event and needs no `source`. An event of another service is
not a trigger.

The trigger attributes that neither the processor nor the SDK reader carries (`sourcePattern`,
`consumerGroup`, `filter`, `startPosition`, `httpPath`, `httpMethod`) and `schedule` emit nothing, and
`-Aexeris.strict` reports a value written for one. The compensation attributes are
untouched.

**Generated tests.** A build with an `EVENT` or an `API` saga gets `RecordingFlow` with the members the
tests read: `scheduledContext`, `choreographyMapper`, `choreographyEventTypes` and `choreographyBus`,
and an override of `registerChoreographyMapper`, which the SPI's default answers by throwing. The flow
test of such a saga gains the cases that cover its trigger, and the handler test of an `API` saga
`handleStartSaga` cases for `202`, a repeated start, `404`, `400` and `503`. A build with neither gets
the test support and tests it had.

This does not apply to a saga with a `MANUAL` trigger or none, whose flow, handler, router, policy,
OpenAPI document and tests are unchanged byte for byte.

### `restApi = false` removes the entity's handler, routes, OpenAPI document and generated handler tests

`@ExerisDomain(restApi = false)` was read by no generator, so an entity that wrote it still got
the whole HTTP surface. It now gets none. For an `Audit` entity that declares
`@ExerisDomain(module = "sales", path = "/audits", restApi = false)` next to an `Order` that
declares nothing, the router the application builds registers `Order` only:

```java
OrderHandler orderHandler = components.orderHandler();
HttpRouter.Builder routerBuilder = HttpRouter.builder();
routerBuilder.route(HttpMethod.GET, "/orders", orderHandler::handleGetAll);
routerBuilder.route(HttpMethod.GET, "/orders/{id}", orderHandler::handleGetById);
routerBuilder.route(HttpMethod.POST, "/orders", orderHandler::handleCreate);
routerBuilder.route(HttpMethod.PUT, "/orders/{id}", orderHandler::handleUpdate);
routerBuilder.route(HttpMethod.DELETE, "/orders/{id}", orderHandler::handleDelete);
```

For `Audit`, none of these is written: `AuditHandler`, its component in `RuntimeComponents` and its
local in `RuntimeLifecycle`, every route and stream route, its rows in `GeneratedRoutePolicy`,
its demand for the `security` subsystem, `openapi/audit-api.yaml`, `AuditHandlerTest`,
`AuditCrudIT`, its cases in `ApplicationRoutePolicyTest` and `GeneratedRoutePolicyIT`, and
`AuditClient`.

The entity is kept as persistence and service: the entity, `AuditRepository`, `AuditService`,
`AuditListQuery` and `AuditPage`, every migration, the event publisher and subscriber, the graph
sync, the saga flow and its test, `AuditServiceTest` and `AuditRepositoryTest`. Hand-written code
reaches it in process through `RuntimeComponents.auditService()` and `auditRepository()`. The
`http` subsystem stays in the application, so an application in which every entity has
`restApi = false` still starts its HTTP server. The contract artifact still lists the entity.

**A missing `restApi` key reads as `true`.** Metadata JSON that did not write the key (a
hand-written file, or one read by `exeris-codegen-cli`) was read as `false` by the Java side and
as `true` by the TypeScript side. Both now read `true`, the annotation's default, so such a file
gets the handler and the routes it always had on the TypeScript side.

**What is now refused.** Six declarations are honoured only by the generated handler and its
routes. On an entity with `restApi = false` each one fails the build, once per declaration, at its
own source line with [`EXT-PROC-1035`](diagnostics.md):

```text
[Exeris] EXT-PROC-1035: @Action 'closeBooks' on Ledger, which declares @ExerisDomain(restApi = false): an action runs only in the generated handler, at POST /ledgers/{id}/actions/close-books, and Ledger has no handler. Set restApi = true, or remove @Action and call the entity method from your own code.
```

| Declaration | What to do |
|---|---|
| any `@Action` | Set `restApi = true`, or call the entity method from your own code. |
| `realTimeApi = true` | Drop one of the two. |
| a `@Blob` field | Set `restApi = true`, or remove `@Blob`. |
| `internalClient = true` | Drop one of the two. |
| a `@Saga` trigger of type `API` | Set `restApi = true`, or start the saga from an event (`EVENT`) or from your own code (`MANUAL`). |
| a `@DomainEvent` with trigger `CREATE`, `UPDATE`, `DELETE` or `ACTION` | Declare `trigger = MANUAL` and publish through `<Entity>EventPublisher`, or set `restApi = true`. |

A `@RouteAccess`, a non-empty `permissions` or a `@NavMenu` on such an entity is reported as a
warning, [`EXT-PROC-1110`](diagnostics.md), because it has no route to guard and no page to
list; a build that treats warnings as errors fails until the annotation is removed.

**Where it does not apply.** An entity that declares no `restApi` or `restApi = true` regenerates
as before, apart from the client step above. An application that detached its generated sources
(L2) keeps the handler, the routes and the documents it committed for such an entity until it
removes them.

### A hand-written metadata file names both inCreate and inUpdate

The processor pinned with SDK 0.13.3 writes `inCreate` and `inUpdate` for every field, `true` or
`false`:

```json
{ "name": "title", "type": "java.lang.String", "inCreate": true, "inUpdate": true }
```

A field whose file carries neither key is read as `inCreate: false` and `inUpdate: false`, and is
left out of the create and update bodies. Both loaders read it so, the Java ones
(`MetadataLoader` and the `generate` goal) and `exeris-codegen-ts`, whichever SDK wrote the file.
A file written by an earlier SDK, which omitted a `false`, is therefore read unchanged: nothing
regenerates differently and the generated output is byte-identical to the previous release.

**What to do.** A metadata file you write or edit by hand names both keys, as above: `true` for a
field the create and update bodies offer. A hand-written field that names neither key is offered
in neither body.

**Where it applies.** Only to a metadata file written by hand, or edited by hand to drop a key. A
file the processor wrote needs no change.

### `exeris:generate` writes the types and a client of each declared peer

A build that declares `peers` (the step on every backend publishing its contract) now generates, from each peer's contract, into the generated tree under `<basePackage>.peers.<segment>`. The segment is the peer's name lower-cased with its hyphens removed, so the peer `billing-core` is `peers.billingcore`. The consumer compiles against these files and not against the producer's jar, which never reaches its classpath. The files for a peer `billing` of a build with base package `eu.acme.shop`:

```
eu/acme/shop/peers/billing/Invoice.java         a record per peer entity that serves an HTTP API
eu/acme/shop/peers/billing/InvoiceStatus.java   an enum per enum of the contract
eu/acme/shop/peers/billing/InvoiceClient.java   a client per peer entity with restApi = true
```

A record has the stored members of the entity, typed from the contract alone:

```java
public record Invoice(UUID id, String number, BigDecimal total, InvoiceStatus status,
        List<String> tags, Customer customer, Object address) {
}
```

A field whose type the contract names and does not publish, such as a class the producer's entity embeds, is `Object`, and the Javadoc of the component names the producer's type. A `@Blob` field and an inverse collection are held outside the row and are not members.

The client takes the shared `KernelWebClient` and the peer's authority, and sends every request through `withAuthority(authority)` (kernel ADR-074). It defines no resolver and does no service discovery: the caller passes the `host:port` it already holds.

```java
var invoices = new InvoiceClient(webClient, "billing.internal:8080");
Optional<Invoice> invoice = invoices.findById(id);
InvoiceClient.Page page = invoices.findAll(0, 20);
```

It sends the verbs and paths of the generated `<Entity>Client` of the same entity: `GET {base}/{id}`, `GET {base}?page=&size=`, `POST {base}`, `PUT {base}/{id}` and `DELETE {base}/{id}`, where `{base}` is the entity's path in the peer's contract. `findAll` takes a page and a size, 1 to 100, and returns the nested `Page` record; the peer's list-query type belongs to the producer and is not part of its contract.

The client is gated on the producer's `restApi` alone. The producer's `internalClient` decides whether the producer has its own client and does not matter here. A peer entity with `restApi = false` gets no client, and gets a record only when a record that has one refers to it from a field. An entity file with no `restApi` key reads as `restApi = true`.

`exeris:generate` refuses, with `EXT-PLUG-2006` naming the peer and before anything is written: a peer whose segment is a Java keyword, `true`, `false`, `null` or not an identifier; two peers whose segments are equal; two types of one peer, entities or enums, with the same simple name, because they share one package; and a type named `<Entity>Client` beside a served entity `<Entity>`, because the client of `<Entity>` is written under that name in the same package.

This does not apply to a build that declares no `peers`, which writes the same files as before. Nothing is written for a peer when the build has no `@ExerisDomain` entity, since the base package places the files. A hand-written class named like a generated peer type in `peers.<segment>` clashes with it; the package is owned by the generator.

### A `@Requires` on a kernel SPI type is satisfied by the kernel

A `@Requires` whose service is a type in `eu.exeris.kernel.spi`, or in a subpackage of it, is a
kernel requirement. The capability graph no longer looks for a `@Provides` of it: the kernel the
build pins satisfies it, and the type is looked up on the module's compile classpath by class-file
presence (no class is loaded). A capability that declared such a requirement with `optional = true`
only to get past the build can declare it as it is:

```java
@CapabilityModule
@Requires(service = TransactionalExecutor.class)   // eu.exeris.kernel.spi.persistence.TransactionalExecutor
public final class LedgerCap { }
```

`cap-manifest.json` lists the requirement with no providers and `providedByKernel`, a new member of
the entry that is omitted when false:

```json
{
  "module" : "eu.exeris.fixture.kernelreq.LedgerModule",
  "service" : "eu.exeris.kernel.spi.persistence.TransactionalExecutor",
  "versionRange" : null,
  "optional" : false,
  "satisfied" : true,
  "providers" : [ ],
  "providedByKernel" : true
}
```

`schemaVersion` stays 2: the manifest of a build without a kernel requirement is unchanged, and
the composition runtime reads only `schemaVersion`, `stamp`, `modules` and `initOrder`. A reader of
`resolutions` that rejects unknown members must accept `providedByKernel`. `exeris:verify-capabilities`
and `exeris:generate` log each such requirement as provided by the kernel.

A build now fails, under `EXT-PLUG-2201` with each cause listed as `EXT-PLUG-2207`, when

- the type is not on the compile classpath: the pinned kernel does not have it (an `optional = true`
  requirement on it is a warning); or
- the requirement carries a version range: the kernel version is the build's pin, so a range has
  nothing to compare with, and it is refused whether the requirement is optional or not.

A `@Provides` of a name in `eu.exeris.kernel.spi` does not satisfy a kernel requirement.

Where a caller has no compile classpath, or the classpath is incomplete, the requirement is neither
accepted nor refused: it is reported as `EXT-PLUG-2208`, unverified, not satisfied. That is the
`CodegenMain` command line, and `exeris:generate` when a main-scope dependency cannot be resolved or
a classpath entry cannot be read and the type is not found on the others (each is named in a warning);
`exeris:verify-capabilities` and `exeris:contract` read the module's compile classpath. A type found
on the entries that did resolve is satisfied whatever else is missing. A manifest written with an
unverified requirement that is not optional is stamped `validated: false`, and the composition runtime
refuses to start on it: run `exeris:generate` with the dependency resolved to write a validated one. See [`EXT-PLUG-2207`](diagnostics.md).

`CapabilityGraph` in `exeris-codegen-core` has a seventh component, `unverifiedKernelRequirements`,
after `warnings`. Code that calls its constructor or matches it with a record pattern adds the
component; code that gets a graph from `CapabilityGraph.build` needs no change.

This changes only what the validation accepts and what the manifest reports. Nothing is emitted that
wires a kernel SPI type. A requirement outside `eu.exeris.kernel.spi` resolves against `@Provides`
as before.

### A standalone saga is a flow and not an entity

A `@Saga` declared on a type with no `@ExerisDomain` is a standalone saga. The processor marks its
metadata file with `"standaloneSaga": true`, and the code generator emits for it the saga flow and
that flow's generated test, and nothing that belongs to an entity. Recompile the application with the
0.12.0 processor to write the key: a metadata file written by an earlier processor has no key, reads
as an entity, and is generated as it was.

For `@Saga(name = "Settlement")` on `com.shop.billing.domain.Settlement`, a build with that type
and the entity `com.shop.domain.Order` writes, for `Settlement`:

```text
src/main/generated/java/com/shop/billing/saga/SettlementFlow.java
src/test/generated/java/com/shop/billing/saga/SettlementFlowTest.java
```

and none of the following, which 0.11.0 wrote for it:

```text
repository/SettlementRepository.java    service/SettlementService.java
handler/SettlementHandler.java          openapi/settlement-api.yaml
db/migration/V1<nnnnnn>__create_<table>.sql
client/SettlementClient.java
```

nor its handler, repository, service and route-policy tests, its routes in `RuntimeLifecycle` and
its rows in `GeneratedRoutePolicy`. `RuntimeComponents` builds `settlementFlow()`, and
`RuntimeLifecycle` calls `settlementFlow().initialize()` at boot, as for the saga of an entity. The
`flow` subsystem and the `FlowProvider` driver check follow a standalone saga as they follow an
entity's.

0.11.0 refused a standalone saga in a package that does not end in `.domain` with `EXT-PROC-1033`
and wrote nothing for that build; such a build generates from 0.12.0 on.

A standalone saga needs no `getId` and `setId` and no package ending in `.domain`; the processor asks
for neither. Its flow is written in `saga` under the package with a trailing `.domain` removed, if it
has one, and under the package itself otherwise. A build with standalone sagas and no entity takes
that package as its base package unless `exeris.basePackage` names one.

An application that used the generated repository, service or handler of a standalone saga declares
an `@ExerisDomain` entity for the data it keeps, and the code generator emits those for the entity.
The table the old migration created stays in a deployed database: the generator no longer writes the
migration file, so Flyway reports the applied version as missing until the file is kept in your own
`db/migration` or the pattern `*:missing` is added to `ignoreMigrationPatterns`.

This does not apply to an `@ExerisDomain` entity, with or without `@Saga`, whose output is unchanged
byte for byte, or to a standalone saga with an `API` trigger, which is refused as before
(`EXT-PROC-1037`). The metadata file of a standalone saga is still published in
`META-INF/exeris/contract`.

### A backend that declares a `@DomainEvent` publishes `events.json` in its contract

`exeris:contract` writes one more file into `META-INF/exeris/contract/` when the build declares at
least one `@DomainEvent`, so the backend's jar gains the entry:

```
META-INF/exeris/contract/events.json
```

The file lists, per event, the name, ordinal and topic it travels under and the schema of its
payload, sorted by entity and event name:

```json
{
  "schemaVersion" : 1,
  "events" : [
    {
      "entity" : "com.acme.shop.domain.Order",
      "name" : "OrderPlacedEvent",
      "ordinal" : 1234567890,
      "persistent" : true,
      "ordered" : true,
      "topic" : "shop.orders.placed",
      "contentType" : "application/json",
      "payload" : [
        {
          "name" : "total",
          "type" : "number"
        }
      ],
      "dataScope" : "GLOBAL"
    }
  ]
}
```

A field in `sensitiveFields` is not listed. A build with no event writes no `events.json`, and its
contract is the one it wrote before. No generated file changes, and a consumer that does nothing
keeps its output byte for byte.

A consumer may list the events of a declared peer, `<events><event>OrderPlacedEvent</event></events>`
under the `<peer>` entry. The goal then reads the peer's `events.json` and refuses with
`EXT-PLUG-2006` a file that is not a JSON object, one with no `events` array, one whose `schemaVersion` is not 1, a contract with no
such file, and an event the file does not carry ([diagnostics](diagnostics.md)). A listed event gives a
subscriber, as the step on a service receiving a peer's events describes.

### `exeris-app-parent` writes a launchable jar

An application on `exeris-app-parent` writes two things at `package`, and `exeris:verify-runtime`
gains one check.

- **`target/lib/`** holds the application's runtime dependencies, one jar each, written by
  `maven-dependency-plugin:copy-dependencies` (runtime scope, `pom`-type artefacts excluded, so the
  starter leaves no file). `-Dmdep.skip=true` leaves the directory unwritten. It costs build time and
  disk for an application that is never started from `target/`.
- **`target/<finalName>.jar`** carries three more manifest attributes, from `maven-jar-plugin`:
  `Class-Path` (every jar in `lib/`, with the prefix `lib/` and a SNAPSHOT named by its base
  version), `Enable-Native-Access: ALL-UNNAMED`, and, when `exeris.mainClass` is set, `Main-Class`.

`exeris.mainClass` is a property the parent declares empty. An empty value writes no `Main-Class`,
so an application that sets nothing gets the jar it got before, plus `Class-Path` and the grant. Set
it to the generated entry point, `<base package>.Application`, and `java -jar target/<finalName>.jar`
starts the application from any directory, configured through `-Dexeris.<key>` or `EXERIS_<KEY>`.
The kernel's `eu.exeris` jars are not preview-compiled, so no JVM flag is needed; an application on
the `eu.exeris.preview` line adds `--enable-preview` itself.

```xml
<properties>
    <exeris.mainClass>com.example.orders.Application</exeris.mainClass>
</properties>
```

`exeris:verify-runtime` fails the build with `EXT-PLUG-2303` when `exeris.mainClass` names a class
the build did not compile. `-Dexeris.verifyRuntime.skip=true` reports it as a warning and does not
fail the build.

The parent's `pluginManagement` pins `maven-jar-plugin` 3.5.1 and `maven-dependency-plugin` 3.11.0,
and so does its build block, which neither plugin had before. An application that declares
either plugin with its own version in its own `<build><plugins>` keeps that version. A version set
only in the application's `<pluginManagement>` is replaced by the parent's, because the parent's
build block spells its version; an application that declares neither takes these.

An application with its own `maven-jar-plugin` `<archive>` configuration sees Maven's merge of it
with the parent's, element by element: a value the application sets, such as its own `<mainClass>`
or `<addClasspath>`, wins; a value it leaves unset, such as `<classpathPrefix>` or the
`Enable-Native-Access` entry, is inherited; and its own `<manifestEntries>` are added to the
parent's. Mark an element `combine.self="override"` to replace the parent's block instead.

An application that copied the build block (route 2 of the README) adds the two plugin entries and
`<exeris.mainClass/>` to its own POM. The README's quick start carries the current block.

### A project written by `exeris-initializr` runs with one command

A project written for PostgreSQL by this `exeris-initializr` starts with `docker compose up --build`
after `sh first-build.sh`. What changes against a project written by 0.10 or 0.11, and what a project
that was written then can take from it:

- **`pom.xml`** sets `exeris.mainClass` to `<package>.Application` and `<finalName>` to the
  artifactId, so `target/<artifactId>.jar` is the jar `java -jar` and the Dockerfile start (see the
  step on `exeris-app-parent`).
- **`Dockerfile` and `.dockerignore`** (under `backend/` for `e2e`) copy `target/lib/` and the jar
  onto a Java 25 runtime image. They run no Maven.
- **`compose/databases.sql`** makes a role and a database named after the artifactId, if they are
  absent, on every start. The role cannot bypass row-level security, which the kernel requires of an
  application that registers a tenant policy and which the superuser of the old compose file would
  fail.
- **`docker-compose.yml`** has `postgres`, a one-shot `db-init` that runs the script, and for the
  service a one-shot `migrate-<artifactId>`, which applies `src/main/generated/java/db/migration`
  with Flyway, and the service itself, which starts after it. For `e2e` it adds `frontend`, built
  from `frontend/Dockerfile` and `frontend/nginx.conf`, on host port 8000. Every image is pinned by
  digest, and the server is PostgreSQL 16 where it was `postgres:17-alpine`.
- **The README** names these commands, and has neither the `psql` loop over the migrations nor the
  `java -cp` line.

The application does not apply its own migrations, and no generator changed. Flyway refuses a
migration that changed after it was applied, and a field or relation change rewrites one, so after
an entity edit `migrate-<artifactId>` exits non-zero and the service does not start. In development,
run `docker compose down -v` and start again; the README states this. A deployed schema is migrated
by a migration its owner writes.

**A project written by 0.10 or 0.11 does not take the new compose file over its data.** The old
volume was initialised by `postgres:17-alpine`, which the PostgreSQL 16 image does not open. Its
superuser is `exeris`, so it has no `postgres` role for `db-init` and the healthcheck, and its tables
are owned by `exeris`, so a service role cannot alter them. A database the `psql` loop filled cannot
be baselined either: Flyway never applies a migration below the baseline, so an entity added later
whose version sorts lower would get no table. To take the new files, run `docker compose down -v`
with the old compose file first, which drops the data, then copy the new files. A project that keeps
its data keeps its old compose file and its `psql` loop.

**`--integration-tests`** is a new command-line flag. It sets `exeris.integrationTests`, adds
`com.h2database:h2` at test scope when the database is PostgreSQL (with H2 the runtime driver is
already on the test classpath), and adds the integration-test tree to `.gitattributes`.
`ProjectScaffoldRequest` gains a boolean component `integrationTests`; the
seven-argument constructor is kept and leaves it `false`.

**A narrowing.** For PostgreSQL, a `backend-only` or `e2e` artifactId whose database name is
`public`, `none`, `postgres`, `template0` or `template1`, or starts with `pg_` (so `postgres` and
`pg-tools`), was accepted in 0.11 and is refused in 0.12 with `EXT-INIT-5001`, because PostgreSQL
refuses such a role or already holds such a database. So is an artifactId `db-init` or `frontend`,
which would share a name with a service of the compose file. So is an artifactId that does not match
`[a-z][a-z0-9]*(-[a-z0-9]+)*`: one with an upper-case letter, such as `Shop`, a `.` or `_`, such as
`a.b` or `shop_api`, a hyphen at either end or twice in a row, such as `shop-` or `a--b`, or a
first character that is a digit. The compose file names the image `<project>-<service>` after it,
and Docker accepts only a lower-case image name of that shape. With `--database=h2` nothing is written
from the name, and the artifactId is accepted.

### A peer that lists events gives a subscriber, a component and a boot-time subscribe

A consumer lists the events of a peer it declares, under the `<peer>` entry of `exeris:generate`
(the contract of that peer carries `events.json`, as the step on a backend's contract describes):

```xml
<peer>
  <name>shipping</name><coordinate>com.acme:shipping-service:1.4.0</coordinate>
  <events><event>ParcelDeliveredEvent</event></events>
</peer>
```

The goal then writes one subscriber for each peer entity that owns a listed event, beside the peer's
types:

```
eu/acme/shop/peers/shipping/ParcelEventSubscriber.java
```

The subscriber registers the event with the name, ordinal, `persistent`, `ordered` and topic the
peer's `events.json` records, and has a protected `on<Event>` method that an application overrides:

```java
public class ShopParcelSubscriber extends ParcelEventSubscriber {
    @Override
    protected void onParcelDeliveredEvent(EventDescriptor descriptor, ParcelDeliveredEventPayload payload) {
        // react to the delivery
    }
}
```

`<Event>Payload` is a record nested in the subscriber. Its components are the elements of the event's
payload that name a field of the peer entity with the same type and format. An element that names no
such field is left out, and the subscriber's Javadoc lists it. The payload is decoded with the codec the
registry resolves for the record, and an event whose payload does not decode, or arrives empty, is
logged and dropped. The bus delivers an event of a `TENANT` or `UNIVERSE` entity to the subscription whose
isolation key carries the event's isolation ordinal. When the payload record has the entity's owner
field as a component, the subscriber also drops an event whose owner differs from the subscription's
key. A producer whose event leaves the owner field out of its payload, which is the default, gets no
such check.

`RuntimeComponents` has, for each subscriber, an accessor
`<segment>Peer<Entity>EventSubscriber()` with an overridable factory, and a `releasePeerSubscribers()`
method. `RuntimeLifecycle` subscribes the subscribers of a `GLOBAL` entity at boot, after the build's
own subscribers, and releases them at shutdown. A subscriber of a `TENANT` or `UNIVERSE` entity is
subscribed by the application, once per isolation key, inside a bound storage context.

A build with such a subscriber lists `events` in the generated `Application.subsystems()` and requires an
event provider, whether or not it declares an event of its own. `exeris:verify-runtime` reads the same
`<peers>` configuration as `exeris:generate` and names a missing event provider; declare the peers where
both goals see them, in the plugin's own `<configuration>`.

An application that publishes payload events, or that has such a subscriber, gets a protected
`eventPayloadCodecRegistry()` in `RuntimeComponents`, and builds its publishers through it:

```java
new OrderEventPublisher(KernelProviders.eventEngine(), eventPayloadCodecRegistry())
```

An override supplies another registry, which replaces the one the kernel binds:

```java
@Override
protected EventPayloadCodecRegistry eventPayloadCodecRegistry() {
    return EventPayloadCodecRegistry.of(List.of(myCodec));
}
```

Two events that cannot be registered together are refused with `EXT-PLUG-2009`
([diagnostics](diagnostics.md)): the same ordinal for two different events, or the same name with
different specs. A peer that lists no event changes no generated file.

The step ends at the Java subscriber. TypeScript gets nothing for a peer's events, a peer's event does not
start a saga, and whether an event crosses from one service to another depends on the event binding both
run on: the in-memory one delivers within a process. The cost falls on an event whose payload leaves out
the owner field: it gets no owner check, and only the bus keeps one tenant's events from another's
subscription.

### Generated integration tests of a tenant-scoped build run on PostgreSQL

A build with a `TENANT` or `UNIVERSE` entity that sets `exeris.integrationTests=true` (`-Dexeris.integrationTests=true`,
`--integration-tests`) gets an integration-test tree. The database follows the build: PostgreSQL for a build with a tenant-partitioned entity, in-memory H2 for a build whose
entities are all `GLOBAL`. The tree of a `GLOBAL` build is byte-identical to the previous release's.

The new tree adds, to the support classes and the `<Entity>CrudIT` of each entity:

- `<Entity>TenantIsolationIT` per tenant-partitioned entity with REST routes and a create body the
  generator can fill: a row tenant A created is `404`, unlisted and
  untouched for tenant B;
- `RowLevelSecurityIT`: the application's role is neither a superuser nor `BYPASSRLS`, every tenant table enables and forces
  row-level security, and a row is visible with its tenant set, hidden with another and an error with none;
- an `ApplicationUnderTest` that starts PostgreSQL through Testcontainers, or uses the server a property names, creates a
  role and a database for the run, applies every generated migration as that role and boots the kernel as the same role
  with row-level security on;
- `IntegrationTokens.OTHER_SUBJECT` and `IntegrationTokens.bearerAs(subject, scopes...)`.

**This breaks a build that has the property on and a tenant-partitioned entity whose routes declare access.**
Such a build got a warning and no tree; it now gets the tree, which needs two more dependencies and a server.
To keep it without generated integration tests, set `exeris.integrationTests` to `false`.

What to do, for such a build:

- Add two test-scope dependencies: `org.testcontainers:testcontainers-postgresql` (`exeris-app-bom` manages its version,
  `2.0.5`) and `org.postgresql:postgresql` (`42.7.14`, the version the kernel BOM manages). Without the first, the generated
  tree does not compile and the plugin names the missing artefact (`EXT-PLUG-2004`). Such a build does not need
  `com.h2database:h2`. A missing `testcontainers-postgresql` fails `testCompile`, so a plain `mvn test` fails too;
  `-DskipITs` does not help.
- Provide a PostgreSQL server for the run: a reachable Docker, or `-Dexeris.it.postgres.url=jdbc:postgresql://host:port/db`
  with `-Dexeris.it.postgres.username` and `-Dexeris.it.postgres.password` naming a login that may create roles and
  databases. `-Dexeris.it.postgres.image` names another image for the container. With neither, the first integration test
  fails with an `AssertionError` that names the three ways out; the third is `-DskipITs`.
- Declare access on the routes of every tenant-partitioned entity: `@RouteAccess(AUTHENTICATED)` or permissions. An entity
  whose routes declare none, or are public, still withholds the tree under `EXT-GEN-3105`, because the generated
  application answers `500` to every request of such a route.

The graph, `@Blob` and `@CapabilityModule` reasons for withholding are unchanged. The tree of a `UNIVERSE` entity never names
its `@SharedScope` field in a request body: the kernel binds no shared scope to a request.

### The Javadoc of `<Entity>EventPublisher` states what the publisher does

The Javadoc said that publishing was transactional and went through an outbox. The generated
code does neither. The Javadoc states what the code does: the event is published after
the write commits and not in its transaction, so a crash between the two loses it; on a brokered bus
a return from `publish` means the event was accepted and not acknowledged; the Kafka binding runs no
outbox.

Only Javadoc changes. A consumer that compares generated sources byte for byte sees the new text in
every `*EventPublisher.java`.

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
  and `EXT-INIT-5006`; see the [diagnostics reference](diagnostics.md).
- A project that exists as `backend-only` or `e2e` is not turned into a workspace, and an existing
  service does not take a peer by command. Both are hand edits that the service README shows.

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
[`EXT-INIT-5001`](diagnostics.md). A service added with `--integration-tests` to a workspace that
has a broker is refused the same way.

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
workspace on H2, is refused with [`EXT-INIT-5001`](diagnostics.md), as is an entity named like a
type the example's sources use or like the service's application class.

### Metadata files have one key order

The processor writes the keys of `exeris-metadata/*.json` in one order: the members of the SDK record
as it declares them, then the values it derives, such as `internal` and `saga`, by name. In earlier
versions the order of the derived keys could differ between two compiles of one source, and with it
the bytes of a jar that carries the files under `META-INF/exeris/contract/`.

The keys, their values and what is generated from them are unchanged, so there is nothing to do. A
tool that compares metadata or contract files of 0.12.0 with earlier ones byte for byte sees the
derived keys in another place.

### Metadata and ZIP bytes do not depend on the machine

The processor writes `exeris-metadata/*.json` as UTF-8 with LF line ends on every machine. In earlier
versions the files followed the compiler's `-encoding` and the platform line separator, so a build on
Windows, or one that reads non-UTF-8 sources, wrote other bytes than a Linux UTF-8 build. The enum
files are also written in the order of their qualified names.

`exeris-initializr` writes the entries of its ZIP archive with the local modification time
2000-01-01T00:00, whatever the default time zone. In earlier versions the stored time moved with the
zone of the JVM that wrote the archive.

The content of the files and what is generated from it are unchanged, so there is nothing to do. The
processor on Linux with UTF-8 sources writes the bytes it wrote before. A tool that compares metadata
built on Windows or from non-UTF-8 sources byte for byte sees it change once, and so does one that
compares ZIP archives from any machine, because an entry holds no extended timestamp.

### A list field is an array in `events.json` and OpenAPI, and a parameterised type in the generated code

A field or an action parameter of type `List`, `Set` or `Collection` is described as an array.

- `events.json` lists such a payload element with `"type": "array"` and no `format`. A service that
  lists the event under `<peers>` gets the field with its type arguments in the generated payload
  record.
- The OpenAPI document gives the schema `type: array` and `items` with the element's type and
  format, for an entity field, an action parameter in the body or the query, and a filter. It was
  a `string` schema.
- The publisher's `<Event>Payload` record and the handler's action request record declare the
  type arguments (`List<String>`, `List<UUID>`, `List<Status>`) where they declared a raw `List`.
  Code that builds such a record with a raw `List` compiles with an unchecked warning; pass a
  `List` of the field's element type.

### A `writeOnly` field of an entity with routes, and a `static` `@Action`, are refused

Two declarations the generated application cannot honour were accepted and ignored. A build that
declares either now fails on the declaration, and the refusal names the fix
([diagnostics](diagnostics.md)).

**`EXT-PROC-1039`.** `@Field(writeOnly = true)`, written explicitly, on an `@ExerisDomain` entity whose
`restApi` is true. The SDK documents that such a field is never included in a response; no generator
keeps it out, so the generated `GET` routes returned the value. Remove `writeOnly` and keep the value
out of the entity, in a type without REST routes, or declare `restApi = false` on the entity, which has
no response. A `@DomainEvent` payload carries the field as well unless the event lists it in
`excludeFields` or `sensitiveFields`.

**`EXT-PROC-1040`.** `@Action` on a `static` method. The generated handler loads one row, calls the
method on it and writes the row back, which a static method has no row for. Make the method an instance
method. An operation over several rows is a method of the application's own service. A `static`
`@Action(bulk = true)` is refused as well: move the operation over several rows into a method of the
application's own service and remove the `@Action`.

A compilation passed `-Aexeris.metadataOnly=true`, as a conformance kit or an editor does, is not
refused for either declaration.

### A POST ignores the read-only and `inCreate = false` fields it names, and the entity schema marks a read-only field `readOnly`

The create handler gives every domain column that the create schema leaves out for
`@Field(readOnly = true)` or `@Field(inCreate = false)` the value a new instance of the entity holds
(its field initialiser, else `null` or the primitive default) before it calls the service's `save`.
In earlier versions a `POST` body that named such a field stored the value it carried. A field in a
system role (key, owner, audit, version, soft delete) keeps its own rule, as before.

A client that follows the published create schema sends none of these fields and sees no change, and
an initialiser such as `status = DRAFT` survives. A client that set one of them through `POST`
gets the initial value back. To keep a way to set it, drop `readOnly` or `inCreate = false` from
the field, or set it in the service's `save`, which runs after the reset. The entity schema of the
OpenAPI document marks a `readOnly = true` field `readOnly: true`; a field that is only
`inCreate = false` is not marked.

### The versions an application inherits move

Four sets of versions a build gets from exeris-tooling change.

- **`exeris-app-parent` pins newer Maven plugins**, in `pluginManagement` and, for the jar and
  dependency plugins, in the parent's build block:

  | Plugin | 0.11.0 | 0.12.0 |
  |:--|:--|:--|
  | `maven-enforcer-plugin` | 3.5.0 | 3.7.0 |
  | `maven-compiler-plugin` | 3.14.1 | 3.16.0 |
  | `maven-surefire-plugin` | 3.2.5 | 3.7.0 |
  | `maven-failsafe-plugin` (`exeris-integration-tests` profile) | 3.2.5 | 3.7.0 |
  | `maven-jar-plugin` | 3.4.2 | 3.5.1 |
  | `maven-dependency-plugin` | 3.8.1 | 3.11.0 |

  The application's jar and `target/lib/` are written as before, and a jar with no
  `exeris.mainClass` still carries no `Main-Class`. An application that declares one of these
  plugins with its own version in its own `<build><plugins>` keeps that version. A script that
  reads Maven's console output for a plugin line, such as `--- failsafe:3.2.5:...`, reads the new
  version after this step; match the goal and the execution id, not the version. Failsafe 3.7.0
  reads only `skipITs`, so the parent sets `skipTests` to `false` and `skipITs` from `skipTests` in its
  `<properties>`: an application that inherits the parent skips the integration tests with
  `-DskipTests` and with `-DskipITs` as before, and one that sets `skipITs` in its own POM keeps
  its value. An application that copied the build block (route 2 of the README) moves the same entries in its own POM and
  adds the two properties, or `-DskipTests` leaves its integration tests running.
- **`exeris-app-bom` manages H2 2.5.252** (was 2.3.232), the version `exeris-kernel-community`
  0.13.2 runs its own tests on. The generated integration tests boot on it. An application that
  sets `h2.version` or declares H2 with its own version keeps it.
- **A project written by `exeris-initializr` declares JUnit 6.1.3** (was 5.11.4), the version the
  kernel BOM manages, and H2 2.5.252. A project scaffolded earlier keeps its own `pom.xml`:
  nothing changes in it until its owner edits the file. To follow, set the `junit-jupiter`
  version to 6.1.3 and the H2 version to 2.5.252 in that POM.
- **`exeris-tooling-bom` manages newer libraries**, for a build that imports it (it is the bill of
  materials of this reactor, not of an application): JUnit 6.1.3 (was 5.11.4, with
  `junit-platform-launcher` at the same version, was 1.11.4), Jackson 2.x 2.23.1 (was 2.18.11),
  JavaPoet 0.24.0 (was 0.15.0), swagger-parser 2.1.49 (was 2.1.45) with swagger-core 2.2.55 (was
  2.2.52), compile-testing 0.24.0 (was 0.21.0) and H2 2.5.252 (was 2.3.232).

Nothing the build writes into `src/main/generated` changes.

### `exeris-codegen-ts`: a childless entity-bound LIST iterates the store

A `LIST` block bound to an entity and declared without children used to render an empty element although the page component loaded the store. It now renders `@for (<entity> of <entity>Store.entities(); track <entity>.<primary key>)` with one `<li>` per row, showing the bound `path` when the binding names one. A childless entity-bound `GRID` still renders an empty element.

Regenerate; a page with such a block changes. Nothing else needs doing.

### `exeris-codegen-ts`: a form without a control no longer imports `FormField`

An entity whose every field is server-owned (system, read-only, or outside the create and update bodies) produces a form with no control. Its component used to declare `imports: [FormField]` and import `FormField` from `@angular/forms/signals`, which `ng build` reports as NG8113 (unused standalone import). The generated form now leaves `FormField` out of the import line and omits the `imports` entry of the `@Component` decorator when it renders no control. A form with at least one control is unchanged.

Regenerate; no action is needed unless you edited a generated form of such an entity, in which case remove `FormField` from its imports.

### `exeris-codegen-ts`: the emitted app depends on zod 4

The emitted `package.json` declares `"zod": "^4.6.6"`, where it declared `"^3.24.0"`; the 3.x line has no release that fixes its published advisory. A `Map` field, bare or parameterised, is emitted with a key schema: `z.record(z.string(), z.unknown())` and `z.record(z.string(), z.number().int().nullable())`, where zod 3 took the value schema alone and zod 4 refuses that form. The other schemas are emitted with the same text and run zod 4's validators, which are not zod 3's for the string formats (`uuid`, `email`, `url`). A `UUID` field's `z.string().uuid()` rejects ids whose version or variant bits are not RFC 9562 (for example `11111111-1111-1111-1111-111111111111`), where zod 3 accepted any 8-4-4-4-12 hex string; `z.guid()` is the permissive form, for an app that parses seeded or non-RFC ids with the exported schemas.

Regenerate, then run `npm install` so the app resolves zod 4. An app that declares `zod` in its own `package.json` under a 3.x range must move it to `^4.6.6`, and any hand-written schema beside the generated ones must use the zod 4 API, for which `z.record` takes a key schema and a value schema. An app that generates with `--no-zod` has no zod dependency and is unchanged.

### `exeris-codegen-ts`: a list shows a search box where `@UI(searchable)` is set

The generated list page offers a search box when the entity's `uiMetadata.searchable` is `true` and at least one `@Field(searchable)` String field exists. The box sends the list route's `search` parameter, applied when the text is committed (Enter or leaving the field), trimmed and cut to the 100 characters the route accepts:

```html
<input
  #searchBox
  type="search"
  (change)="setSearch(searchBox.value)"
  placeholder="Search consignments"
  aria-label="Search consignments"
  maxlength="100"
  data-testid="list-search"
  class="exeris-input sm:w-auto"
/>
```

The list component gains `searchText`, `setSearch(value)` and a `search` member in the page request; `filtersActive` also holds while a term is set.

`@UI` writes `searchable` as `true` when the attribute is left unset, so an entity that carries a type-level `@UI` and a searchable field now shows the box after regenerating. To keep the list as it was, set `@UI(searchable = false)`. An entity with no type-level `@UI`, or with no searchable String field, emits no box.

### `exeris-codegen-ts`: sitemap.xml and robots.txt for a prerendered site

Under `render: 'ssg'` with the scaffold on, two keys in `exeris-codegen.json` ask for a sitemap:

```json
{ "render": "ssg", "sitemap": true, "siteUrl": "https://example.com" }
```

The run then writes `src/sitemap.xml` and `src/robots.txt`, and the generated `angular.json` copies both to the root of the build output. For two `PAGE` views, `home` and `about-us`, the files are:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
  <url>
    <loc>https://example.com/about-us</loc>
  </url>
  <url>
    <loc>https://example.com/home</loc>
  </url>
</urlset>
```

```
User-agent: *
Allow: /
Sitemap: https://example.com/sitemap.xml
```

The sitemap lists the pages the static build prerenders: `PAGE` views whose route has no parameter or wildcard and that read no entity data. A parameterised page, an entity page, a `SECTION` view and the `''` redirect page are not listed. The URLs are sorted, XML-escaped and percent-encoded per path segment, and the files carry no `lastmod`, so the bytes depend on the metadata and the configuration only. A path prefix in `siteUrl` (`https://example.com/docs`) is kept. With no page to list, `sitemap.xml` is not written and `robots.txt` has no `Sitemap` line.

`sitemap: true` without `siteUrl`, or with a `siteUrl` that is not an absolute `http(s)` URL without a query or fragment, stops generation with `SitemapConfigError` and writes nothing: the generator knows no host to build absolute URLs from.

Ownership: `src/sitemap.xml` and `src/robots.txt` are generator-owned. Every run rewrites them, and a run that no longer produces them deletes them; edits to them are lost, so a hand-written `robots.txt` belongs in an app that leaves `sitemap` off. `angular.json` is a seed the generator writes once, so an app that already has one must add the two asset entries itself, next to the favicon entry:

```json
{ "glob": "robots.txt", "input": "src", "output": "/" },
{ "glob": "sitemap.xml", "input": "src", "output": "/" }
```

The change does not apply to an app with `render: 'csr'` (the default), to one with `scaffold: false` (the consumer owns the app and its assets; nothing is emitted), or to one that leaves `sitemap` unset: its output is unchanged. The two keys are file-only and have no CLI flag.

### `exeris-codegen-ts`: an action button is labelled by `@Action(label)`

The action buttons of the detail view and of the list rows read `ActionMetadata.displayName`, which the SDK reader writes from `@Action(label)`. An action with `label = "Send it out"` now reads:

```html
<button type="button" (click)="runAction('dispatch')" [disabled]="actionPending()" data-testid="action-dispatch" class="exeris-btn exeris-btn-secondary">Send it out</button>
```

`@Action(label)` has no default, so every action the processor writes carries a label and every generated action button takes it. Only metadata with a blank or absent `displayName` keeps the title-cased method name. The action is still addressed by its name: the `data-testid`, the handler and the request path do not change. A test that finds a button by its text needs the declared label.

### `exeris-codegen-ts`: `@NavMenu` parent, permissions, badge and the other presentation attributes shape the sidebar

When some entity declares `@NavMenu`, the sidebar of `shell/app-shell.component.ts` reads these attributes besides the ones it read before (`group`, `label`, `icon`, `order`, `groupOrder`, `groupIcon`, `hidden`):

- `parent` opens a `<details data-testid="nav-submenu-<parent>">` inside the entity's group, holding every entry of that parent name; it is `open` when any of its entries sets `expanded`, and it sorts among its siblings by the smallest `order` it holds.
- `badge` and `badgeColor` (`primary`, `accent` or `warn`, `accent` when unset) render a `nav-badge-<label>` pill after the label. A badge that is an expression (starts with `@` or `#`) renders nothing: the shell has nothing to evaluate it with.
- `tooltip` becomes `title`, `openInNewTab` adds `target="_blank" rel="noopener noreferrer"`, and `divider` (`BEFORE` or `AFTER`) adds a `role="separator"` rule around the link.
- `routePath` replaces the link's route; an `http://` or `https://` value is linked with `href` and no router. `queryParams` (`key=value&key=value`) become the link's `[queryParams]`, or are appended to an absolute `href`.
- `permissions` hides the entry unless `AuthService.hasAnyPermission(...)` admits the signed-in user, the call `requireAnyPermission` makes for a guarded route. Repeated names are dropped as the guards drop them. A group or submenu whose entries are all gated is hidden with them.

```html
@if (auth.hasAnyPermission(['consignment:read'])) {

<a routerLink="/consignments"
   [queryParams]="{ 'state': 'open', 'page': '1' }"
   target="_blank"
   rel="noopener noreferrer"
   title="Goods in transit"
   routerLinkActive="..."
   class="...">
  <span class="mr-3 text-xl">📁</span>
  Consignments
  <span data-testid="nav-badge-Consignments" class="... bg-indigo-100 ...">NEW</span>
</a>
<div role="separator" class="my-2 border-t border-gray-200 dark:border-gray-700"></div>
}
```

When an entry declares `permissions`, `AppShellComponent` imports `AuthService` from `../core/auth.service` and injects it as `auth`. That file is the seed the route guards use; it is now also emitted when no route demands identity but a menu entry declares permissions (without the interceptor or the guards). `@NavMenu(roles)` is still not read.

An entity with no `@NavMenu` keeps the sidebar it had. An entry that sets none of these attributes is emitted as before.

### `exeris-codegen-ts`: `@Tab` lazy, badge, disabled and cssClass shape the tab strip

The tab strip of the detail view and of the form reads the attributes below. A tab that sets none of them is emitted as before.

- `disabled` makes the button inert (`disabled aria-disabled="true"`, dimmed) and the strip opens on the first tab that is not disabled.
- `cssClass` adds the declared classes to the tab's panel; a token that could break the attribute is dropped.
- `badgeField` and `badgeColor` (`primary`, `accent` or `warn`, `primary` when unset) show a count beside the label, read from the loaded record: an array's length, any other value as text, nothing when it is empty. A `badgeField` that names no field of the entity shows nothing. A form shows the badge once the record to edit has loaded.
- `lazy` renders the panel's content once its tab has been selected and keeps it afterwards, through a `loadedTabs` signal:

```html
<div role="tabpanel" id="panel-details" aria-labelledby="tab-details" [hidden]="activeTab() !== 'details'" data-testid="tabpanel-details">
  @if (loadedTabs().has('details')) {
    ...
  }
</div>
```

```html
<span class="mr-2">📋</span>Details@if (tabBadge(entity()?.parcels); as badge) {<span data-testid="tab-details-badge" class="ml-2 inline-flex ... bg-red-100 ...">{{ badge }}</span>}
```

The component gains `loadedTabs` and `tabBadge(value)` only when a tab uses them. `disabledWhen` and `visibleWhen` are still not read.

### `exeris-codegen-ts`: an event interface declares the fields the publisher sends and no other

The generated Java publisher sends the payload record of a `@DomainEvent`: its `payloadFields`, without its `sensitiveFields`, and without a name the entity declares no field for. The TypeScript interfaces now declare the same set.

- `<Entity><Event>Event` in `events/<entity>.events.ts` and `DomainEvent` in `events/event-bus.service.ts` no longer declare `occurredAt`, `userId` and `correlationId`. No frame carries them, so a read of one gave `undefined`. `id`, `aggregateId`, `aggregateType` and `type` are unchanged, and `parseEvent` no longer builds the three.
- `<Entity><Event>Payload` and the spectate payload `<Entity><Event>SpectatePayload` no longer declare a sensitive field, and no longer declare `unknown` for a name no entity field carries.

For an `Order` event listing `payloadFields = {"orderId", "customerEmail", "total"}` with `sensitiveFields = {"customerEmail"}`, the payload interface was:

```ts
export interface OrderPlacedPayload {
    orderId: string;
    customerEmail: string; // sensitive: redacted before publish
    total: string;
}
```

and is now:

```ts
export interface OrderPlacedPayload {
    orderId: string;
    total: string;
}
```

An event whose payload resolves to no field is emitted as before, with the `// No additional payload fields` comment. Code that reads `occurredAt`, `userId`, `correlationId` or a sensitive member of an event no longer compiles; remove the read. The frame carries no envelope field, so none replaces them here.

### `exeris-codegen-ts`: view routes, navigation and prerendered paths are in files the generator rewrites on every run

With `scaffold: true`, the entity routes, the view routes, the sidebar and the prerendered paths are no longer written into the seeds `app.routes.ts`, `app.component.ts` and `app.routes.server.ts`. Three files the generator rewrites on every run hold them, and the seeds import and compose those files:

| File | Class | Holds |
|:--|:--|:--|
| `src/app/app.routes.generated.ts` | owned | `generatedRoutes`: one empty-path route whose component is `AppShellComponent` and whose children are the entity routes (with their `canActivate`) and the view routes; `notFoundRoutes`, the not-found routes (ts-08) |
| `src/app/shell/app-shell.component.ts` | owned | `AppShellComponent`: the header, the sidebar, and the `<main>` that holds the router outlet |
| `src/app/app.routes.server.generated.ts` | owned, `render: 'ssg'` only | `generatedServerRoutes`: the prerendered view paths |
| `src/app/app.routes.ts` | seed | the landing redirect, `...generatedRoutes`, your own routes, `...notFoundRoutes` |
| `src/app/app.routes.server.ts` | seed, `render: 'ssg'` only | the root `Prerender` entry when the app has a redirect, `...generatedServerRoutes`, the `**` `Client` entry |
| `src/app/app.component.ts` | seed | `<router-outlet />` |

The owned files are in the manifest, so a view added to the metadata, or removed from it, changes them on the next run without `--overwrite`, and a file the run stops producing is pruned. The seeds are kept as they are.

An app generated by 0.11 keeps the seeds it has. It still builds and still routes the views it had, but a view added after the upgrade gets no route, no sidebar link and no prerendered page until its seeds import the owned files. The run says so when it keeps an `app.routes.ts` that does not import `app.routes.generated`:

```text
src/app/app.routes.ts was kept and does not import app.routes.generated.
```

To take the new shape, edit the seeds by hand. A 0.11 `app.routes.ts`, here the one `node scripts/gen-sample-app.mjs <dir> --ssg` writes, with four `@View` pages:

```ts
import { Routes } from '@angular/router';
import { aboutRoutes } from './pages/about.route';
import { footerRoutes } from './pages/footer.route';
import { homeRoutes } from './pages/home.route';
import { postRoutes } from './pages/post.route';

export const routes: Routes = [
  {
    path: '',
    redirectTo: 'about-us',
    pathMatch: 'full'
  },
  ...aboutRoutes,
  ...footerRoutes,
  ...homeRoutes,
  ...postRoutes,
];
```

becomes, in 0.12:

```ts
import { Routes } from '@angular/router';

import { generatedRoutes, notFoundRoutes } from './app.routes.generated';

export const routes: Routes = [
  {
    path: '',
    redirectTo: 'about-us',
    pathMatch: 'full'
  },
  ...generatedRoutes,
  // Routes of your own go here, before notFoundRoutes.
  ...notFoundRoutes,
];
```

1. In `app.routes.ts`, delete the imports of `./pages/*.route`, the guard import from `./core/route-guards` and every entity route and view spread the generator wrote, add the import of `generatedRoutes` and `notFoundRoutes`, and put `...generatedRoutes` where the generated routes were. Keep the redirect and any route you added yourself; a route of your own goes before `...notFoundRoutes`.
2. Replace `app.component.ts` in the same change. The sidebar and the `<main>` now live in `AppShellComponent`, a parent of the generated routes: an `app.component.ts` that still renders its own header, sidebar and `<main>` around the outlet shows them twice. Its template becomes:

   ```ts
   import { ChangeDetectionStrategy, Component } from '@angular/core';
   import { RouterOutlet } from '@angular/router';

   @Component({
     selector: 'app-root',
     standalone: true,
     changeDetection: ChangeDetectionStrategy.OnPush,
     imports: [RouterOutlet],
     template: `<router-outlet />`,
   })
   export class AppComponent {
     title = 'Exeris Foundation';
   }
   ```

   Edits made by hand to the sidebar or the header have no place in a seed any more: `shell/app-shell.component.ts` is rewritten on every run. Take the navigation from `@NavMenu`, and put anything else around the outlet in your own components.
3. Under `render: 'ssg'`, replace the prerender entries in `app.routes.server.ts` with `...generatedServerRoutes`, keeping the root entry and the `**` entry:

   ```ts
   import { RenderMode, ServerRoute } from '@angular/ssr';

   import { generatedServerRoutes } from './app.routes.server.generated';

   export const serverRoutes: ServerRoute[] = [
     { path: '', renderMode: RenderMode.Prerender },
     ...generatedServerRoutes,
     { path: '**', renderMode: RenderMode.Client },
   ];
   ```

   A `getPrerenderParams` entry you added for a parameterised route stays in this seed, before `{ path: '**' }`.

Regenerating into a fresh directory and comparing the three seeds is the quickest way to see the target. `--overwrite` also replaces them, with the loss of every edit made to them.

This does not apply with `scaffold: false`: no seed is written, `view.routes.ts` and `view.routes.server.ts` keep their shape, and the app's own routes file imports them as before. It does not change which views are routed in this release: every view with a route is in `generatedRoutes`, as it was in the seed, and the layout shell and the single `<main>` per page are not part of it. The not-found route is ts-08.

### `exeris-codegen-ts`: an optional action parameter is optional in the service method

The service method of an action takes an `@ActionParam(required = false)` parameter as optional, and
documents a parameter that declares a `description`. For an `escalate` action with the parameters
`reason` (required), `level` (optional), `approver` (required) and `note` (optional, described):

```ts
/**
 * Execute escalate action
 *
 * @param reason - Why the ticket is escalated
 * @param note - Free text
 */
escalate(id: string, reason: string, level: string | undefined, approver: string, note?: string): Observable<Ticket> {
```

An optional parameter that no required parameter follows is written `note?: string`. TypeScript
refuses a required parameter after an optional one, so an optional parameter that a required one
follows keeps its position and is typed `string | undefined`: pass `undefined` for it. A required
parameter is typed as before. Every call that compiled keeps compiling.

This does not apply to the detail view and the list rows, which still offer a button only for an
action without parameters, and to a parameter of a streaming action, whose client is the action
stream client.

### `exeris-codegen-ts`: HERO, CARD, IMAGE, RICH_TEXT and NAV take typed props

The `props` of a HERO, CARD, IMAGE, RICH_TEXT or NAV block is a JSON object checked against that block's definition in `block-props.schema.json`. In 0.11 the same attribute was free text that the generator printed inside the element. The generator now writes the values into the template as HTML, so the prerendered page carries them, and it fails the run when the props do not hold.

An author of 0.11 text props changes each of the five blocks:

| Block | 0.11 `@Block(props)` | 0.12 `@Block(props)` |
|:--|:--|:--|
| HERO | `Welcome` | `{"title":"Welcome"}`, with optional `eyebrow`, `lede`, `image` and `links` |
| CARD | `Authored content` | `{"title":"Authored content"}`, with optional `eyebrow`, `body`, `href` and `image` |
| IMAGE | `Team photo` | `{"src":"/assets/team.png","alt":"Team photo"}`, with optional `width` and `height` (both or neither), `caption` and `loading` |
| RICH_TEXT | `About this site` | `{"markdown":"About this site"}` |
| NAV | `Links` | `{"links":[{"label":"Home","href":"/home"}]}`, with an optional `label` |

A key the definition does not list is refused. Text that is not a JSON object fails generation, naming the view, the node and the key:

```text
view 'Home': the HERO block at regions[0].components[0]: props are not valid JSON (SyntaxError: Unexpected token 'W', "Welcome" is not valid JSON); a HERO block takes a JSON object (see block-props.schema.json): Welcome
view 'Home': the HERO block at regions[0].components[0]: props do not match the HERO definition in block-props.schema.json: key 'colour' is not a key of this block
```

A block with no props renders its wrapper and its children with no typed content and is not validated. Props that are present are validated, an empty object `{}` included, so give a block either no props or the props its definition requires.

#### What each block emits

The values below are the output of the sample app the generator's CI builds. Text is escaped for HTML and for Angular template syntax (`{`, `}` and `@` become entities, and `{{` is written so that it does not open an interpolation).

HERO, with a link to a route:

```html
<section class="exeris-hero bg-exeris-primary text-white p-8 rounded-md" data-block="HERO">
  <p class="exeris-hero-eyebrow text-sm uppercase tracking-wide">Static site</p>
  <h2 class="exeris-hero-title text-3xl font-bold">A front with no backend</h2>
  <p class="exeris-hero-lede mt-2 text-lg">Pages {{ '{' }}&#123; authored &#125;&#125; at build time</p>
  <div class="exeris-hero-links mt-4 flex gap-4">
    <a routerLink="/about-us" class="exeris-link exeris-link-primary">Read more</a>
  </div>
</section>
```

CARD, whose `href` links its title:

```html
<article class="exeris-card p-4" data-block="CARD">
  <h3 class="exeris-card-title text-lg font-semibold"><a routerLink="/about-us">Authored content</a></h3>
  <p class="exeris-card-body">Typed props</p>
</article>
```

IMAGE, with a caption:

```html
<figure class="exeris-image" data-block="IMAGE">
  <img src="/assets/diagram.svg" alt="How a page is built" width="640" height="360" loading="lazy" class="max-w-full h-auto">
  <figcaption>From metadata to HTML</figcaption>
</figure>
```

RICH_TEXT, from the markdown `## About this site`, a paragraph with `**metadata**` and `` `no` ``, and a list:

```html
<div class="exeris-rich-text prose dark:prose-invert max-w-none" data-block="RICH_TEXT">
  <h2>About this site</h2>
  <p>Built from <strong>metadata</strong>, with <code>no</code> runtime parser.</p>
  <ul>
    <li>typed props</li>
    <li><a href="https://example.com/docs">the docs</a></li>
  </ul>
</div>
```

NAV:

```html
<nav class="exeris-nav flex gap-4" data-block="NAV" aria-label="Footer">
  <ul class="flex gap-4">
    <li><a routerLink="/home" class="exeris-link">Home</a></li>
    <li><a href="https://example.com/docs" class="exeris-link">Docs</a></li>
  </ul>
</nav>
```

RICH_TEXT renders paragraphs, headings `##` to `####`, emphasis, strong, inline code, links and flat lists at generation time; raw HTML and every other construct is written as text. The emitted app gains no markdown dependency and no `innerHTML` binding.

#### Links and image sources

A url that starts with `/` is a `routerLink`; `http:`, `https:`, `mailto:`, `tel:` and `#` are an `href`. Any other scheme, `javascript:` included, fails generation naming the key. An image `src` is an absolute path or an `http(s):` url. A page that has a `routerLink` imports `RouterLink` from `@angular/router`.

#### The schema

`block-props.schema.json` (JSON Schema 2020-12) ships in the package and is exported as `@exeris/codegen-ts/schemas/block-props.schema.json`; the generator validates with the Zod schemas the file is derived from, so a third party that validates with the file gets the same answers. Removing or narrowing a key of it is breaking, and adding an optional key is additive.

GRID, CONTAINER, LIST, SLOT and FORM are not affected: their `props` print as before. `exeris-codegen-ts` gains no runtime dependency: its dependencies stay `commander`, `picocolors` and `zod`.

### `exeris-codegen-ts`: a `**` route to a not-found page, and `404.html` under `render: 'ssg'`

An address the app has no page for now resolves to a not-found page, and a static build writes `404.html`.

The not-found page is the `PAGE` view whose `route` is `404`. Two such views fail generation:

```text
Views About, Missing all declare the route "404". The not-found page is the one PAGE view whose route is "404": give all but one another route.
```

With `scaffold: true`, `notFoundRoutes` in the owned `src/app/app.routes.generated.ts` holds the route. With a view routed at `404` (here a view `NotFound`, from `node scripts/gen-sample-app.mjs <dir> --ssg`), it routes `**` to the view's component inside `AppShellComponent`; the view is also routed at `404` with the other pages:

```ts
export const notFoundRoutes: Routes = [
  {
    path: '',
    component: AppShellComponent,
    children: [
      {
        path: '**',
        loadComponent: () => import('./pages/not-found.component').then((m) => m.NotFoundPageComponent),
        title: 'Not found',
        data: { view: 'NotFound' },
      },
    ],
  },
];
```

With no such view, the generator writes the owned `src/app/shell/not-found.component.ts` (`NotFoundComponent`, a heading and a link to `/`) and `notFoundRoutes` routes it at `404` and as `**`:

```ts
export const notFoundRoutes: Routes = [
  {
    path: '',
    component: AppShellComponent,
    children: [
      {
        path: '404',
        loadComponent: () => import('./shell/not-found.component').then((m) => m.NotFoundComponent),
        title: 'Page not found',
      },
      {
        path: '**',
        loadComponent: () => import('./shell/not-found.component').then((m) => m.NotFoundComponent),
        title: 'Page not found',
      },
    ],
  },
];
```

The not-found view is left out of the sidebar and is never the target of the `''` redirect. A view named `NotFound` exports its route const as `notFoundPageRoutes`, because `notFoundRoutes` is the name of the aggregate in the module that imports it; the same holds for a view named `Generated` or `View`, whose consts would be `generatedPageRoutes` and `viewPageRoutes`.

Under `render: 'ssg'` the generated server routes prerender `404`, whether a view or the default page serves it, and the generator writes the owned `exeris-postbuild.mjs` at the project root. It reads `outputPath` from `angular.json` and copies `<browser>/404/index.html` to `<browser>/404.html`; it imports nothing outside `node:`. The scaffold's `package.json` runs it after the build:

```json
"build": "ng build && node exeris-postbuild.mjs",
```

`sitemap.xml` lists every prerendered `PAGE` view, so a view routed at `404` is listed. The default page is not a view and is not listed.

An app generated earlier keeps its seeds, and what each needs depends on how far it has taken ts-07:

- An app whose `app.routes.ts` spreads `...notFoundRoutes` (the seed ts-07 writes) needs nothing: `notFoundRoutes` was an empty array and now holds the routes, the default page is written, `404` is added to `app.routes.server.generated.ts`, and `app.routes.server.ts` is unchanged.
- An app whose `app.routes.ts` still lists its routes itself (before ts-07) gets no `**` route until it takes ts-07; the generator keeps the file and prints the warning that step describes.
- Under `render: 'ssg'`, a kept `package.json` still reads `"build": "ng build"` and writes no `404.html`: the build step does not run `exeris-postbuild.mjs`, which the run now writes. Change the script by hand:

  ```json
  "build": "ng build",
  ```

  becomes

  ```json
  "build": "ng build && node exeris-postbuild.mjs",
  ```

  With `package.json` left as it is, the host's own rule for an unknown address applies, as before. The run prints a warning that names this step when it keeps a `package.json` whose build script does not run `exeris-postbuild.mjs`.
- Under `render: 'csr'`, `exeris-postbuild.mjs` is not generated and an existing one is pruned. A kept `package.json` whose build script still runs it fails `npm run build`: remove `&& node exeris-postbuild.mjs` from the script. The run prints a warning that names the step.

With `scaffold: false`, `view.routes.ts` also exports `notFoundRoutes`: `[]` with no view routed at `404`, and otherwise the `**` route to the view's component, with no shell around it in this release:

```ts
export const notFoundRoutes: Routes = [
  {
    path: '**',
    loadComponent: () => import('./pages/not-found.component').then((m) => m.NotFoundPageComponent),
    title: 'Not found',
    data: { view: 'NotFound' },
  },
];
```

Spread it after the app's own routes, as the last entry of the routes file: `...viewRoutes, ...ownRoutes, ...notFoundRoutes`. With the scaffold off the generator writes no default page, no `exeris-postbuild.mjs` and no `404.html`; the app's build produces `404.html` from the prerendered `404` page, which `view.routes.server.ts` lists when the view reads no entity data.

A view routed at `404` that reads entity data is not prerendered. Under `render: 'ssg'` the run prints a warning that names the view, and emits the same files; `exeris-postbuild.mjs` then stops the build with `exeris-postbuild: <browser>/404/index.html does not exist, so 404.html cannot be written.`

### `exeris-codegen-ts`: a peer's contract from a jar or a Maven coordinate

A peer declared in `exeris-codegen.json` takes `coordinate` where it took only `path`, and `--peer` takes the same two forms:

```json
{
  "peers": [
    { "name": "billing", "coordinate": "eu.acme:billing:1.2.0" },
    { "name": "shipping", "path": "../shipping/target/shipping-1.0.0.jar" }
  ]
}
```

```bash
exeris-gen generate --peer billing=mvn:eu.acme:billing:1.2.0 --peer shipping=../shipping/target/shipping-1.0.0.jar
```

A peer gives exactly one of `path` and `coordinate`; a configuration that gives both or neither fails when it is read. A `path` is a contract directory, a directory that holds `META-INF/exeris/contract/`, or a `.jar`, whose entries directly under `META-INF/exeris/contract/` are read in memory and nothing is extracted. A backend built with `exeris:contract` carries that directory in its main jar.

A coordinate names the backend's main jar. It is looked up in the local Maven repository, then in the remote repositories in order. Two optional keys set them, both file-only:

```json
{
  "mavenLocalRepository": "~/.m2/repository",
  "mavenRepositories": ["https://repo.maven.apache.org/maven2"]
}
```

Those values are the defaults. A remote repository must be an `https://` URL. A download is a release version only, is checked against the repository's `.sha1` before use, and is held in memory, never cached. A version ending in `-SNAPSHOT` resolves from the local repository only. No credential is read, so a repository that needs one is not reachable; install the peer into the local repository instead. The reader does not run Maven or Java.

A directory and a jar share these rules: the manifest is required and its `schemaVersion` is at least 2, members of the manifest the reader does not know are ignored, only `cap-manifest.json`, `enum_*.json` and entity files are read, and peers are processed sorted by declared name. They differ in one respect: a jar is read only directly under `META-INF/exeris/contract/`, while a directory is searched recursively, so the documented `exeris-metadata/` subdirectory of a contract directory is still read. A refusal names the peer. Examples:

```
peer 'billing': eu.acme:billing:1.2.0 is a SNAPSHOT, which resolves from the local repository only, and /home/me/.m2/repository/eu/acme/billing/1.2.0/billing-1.2.0.jar does not exist. Install the peer into the local repository, or declare a release version
peer 'billing': checksum not verified: https://repo.maven.apache.org/maven2/eu/acme/billing/1.2.0/billing-1.2.0.jar hashes to <actual>, its .sha1 says <expected>
```

The change does not apply to an app that declares no peer, or one whose peers are all directories: the configuration and the output are unchanged. The two repository keys have no CLI flag.

### `exeris-codegen-ts`: a CUSTOM block's component is found by its selector, and `customBlocks` is an override

No action is needed: a configuration whose `customBlocks` names every `customType` its views use generates the same output and reads no directory. What is new is that the map no longer has to list them.

For a CUSTOM block with `customType` `StatTile` and no `customBlocks` entry, the CLI reads `customBlocksDir`, which defaults to `src/app/blocks` under the app root (`outputPath` with `scaffold: true`, the working directory with `scaffold: false`). The component is the one `*.ts` file directly in that directory, not `*.spec.ts`, that declares `selector: 'stat-tile'`, the element the page emits. Its class is the first `export class` after the literal. This file:

```ts
@Component({
  selector: 'stat-tile',
  template: `<p>{{ props().label }}</p>`,
})
export class StatTileComponent {
  readonly props = input<{ label?: string }>({});
}
```

at `src/app/blocks/stat-tile.component.ts` gives the page `src/app/pages/home.component.ts` the import it had from the map entry `{ "import": "../blocks/stat-tile.component", "symbol": "StatTileComponent" }`:

```ts
import { StatTileComponent } from '../blocks/stat-tile.component';
```

`exeris-gen init` writes `"customBlocksDir": "src/app/blocks"` in both presets. The key is relative to the app root, so what it resolves to depends on the scaffold:

| Preset | `outputPath` | `scaffold` | Block directory read | Pages written to |
|---|---|---|---|---|
| default | `src/app/generated` | `true` | `<project>/src/app/generated/src/app/blocks` | `<project>/src/app/generated/src/app/pages` |
| `--views-only` | `src/app/generated` | `false` | `<project>/src/app/blocks` | `<project>/src/app/generated/pages` |

With the scaffold on, put the components under the output directory's own `src/app/blocks`, or set `customBlocksDir` to the path under the output directory where they live. A symbolic link in the directory counts when it resolves to a regular file inside the app root; any other link is ignored. A `selector` literal inside a comment or inside another string is not a match.

An entry in `customBlocks` still wins, and its `customType` is not looked up; keep one when the file's selector is not the kebab-cased `customType`, or the file is outside `customBlocksDir`.

A `customType` that has no entry and no matching file still fails generation, and the message names the directory read:

```text
CUSTOM block customType 'StatTile' has no customBlocks entry, and no *.ts file directly in /work/app/src/app/blocks/ declares the selector 'stat-tile' (the directory has no component files or does not exist); add the component there, or set customBlocksDir, or add a customBlocks entry
```

Two files declaring the selector fail with `matches 2 files in …: a.ts, b.ts`. A run in a directory that has no block directory, a preview in a scratch directory for one, fails on every CUSTOM block without an entry.

The lookup does not apply to a run that calls `buildGeneratedFiles` itself: it reads no file, and takes the map in `config.customBlocks`. `resolveCustomBlocks` in `custom-blocks.ts` is the function the CLI calls to build it. `customBlocksDir` must stay inside the app root; an absolute path, a `..` that leaves it and a symbolic link that resolves outside are refused. Nothing is written into the directory.

### `exeris-codegen-ts`: a saga and a saga step carry their description in the state machine

`@Saga.description` and `@SagaStep.description` reach `sagas/<entity>.saga.ts`. The state machine
class and each described step entry in `SAGA_STEPS` take a TSDoc line. `SagaStepMetadataSchema`
declares the optional `description`. For a saga described `Fulfils an order` with a `reserve` step
described `Holds stock`:

```ts
const SAGA_STEPS: SagaStep[] = [
  /** Holds stock */
  {
    name: 'reserve',
    ...
  }
];

/** Fulfils an order */
@Injectable({ providedIn: 'root' })
export class OrderFulfilmentStateMachine {
```

The text is one line. A backslash, `@`, `{`, `}`, `<` and `>` take TSDoc's backslash escape, and a
`*/` is written `* /`: `Holds stock */ {@link X}` becomes `Holds stock * / \{\@link X\}`.

This does not apply to a saga or step without a description, whose output is unchanged byte for
byte. The `SagaStep` interface and the machine's members do not change.

### `exeris-codegen-ts`: `@View.layout` is a shell, only a `PAGE` view is a page, and the document has one `<main>`

Three things change in the output for `@View`.

**1. A layout holds the header, the navigation and the footer of the pages that declare it.** Every distinct `@View.layout` value is a layout. `layouts/<kebab>.layout.ts` is written for it and rewritten on every run. A `SECTION` view with that layout has one region whose slot is `header`, `nav`, `aside` or `footer`, and the layout renders the view in that slot, around the `<main>` that holds the router outlet. For `layout = "Site"` and sections in the `header`, `nav` and `footer` slots, `node scripts/gen-sample-app.mjs <dir> --ssg` writes `src/app/layouts/site.layout.ts`:

```ts
@Component({
  selector: 'app-site-layout',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterOutlet, FooterPageComponent, SiteHeaderPageComponent, SiteNavPageComponent],
  template: `
    <div class="exeris-layout">
      <header><app-site-header-page /></header>
      <div class="exeris-layout-nav"><app-site-nav-page /></div>
      <main><router-outlet /></main>
      <footer><app-footer-page /></footer>
    </div>
  `,
})
export class SiteLayout {}
```

In `app.routes.generated.ts` the layout is an empty-path parent of the `PAGE` views that declare it, placed before the `AppShellComponent` parent; a page without a layout stays a child of `AppShellComponent`, and so does the sidebar's list of them:

```ts
export const generatedRoutes: Routes = [
  {
    path: '',
    component: SiteLayout,
    children: [
      ...aboutRoutes,
      ...homeRoutes,
    ],
  },
  {
    path: '',
    component: AppShellComponent,
    children: [
      ...notFoundPageRoutes,
      ...postRoutes,
    ],
  },
];
```

A `PAGE` view that declares a layout is therefore no longer wrapped in `AppShellComponent` and no longer has a sidebar link; its navigation is the `NAV` block of the layout's `nav` section. A `SECTION` with another slot, with more than one region, or with a slot another `SECTION` of the same layout fills fails generation with an error naming the views. A `SECTION` with no layout is emitted as a component and placed nowhere.

**2. Only a `PAGE` view is a page.** A `SECTION`, `COMPONENT` or `FRAGMENT` view keeps `pages/<kebab>.component.ts` and loses `pages/<kebab>.route.ts`, its route, its prerendered path and its sitemap entry; the next run deletes the route file. The same sample prerendered five routes in 0.11 (`''`, `home`, `about-us`, `footer`, `404`) and prerenders four now, and `footer/index.html` is not written. A `SECTION` view's page component no longer starts with its title as an `<h1>`.

Remove, by hand:

- from `app.routes.ts`, the import and the spread of a `SECTION`, `COMPONENT` or `FRAGMENT` view's route const. An import of a file the run deleted stops the build; the spread of `generatedRoutes` (ts-07) carries every route now;
- from `app.routes.server.ts`, a `getPrerenderParams` or path entry you added for such a view;
- every link to the path such a view used to have: it is no longer a page.

**3. The page root is a `<div>`, and the document has one `<main>`.** A page component's root was `<main class="exeris-page" data-view="About">` and is `<div class="exeris-page" data-view="About">`. The only `<main>` is in the component that holds the router outlet the page renders in: the layout, `AppShellComponent` for a page without a layout, or `ViewMainComponent` with `scaffold: false`. A style or a test that selects `main.exeris-page` selects `.exeris-page` now. An `app.component.ts` or a layout of your own that wraps its outlet in `<main>` shows two `<main>` elements; remove yours.

With `scaffold: true` that is all: the owned files change on the next run, and the seeds `app.routes.ts`, `app.routes.server.ts` and `app.component.ts` need only the edits above (ts-07 holds the rest, and the run prints its warning when the kept `app.routes.ts` does not import `app.routes.generated`).

With `scaffold: false`, `view.routes.ts` has a new shape and `view-main.component.ts` is written beside it, plus `layouts/<kebab>.layout.ts` for each layout. `viewRoutes` is one empty-path parent per layout, then one whose component is `ViewMainComponent` and whose children are the pages without a layout; `notFoundRoutes` routes `**` inside the layout the not-found view declares, or inside `ViewMainComponent`. The consuming app keeps spreading `...viewRoutes` and, last, `...notFoundRoutes`; if its own shell wraps the router outlet in `<main>`, that `<main>` goes. `view-main.component.ts` is not written when every page declares a layout.

This does not apply to an app with no `SECTION` view and no `@View.layout`, except for the page root of point 3 and, with `scaffold: false`, the `ViewMainComponent` parent.

### `exeris-codegen-ts`: no service, store, pages, routes or navigation for an entity with `restApi = false`

An entity whose metadata says `restApi: false` has no route on the kernel application, so the
front writes nothing that calls one. For a `Ledger` with `restApi: false` and an `Account` that
references it, the entity files are:

```text
src/app/types/account.types.ts
src/app/services/account.service.ts
src/app/components/account-form.component.ts
src/app/components/account-list.component.ts
src/app/components/account-detail.component.ts
src/app/stores/account.store.ts
src/app/types/ledger.types.ts
src/app/sagas/ledger.saga.ts
src/app/schemas/account.schema.ts
src/app/schemas/ledger.schema.ts
```

`Ledger` has its types, its Zod schema, its enum module share, its event handler and its saga state
machine, as before. It has no `services/ledger.service.ts`, `stores/ledger.store.ts`, list, form or
detail component, stream client or action stream client, no service, store or form spec, no
`app.routes.generated.ts` route, no sidebar link, no proxy rule, no barrel export of a service or
store, and no row in the route requirements, so it adds none to the bearer interceptor or the
guards. `app.routes.generated.ts` routes `accounts` only:

```ts
      {
        path: 'accounts',
        loadComponent: () => import('./components/account-list.component')
          .then(m => m.AccountListComponent),
        title: 'Accounts - Exeris Foundation'
      },
```

**A reference to it is plain text.** `Account`'s list and detail show the `ledgerId` value as text,
its form renders the field with the control its type gets without a picker, and its detail view
has no "Related records" entry for a `ONE_TO_MANY` into `Ledger`. The foreign key, the routes of
`Account` and the Java side are unchanged.

**A view that binds it fails generation.** A `@View` node whose data source is `ENTITY` with a
`ref` naming such an entity throws a `ViewGenerationError`, because the page reads the entity's
store:

```text
ViewGenerationError: view 'LedgerPage': the LIST block at regions[0].components[0] binds ENTITY 'Ledger', which declares @ExerisDomain(restApi = false) and has no generated store. Remove the binding, or set restApi = true on Ledger.
```

**What to do.** Remove the binding or set `restApi = true` on the entity. Hand-written code that
imports `LedgerService` or `LedgerStore` stops compiling; reach the entity through the Java side
instead, or set `restApi = true`.

**Where it does not apply.** An entity that writes no `restApi` or `restApi: true` is unchanged. An
application that committed the files of such an entity keeps them until it removes them. An app
whose entities all have `restApi: false` also loses the HTTP wiring of the scaffold
(`provideHttpClient()`, the proxy and the `apiUrl` environment entries), unless an emitted file
still imports `@angular/common/http`.

### `exeris-codegen-ts`: an entity whose saga an API trigger starts gets `startSaga(id)` and a start control, and a SCHEDULED trigger is refused

A saga with `trigger.type = API` is started by `POST {base}/{id}/saga`
([ADR-113](adr/ADR-113-saga-trigger-reaches-the-generated-application.md)), and the emitted frontend
calls it. The entity's service declares the answer and the method:

```ts
/** What a saga start answers: the instance it started and the Product the instance belongs to. */
export interface ProductSagaStart {
  instanceId: string;
  correlationId: string;
}

  /**
   * Starts the ProductRestock saga for a record. A repeated start names the same instance.
   *
   * @param id - the id of the record the saga runs for
   */
  startSaga(id: string): Observable<ProductSagaStart> {
    return this.http.post<ProductSagaStart>(`${this.baseUrl}/${id}/saga`, null);
  }
```

The detail view renders a start button, labelled `Start` and the saga's name, beside the entity's
action buttons. It is rendered as they are, with no permission check of its own: the page's route
guard and the server's route-policy row decide who may start the saga. The answer goes to an element
with `data-testid="saga-started"` and a failure to `data-testid="saga-start-error"`; the button is
`data-testid="saga-start"`:

```html
<button type="button" (click)="startSaga()" [disabled]="sagaPending()" data-testid="saga-start" class="exeris-btn exeris-btn-secondary">Start Product Restock</button>
```

`deriveRouteRequirements` gains the row `POST {base}/{id}/saga` of such an entity, after its action
rows, under the entity's requirement.

`loadMetadataFamilies` and `loadMetadataFamiliesFromContents` reject metadata whose saga has
`trigger.type = SCHEDULED` with an error that starts `EXT-PROC-1036`, as the processor and the Java
pipeline do. A processor-written file cannot carry one.

This does not apply to an entity whose saga trigger is `EVENT`, `MANUAL` or absent, whose service,
detail view and route rows are unchanged byte for byte, nor to `sagas/<entity>.saga.ts`, which a
trigger does not change.

### `exeris-codegen-ts`: a client beside each peer's types

A peer's tree gains a client for each entity that serves an HTTP API (`restApi`, which an absent key reads as `true`), exported from that peer's barrel only:

```
peers/billing/client/page.ts            PeerPage<T> and PeerPageRequest, shared by the clients of the peer
peers/billing/client/invoice.client.ts  InvoiceClient
```

The client takes the app's `HttpClient` and the peer's origin, the scheme and authority, and requests the path the app's own `InvoiceService` requests for the same entity, with the same verbs:

```ts
import { InvoiceClient } from './peers/billing';

const invoices = new InvoiceClient(inject(HttpClient), 'https://billing.example.com:8443');
invoices.findAll({ page: 0, size: 20 });   // GET  /invoices?page=0&size=20
invoices.findById(id);                     // GET  /invoices/{id}
invoices.create(data);                     // POST /invoices
invoices.update(id, data);                 // PUT  /invoices/{id}
invoices.delete(id);                       // DELETE /invoices/{id}
```

It defines no resolver: the origin is the address the caller already holds. A peer entity with `restApi = false` keeps its types and has no client. The Java peer client of the same contract sends the same verbs to the same paths.

An app that declares peers regenerates with the new files and two new barrel exports, `PeerPage` and `PeerPageRequest`, besides one `<Entity>Client` per entity. A peer entity named `PeerPage`, `PeerPageRequest` or `<Other>Client` for another entity `<Other>` collides with them and the barrel stops compiling; rename it in the peer.

This does not apply to an app that declares no peer. It does not apply either to a run with no local entity, enum or view, which writes the contracts alone for a consumer that need not be an Angular app, or to a run with `--no-services` (`generateServices: false`): neither writes a client, since it binds `HttpClient`.

### `exeris-codegen-ts`: a standalone saga is a state machine and not an entity

`DomainMetadataSchema` declares `standaloneSaga`, a boolean that defaults to `false`. The processor
writes `true` for a `@Saga` type declared without `@ExerisDomain`, and the generator emits for it its
saga state machine and nothing else: no types, schema, service, store, form, list, detail page,
stream client, route or navigation entry. For `@Saga(name = "Settlement")` on `Settlement`:

```text
src/app/sagas/settlement.saga.ts
```

and, in `src/app/index.ts`, the line

```ts
export { SettlementStateMachine } from './sagas/settlement.saga';
```

An application with a standalone saga and no entity or enum has a barrel with that section only, and
no `types/enums.ts`. Recompile the application with the 0.12.0 processor to write the key: a metadata
file written by an earlier processor has no key and reads as an entity, so its output is unchanged.

An application that imported a type, schema, service or store of a standalone saga declares an
`@ExerisDomain` entity for the data it keeps; the generator emits those for the entity. A peer's
standalone saga produces no type under `peers/<name>/`.

This does not apply to an entity, with or without `@Saga`, whose output is unchanged byte for byte.

### `exeris-codegen-ts`: `--framework` and the `framework` key refuse `react` and `vue`

`exeris-gen` emits Angular only. `--framework react`, `--framework vue` and the same value under
`framework` in `exeris-codegen.json` were accepted and changed nothing; the run wrote Angular. They
are now refused before anything is written, with exit status 1:

```text
Error: framework 'react' is not served: exeris-gen emits Angular only. Use 'angular' or drop the key.
```

**What to do.** Pass `--framework angular`, or remove the flag and the `framework` key; both give
the output the run wrote before.

**Where it does not apply.** `angular`, an absent flag and an absent key are unchanged, and so is
`--styling`: it is accepted and printed, and no generator reads it. The `GeneratorConfig` type
narrows `framework` to `'angular'`, so code that assigns `'react'` or `'vue'` to it stops compiling.

### `exeris-codegen-ts`: a required action parameter has no null in its type

The service method of an action types a parameter declared `required` without `null`, whether it
is bound from the body or from the query. A required parameter of a boxed Java type such as
`Integer` was typed `number | null`, although the generated handler answers `400` to a `null`:

```ts
// before
approve(id: string, times: number | null): Observable<Order>
// after
approve(id: string, times: number): Observable<Order>
```

An optional parameter keeps the type it had. A call that passed a number compiles as before; a
call that passed `null` for a required parameter no longer compiles, and was refused by the
service at run time.

### `exeris-codegen-ts`: the generator runs on Node 22.12 or newer

`@exeris/codegen-ts` declares `"node": ">=22.12.0"` under `engines`; it declared `>=18.0.0`. Its
command-line parser, `commander` 15, needs that version. The application the generator writes
already declares Node 22 or newer.

**What to do.** Run `exeris-gen` on Node 22.12 or newer. On an older Node, `npm install` warns about
the engine, and refuses the package where `engine-strict` is set.

**Where it does not apply.** The options of `exeris-gen` and the files it writes are unchanged.

## 0.13.0 train — regeneration deltas

<!-- BEGIN migration-fragments 0.13.0 -->
Until 0.13.0 is cut, each step of this train is a file of its own under `docs/migration/0.13.0/`,
and the release assembles them here ([how a step is written](migration/README.md)).
<!-- END migration-fragments 0.13.0 -->
