---
title: "ADR-058 — Generated tests: emission channel and dependency contract"
type: adr
visibility: public
owning-repo: exeris-tooling
status: active
slug: adr/ADR-058
---

# ADR-058 — Generated tests: emission channel and dependency contract

- **Status:** ACCEPTED (2026-07-31) · amended 2026-11-07 (Amendment 1 — an opt-in integration-test channel that boots the generated application on H2) · amended 2026-12-15 (Amendment 2 — the integration tests of a build with a tenant-partitioned entity run on PostgreSQL)
- **Repo:** `exeris-tooling`
- **Scope:** tooling / codegen pipeline
- **Visibility:** public
- **Milestone:** 0.7.0 (backlog item **T2**, slice a)
- **Supersedes / superseded by:** —

## Context

The pipeline emits handlers, services, repositories, clients, sagas, events, Flyway migrations and
an OpenAPI document — and **zero tests**. T2 has carried that gap since the completeness audit.

Emitting tests is not simply "one more `*Generator`". It changes the pipeline's shape in two ways
that ADR-015 never had to answer, which is what makes this ADR-triggering rather than a refactor:

1. **A second output root.** Every artefact so far lands in one tree (`src/main/generated/java`)
   owned by one `OutputWriter` and one T13 manifest. A test emitted there would be compiled into
   the application artefact and would put JUnit on its *runtime* classpath.
2. **A dependency contract on the consumer's build.** Tooling emits no `pom.xml`. Whatever a
   generated test imports becomes a hard requirement on every downstream project that turns the
   feature on — a decision about *their* build, made in *our* emitter.

A third question is downstream of those two: what a generated test may legitimately assert without
infrastructure. The generated repository talks to a `TransactionalExecutor`, and faking that means
faking a `PersistenceConnection` / `PersistenceStatement` / `QueryResult` / `RowCursor` stack.

## Decision

### 1. Generated tests are opt-in, and land in their own output root

A new pipeline entry point `CodegenPipeline.runTests(metadataDir, testOutputDir, basePackage)`,
driven by `exeris:generate`'s `exeris.tests` flag (default `false`), writing to
`src/test/generated/java` (`exeris.testOutputDir`). The mojo registers it via
`project.addTestCompileSourceRoot(...)`, never `addCompileSourceRoot(...)`.

A **separate entry point** rather than a sixth parameter on `run(...)`, matching the precedent set
by `validateCapabilities` and `verifyCapTierWall`: each public entry point stays self-contained and
separately callable. The metadata is loaded twice when both run; the same trade-off was accepted
and documented for `verifyCapTierWall`.

A **separate root** with its own `OutputWriter` means its own T13 manifest, so pruning a removed
entity's test is scoped to the test tree and can never reach main sources.

Zero domains is a no-op that writes and prunes nothing — the T18 masked-compile-failure reasoning
applies unchanged: empty metadata must never delete a committed tree.

### 2. The dependency contract is JUnit 5 + AssertJ, and nothing else

No mocking framework. Doubles are **emitted**, not mocked:

- `RecordingHttpExchange` (project-wide, `<basePackage>.testsupport`) implements `HttpExchange` —
  two abstract methods — and overrides **every** `respond(...)` overload including the interface's
  defaults, because those build an `HttpResponse` through the codec path and would need an encoder
  bound at runtime.
- The per-entity service double **subclasses the generated service** (`super((Repository) null)`).
  This is only possible because generated classes are `public` and non-final and the generated
  service constructor merely assigns its repository — properties this ADR now makes load-bearing.

Rationale: `-Dexeris.tests=true` should cost a consumer two test-scope dependencies they almost
certainly already have. Mockito would be a third, imposed by us, to save emitting ~40 lines.

### 3. Slice a covers the handler's bodyless routes

`<Entity>HandlerTest` covers `handleGetAll`, `handleGetById` (found / absent / malformed id) and
`handleDelete` — asserting the **status**, which is the handler's actual contract with the router.

`handleCreate` / `handleUpdate` are out of this slice: they read the request body as a
`LoanedBuffer`, so they need a heap-backed buffer double on top of the exchange double, and they
carry the `@Validation` rejection paths with them. Repository tests (a fake persistence stack) and
service-delegation tests follow the same "own slice" reasoning.

### 4. The gate runs the generated tests, it does not merely compile them

`GeneratedTestsE2ETest` walks annotated source → processor → `run` → `runTests` → `javac` over both
trees → the JUnit Platform launcher, and asserts the emitted tests **pass** (and that a non-zero
number of them executed). A test emitter whose output is only compiled is the inert-output failure
mode this repo rejects elsewhere: a wrong expected status would ship silently.

## Consequences

- Turning the flag on requires `junit-jupiter` and `assertj-core` in the consumer's `test` scope.
  Documented in MIGRATION; not enforceable from here, since tooling owns no `pom.xml`.
- Generated tests are committed like the rest of the L1 output and regenerate on demand. They are
  covered by the L2 `exeris:detach` story exactly as main sources are.
- The emitted doubles rely on generated classes staying `public`, non-final, with assignment-only
  constructors. That is now a contract, not an accident — a generator that finalises a class or
  adds a `requireNonNull` to a constructor breaks the test emitter, and the e2e gate says so.
- Emitter parity (hard-constraint #5): the FE half of T2 (`*.service.spec.ts` +
  `*.schema.spec.ts`) is a separate slice, and it carries a decision this ADR does not make — the
  emitted Angular app declares `"test": "ng test"` but ships **no** test runner or test
  dependencies, so specs alone would be unrunnable. That slice must wire the runner
  (`@angular/build:unit-test` + Vitest, founder-ruled 2026-07-31) as part of emitting the specs.

## What is NOT in scope

- Body-carrying handler routes, repository tests, service-delegation tests, saga step-wiring tests.
- Any assertion about the *database*: nothing here starts a persistence engine.
- The FE spec slice (above).

> **Note (2026-08-02, slice c).** Service-delegation tests shipped, and they cost nothing this ADR
> had reserved for them. The generated repository is `public`, non-final, and its constructor only
> assigns the `TransactionalExecutor`, so the same emitted-double pattern reaches it: `super(null)`
> and no persistence engine is involved — the "no database" exclusion above is *why* this slice is
> cheap, not a reason it was blocked. What the tests pin is the part of a delegation layer that is
> hand-wired rather than mechanical: the `delete` → `deleteById` rename, that `save`/`update` return
> the **repository's** result and not their own argument (the repository fills in a generated id
> before returning, so the wrong one compiles and silently yields a null-id entity), and that each
> T8 finder reaches the same-named repository finder. Emitting both the service's finders and the
> double's overrides from one `finderSpecs` source is load-bearing: a double that overrides a method
> the service never calls is how this test would quietly stop testing anything.

> **Note (2026-08-02, slice d).** Repository tests shipped, and the scope line above — "any
> assertion about the *database*" — turned out to be the wrong place to draw it. Nothing here
> starts a persistence engine either: a second shared double, `RecordingPersistence`, implements
> the five persistence-SPI roles a repository walks through (`TransactionalExecutor` →
> `PersistenceConnection` → `PersistenceStatement` → `QueryResult` → `RowCursor`) **in one class**,
> because collapsing them is what lets a test replay what the repository *bound* back as what it
> *reads*.
>
> The design ruling worth recording is what these tests **must not** assert: the emitted SQL. The
> test and the repository are generated from one `DomainMetadata`, so a changed column list changes
> both — a SQL-text assertion could never fail, and would be a change-detector for a change that
> cannot happen. What is genuinely at risk is the *alignment* of two independent emitter paths:
> `emitInsertBinds` numbers the INSERT's parameters, `emitReadCol` numbers `mapRow`'s cursor reads,
> each with its own counter over the shared column layout. So the central test is a save/load
> **round-trip**, which asserts runtime behaviour rather than emitted text: an index that drifts on
> one side lands on a neighbour's value, and a value bound as one type but read as another fails the
> double's cast. Verified by perturbation — shifting `mapRow`'s indices by one makes the generated
> test fail, which is the property that distinguishes this from a tautology.
>
> This generalises the slice-c lesson: a generated test earns its place only where the emitter has
> **two paths that must agree**. Where there is one path, the emitted artefact and the emitted test
> say the same thing twice.
>
> The gate runs the round-trip for two fixtures, not one: a plain entity and a second carrying every
> system-column flag (`tenantScoped` / `audited` / `softDelete` / `versioned`), because those columns
> are appended after the domain ones and each has its own accessor rule. That second fixture paid for
> itself on the first run — it surfaced ROADMAP finding **T54**, an NPE in generated *main* code when
> a versioned entity declares `Long version` rather than `long`. The emitter fix is out of this
> slice's scope (the column type is a constant, so no null guard is expressible without reading the
> declared field type), but it is exactly the class of defect this channel exists to find, and it was
> found by generated code exercising generated code.

> **Note (2026-08-02, slice e).** Saga step-wiring tests shipped, and the slice-d rule — a generated
> test earns its place only where the emitter has **two paths that must agree** — is what decided
> their content rather than their existence. Most of the saga skeleton is compile-checked:
> `builder.step(name, this::action, this::compensation)` cannot name a method that does not exist,
> so asserting the step *names* would be the circular check all over again. Three things are not
> compile-checked and are all this covers: the **transition chain** (`initialize()` walks the step
> list twice, once to register and once to lay `transition(i, i + 1)` over it, each walk deriving
> its own indices), **lazy-init idempotence**, and that **`schedule()` uses the plan `initialize()`
> built** rather than compiling its own. The chain assertion is structural and reads the *recorded*
> steps, so a chain built over a different list than the one registered fails; verified by
> perturbation, as in slice d. A third shared double, `RecordingFlow`, collapses the flow SPI the
> same way `RecordingPersistence` collapses the persistence one — engine, plan factory, definition
> builder, scheduler, plan and context in one object, because the two walks can only be compared
> where both were recorded.
>
> With this, T2's Java half is complete: handler, service, repository and saga. What remains is the
> `@Validation` decision (taken in slice f, below) and the FE spec slice.

> **Note (2026-08-01, slice b).** The body-carrying routes split at a line this ADR did not
> anticipate. Their **guard** paths need nothing new: `parseBody` throws on `hasBody() == false`
> before it resolves a decoder, and `handleUpdate`'s path-id guard runs earlier still, so
> `handleCreate`/`handleUpdate` rejections are reachable with the slice-a exchange double alone
> (they shipped in slice b). What is left is the paths **past** a successful decode — the
> `@Validation` rejections — and those need a body decoder, a memory allocator and a `LoanedBuffer`
> bound through the kernel's `ScopedValue` provider slots. Whether a generated test may bind kernel
> providers is a question §"Any assertion about the database" gestures at but does not answer; it is
> a decision, not one more test, so nothing binds them yet and a generator test asserts the emitted
> source names none of them.

> **Note (2026-08-05, slice f) — the provider-binding decision, taken.** A generated test **may**
> bind kernel `ScopedValue` provider slots with emitted doubles. What it may not require is a
> *driver* or a *bootstrap*. The line is a dependency line, not a purity line: `HttpKernelProviders`,
> `KernelProviders` and the SPI interfaces behind them all live in `exeris-kernel-spi`, the artefact
> the generated **main** code already compiles against — so binding a slot adds nothing to a
> consumer's build, and §2's contract still reads JUnit 5 + AssertJ. The kernel's own
> `KernelBootstrapHttpEngineFixture` binds `HTTP_SERVER_HANDLER` exactly this way; what it also does
> — boot a real engine on a real port — is the half this slice does not take.
>
> `@Validation` rejections shipped on that basis, through a fourth shared double,
> `RecordingRequestBody`, collapsing the four roles `parseBody` resolves past `hasBody()`: the
> decoder registry, the decoder, the `LoanedBuffer` and the `MemoryAllocator`.
>
> **The allocator is the load-bearing detail, and it is easy to miss.**
> `HttpRequestDecodingContext` is a record with `requireNonNull(allocator)`, and `parseBody` fills
> that slot from `KernelProviders.MEMORY_ALLOCATOR.get()`. An unbound `ScopedValue` throws inside
> the `try` that maps everything to `400 BAD_REQUEST` — the *same* status a validation rejection
> produces. So a suite of reject-only cases would have gone green having never once reached a
> validation guard. That is why every entity also gets an **accept** case: `201 CREATED` can only
> come out the far end of a decode that worked. Confirmed by perturbation — dropping the allocator
> binding leaves every reject case green and fails only the accepts.
>
> The same pairing answers the slice-d rule for this surface. A reject case alone is near-circular:
> the rule and the probe value both come from one `minLength = 3`, so an emitter that wrote `<=`
> where it meant `<` still rejects a 2-character string. The accept case sits **exactly on** the
> boundary, so it fails the moment the operator slips — also confirmed by perturbation. Neither half
> carries the test alone; the pair is the test.
>
> Two things are deliberately **not** covered, because a case that passes for the wrong reason is
> worse than no case. A `pattern` rule has no synthesizable member and no synthesizable near-miss,
> so a required pattern-constrained field suppresses the entity's validation cases entirely rather
> than emitting cases another field would answer. And floating-point bounds are skipped: the bound
> is a `long`, the comparison promotes, and a boundary probe that is only approximately on the
> boundary tests nothing.
>
> The rule set itself moved into `KernelValidationRules`, read by both the handler emitter and the
> handler-test emitter. Which fields carry a check is the one thing they must not derive separately
> — disagree there and the generated test covers a different set of guards than the handler emits,
> green either way. The *comparison* stays unshared on purpose: deriving the operator once and
> handing it to both would make the pair agree by construction instead of by behaviour.

## Amendment 1 — an opt-in integration-test channel that boots the generated application on H2 (2026-11-07)

**Status:** Accepted *(adds a second test channel beside §1. §1 to §4 and the slice notes are
unchanged. The scope line "Any assertion about the database: nothing here starts a persistence
engine" still holds for the unit channel, and this channel is where those assertions go.)*

**Deciders:** the founder (ruling 2026-11-07, `exeris-tooling#408`).

The generated unit tests run generated code against emitted doubles. Some pairs of emitter paths
can only be compared by a running kernel, and no double can stand in for one:

- the emitted migration and the repository's SQL, on a real engine;
- the request codec and the entity's accessors;
- the router and the handlers;
- `GeneratedRoutePolicy`'s copy of the router's matching and the router itself (ADR-105
  obligations 1 to 5).

The tooling e2e compares them by booting the emitted `Application`. A consumer had none of that.

### The decision of the amendment

1. **A second opt-in, with its own root.** `exeris:generate` takes `exeris.integrationTests`
   (default `false`) and `exeris.integrationTestOutputDir` (default `src/test/generated-it/java`).
   The command line takes `--integration-tests` and `--integration-test-output-dir`, each refused
   without the other. `CodegenPipeline.runIntegrationTests(metadataDir, itOutputDir, basePackage)` is
   a separate entry point, as §1 reasons. The root has its own `OutputWriter` and manifest, so
   neither test tree prunes the other, and it is registered with `addTestCompileSourceRoot`, under
   `exeris.codegen.skip` too. The generator catalogue (ADR-097) names the tree `integration-test`.
2. **Failsafe runs them, by name.** Every emitted test class ends in `IT`, and no support class
   matches a Surefire or Failsafe default include (`ApplicationUnderTest`, `IntegrationHttp`,
   `IntegrationTokens`). So `mvn test` runs the unit channel only, and `mvn verify` adds this one.
3. **What boots.** The emitted `Application` boots once per test JVM, on the kernel driver already
   on the test runtime classpath; the `exeris.it.application` system property names another class
   to boot, such as a subclass that overrides a hook. It boots against a fresh in-memory H2 database
   in PostgreSQL mode, handed over through the kernel's own `exeris.http.*` and
   `exeris.persistence.*` keys, which are restored once the kernel has read them. The kernel's
   persistence driver applies its own migrations only, so the support class applies the generated
   ones before the boot, read from the test classpath in version order, as a migration tool would.
   H2 knows two PostgreSQL spellings the migrations use by other names, `TIMESTAMPTZ` and a key
   column's `PRIMARY KEY DEFAULT gen_random_uuid()`, and those two are restated; nothing else in a
   migration is changed. Readiness is a response other than `503` from a path no route serves.
4. **Scope of 0.11: `GLOBAL` applications.** The channel is emitted only when every entity resolves
   to `GLOBAL` and the build derives neither `graph` nor `storage` and carries no capability
   composition. H2 runs no row-level-security DDL, and the migrations apply to the whole
   application, so one tenant-scoped entity rules H2 out for all of them. Otherwise nothing is
   written or pruned, and the build warns `EXT-GEN-3105` with the first reason. A failure to write
   the tree is `EXT-PLUG-2005`. PostgreSQL through Testcontainers, the tenant scopes and a
   `NOBYPASSRLS` role (ADR-090) are a later amendment.
5. **How a test binds a principal.** A route requirement is evaluated before the generated edge
   handler, so a `decorate` wrapper cannot satisfy one. When some route demands an identity
   (ADR-105 obligation 17), the support class starts a loopback JWKS endpoint
   (`com.sun.net.httpserver`) with an RSA key pair made at test runtime. It sets
   `security.jwks.uri`, `security.jwt.issuer` and `security.jwt.audience`, and mints RS256 tokens
   with `java.security`. The `sub` is a fixed UUID, and a token carries a `scope` claim when it
   is given scopes. The kernel verifies them exactly as it verifies a production token.
6. **What the tests assert.** The ITs assert statuses and identifiers over HTTP, never SQL text or
   emitted source.
   - Per entity: the CRUD round trip; `404` for an absent row and after a delete; `400` for a
     malformed key; `409` for a stale versioned update; `422` and `409` for foreign-key refusals;
     exclusion of a deleted row from the list; the `@Validation` boundary pair. A case that would
     have to create a row is emitted only where a valid body can be synthesized.
   - Per declared route requirement: `401` without a token, with a query string and on `HEAD`;
     `403` for a verified caller lacking every declared scope, and for one holding only the
     entity's scopes on an action that declares its own; and passing the policy with a declared
     scope.
   - The expected requirement is read from the same declaration rules `GeneratedRoutePolicy` is
     emitted from. The request is built independently of the emitted routing table, so the two
     paths are compared and not shared.
7. **The dependency contract.** The emitted integration tests import JUnit 5, AssertJ, the JDK
   (`java.net.http`, `jdk.httpserver`, `java.security`, `java.sql`) and the generated main code. At
   test runtime they need `com.h2database:h2`, which `RequiredCompileArtifacts` reports as
   `EXT-PLUG-2004` when it is absent, and a kernel driver. `exeris-app-bom` manages the H2 version
   the tooling e2e ran, and `exeris-app-parent` binds `maven-failsafe-plugin` in a profile active
   only when the default root exists (ADR-091 Amendment 7). No mocking framework and no kernel
   testkit are imported.
8. **The gate runs them.** `GeneratedIntegrationTestsE2ETest` runs annotated source through the
   processor, `run` and `runIntegrationTests`, compiles both trees with `javac` against JUnit,
   AssertJ and the kernel alone, and executes the `*IT` classes on the JUnit Platform launcher. It
   asserts that they pass and that each kind of case ran. The `app-integration-tests` invoker
   fixture runs them under Failsafe in a consumer build on `exeris-app-parent`. §4's rule applies
   unchanged.
9. **Out of scope.** PostgreSQL and the tenant scopes. `@Action` stream frames, live view and
   spectate over the booted application. Graph and blob routes. A TypeScript or browser smoke test
   against the booted backend, which is not planned. The initializr option that turns the channel
   on.

### Consequences

- Turning the channel on costs H2 at test scope and a Failsafe binding. The binding arrives with
  `exeris-app-parent`'s profile once the root exists; an application on route 2 copies the
  profile, and adds H2 either way. The build that first writes the root does not run the tests;
  the builds after it do.
- The integration tests are committed L1 output like the rest, and `exeris:detach` does not move
  them, as for the unit tree.
- A generator that changes a status, a route or a requirement fails a consumer's `mvn verify`
  when the channel is on. That is the purpose of the channel.
- The tests read nothing from `DomainMetadata` that the Java emitters do not already read, and add
  nothing to it, so the channel is Java-only for emitter parity.

## Amendment 2 — PostgreSQL and the tenant scopes (2026-12-15)

- **Status:** ACCEPTED (2026-12-15)
- **Deciders:** Arkadiusz Przychocki
- **Plan row:** T2 of `docs/0.12.0-release-plan.md`; exeris-tooling#518.
- **Amends:** §2 (the dependency contract, as the engineering protocol's point 3 requires) and
  Amendment 1, points 3 to 8. Point 1 (the flag and the root), point 2 (Failsafe by name) and the
  slice notes are unchanged.
- **Relates to:** ADR-090 (the role model), ADR-105 obligation 9 (a tenant-partitioned entity with
  no access declaration), ADR-059 (data scopes), ADR-091 Amendments 7 and 8 (the BOM, the parent's
  profile, the compose server; Amendment 8 and ADR-115 are in the registry and land in pull requests
  of their own), ADR-115 obligation 19 (row R3), ADR-097 (the catalogue), ADR-095
  (identifiers).

### What this amendment rests on

The pins are kernel 0.13.2 and SDK 0.13.3. Kernel sources are read at tag `v0.13.2`, and this
repository at `origin/main` `cb7c7da7`. `K` is the kernel repository at that tag.

| # | Fact | Source |
|---|---|---|
| P1 | A build with a `TENANT` or `UNIVERSE` entity gets `EXT-GEN-3105` and no tree. The check runs before the root is created. | `KernelIntegrationScope.java:48-53`; `CodegenPipeline.java:798-807` |
| P2 | The support class boots on H2 with `exeris.persistence.rlsEnabled=false`, and applies the `CREATE TABLE` and foreign-key migrations only. Tiers 4 and 5 are never on its list. | `KernelIntegrationSupportGenerator.java:158-170,318-319,334` |
| P3 | Every minted token carries one fixed subject, `01890000-0000-7000-8000-000000000001`. | `KernelIntegrationSupportGenerator.java:74,822-831` |
| P4 | Every tenant-partitioned table is `ENABLE` and `FORCE ROW LEVEL SECURITY`. A tier-5 file replaces the policy with an unguarded `::uuid` cast, so a tenant-less read raises `22P02`. A `UNIVERSE` table gets a tier-4 `FOR SELECT` policy on `exeris.shared_scope`. | `KernelFlywayGenerator.java:84-95,128-129`; `KernelTenantPolicyMigrationGenerator.java:61-70,134-135`; `KernelSharedScopeMigrationGenerator.java:87-102` |
| P5 | The Community claims mapper makes the token's `sub` both the principal id and the tenant id. For a JWT request the identity provider builds the storage context with `IdentityStorageMapping.fromClaims`, keyed by that principal id: `shared(sub)`. The provider is built with shared scope not enforced, and no boot path calls `enforcingSharedScope()`, so a token that declares a shared scope is refused (`401`). | `K/exeris-kernel-community/src/main/java/eu/exeris/kernel/community/security/CommunityClaimsMapper.java:79-80`; `K/exeris-kernel-community/src/main/java/eu/exeris/kernel/community/security/CommunityOidcIdentityProvider.java:58,96,138-139,301-307`; `K/exeris-kernel-community/src/main/java/eu/exeris/kernel/community/security/CommunitySecurityProvider.java:82,140`; `K/exeris-kernel-spi/src/main/java/eu/exeris/kernel/spi/security/identity/IdentityStorageMapping.java:120-124,174-183,194-197` |
| P6 | The tenant key is the canonical UUID string. The RLS interceptor publishes it as `exeris.tenant_id`, and `''` when absent. | `K/exeris-kernel-spi/src/main/java/eu/exeris/kernel/spi/security/ImmutableStorageContext.java:177-185`; `K/exeris-kernel-community/src/main/java/eu/exeris/kernel/community/persistence/RlsConnectionInterceptor.java:174-175,257-258` |
| P7 | A `permitAll()` route runs no security interceptor, so no `STORAGE_CONTEXT` is bound. The generated `unmatchedRoutes()` answers `permitAll()`, and a tenant-partitioned entity with no access declaration answers `500` on every request of the generated `Application`. A subclass can bind a tenant in `decorate`. | `K/exeris-kernel-community/src/main/java/eu/exeris/kernel/community/http/CommunityHttpRequestDispatcher.java:188-192`; `KernelApplicationGenerator.java:775-790`; `docs/adr/ADR-105-generated-route-policy-emission.md:117-120` |
| P8 | `persistence.rlsEnabled` defaults to `false`. Once the RLS interceptor registers, the kernel refuses a `SUPERUSER` or `BYPASSRLS` role with `EX-PERS-5009`, unless `persistence.rlsAllowBypassRole` is set. | `K/exeris-kernel-community/src/main/java/eu/exeris/kernel/community/bootstrap/CommunityPersistenceConfigResolver.java:104-105,116`; `K/exeris-kernel-community/src/main/java/eu/exeris/kernel/community/persistence/CommunityPersistenceEngine.java:339-350`; `RlsRoleCheck.java:37` in the same package |
| P9 | With no shared scope bound, the generated repository keeps a caller's shared-scope tag; the tier-5 `WITH CHECK` then admits only an untagged row. | `KernelRepositoryGenerator.java:1360-1391`; `KernelTenantPolicyMigrationGenerator.java:72-83` |
| P10 | This repository uses no Testcontainers. Its `@Tag("postgres")` classes run against a server named by `exeris.e2e.postgres.url`, in the `e2e-postgres` job, on a GitHub service container `postgres:16-alpine` pinned by digest. Once the tag is selected, a missing URL fails the class rather than skipping it. | `PostgresTarget.java:23-31,44-50`; `exeris-e2e-tests/pom.xml:35-38,207-227`; `.github/workflows/build.yml:179-218` (image at `:186`) |
| P11 | The tooling e2e binds a tenant with a `decorate` wrapper reading test headers, and connects as a `NOSUPERUSER NOBYPASSRLS` role that owns no entity table. | `TenantIsolationPostgresBootE2ETest.java:44-55,97-115` |
| P12 | The kernel BOM manages Testcontainers 2.0.5 (`testcontainers-bom`). Its own tests use `testcontainers-postgresql`, `testcontainers-kafka` and `org.testcontainers.postgresql.PostgreSQLContainer`, PostgreSQL and Kafka together in one class. | `K/exeris-kernel-bom/pom.xml:43,191-195`; `K/exeris-kernel-community/pom.xml:211`; `K/exeris-kernel-community-kafka/pom.xml:110,122`; `K/exeris-kernel-community-kafka/src/test/java/eu/exeris/kernel/community/kafka/CommunityCrossEngineChoreographyIT.java:36,85` |
| P13 | `org.testcontainers:testcontainers-postgresql:2.0.5` holds `org.testcontainers.postgresql.PostgreSQLContainer`, whose default login `test` is a superuser. `DockerImageName.parse` reads `postgres:16-alpine@sha256:…` as the repository `postgres:16-alpine`, so `new PostgreSQLContainer(String)` refuses it, as it refuses a mirror's name, as no compatible substitute for `postgres`; `asCompatibleSubstituteFor("postgres")` accepts both. `testcontainers-junit-jupiter` offers `@Testcontainers(disabledWithoutDocker = true)`. `testcontainers` 2.0.5 depends on `slf4j-api`. | the jars and sources jars in `~/.m2`: `PostgreSQLContainer.java:33-41,49-51,79`, `Testcontainers.java:67`, `DockerClientFactory.java:136`, `testcontainers-2.0.5.pom:35`; a construction run against the 2.0.5 jars |
| P14 | `exeris-app-bom` manages H2 and no Testcontainers artefact. The PostgreSQL driver is in no tooling BOM on purpose; `exeris-e2e-tests` declares 42.7.14, the kernel BOM's. | `exeris-app-bom/pom.xml:64-77,140-146`; `exeris-e2e-tests/pom.xml:150-160` |
| P15 | The parent's `exeris-integration-tests` profile binds Failsafe when `src/test/generated-it/java` exists. A missing test artefact is a warning, `EXT-PLUG-2004`, not a failure. | `exeris-app-parent/pom.xml:173-198`; `GenerateMojo.java:601-608`; `RequiredCompileArtifacts.java:145-153` |
| P16 | The invoker runs every fixture under `src/it` that `pomIncludes` matches. | `exeris-app-starter-it/pom.xml:128-131` |
| P17 | With `DOCKER_HOST` unreachable, Testcontainers 2.0.5 falls back to `/var/run/docker.sock`. `isDockerAvailable()` answers `false` only when no Docker endpoint it tries answers. Failsafe 3.2.5 passes `-D` properties of the Maven command line to the forked JVM. | `DockerClientProviderStrategy.java:227-278`, `UnixSocketClientProviderStrategy.java:18-48` (testcontainers 2.0.5 sources); runs against Testcontainers 2.0.5 and Failsafe 3.2.5 without a Docker socket |

### Context

Amendment 1 boots the generated application on H2. H2 runs no row-level-security DDL, so every
build with a tenant-partitioned entity gets `EXT-GEN-3105` and no tree (P1). Those are the builds
where a wrong policy, a missing `FORCE` or a wrong tenant binding leaks data. The kernel at the pin
binds the tenant from a verified token's `sub` (P5), so an HTTP test can act as two tenants
without any hook in the application.

**The question this amendment answers:** where a generated integration test runs for a
`TENANT` or `UNIVERSE` build, what it needs from the consumer's build, what it asserts, and what
this repository runs to hold it.

### Decision

**A build with a tenant-partitioned entity boots on PostgreSQL. The generated support class
starts PostgreSQL with Testcontainers, or uses a server named by a system property. It creates a
`NOBYPASSRLS` role that owns a fresh database, applies every generated migration as that role, and
boots the kernel with row-level security on. Two fixed subjects act as two tenants. A GLOBAL build
stays on H2, byte for byte. Without Docker and without a server the tests fail; they never skip.**

#### A. Which database

1. **The database follows the build.** `exeris.integrationTests` and `--integration-tests` stay
   the only switch; no key is added. A build with no `TENANT` or `UNIVERSE` entity boots on H2 as
   Amendment 1 says, and its tree is byte-identical to the one 0.11 wrote. A build with at least
   one boots on PostgreSQL, every entity included: the migrations apply to the whole application.
   *Class:* none for a GLOBAL build; obligation 13 for a tenant build. *Test:* a
   `KernelIntegrationTestGeneratorsTest` golden comparison of the existing GLOBAL fixture, and a
   `CodegenPipelineTest` case that a tenant fixture writes the PostgreSQL variant.

2. **What is still withheld.** `KernelIntegrationScope` keeps the graph, storage and capability
   reasons. It drops the data-scope reason and adds one, checked first, over the entities in build
   order: a tenant-partitioned entity with `restApi` whose CRUD routes carry no requirement, or
   `permitAll()`. Booted as generated, such an entity answers `500` on every request (P7). A
   subclass that binds a tenant in `decorate` is the application's own, and the generated tests
   cannot know its binding. The reason names the entity
   and the remedy ADR-105 obligation 9 gives, `@RouteAccess(AUTHENTICATED)`. Nothing is written or
   pruned, as before. The registry text of `EXT-GEN-3105` becomes "the build is outside what the
   generated integration tests boot". No identifier is allocated.
   *Class:* a narrower refusal. *Test:* `KernelIntegrationScopeTest`, one case per reason and one
   for the order; `DiagnosticIdTest`; the `docs/diagnostics.md` row.

#### B. Who starts PostgreSQL

3. **The support class starts it, once per test JVM.** On the first `baseUri()`:
   - when `exeris.it.postgres.url` is set, it uses that server, signing in with
     `exeris.it.postgres.username` and `exeris.it.postgres.password`, or with the URL's own
     `user` and `password`;
   - otherwise it starts one `org.testcontainers.postgresql.PostgreSQLContainer` and signs in
     with the container's login, the image's superuser (P13). The image is
     `exeris.it.postgres.image`, or the generator's literal
     `postgres:16-alpine@sha256:721873c34ceb9f8d8fc265984940dc982404c105f19ad51be9fdc5970a6080ea`,
     the image `build.yml` pins (P10).

   The container is built from
   `DockerImageName.parse(image).asCompatibleSubstituteFor("postgres")`, whatever the image
   property names, because the pinned literal and a mirror's name are not `postgres` to
   Testcontainers (P13). `stop()` stops a container it started. Testcontainers removes it at JVM
   exit otherwise.
   *Class:* additive. *Test:* a unit test that needs no Docker constructs the container from the
   emitted literal and from a mirror's name; a generator unit test reads
   `.github/workflows/build.yml` and holds the literal's digest equal to the `e2e-postgres` service
   image's digest; obligations 15 and 16 run both paths.

4. **Without Docker the tests fail.** With no URL set and
   `DockerClientFactory.instance().isDockerAvailable()` false, the first `baseUri()` throws an
   `AssertionError` that names three ways out: start Docker, set `-Dexeris.it.postgres.url`, or
   skip the integration tests with `-DskipITs`. Later calls rethrow it, as Amendment 1 caches a
   boot failure. The support class uses no `disabledWithoutDocker` and no assumption: a skipped
   isolation test reports the same green as a passing one (P10).
   *Class:* additive. *Test:* obligation 16's Docker-absent fixture.

#### C. The role and the database

5. **One role and one database per run.** Signed in as the server's administrative login, the
   support class creates:
   - the role `exeris_it_<suffix>`, `LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE`, with a
     password made at runtime;
   - the database `exeris_it_<suffix>`, owned by that role, with `CONNECT` revoked from `PUBLIC`.

   The login must be a superuser, or hold `CREATEROLE` and `CREATEDB` and be able to `SET ROLE` to the roles
   it creates. The container's login is a superuser (P13), and so is the `postgres` login of the
   compose file ADR-091 Amendment 8 writes.

   `<suffix>` is made at runtime, as the H2 database name is. Against a server named by URL, the
   support class drops the database (`WITH (FORCE)`) and the role on `stop()` and in a shutdown
   hook. *Class:* additive. *Test:* obligation 11; obligation 15 runs two cases against one server.

6. **The role applies every migration, unchanged.** As the run's role, the support class applies
   each generated migration file from the test classpath in version order: the `CREATE TABLE`
   tiers, the foreign keys, the shared-scope tier 4 and the tenant-policy tier 5. Each file is one
   `Statement.execute`, as written. Nothing is restated: PostgreSQL runs the spellings H2 needed
   restated. A GLOBAL build has no tier-4 or tier-5 file, so its list does not change (P2).
   *Class:* additive. *Test:* obligation 11 reads the tier-5 behaviour; obligation 15.

7. **The kernel connects as the same role, with row-level security on.** The support class sets
   `exeris.persistence.rlsEnabled=true`, `runMigrations=true` and the run's JDBC URL and login. It
   never sets `rlsAllowBypassRole`, so the kernel itself refuses a bypassing role (P8). The role
   owns the tables, and every tenant-partitioned table is forced (P4). This is the model
   ADR-091 Amendment 8 obligation 11 writes for a service. A table that lost its `FORCE` would let
   its owner read every tenant, and obligation 10 would fail.
   *Class:* additive. *Test:* the perturbation case of obligation 15.

#### D. How the tenant reaches the request

8. **Through the token's subject.** The kernel makes `sub` the tenant (P5, P6). In a tenant build,
   `IntegrationTokens` gains the constant `OTHER_SUBJECT`, `01890000-0000-7000-8000-000000000002`,
   and the method `bearerAs(String subject, String... scopes)`. `bearer(String...)` keeps
   `SUBJECT`. So `SUBJECT` is tenant A and `OTHER_SUBJECT` is tenant B. The booted class is the
   generated `Application`, or `exeris.it.application`, as before: no header, no `decorate`
   wrapper and no override is emitted. A GLOBAL build's `IntegrationTokens` does not change.
   *Class:* additive. *Test:* obligation 10's cases pass only when the two subjects are isolated;
   the golden comparison of obligation 1.

9. **No shared scope at the pin.** A JWT request's storage context is `shared(sub)`, and a token
   that declares a shared scope is refused with `401` (P5). A `UNIVERSE` entity therefore gets the
   `TENANT` cases. Every create and update body the generated tests send for it, in
   `<Entity>CrudIT` and `<Entity>TenantIsolationIT`, leaves the `@SharedScope` field out. With no
   scope bound the repository keeps a caller's tag, and the tier-5 `WITH CHECK` refuses a tagged
   row (P9). Neither the read widening nor a tagged write is asserted. The trigger for the
   amendment that asserts them is a configuration key, or the generated `Application`, that
   enables `enforcingSharedScope()`.
   *Class:* none. *Test:* a generator unit test that no body of a `UNIVERSE` entity's tests
   carries the shared-scope member.

#### E. What the tests assert

10. **`<Entity>TenantIsolationIT`**, one per tenant-partitioned entity with `restApi` and a
    synthesizable create body, in the package of its `<Entity>CrudIT`. Over HTTP, statuses and
    identifiers only:
    - tenant A creates a row: `201` with a key;
    - tenant B reads it: `404`; B's list does not carry the key; B's `PUT` is `404`, or `409` for a
      versioned entity (ADR-076), where an update body can be synthesized; B's `DELETE` is `404`;
    - tenant A reads it afterwards: `200`, and the row is unchanged: the values A posted and, for a
      versioned entity, the version A's create returned;
    - where the create body may carry the owner field, A's create naming B as owner is `400`
      (ADR-090), and B's list does not carry it.

    Otherwise a body leaves the owner field out, and the repository stamps the bound tenant. Each
    request carries the scopes `<Entity>CrudIT` would send.
    *Class:* additive. *Test:* obligations 15 and 16.

11. **`RowLevelSecurityIT`**, one per tenant build, in the base package. In a tenant build
    `ApplicationUnderTest` gains `public static java.sql.Connection connect()`, a new connection to
    the run's database as the run's role; a GLOBAL build's class does not change. Through it the
    test asserts:
    - the role is neither `rolsuper` nor `rolbypassrls`;
    - every tenant-partitioned table has `relrowsecurity` and `relforcerowsecurity`;
    - for each tenant-partitioned entity with `restApi` and a synthesizable create body: the test
      first creates a row over HTTP as tenant A, then reads that row by key. With
      `exeris.tenant_id` set to tenant A it finds the row; set to tenant B it finds none; set to
      `''` the read raises SQLSTATE `22P02`, which only the tier-5 policy does (P4).

    The test creates the rows it reads, so it holds whatever the class order. It is the one
    generated test that reads the database. It asserts catalogue facts, row counts and a SQLSTATE,
    never SQL text. Table names come from the rule the migrations use.
    *Class:* additive. *Test:* obligation 15 asserts it ran.

12. **The other tests keep their cases.** `<Entity>CrudIT` and `GeneratedRoutePolicyIT` of a tenant
    build follow Amendment 1, acting as tenant A, with one difference: a `UNIVERSE` entity's
    bodies leave the `@SharedScope` field out (obligation 9). *Class:* none. *Test:* obligation 15.

#### F. The dependency contract

13. **What a tenant build's tree needs.** It imports JUnit 5, AssertJ, the JDK and the generated
    main code. `ApplicationUnderTest` also imports
    `org.testcontainers.postgresql.PostgreSQLContainer`,
    `org.testcontainers.utility.DockerImageName` and `org.testcontainers.DockerClientFactory`. No
    other file imports Testcontainers. At test runtime it needs
    `org.testcontainers:testcontainers-postgresql` and `org.postgresql:postgresql`, and not H2.
    `RequiredCompileArtifacts` reports the two, and H2 only for a GLOBAL build; a missing one is
    `EXT-PLUG-2004` (P15). Testcontainers brings `slf4j-api` to the test classpath
    (P13); no generated file imports it, and ADR-060 is unchanged.
    - With the flag on and `testcontainers-postgresql` absent, a tenant build fails at
      `testCompile`, in `mvn test` too, and `-DskipITs` does not help. `EXT-PLUG-2004` warns
      first. The fix is to declare the dependency or turn the flag off.
    - A build that had the flag on and a tenant-partitioned entity gets a tree for the first time.
      From its next build, `mvn verify` runs it and needs Docker or a URL. A fragment under
      `docs/migration/0.12.0/` states the two dependencies, the four properties, `-DskipITs`, and
      the `testCompile` failure without `testcontainers-postgresql`.
    - No public signature changes, so `accepted-api-changes.json` gains no entry.

    *Class:* a widening of the consumer contract for a tenant build, with a migration fragment.
    A GLOBAL build's contract does not change. *Test:* `RequiredCompileArtifactsTest`; an import
    assertion over the emitted tree of each kind of build.

14. **Who pins the versions.** `exeris-app-bom` manages
    `org.testcontainers:testcontainers-postgresql` at `testcontainers.version` `2.0.5`, the kernel
    BOM's (P12). Like `h2.version`, it is a literal equal to `exeris-tooling-bom`'s, and
    `tools/release-readiness` fails a release where they differ. The app BOM does not import
    `testcontainers-bom`, which would manage every Testcontainers module in a consumer's build.
    The PostgreSQL driver stays the application's own (P14). The parent's Failsafe profile does not
    change. This changes ADR-091 obligation 1 as Amendment 7 did for H2; the implementing pull
    request records it as an ADR-091 amendment.
    *Class:* additive. *Test:* `release-readiness`; obligation 16 resolves the dependency without
    a version.

#### G. What this repository runs

15. **The launcher gate on a server.** `GeneratedIntegrationTestsPostgresE2ETest`, tagged
    `postgres`, walks Amendment 1 point 8's path over a fixture with a `TENANT`, a `UNIVERSE` and a
    `GLOBAL` entity, each with routes that demand an identity. It compiles against JUnit, AssertJ,
    the kernel and `testcontainers-postgresql`, and runs the `*IT` classes with
    `exeris.it.postgres.url` set to the `e2e-postgres` job's server. It asserts that they pass, and
    that a CRUD, an isolation, a row-level-security and a route-policy case ran. A second case
    removes `FORCE ROW LEVEL SECURITY` from the emitted migrations and asserts that tenant B's
    read in `<Entity>TenantIsolationIT` fails. It runs in the existing `e2e-postgres` job.
    *Holds:* obligations 2, 5 to 12, and the server path of obligation 3.

16. **The consumer fixture on a container.** The invoker fixture `app-integration-tests-postgres`
    builds an application on `exeris-app-parent` with a `TENANT` entity, the channel on, and the
    two test dependencies declared without a version. Its first pass writes the root. Its second
    runs Failsafe through Testcontainers; every generated `*IT` has a report and none failed.

    A second fixture, `app-integration-tests-no-docker`, builds the same application with no URL
    and no reachable Docker; the build fails, and the Failsafe report carries obligation 4's
    message. `DOCKER_HOST` alone does not take Docker away, because Testcontainers falls back to
    `/var/run/docker.sock` (P17). So this fixture runs in its own step, the last of the job, which
    sets `DOCKER_HOST` to a closed port, makes the socket unreadable to the runner's user, and
    checks that `docker info` fails before it runs Maven.

    `exeris-app-starter-it`'s default invoker run lists both fixtures in `pomExcludes`. Its
    `e2e-containers` profile selects `app-integration-tests-postgres`. The last step selects
    `app-integration-tests-no-docker` with
    `mvn -B -ntp -pl exeris-app-starter-it -am verify -Dinvoker.test=app-integration-tests-no-docker`,
    which overrides the includes and excludes. It does not activate the profile, so no class that
    needs Docker runs in that step.
    *Holds:* obligations 3, 4, 13 and 14.

17. **The setup R3 shares.** Row R3's test (ADR-115 obligation 19) starts its broker the same way:
    - every Testcontainers module this repository's tests use is managed in `exeris-tooling-bom` at
      the one `testcontainers.version` of obligation 14;
    - `exeris-e2e-tests` gets the JUnit tag `containers`, excluded by default as `postgres` is and
      selected by the `e2e-containers` profile. Once selected, a `containers` class fails when
      Docker is unavailable, and never skips. R3's test is such a class;
    - every image this repository's tests and emitted code start is pinned by digest. One unit test
      holds the digest of each PostgreSQL reference equal to that of `build.yml`'s `e2e-postgres`
      service image;
    - a new CI job, `e2e-containers (Docker, JDK 25)`, runs
      `mvn -B -ntp -pl exeris-e2e-tests,exeris-app-starter-it -am verify -Pe2e-containers`, which
      covers the `containers` classes and `app-integration-tests-postgres`, then obligation 16's
      Docker-absent step.
      It is not a required check. It must pass on the commit that is tagged, as R3 must.

    ADR-091 Amendment 8's `--integration-tests` writes the same root. This amendment does not
    change what the initializr writes: a project it writes is a GLOBAL build until an entity
    becomes tenant-partitioned, and then `EXT-PLUG-2004` names the Testcontainers coordinate. The
    compose server it writes serves as an external URL.
    *Class:* test-only. *Test:* the CI job itself.

18. **Records.** `docs/generators.md` gains rows for `<Entity>TenantIsolationIT` and
    `RowLevelSecurityIT` (ADR-097). `AGENTS.md`, `.agents/policies/consumer-build-contracts.md` and
    the README's "Generated tests" section state the tenant build's contract. Same pull request.
    *Class:* none. *Test:* `GeneratorCatalogueTest`.

19. **Determinism and parity.** The image digest and the two subjects are literals in emitted
    text. The suffix, the password, the port and the key pair are made at test runtime. The tests
    read nothing from `DomainMetadata` the Java emitters do not already read, so the channel stays
    Java-only for emitter parity.
    *Class:* none. *Test:* the determinism re-run over the tenant fixture.

### Compatibility of each obligation

| Obligations | Class | Ledger and migration |
|---|---|---|
| 1, 9, 12, 18, 19 | none | — |
| 2 | a narrower refusal | the `docs/diagnostics.md` row of `EXT-GEN-3105` |
| 3 to 8, 10, 11 | additive, for a tenant build | — |
| 13 | a wider consumer contract, for a tenant build | `docs/migration/0.12.0/` fragment; no `accepted-api-changes.json` entry |
| 14 | additive (a managed version) | the ADR-091 amendment |
| 15 to 17 | test-only | — |

### Alternatives considered

- **A server URL and no Testcontainers.** The import contract would not change. But the parent
  runs the channel on every `mvn verify`, so every checkout without a server would fail. Kept as
  the override in obligation 3.
- **Skipping without Docker** (`disabledWithoutDocker`). A skipped isolation test reports green.
- **A role that owns no table, granted DML** (P11, ADR-090). It passes with `FORCE` missing, so the
  test could not see that defect. The owner with forced tables is the deployed model and sees it.
- **A tenant bound from a test header in a `decorate` wrapper.** It tests a binding the generated
  application does not ship.
- **Booting a subclass that makes undeclared routes `authenticated()`.** It tests another
  application. The build is withheld with the remedy instead (obligation 2).
- **PostgreSQL for every build.** It would put Docker on every GLOBAL build that runs on H2 today.

### Consequences

- **[+]** A tenant build's isolation is checked over HTTP, against its own migrations, as a
  `NOBYPASSRLS` role, on every `mvn verify`.
- **[+]** A missing `FORCE`, a missing tier-5 file or a tenant binding that leaks fails a
  consumer's build.
- **[+]** A GLOBAL build is untouched.
- **[-]** A tenant build's `mvn verify` needs Docker, a server, or `-DskipITs`.
- **[-]** Two test dependencies, one managed by the app BOM.
- **[-]** The `UNIVERSE` read widening is not checked until the kernel derives a shared scope.
- **[-]** A build whose tenant-partitioned entity declares no access gets no tree, only the
  reason.
- **Risk:** the pinned image is withdrawn or rate-limited. The image property is the way round it.
- **Assumes:** the kernel keeps taking the tenant from `sub` (P5). A kernel that maps another
  claim changes obligation 8.
- **Reversed by:** a kernel that maps a claim other than `sub` to the tenant, or one that applies an
  application's row-level security on a database that needs no server.

### What is NOT in scope

- The shared-scope read widening and tagged writes over HTTP (obligation 9).
- Graph, storage and capability composition, which stay withheld.
- Events between services in the channel. R3 is a test of this repository, not an emitted one.
- `@Action` stream frames, as in Amendment 1.
- A change to what the initializr writes.
- PostgreSQL for a GLOBAL build, and any database other than PostgreSQL.
- A server shared by several test JVMs: each JVM creates its own role and database.

## Engineering protocol

1. Every new generated-test emitter is proven by the run-the-tests gate, not by substring checks.
2. Determinism (hard-constraint #3) covers the emitted tests: no `UUID.randomUUID()` or timestamps
   in emitted sources — the fixed id literal exists for this reason.
3. When the contract of §2 is widened (a third dependency, or a mocking framework), it amends this
   ADR — it is a change to every consumer's build, not an emitter detail.
