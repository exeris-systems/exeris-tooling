---
title: "Exeris Tooling — Roadmap to 1.0.0 GA"
type: roadmap
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-10-14
---

# Exeris Tooling — Roadmap to 1.0.0 GA

The tooling layer is the **build-time pipeline**: annotation processor reads
`@ExerisDomain` user code → emits `DomainMetadata` JSON → kernel-target Java
generators consume it → emit handlers, services, repositories, OpenAPI specs,
sagas. 1.0.0 GA means: **the codegen output is stable**, the Maven plugin API
is stable, and downstream user apps can pin to it with semver guarantees.

This file tracks scope per milestone. Items marked `[ ]` are open; `[x]` shipped;
`[~]` partial / in-progress. In the backlog table below, a ✅ in the target column marks an
item already shipped (its full status lives in the per-item detail entry); the table is a
cross-reference index, so it retains shipped items alongside open ones.

---

## 0.1.0 — scaffold (shipped)

- [x] Maven multi-module reactor (`bom`, `parent`, `processor`, `codegen-core`, `codegen-java`, `e2e-tests`)
- [x] `@AutoService`-registered `ExerisDomainProcessor` reading `javax.lang.model`
- [x] `KernelArtifactGenerator` interface + 12 kernel generators (Handler, Service, Repository, Saga, Events, EventHandler, GraphSync, OpenAPI, Flyway, Application, Client, …)
- [x] Single-target story (Spring/Quarkus/Micronaut/Vanilla generators removed; multi-backend abstraction deleted)
- [x] Round-1 + round-2 review fixes (sendError JSON escape, OutputWriter timestamp drop, dep cleanup, BackendGenerator rename, ArtifactType trim)
- [x] `exeris-codegen-ts` Angular generator (npm package, separate build)

## 0.2.0 — quality gates + processor hardening

> Goal: regressions caught by CI, generated code provably compiles, processor diagnostics usable in real builds.

- [ ] **CI** — `.github/workflows/build.yml` (clones + installs `exeris-sdk` first, then `mvn verify`)
- [x] **Compile-test gate** — `KernelCodegenCompileTest` runs the full Kernel generator strategy and feeds the union of generated `.java` artifacts plus a synthetic source entity through `javax.tools.JavaCompiler`, against minimal kernel SPI stubs in `src/test/java/eu/exeris/kernel/...`. Catches broken imports / removed-symbol references that the substring assertions in `KernelCodegenE2ETest` miss. Currently scoped to the no-events / no-saga / no-graph CRUD path; richer scenarios (Saga generator imports `tools.jackson.databind.*`, Events generator references `EventStore` / `OutboxSignal`, etc.) require Jackson 3 + larger SPI stub coverage and are tracked as a 0.3 follow-up
- [x] **Processor minors** (see [issue #2](https://github.com/exeris-systems/exeris-tooling/issues/2)): `triggerToEventSuffix` switched to exact-string match (a future `BULK_CREATE` enum value will no longer silently match `CREATE`); `-Aexeris.verbose` opt-in flag gates per-entity `note()` chatter and adds stack-trace dumps to processing-failure diagnostics; processing-failure messages now use `e.toString()` (always populated) instead of `e.getMessage()` (often `null` for JDK exceptions, which produced "Failed to process …: null"); typed `getString`/`getBoolean`/`getInt`/`getLong` helpers added over the raw annotation-value map (kills the cross-cast hazard at numeric extraction sites); `// LIMITATION:` comment on `extractTargetEntityFromType` documenting the Map<K,V> case (`extractPathId` no longer exists); `MetadataLoader` unused `DomainMetadata` import dropped; `@ActionParam.required` default verified aligned (SDK and processor both `true`); `@InternalApi` SDK↔AST drift flagged in code with a comment — the SDK annotation only exposes `consumers/rateLimit/requireMtls/timeout/documented`, none of the AST's `hidden/readOnly/internal/reason` fields, so the processor now only signals presence (`internal=true`) and the larger reconciliation moves to the SDK side
- [x] **Warn-and-read for deprecated `@Validation.required` / `@Validation.validateOn`** — implements the SDK 0.2.0 contract from `exeris-sdk` PR #8 (the canonical Field/Validation scoping fix). `ExerisDomainProcessor.applyDeprecatedValidationFallbacks` reads the deprecated attributes as a fallback when the canonical `@Field` ones are unset, and emits a build warning pointing each user to the migration target. Both attributes are removed in SDK 1.0.0; this code is dead at that point and must be removed in the same tooling release that adopts SDK 1.0.x
- [x] **Pre-publish POM metadata** — root POM now declares `<url>`, `<organization>`, `<licenses>`, `<developers>`, `<scm>`, `<issueManagement>`, `<distributionManagement>` (Sonatype Central Portal). Required by Maven Central

## 0.3.0 — codegen Maven plugin

> Goal: `mvn exeris:generate` and `mvn exeris:detach` are first-class build steps in user apps.

- [x] `exeris-codegen-maven-plugin` module — `maven-plugin` packaging, reactor-wired; a thin Maven shell over `CodegenPipeline` (no emission logic). ASM override (9.9.x) on `maven-plugin-plugin` so the descriptor scanner reads the reactor's bytecode
- [x] `exeris:generate` — bound to `generate-sources`; runs the pipeline against the processor-emitted `DomainMetadata` and writes to `src/main/generated/java`, registering it as a compile source root (`skip` / `addCompileSourceRoot` toggles)
- [x] `exeris:detach` — promotes generated code to `src/main/java/`, prunes the emptied tree, strips the `.gitignore` entry (L2). Idempotent; never overwrites an owned file (conflicts reported, `failOnConflict` opt-in). Logic in a testable `DetachService`
- [ ] `exeris:reattach` — inverse; re-enables on-demand regen. **Blocked on SDK 0.3.0** source-model round-trip (must re-derive `DomainMetadata` from owned `.java` to know what to regenerate)
- [x] Plugin wraps the pipeline directly (Jackson 3 stays inside `codegen-java`; no `compile-testing` on the plugin classpath)

## 0.4.0 — codegen quality refactor

> Goal: collapse the duplication Sonar flagged (3.8% on new code, KernelHandlerGenerator 59.8%, KernelClientGenerator 40.6%).
>
> Strategy: see [ADR-015 — Codegen Emission Strategy](docs/adr/ADR-015-codegen-emission-strategy.md).

- [x] **`StringBuilder.append(...)` → text blocks** for SQL/YAML emission paths — `KernelFlywayGenerator` emits SQL via text blocks + `String.join`; the per-column assembly is plain concatenation (no `StringBuilder`). Output byte-equivalence is pinned by `KernelFlywayGeneratorTest`'s golden snapshots. The only remaining `StringBuilder`s in the kernel package are char-by-char case-conversion **utilities** (`toSnakeCase` in GraphSync, `toCamelCase` in Saga) — idiomatic there, not emission paths, deliberately left as-is
- [x] **JavaPoet** for Java-emitting paths — type-safe, compile-checked. All 9 Java-emitting `Kernel*Generator`s are JavaPoet-based (Palantir fork)
- [x] Shared scaffold extraction — `KernelScaffold` (`publicClass` + `render`) owns the package decl / imports / class-header scaffold; every Java-emitting generator routes through it
- [ ] **Re-confirm the Sonar duplication target** (was 59.8% `KernelHandlerGenerator`, 40.6% `KernelClientGenerator`) now that JavaPoet + `KernelScaffold` are in across the suite — the strategy is applied; the headline duplication figure needs a fresh Sonar read to close the goal
- [x] **`System.Logger` in `CodegenMain`** — replaced `System.out/err.println` + emoji + box-drawing with JDK-standard `System.Logger` (JSR 264). No third-party logging dep; downstream consumers plug a `LoggerFinder` (or, for the eventual Maven plugin, opt in to `slf4j-jdk-platform-logging`). Per-domain detail at `DEBUG`, milestones at `INFO`, missing-metadata at `WARNING`, failure path at `ERROR` with attached `Throwable`. Argument-parsing usage hint stays on stderr (CLI contract; emitted before the JVM exits).

## 0.5.0 — `@Capability`-aware codegen

> Goal: capability annotations (`@CapabilityModule`/`@Provides`/`@Requires`/`@CapabilityLifecycle`,
> SDK capability package) drive build-time composition validation + a platform registry artifact.

- [x] Processor extracts `@CapabilityModule` (+ repeatable `@Provides`/`@Requires`, `@CapabilityLifecycle`)
      into `capability_*.json` — app-wide, parallel to `DomainMetadata`, never nested in it. (Resolves
      **S5**, the SDK-side "extracted by no processor pass" gap.)
- [x] `CapabilityGraph` (codegen-core) resolves the `@Requires`→`@Provides` graph with Maven-style
      version-range matching (`VersionRange`), **fails the build** on an unsatisfied non-optional
      requirement / version mismatch / dependency cycle, and **warns** on an unsatisfied optional.
- [x] Deterministic `cap-manifest.json` emitted at the output root — the platform-side capability
      registry (input for the cross-app mesh contract, **T12**). T13-tracked like every emitted file.

> **Adopting this pass downstream surfaced its next limits** (backlog): the validator is closed-world
> per app, so a legitimate cross-service `@Requires` hard-fails the build (**T17**, the capability-axis
> twin of T12), and the `generate-sources`-before-`compile` ordering makes the pass deadlock on stale
> metadata and lets `mvn clean` + the T13 pruner wipe the committed L1 tree (**T18**).

> **Capabilities are a PLATFORM concern, not a kernel one.** `@Provides`/`@Requires` model composition /
> SKU / mesh, and every SDK annotation is `@Retention(SOURCE)` (erased from bytecode), so the kernel —
> the runtime substrate — neither sees nor *should* see the platform registry; the dependency direction
> is platform → kernel, never the reverse. The earlier "capability port clients / event-handler wiring"
> framing is **dropped**: it had no SDK AST backing and would have made the kernel aware of the platform
> registry (a Wall inversion). If a *runtime* module-composition story ever materialises (assembling
> active modules per SKU/deployment), it is **host-runtime** (`exeris-spring-runtime`) work consuming
> this manifest — never a kernel SPI, and never a second backend here (hard-constraint #1). This is the
> key distinction from `@EventSourced` (**EV2**), which genuinely *is* runtime and so genuinely needs a
> kernel SPI.
>
> This satisfies prerequisite (1) of **T12**'s contract-registry. See **Codegen completeness backlog → T12**.

## 0.6.0 — codegen-ts hardening (shipped 2026-07-02)

> Goal: TS/Angular generator is on equal footing with Java (currently treated as preview-grade).

- [x] **ADR-024 composition validation stamp (obligation 7) — emitted into `cap-manifest.json`.** The
      0.5.0 cap pass validated the graph (build-fail on unsatisfied `@Requires`/cycle/version) and emitted
      the manifest, but the *explicit* stamp the platform composition runtime asserts (ADR-024 2026-06-17
      "Validation Stamp Lifecycle" amendment, obligation 7) was never emitted — validation was only
      *implicit* ("the build succeeded → a manifest exists"). *Done (0.6.0):* `CompositionStamp(validated,
      compositionVersion, contentBinding)` stamped onto `CapabilityGraph` on the validation-success path and
      serialized into `cap-manifest.json` (manifest `schemaVersion` 1→2). `contentBinding` =
      `sha256:<hex>` over the sorted resolved cap set (modules + provided `service@version`) — the
      non-transferable "*this* composition is valid" attestation. `compositionVersion` is a build input via
      `-Dexeris.composition.version` (degrades to `0.0.0`). Deterministic (#3), Wall-safe (kernel stays
      cap-blind, obligation 9). **Pulled forward from 0.7.0 to unblock Caps/SKU — it is the precondition for
      a publishable-unit corpus** (the gate the presentation + marketplace RFCs wait on). *Cross-repo pair
      (handoff issued):* the **platform composition runtime** assertion (obligation 8 — presence +
      well-formedness + version-match + binding-match, no DAG re-resolution) is the consumer that makes this
      non-inert; `exeris-platform` owns it. Contract pinned so platform asserts the exact emitted shape.
- [ ] Add `exeris-codegen-ts` to a top-level orchestration target (Makefile or `frontend-maven-plugin`).
      *Status (0.6.0): DEFERRED → 0.7.0* — CI already orchestrates both toolchains (separate jobs below);
      a local single-command target is DX polish, not a gate.
- [x] CI: separate npm-build job — *done during the cycle, checkbox was stale:* `build.yml` runs
      `ts-coverage` (vitest + data-layer `tsc --noEmit`) and `fe-app-build` (`ng build` of a generated
      sample app) as separate gating jobs alongside the JVM matrix.
- [~] **Angular v22 migration** (emitted scaffold + idioms; scope T-C, phased A→B→C). **Done:**
      Phase A compat bump — `@angular/* ^22`, TS `~6`, drop `withFetch()` (#95); Phase B1 scaffold cleanup —
      drop `@angular/platform-browser-dynamic`, Node-22 floor, `@angular/build` builder (#96); Phase B3
      data-fetch fix — `rxResource` in detail, `firstValueFrom` in store (#98). **Pending:** Phase C
      (Reactive Forms → Signal Forms, ADR-worthy → flag-gated WebMCP); small tidy (`@Service`, `?.` audit).
      `debounced()` rejected (experimental). Gated by the `ng build` round-trip above.
      *Status (0.6.0): Phases A/B1/B3 shipped; Phase C DEFERRED → 0.7.0* (ADR-worthy Signal Forms
      reshape — reserve the ADR before code, per the shape gate).
- [x] Round-trip tests against generated Angular workspace (compiles + `ng build` / `tsc --noEmit` green)
      — the FE analog of `KernelCodegenCompileTest`; **this was the catch for T20** (the generated frontend
      wasn't building before #101/#102) and guards the Phase C reshape just as it caught T20. Shipped (#101/#102).

### 0.6.0 scope (agreed) — "codegen-ts on par with Java + parity/correctness debts closed + a gate that keeps it honest"

**Shipped:** **T1** action-serving (#92) · Angular v22 Phase A/B1/B3 (#95/#96/#98) · SDK pinned to released 0.7.0 (#100) · **T20 + FE build gate** (#101/#102) · **T7** remainder — configurable title/redirect via `--app-name` (#120) · **T10** server-side `@Validation` (#103) · **T8** finders + FK/`filterable` indexes (#118) · **U1** ui-kit wiring (#120) · **release pins** — kernel `0.10.0` + SDK `0.8.0`, CI SDK checkout on the `v0.8.0` tag, stale `-U` dropped (#133/#136; SDK 0.8.0 released the same day as kernel 0.10.0, so the planned "bump the SDK pin as the last step" gate collapsed into the same batch — both `eu.exeris` pins are releases, no-SNAPSHOT-deps-at-release satisfied).

**In this cut:**
- **T2 (FE slice)** — emit `*.service.spec.ts` + `*.schema.spec.ts` into the generated app, run by the
  FE gate. *Status (0.6.0): DEFERRED → 0.7.0* (release-cut decision 2026-07-02) — rides with the full
  Java `Kernel*TestGenerator`, so 0.7.0 delivers the generated-test story in one piece.
  *Superseded 2026-08-18: deferred again, to 0.8.0.* The "one piece" argument was made before the
  gateway-caps track was folded into 0.7.0 and before UP0/UP1 arrived as forced upstream work; holding
  a milestone whose stated goal (GC0–GC3) was complete, for a slice on the other side of the
  toolchain split, would have paid the delay for a symmetry no consumer can observe.
- **T18** — build-safety: guard the T13 pruner on empty input (#129) + the capability-pass phase
  ordering (`exeris:verify-capabilities` fresh-metadata gate + deferred validation at
  `generate-sources`) — **done**, see the backlog entry.
- **D1** — `requireJavaVersion` enforcer + README up-front. ✅ 0.6.0 (root-POM enforcer at `validate` + README rewrite; detail in Build & DX).
- **Release-cut riders (agreed 2026-07-02, after kernel 0.10.0 released):** **ADR-045** client-retry
  composition-root wiring + `ADR-045.link.md` stub (#135) · roadmap truth-fixes post-0.10 (EV2
  blocker text, EV1-stream/U7 per-action kernel gate — this entry). The release pins shipped with
  the same batch — see **Shipped**. The EV1-stream per-action slice is explicitly **not** in
  0.6.0 — see the Events section (kernel stream-route `{id}` gate, v0.11 ask).

**Deferred to 0.7.0+:** **T12 + T17** (the cross-app mesh epic), **T9** (FK-constraint relationship graph), the full **T2** test-emitter (Java **and** the FE spec slice, per the 2026-07-02 release-cut decision), the **EV1-stream per-action slice** (kernel stream-route `{id}` gate, v0.11 ask), **Angular Phase C** (Signal Forms, ADR-worthy), the codegen-ts **orchestration target**, and the **U2–U5** UI-depth cluster (U2 universal lists is the lead 0.7.0 item). EV1/EV2 per their own section. (**T19** typed `Instant` bind — done in 0.6.0, the kernel persistence-SPI gate cleared in 0.10.)

See the **Codegen completeness backlog** below for per-item detail.

## 0.7.0 — gateway-caps enablement (tooling's half of the first SKU) (shipped 2026-08-18)

> Goal: unblock Phase 2 of the 2026-07-21 gateway-caps implementation plan — the first
> `exeris-caps-*` repository — by closing the tooling-owned remainder of the plan's Phases 0/1.
>
> Contract layer: [ADR-024](https://github.com/exeris-systems/exeris-docs/blob/main/adr/ADR-024-capability-composition-model.md)
> (composition model + the 2026-06-17 stamp-lifecycle and 2026-07-21 boot-conductor-call-site
> amendments) and [ADR-053](https://github.com/exeris-systems/exeris-docs/blob/main/adr/ADR-053-sku-composition-manifest-format.md)
> (manifest format = JSON).
>
> **The SDK half shipped in 0.9.0** — `CapabilityLifecycleHooks` (new zero-dep
> `exeris-sdk-composition-lifecycle`) and `CompositionConductor` / `CompositionBootException`
> (`exeris-sdk-composition-runtime`). Everything still open on the plan's critical path is
> tooling-owned, which makes this milestone the gate on the whole gateway track.

- [x] **GC0 (was G0) — release-pin bump.** SDK `0.8.0` → `0.9.0`, kernel `0.10.0` → `0.10.2`; CI SDK
      checkout re-pinned to the `v0.9.0` tag. Prerequisite for GC1–GC3 (the conductor types must
      resolve). Carries two riders: the **ADR-054 lockstep** (drop the dead TS
      `ValidationMetadataSchema` — a never-consumed orphan whose Java counterpart was removed
      outright in SDK 0.9.0) and the `CapManifest.ModuleBody` adaptation for the trailing
      `lifecycleOwner` component added in 0.9.0 (binding-invariant — `CompositionBinding`
      canonicalizes `qualifiedName` + sorted `provides` only).
- [x] **GC1 (was G1) — cap-tier Wall guard** (plan P1.3; ADR-024 validation predicate 4 — the last
      unimplemented one). Bytecode import scan over `target/classes` wired into
      `exeris:verify-capabilities` at `process-classes`, gated on the module actually being a cap.
      Forbidden: `org.springframework.*`, `io.netty.*`, `reactor.*`, `jakarta.servlet.*`, kernel
      `**.internal.**`, and **sibling**-cap internals (a cap may read its own).
      **Bytecode, not sources** (founder-ruled 2026-07-29): a source scan sees only the cap's own
      files and misses a violation pulled in transitively when a dependency changes. Decided in
      [ADR-055](docs/adr/ADR-055-cap-tier-wall-guard.md), which also records the two findings that
      shaped it: the scan needs **no new dependency** (JDK-standard Class-File API, JEP 484 — not
      ASM, since the repo pins a JDK floor the API predates), and a constant-pool walk alone is
      **unsound** (a `void configure(ApplicationContext)` parameter and a `List<Forbidden>` type
      argument appear only in a descriptor and a `Signature` attribute respectively), so the
      extraction surface — pool ∪ descriptors ∪ signatures ∪ annotations — is the load-bearing
      part rather than the forbidden-prefix list.
- [x] **GC2 (was G2) — SKU bootstrap emitter.** `KernelApplicationGenerator` emits the conductor call site
      inside `KernelBootstrap.boot(...)`, after `KERNEL READY`, per the shape pinned in
      `CompositionConductor`'s javadoc. The `@CapabilityLifecycle` → `cap-manifest.json`
      (`lifecycleOwner`) → conductor chain is already complete on the data side, so the emitter is
      the last missing link. **Conditional on the build actually having a composition** (driven by
      the `capability_*.json` this run loaded, not by the manifest on disk — that one may be a
      preserved older file on the T18(a) deferred path): a cap-less build emits byte-identically
      to every release before 0.7.0, down to the absent import. The call site is a
      try-with-resources over the *concrete* conductor type — its `close()` declares no checked
      exception, which is what lets it sit inside `boot(Runnable)` — so cap `initialize`/`ready`
      complete **before** `RuntimeLifecycle` sets the handler slot (no request is served against a
      half-initialized composition), and drain/terminate run **after** the shutdown latch releases
      and before the kernel stops. The compile gate now runs twice, once per bootstrap variant.
      Runtime manifest location is an overridable `protected Path capManifest()` seam
      (`exeris.capManifest` system property, default `cap-manifest.json` in the working directory):
      the build writes the manifest at the codegen output root, which is a *source* root and so
      never on the runtime classpath. **Packaging it as a deployment artefact stays a SKU-scaffold
      concern** (Phase 5, alongside the ADR-053 canonical `composition.json` reader) — tooling owns
      the seam, not the deployment layout.
- [x] **GC3 (was G3) — e2e composition proof** (plan P1.4; the plan's Phase-1 **exit gate**). Sample two-cap
      composition → processor → `verify-capabilities` → kernel boot via
      `KernelBootstrapHttpEngineFixture` (`exeris-kernel-community-testkit`) → conductor run
      SKU-style after `KERNEL READY`; asserts verbatim `initOrder` and drain semantics. Negative
      half: a Wall-violating sample fails the build (host-runtime reach *and* sibling-internal
      reach). Unlike every other capability test here, it starts from **annotated Java** — real
      `javac` + `ExerisDomainProcessor`, real class files — so it is the only place two joints are
      held: (1) the build-time `CompositionStamp` and the SDK's runtime
      `CompositionStampAssertion` recomputation must agree, and (2) the sample is arranged so the
      topological order is the **reverse** of the alphabetical one (`vault` provides, `audit`
      requires), so neither a re-sorting conductor nor a lexicographic emitter can pass by
      coincidence. The kernel runs the `http` subsystem only (no database, ~0.5 s), and is
      deliberately never wired to the conductor — ADR-024 obligation 9 keeps it cap-blind. Two
      build consequences worth knowing: `exeris-e2e-tests` gained the community driver + testkit,
      and its surefire JVM now runs `--enable-preview` (module-scoped) because this is the first
      test that *executes* kernel classes rather than only compiling against them.

**Not in 0.7.0:** the cross-app mesh epic (T12/T17) — the gateway-caps plan (§2, item 6) explicitly
defers mesh resolution as unnecessary for a single-node API Gateway MVP. The ADR-053 canonical
`composition.json` reader is Phase 5 (it ships with the `exeris-sku-api-gateway` scaffold alongside
the authored-manifest schema in `exeris-sdk-composition-spec`), not this milestone.

- [~] **T2 — Generated tests for the generated surface** (slices a–f shipped; the Java half is complete). Opt-in
      (`-Dexeris.tests=true`) emission into a **second output root** `src/test/generated/java`, with
      its own `OutputWriter` + T13 manifest and registered via `addTestCompileSourceRoot` — a test
      under the main root would compile into the application artefact and put JUnit on its runtime
      classpath. Decided in [ADR-058](docs/adr/ADR-058-generated-test-emission-channel.md), which
      also fixes the half this repo cannot enforce: tooling emits no `pom.xml`, so every import in a
      generated test is a hard requirement on the consumer's build. The contract is **JUnit 5 +
      AssertJ and nothing else** — the doubles are emitted (an `HttpExchange` recorder; a service
      stub that subclasses the generated service) rather than mocked, which in turn makes `public` +
      non-final + assignment-only constructors a *contract* of generated code rather than an
      accident. Slice a covers the handler's bodyless routes (`handleGetAll`, `handleGetById`
      found/absent/malformed-id, `handleDelete`) — the statuses the handler owes the router. Slice b
      adds the body-carrying routes' **guard paths**: `handleCreate` and `handleUpdate` both reject
      before the body is read (`parseBody` throws on `hasBody() == false` ahead of resolving any
      decoder, and `handleUpdate`'s path-id guard runs ahead of that again), so those three cases
      need no request-body double at all, and each asserts the service was never reached. Slice c
      adds `<Entity>ServiceTest` — the delegation contract, which is the whole of what a service
      owes its callers: which repository method each call reaches (the `delete` → `deleteById`
      rename included), that `save`/`update` return the **repository's** result and not their own
      argument (the repository fills in a generated id before returning, so the wrong wiring
      compiles and hands callers a null-id entity), and one case per T8 finder. It needed no new
      machinery: the generated repository is `public`, non-final and assignment-only, so the same
      emitted-double pattern reaches it with `super(null)` and no persistence engine. Its finders
      and the double's overrides are emitted from one `KernelRepositoryGenerator.finderSpecs`
      source — three surfaces (repository, service, double) each carrying their own copy of "which
      finders exist, in what order" is how the double would drift into overriding methods the
      service never calls, i.e. quietly testing nothing. The
      Slice d adds `<Entity>RepositoryTest` and a second shared double, `RecordingPersistence`,
      which implements the five persistence-SPI roles a repository walks through
      (`TransactionalExecutor` → `PersistenceConnection` → `PersistenceStatement` → `QueryResult` →
      `RowCursor`) in **one class** — collapsing them is what lets a test replay what the repository
      *bound* back as what it *reads*. The ruling that shapes it is what these tests must **not**
      assert: the emitted SQL. Test and repository come from one `DomainMetadata`, so a changed
      column list changes both and a SQL-text check could never fail. What is at risk is the
      alignment of two independent emitter paths — `emitInsertBinds` numbers the INSERT's
      parameters, `emitReadCol` numbers `mapRow`'s reads — so the central test is a save/load
      **round-trip**, asserting runtime behaviour instead of text. Verified by perturbation:
      shifting `mapRow`'s indices by one makes the generated test fail. Still no database, driver or
      transaction. The gate runs it over two fixtures — a plain entity and one carrying every
      system-column flag — and that second fixture immediately paid for itself by surfacing **T54**
      (a versioned entity with a wrapper `Long version` NPEs on its first `save()`). The
      gate **runs** the emitted tests through the JUnit Platform launcher instead of just compiling
      them; a test emitter whose output is never executed is the inert-output failure mode this repo
      rejects everywhere else. Slice e closed saga step-wiring:
      most of that skeleton is compile-checked, so what the emitted `<Saga>FlowTest` covers is the
      three things that are not — the **transition chain** (`initialize()` walks the step list
      twice, once to register and once to lay `transition(i, i + 1)` over it, with each walk
      deriving its own indices), lazy-init **idempotence**, and that **`schedule()` reuses the plan
      `initialize()` built**. The chain assertion reads the *recorded* steps rather than a baked-in
      count, and a third shared double (`RecordingFlow`) collapses engine, plan factory, definition
      builder, scheduler, plan and context into one object for the same reason
      `RecordingPersistence` does. Perturbation-verified. Slice f takes the decision ADR-058 had
      deferred — a generated test **may** bind kernel `ScopedValue` provider slots with emitted
      doubles, but may not require a driver or a bootstrap. The line is a dependency line: those
      slots live in `exeris-kernel-spi`, which the generated *main* code already binds, so the
      JUnit + AssertJ contract is untouched (the kernel's own `KernelBootstrapHttpEngineFixture`
      binds `HTTP_SERVER_HANDLER` the same way — booting an engine is the half not taken). On that
      basis the `@Validation` paths ship through a fourth double, `RecordingRequestBody`, collapsing
      the decoder registry, decoder, `LoanedBuffer` and `MemoryAllocator`. The allocator is the
      detail that decides the slice: `HttpRequestDecodingContext` rejects a null one, and an unbound
      slot throws inside the `try` that maps everything to **400** — the same status a rejection
      produces, so a reject-only suite would go green having never reached a guard. Hence an
      **accept** case per entity (`201` cannot be faked that way) and, for every bounded rule, an
      accept sitting *exactly on* the boundary next to a reject one step outside it — a reject alone
      would survive an emitter that wrote `<=` for `<`, since rule and probe come from the same
      metadata. Both perturbations verified. `pattern` rules and floating-point bounds are
      deliberately uncovered: neither has a probe that fails for the right reason. Which fields
      carry a check now comes from one `KernelValidationRules`, read by the guard emitter and the
      test emitter; the *comparison* stays unshared, or the pair would agree by construction rather
      than by behaviour. **The FE spec slice is deferred to 0.8.0** (release-cut decision
      2026-08-18) — see the 0.8.0 entry for what it owes and why it did not ride along.
      *Found on the way:* a filterable field named `id` emitted a second `findById(UUID)` on both
      the repository and the service — uncompilable. Easy to hit by accident, since the processor
      records any field without `@Field` via `FieldMetadata.simple(...)`, which sets
      `filterable(true)`: a plain `private UUID id;` was enough. Fixed by skipping the finder that
      shadows the primary-key lookup.

- [x] **T4-follow-up — `@Relationship(relationshipType = …)` reaches the emitters.** The processor
      read an attribute named `type`, which the SDK annotation does not have (it declares
      `relationshipType`), so every relationship arrived as the builder default `MANY_TO_ONE` — and
      because the Flyway, repository, service and FK-constraint emitters all *correctly* gate on
      `MANY_TO_ONE`, the non-owning side of a relationship was emitting an FK column, its index, its
      `FOREIGN KEY` constraint and a `findBy<Rel>Id` finder. `cascadeDelete`/`cascadeUpdate` were
      likewise never extracted, so every generated FK was `RESTRICT` regardless of the annotation.
      **Why it survived T11 strict mode:** that audit reports attributes which are *extracted but
      unconsumed*; an attribute the processor never reads at all is invisible to it. Also why the
      unit suites missed it — the generators are tested against hand-built metadata that sets the
      type explicitly, and the processor tests asserted only that *a* relationships array exists.
      The fix ships with an `annotation → emitted SQL` e2e (`RelationshipSqlE2ETest`) that closes
      that seam, and it found a second, unrelated defect: a field of a collection type crashed the
      pipeline outright (`not a valid name: List<…`) because the repository emitter accepted only
      the short spelling `List<` while the processor records javac's fully-qualified
      `java.util.List<…>`. Schema consequences are written up in
      [MIGRATION](docs/MIGRATION-0.x-to-1.0.md#070-train--regeneration-deltas) — a regen *removes*
      DDL, so it needs a Flyway decision, not just a commit.

**T9 was not open in this milestone after all** — FK *constraints* shipped in 0.6.0 alongside T8
(single trailing `V3000000__foreign_keys` migration; see the T8 entry). The 0.7.0 line and the
completeness-table row saying otherwise were doc drift, corrected here. What was genuinely missing
was that the constraints could never see a non-`MANY_TO_ONE` relationship or a cascade — the
extraction fix above. The remaining backlog item already targeted at 0.7.0 before the gateway track
was folded in is **T2** (the full test-emitter, Java + the FE spec slice); GC0–GC3 lead the milestone
because they gate the cap track, not because T2 was displaced. In the end T2 *was* split at the cut:
the Java half shipped here, the FE spec slice moved to 0.8.0.

### Upstream catch-up (UP0–UP3) — added 2026-08-12

Kernel 0.11.0 and SDK 0.10.0 both released, and both moved off the JDK this repo pins. The sequence
below is **forced, not preferred**: 0.10.2 was class-file major 70 (and `exeris-kernel-core` carried
9 preview-stamped classes), which JDK 25 refuses outright — so the pin bump has to land before the
LTS descent can even compile. Verified by reading the jars.

- [x] **UP0 (was U0) — release pins.** SDK `0.10.0-SNAPSHOT` → released `0.10.0`, kernel `0.10.2` → `0.11.0`;
      CI SDK checkout back from the moving `main` ref to the `v0.10.0` tag. A SNAPSHOT pin blocks
      cutting *any* release, so this is a release blocker rather than a convenience. Rider: SDK
      bumps `SchemaVersion.CURRENT` `0.9.0` → `0.10.0`, which the processor picks up for free (it
      stamps from `BaselineTrust.current(...)`, never the inlined constant) — consumers re-run
      codegen once, per ADR-042 skew. Behaviour-neutral by design and by result: 82 / 99 / 388 / 43
      / 24, unchanged.
- [x] **UP1 (was U1) — JDK 25 LTS baseline.** Enforcer `[26,27)` → `[25,)`, `maven.compiler.release` 26 → 25,
      `@SupportedSourceVersion(RELEASE_26)` → an override returning `SourceVersion.latestSupported()`
      (a pinned constant would warn on a consumer compiling at release 28 on the preview line), the
      two hardcoded `--release 26` sites in `InMemoryJavaCompiler` + `GeneratedTestsE2ETest`, the
      now-vestigial `--enable-preview` on the e2e surefire JVM, and the README D1 text. Net
      *removal*. Measured ahead of the work: the whole main pipeline compiles clean at `--release 25`
      against kernel 0.11.0, with that one `SourceVersion` constant as the sole blocker — the same
      trap kernel ADR-066 documented. **This is what unblocks LTS consumers**; SDK 0.10.0's notes
      name this repo as the remaining stop ("an LTS build can compile against the annotations but
      not run the processor"). Pinned by a new `ClassFileBaselineTest`, which reads the emitted
      class files rather than the build property — the two can disagree, and the bytes are what a
      consumer's JVM refuses. Proven to fail by building at release 26. The ASM override on
      `maven-plugin-plugin` was re-measured and **stays**: plugin-tools 3.13.1 aborts on major 69
      too, not just 70.
- [x] **UP2 (was U2) — CI matrix `['25','26']`**, 25 as the release-bearing row, copying the shape SDK 0.10.0
      adopted. A third `eu.exeris.preview` row is *schedulable* (JDK 28 EA is publicly downloadable)
      but deliberately not taken yet — see below. The matrix itself landed with UP1 (#160); what
      remained here was the half a workflow file cannot express — branch protection still required
      `mvn verify (JDK 26)`, so the row that gated merges was the *forward-compatibility* row and
      not the release-bearing one. Flipped to `mvn verify (JDK 25)` on 2026-08-18. The 26 row still
      runs and still reports; it no longer blocks. `ng build (generated sample app)` is **not** in
      the required list — the workflow comment claimed it was, which was never true and is corrected
      rather than made true, because adding a gate is a decision and not a doc-fix.
- [x] **UP3 (was U3) — SDK pin `0.10.0` → `0.11.0`** (SDK released 2026-08-26). Same shape as UP0 and the same
      rider: SDK bumps `SchemaVersion.CURRENT` `0.10.0` → `0.11.0`, the processor picks it up for
      free (it stamps from `BaselineTrust.current(...)`, never the inlined constant), and consumers
      re-run codegen once per ADR-042 skew. Behaviour-neutral by design and by result: **83 / 99 /
      402 / 45 / 28 on both sides of the pin**, measured by flipping it back and re-running, and no
      source change was needed at all. The delta is additive on every record this repo reads —
      `FieldMetadata.blob`, `ActionMetadata.schedule`, `DomainEventMetadata.{trigger, actionName,
      fieldName}`, plus the new `BlobMetadata` / `ScheduleMetadata` carriers — and all of it is
      reserved: the processor extracts none of it, no generator consumes it. One narrowing rides
      along: `@Action.path` moved from `required` to `default`, and stays registered inert (T44).

      **What it puts on a released coordinate**, which is the point of doing it now rather than at
      the cut: T48, and the `@Schedule` half of the transcription. Worth stating the shape of what
      moved, because it does not move everything — a released coordinate unblocks work whose blocker
      was **metadata-shaped**. T48's was (no carrier for the trigger), `@Schedule`'s design-time half
      was. `@Blob`'s blocker is **runtime-hosting-shaped** (K6), so the same bump changed nothing
      binding for it: `FieldMetadata.blob` and `BlobMetadata` arrived with everything else and were
      simply never the constraint. T48 needed the trigger triple specifically: until
      0.11.0 the processor read `@DomainEvent.trigger` only to derive the event *name* suffix and
      then discarded it — and only when the author supplied no explicit `name` — so
      `@DomainEvent(name = "OrderPlaced", trigger = CREATE)` left no trace of the trigger anywhere
      and no generator could know where a publish call belongs. Extracting the triple is a processor
      slice this repo owes; the carrier for it now exists.

**Not a codegen fork.** Kernel 0.11 ships two lines (`eu.exeris` on JDK 25, `eu.exeris.preview` on
JDK 28 EA with Valhalla `value record`), but the emitted source is identical against either: of the
46 kernel types the emitters name, only `EventBus` (javadoc-only) and `MemoryStats` (the `value`
modifier, transparent to a consumer) differ, and tooling emits no `pom.xml`, so no groupId reaches
the output. Choosing a line is a build-matrix question. *Emitting* Valhalla shapes ourselves is a
separate and legitimate question — it would be a language-level profile, not a backend target — but
the prize today is two emitted record shapes (`<Event>Payload`, `<Action>Request`; entities are
user-authored and mutable), and it needs measurement first (does the codec/decoder path construct a
`value record` reflectively; what does the committed-L1 provenance manifest do with a profile stamp).
Deferred by decision, not blocked.

## 0.8.0–0.9.0 — feedback-driven cleanups

### Annotation surface — measured against the SDK catalogue, 2026-09-02

The planning unit is the **annotation element**, not the annotation. The SDK ships the catalogue:
`exeris-sdk-annotations/src/test/resources/annotation-surface.txt`, guarded by
`AnnotationSurfaceContractTest`, one line per element as
`fully.qualified.Annotation#element=returnType:default|required`. It covers 49 annotations with
elements; `@CapabilityModule` and `@CapabilityLifecycle` are pure markers, making 51.

**943 elements against 283 AST components across 30 records.** That ratio is the ceiling: at most
~30% of the declared surface can reach a generator without an SDK record change. Measured against
the AST and against every emitter read in `exeris-codegen-{core,java,ts}`:

| bucket | elements | |
|---|---:|---|
| **A — reaches emitted output** | 100 (10%) | carried by an AST component *and* read by an emitter |
| **B — carried, unread** | 50 (5%) | no SDK change and no kernel change needed |
| **C — no carrier** | **793 (84%)** | an SDK record change is the prerequisite |

**The A/B split is what same-name matching reports, not a count.** It undercounts A where a semantic
mapping exists (`@Graph.nodeClass` → `GraphMetadata.label`) and overcounts it where an identifier
collides: `@Blob` is tabulated A=1 because `BlobMetadata.container` matches a local in
`dsl-mapper.ts`, while nothing reads `BlobMetadata` at all — read by hand it is A=0, B=2. The A+B
boundary therefore moves under inspection; **their sum does not**, and neither does C, which derives
from the absence of a carrier and cannot be manufactured by a collision.

**Seven annotations hold 490 of the 943**: `@Projection` 97, `@Saga` 81, `@SagaStep` 75,
`@GraphQuery` 65, `@DomainEvent` 58, `@EventSourced` 57, `@Graph` 57. Fully carried (C = 0):
`@View`, `@Bind`, `@Rule`, `@Derived`, `@Requires`, `@Provides`, `@Region`, `@Blob`.

#### B — no kernel, no SDK change (50)

Carrier populated, read by nobody. `@ExerisDomain` 11, `@SagaStep` 6, `@UI` 6, `@EventHandler` 6,
`@EventSourced` 4, `@Saga` 3, `@Field` 3, singles elsewhere. The cheapest work on the board and the
least visible: a quiet `-Aexeris.strict` build says nothing about it, because strict audits
*extracted-then-unconsumed* against its registries, not *carried-then-unread* wholesale.

#### C-none (was C1) — no kernel involvement (~220)

Front-end, DDL and OpenAPI targets, whose only prerequisite is an SDK record component: `@UI` 29,
`@ActionParam` 29, `@Validation` 24, `@Relationship` 20 (display half), `@NavMenu` 18,
`@RowLevelSecurity` 16, `@Field` 14 (presentation half), `@Tab` 11, `@Encrypted` 11, `@QueryParam`
10, `@UIGroup` 10, the ten `annotation.system.*` (24 between them), `@InternalApi` 5.

`@RowLevelSecurity` compiles to Postgres DDL and the kernel has no RLS type by design —
`KernelFlywayGenerator` already emits predicates from `dataScope`, and kernel 0.12 names the session
keys those predicates assume (`ConnectionInterceptor.SESSION_KEY_TENANT_ID`,
`SESSION_KEY_SHARED_SCOPE`).

#### C-kernel (was C2) — the kernel expresses it; the AST is the gap

The kernel takes more than the AST carries, in two families:

- `GraphEdgeDescriptor(sourceNode, edgeType, targetNode, weight, bidirectional, direction,
  tableName)` accepts **weight, bidirectional and direction**. SDK 0.13's `GraphEdgeMetadata`
  carries them, and the 0.11.0 graph sync emits them; `tableName` has no component.
- `GraphNodeDescriptor(nodeLabel, sourceTable, idProperty, properties, syncToGraph)` — likewise for
  `@Graph.idProperty`, `.sourceTable`, `.syncToGraph`.

Also here: `@Schedule` (cron / every / at) is fully available — `JobScheduler`, `JobDescriptor`,
`JobTrigger`, `CronSyntax`; `EventTypeSpec(name, ordinal, persistent, ordered, topic)` covers
`@DomainEvent.persistent`, `.orderingRequired` and `.topic`; and `FlowDefinitionBuilder.version(int)`
is present at 0.12, which is T55's emitter half.

`emitMetrics` and `metricPrefix` belong here rather than with the caps below: `TelemetrySink` and
`TelemetryProvider` are SPI and an emitter can bind them. `PrometheusMetricsSink` is a Community
driver — evidence that a sink exists at runtime, never a type emitted code may name.

#### C-tier2 (was C3) — Tier 2 capability territory

The kernel is not the owner. HLA §3.2 names one:

| attributes | cap |
|---|---|
| `@SagaStep.circuitBreaker*` | `exeris-caps-circuit-breaker` |
| saga idempotency window, dedup | `exeris-caps-idempotency` |
| approvals, timers, state machines around a flow | `exeris-caps-workflow-engine` |
| `@RowLevelSecurity` runtime half | `exeris-caps-multi-tenancy` |
| `@SoftDelete.retentionPeriod` and siblings | `exeris-caps-soft-delete` |
| `@Version`, `@Audit*` | `exeris-caps-entity-versioning`, `exeris-caps-audit-trail` |
| every `graphql*` attribute | `exeris-caps-graphql-emission` |
| `fullText*`, `@GraphProperty.similarity*` | `exeris-caps-search-index`, `-ai-vector-store`, `-ai-embedding-pipeline` |
| `traceSampleRate`, `alertChannels` | `exeris-caps-observability-bridge` |

**A correct owner and an empty one.** `cap-license-registry.md` records **55 of 58 caps as
`specified`**, 2 scaffolded, 1 implemented; `exeris-caps-cors-policy` is the only repository that
exists. The distinction that matters is between a kernel ask and a product-roadmap item — only one
of those is ours to file.

#### C-kernel-shaped (was C4) — kernel-shaped

- **The saga shape.** `FlowDefinition(name, version, steps, timeoutNanos, maxRetries)` +
  `FlowStepDescriptor(stepId, name, action, compensation)` + `FlowTransitionDescriptor(fromStep,
  toStep, conditionTag)` — **12 components** against `@Saga`'s 81 and `@SagaStep`'s 75. A cap adds
  policy around a flow; it cannot add a field to a `FlowDefinition`.
- **`@SagaStep.parallel`.** A `FlowDefinition` cannot express concurrency, so a linear chain is the
  only correct compilation. Kernel ask.
- **`@EventSourced`'s storage half.** The replay SPI is present (`EventStreamReader` /
  `EventStreamAppender`), so EV2 is tooling debt; snapshot strategy, compression, encryption and
  lock policy have no kernel type and no cap owner.

#### `@Projection` has no owner at any tier (90 of 97)

The attributes describe a CQRS read-model worker: `eventClasses`, `startPosition`,
`checkpointInterval`, `checkpointStorage`, `rebuildStrategy`, `onlineRebuild`, `cacheReadModel`,
`consumerGroup`, `topics`, `partitionKey`, `lagAlertThreshold`, `exposeRestApi`.

**The kernel has projection types, and they are a different thing.**
`exeris-kernel-core/.../events/projection/` holds `Projection<S>`, `ProjectionEngine` and
`ProjectionHandler<S>`, with `ProjectionAppliedEvent` / `ProjectionHandlerFailureEvent` in JFR.
`ProjectionHandler.apply(S, EventDescriptor, EventPayload)` is a fold step;
`Projection<S>(name, type, initialState, handler, EventBus, EventRegistry)` keeps `S state()` on the
heap; `ProjectionEngine` is a `register`/`get`/`unregister` registry over the bus. **A live
single-aggregate fold in memory** — no checkpoint, no replay from a position, no keyed or queryable
model, no persistence.

Being in Core is not the objection — emitted code compiles against SPI **and** Core by design, which
is how it already reaches `KernelWebClient` and `HttpRouter`. The objection is shape. What Core
placement does mean is that there is no provider seam: unlike flow, graph or events, a deployment
cannot substitute a different projection engine, so growing this one is a kernel change rather than
a driver choice.

So the question is sharper than "the kernel has nothing": does `ProjectionEngine` grow into the
worker `@Projection` describes, or does `@Projection` describe something else that needs a cap?
Either way there is no owner today:

- **Tier 2:** seven layers, ~50 caps, none is a projection or read-model cap. Nearest neighbours are
  `exeris-caps-search-index` (a read side, but full-text rather than event-derived) and
  `exeris-caps-entity-versioning`.
- **Tier 3:** no SKU manifest composes anything projection-shaped.
- The HLA names event sourcing once, as "transactional outbox plus in-process publish/subscribe" —
  that is delivery, not read-model maintenance.

97 attributes of surface against an in-heap fold. The question belongs to the HLA: either the Core
engine is promoted and grown, or a read-model cap enters Tier 2, or the annotation is withdrawn
rather than left declaring a capability the platform has never placed.

#### Kernel baseline — 0.12, the line 0.9.0 pins

Member-level diff 0.11 → 0.12: 1964 → 2052 members; **5 API types added, 0 removed**
(`FaultOrigin`, `RequestBodyDecodeException`, `HttpConfigValidation`, `TimeSource`, and the nested
`RouteRequirement.Execution`, plus two synthetic `TimeSource$1`/`$2`). Three additions bear on
entries in this file:

- **A storage subsystem is bootable.** `KernelProviders` carries `BLOB_STORE` and
  `BLOB_STORAGE_PROVIDER` (SPI), and the Community tier ships a subsystem answering to the name
  `"storage"` (`dependsOn` `["memory"]`, phase `SERVICES`). The generated app declares subsystems as
  **strings** through `BootstrapSelector.forNames(...)`, so it names `"storage"` rather than any
  driver type — which is what keeps the Community ↔ Enterprise swap intact. **Kernel ask K6 is
  answered.**
- **`FlowDefinitionBuilder.version(int)`** — T55's emitter half is one call.
- **T53's vocabulary**: `RouteRequirement.Execution{PROMPT, LONG_RUNNING}`, `abstain()` /
  `isAbstention()`, `Kind.ABSTAIN`, `HttpRoutePolicy.firstDeclared(List, RouteRequirement)`. The
  ordering rule is the kernel's; read it before the T53 RFC fixes the policy-table shape.

Also present, neither blocking: **`TimeSource`** with `KernelProviders.timeSource()` — emitted
repositories stamp `Instant.now()`, so a consumer cannot freeze the clock.

**Absent across SPI, Core and Community at 0.12:** `ReadModel`, `CircuitBreaker`, `Partition`.

Three near-misses, because a name match is not a contract. `FlowParkCheckpoint` (Core) is saga
parking, not projection checkpointing. The only `Alert` is `TransportQueueBackpressureAlertEvent`, a
JFR event. **Metrics are the real one**: `TelemetrySink` and `TelemetryProvider` are SPI, so an
emitter can bind them; `PrometheusMetricsSink` is a *Community driver* — evidence that a sink exists
at runtime, never a type emitted code may name. So `emitMetrics` and `metricPrefix` are not
contract-less; the missing half is ours.

#### The 1.0 GA commitment

The commitment is recorded below. **Every annotation and every attribute in the SDK's 1.0 freeze
reaches emitted output, or the SDK withdraws it or lists it outside the freeze before its 1.0.0-RC.**
Removed and Preview annotations are not in the target. `@Schedule` is Preview and refused at build
time (`EXT-PROC-1030`), so it is answered rather than covered. The measurement, the placement of what
remains and the SDK withdrawal list are in
[`docs/1.0.0-annotation-coverage-plan.md`](docs/1.0.0-annotation-coverage-plan.md). At the cut, a test
reading the pinned SDK's annotation catalogue replaces the hand count.

That metric and this measurement are not the same thing. Reading one attribute of `@Saga` scored
`@Saga` as covered while most of its attributes did nothing. SDK 0.13.0 has since deprecated 76
`@Saga` elements for removal at 1.0, and the coverage plan counts what survives in the attribute unit.

Most of C is surface designed ahead of any runtime contract — circuit breakers, Kafka topic
patterns, GraphQL exposure, alert thresholds, embedding services. The open question is whether the
annotation surface should **shrink** toward what the pipeline can compile rather than the pipeline
growing toward the surface. Founder call; this section exists so it is taken against measurements.

### Every generated app boots three subsystems it may never use

- [x] **`SUBSYSTEMS` is a hardcoded six-name string and half of it is conditional.** *Consumed in
      #261: `Application.subsystems()` is derived from `DomainMetadata` (`RequiredSubsystems`), and
      `RequiredDrivers` shares its predicates. What follows is the measurement that motivated it.*
      `KernelApplicationGenerator` emits `subsystems()` returning
      `"http,persistence,graph,flow,events,crypto"` unconditionally. `graph` is needed only by a
      domain declaring `@Graph`, `flow` by one declaring `@Saga`, `events` by one declaring
      `@DomainEvent` — three facts held in `DomainMetadata`, at the call site.

      **A cost, not a boot failure, and the cost is specific.** `CommunityFlowSubsystem.initialize()`
      builds a `FlowEngineConfig`, runs `FlowBootstrap.loadWithProvider(...)` for a provider and an
      engine, and with persistence enabled resolves a JDBC-backed `JdbcFlowSnapshotStore`; `start()`
      starts the engine. `CommunityGraphSubsystem.initialize()` loads a graph provider and engine,
      and `stop()` closes it. `CommunityEventsSubsystem` is mildest — its own comment says the slots
      stay unbound with no engine — but it still initialises and starts one. An app with no saga, no
      graph node and no domain event starts two engines and may open a snapshot store against the
      database.

      **It contradicts a claim the platform makes in public.** HLA §3.1 asserts
      manifest-proportional resident cost: "a composition pays only for the caps it lists", "an
      uncomposed cap is absent from the image rather than dormant inside it".

      The emitted Javadoc already names the gap and hands it to the reader — "Subclass
      `Application` and override this method to add/remove subsystems — e.g. to drop `graph` when
      the project has no graph projections." Same shape as the barrel and composition-root gaps
      0.9.0 closed: a correct default the generator could compute, delegated to whoever reads a
      Javadoc.

      **Prerequisite for `@Blob`**: `storage` cannot join the list until the list is domain-derived.
      Two questions to settle first — whether `crypto` and `persistence` are genuinely
      unconditional (an entity-free app is a real shape), and whether an override that *adds* a name
      must keep working, since that method is the documented extension point.

### Annotation-surface debt (T55–T57, C) — inventoried 2026-08-12

An evidence survey against SDK 0.10.0 (matching on `eu.exeris.sdk.annotation.*` FQNs, since a
word-grep false-positives on `Rule` / `EventHandler` / `GraphEdge` against our own and the kernel's
types) found the processor names **21 of ~44** annotations; the catalogue puts the denominator at
**51**. **Superseded as the planning unit** by
the three-bucket measurement above — kept because its per-item entries carry the evidence behind
each fix.

- [x] **T55 (was S1) — `@Saga.version` is never extracted.** *Processor half shipped 0.8.0; emitter
      half shipped 0.9.0 on the B0 pin (K5).* `KernelSagaGenerator` emits `private static final int
      DEFINITION_VERSION = n` and `builder.version(DEFINITION_VERSION)` for any declared version other
      than 1, and refuses a version below 1 at generation time. Version 1 emits nothing: it is
      `FlowDefinition.INITIAL_VERSION`, so the plan identity is unchanged, every unversioned saga
      regenerates byte-identical, and the throwing `default` of `FlowDefinitionBuilder.version(int)`
      never reaches an out-of-tree engine for a saga that did not ask for a version. The emitted
      `RecordingFlow` test double overrides `version(int)`. The compile gate and
      `GeneratedTestsE2ETest` both run a versioned saga. The SDK's `-io` reader reads `@Saga.version`
      too (SDK `main`, exeris-sdk#150), so metadata from either build path carries the version.

      **History — the processor half (0.8.0), and the 0.11 measurement that held the emitter back.**
      `SagaMetadata` declares `int version` defaulting to 1 and nothing set it, so
      `@Saga(version = 3)` produced a metadata document contradicting its own source. The processor
      now reads it — a correction to an existing field, not a new one: the record already declares
      it and the TypeScript schema already mirrors it.

      **The emitter half cannot land on the pinned line, and the workaround is a documented trap.**
      Measured against the artefact this repo actually compiles against rather than the kernel
      working tree (which is `0.12.0-SNAPSHOT` and would have answered the wrong question):
      `javap` on `exeris-kernel-spi-0.11.0.jar` shows `FlowDefinitionBuilder` with
      `step`/`transition`×2/`timeoutDuration`/`maxRetries`/`build` and **no `version` setter at
      all**. Emitting `.version(n)` would not compile. The kernel's own Javadoc on the 0.12 setter
      says why the obvious workaround is worse than the gap: building through the builder and then
      rebuilding the record with the five-argument `FlowDefinition` constructor "works only by side
      effect", and a versioned definition constructed without first building one under the same name
      "compiled to a plan with steps and **no declared edges**, and no diagnostic" — which
      linearises rather than stalls, so a declared branch silently runs a path it never declared.

      So the emitter half waits for the kernel 0.12 bump, where it is one `.version(...)` call.
      ADR-064's stakes are unchanged and are why this is worth finishing: `(name, version)` is the
      plan's identity, a parked saga resumes on the exact version it parked under, and an unhosted
      version fails closed. **No `INERT_ATTRIBUTES` entry** — the cause is a missing upstream
      contract, which is exactly the carve-out C0 wrote into the registry Javadoc.
- [x] **T56 (was S2) — a repeated `@SagaStep` yielded zero steps.** *Shipped 0.8.0.* `@SagaStep` is
      `@Repeatable(SagaSteps.class)` and the container is public precisely so a step can be repeated
      from any package — so repeating one is a supported authoring shape. But `javac` replaces the
      repeats with the synthesised container, and the lookup matched the exact type
      `eu.exeris.sdk.annotation.SagaStep`, which a container does not present: **every step on that
      method was dropped, silently, and the emitted flow was short by however many the author
      wrote.** The SDK's own `SagaSteps` Javadoc records the same finding as a 0.10.0 correction —
      "repeating a step compiles, and is then dropped".

      Both shapes are read now, through the `forEachContained` helper the capability extraction
      already used for `@Provides.List`. A second test pins that they do not double-count: `javac`
      never presents both the direct mirror and the container on one element, and the fix reads both
      — an assumption worth a test rather than a comment.
- [x] **T57 (was S3) — `@GraphEdge` processor half.** *Shipped 0.8.0.* `extractGraphMetadata` built
      `new GraphMetadata(label, null, List.of(), List.of())` — the edge list was a **literal
      empty**, so every generated graph-sync artefact carried zero edges in every build, whatever
      the entity declared. The consumer was ready and waiting: `KernelGraphSyncGenerator` iterates
      `graph.edges()` to emit one `GraphEdgeDescriptor` constant apiece, and the compile gate
      already exercises it with a hand-built non-empty list. Only the producer was missing.

      `@GraphEdge` is `@Repeatable(GraphEdges.class)`, so both the direct mirror and the synthesised
      container are read — the same shape T56 fixed for `@SagaStep`, through the same
      `forEachContained` helper. Third call site for it now.

      **The target label needed a precedence rule, and that is the one judgement call here.**
      `GraphEdgeMetadata` holds a single `targetLabel`; the annotation offers three ways to name a
      target — `targetLabel()`, `target()` (the class) and `targetName()`. Reading only the first
      would mean `@GraphEdge(type = "OWNED_BY", target = User.class)` — the obvious way to write one
      — emitted a descriptor pointing at the generator's `"Node"` fallback, which is nobody's label.
      Explicit label wins, then the class's simple name, then the name string; this mirrors how the
      node label itself is derived from `nodeClass` or the element's own simple name.

      **Two edges on one field are refused, at the field.** `@GraphEdge` is repeatable and
      `GraphEdgeMetadata` cannot express the result: `name` is the edge's identity — the graph-sync
      generator's `assertDistinctEdgeNames` rejects a repeat — *and* the source of the entity getter
      (`"get" + capitalize(name)`). Two edges on one field need the same getter and different
      identities, and one `String` cannot be both. Extracting them would have built at `javac` time
      and crashed `codegen-java` two stages later, with a message telling the author to "declare a
      unique name" on an annotation that has no `name` attribute. Raised in review, after the first
      version of this slice shipped a test documenting the shape as supported. The processor now
      errors at the declaration, naming the real limitation; lifting it is an SDK ask —
      `GraphEdgeMetadata` needs the field and the identity as separate components.

      **`@GraphEdge` joined `EXTRACTED_ANNOTATIONS` and lost its `UNREAD_NOTES` entry** — also
      caught in review, and it is the rule C0 wrote being broken by the next change to touch it:
      "a new extraction must join the set in the same change." Without it, strict mode told every
      author that a now-consumed annotation has no effect on emitted output. There is now a test
      for that specific direction, which C0's own suite lacked.

      **The Java/TS parity gap raised in the same review is closed.** *Shipped 0.9.0.*
      `exeris-codegen-ts` declared `GraphEdgeMetadataSchema` as `name`/`targetEntity`/`edgeType`/
      `direction` while the Java side serialises `name`/`targetLabel`/`relationType`, and
      `targetEntity` carried no `.optional()` — so the first TS graph consumer would have failed to
      parse any real document, on a required key the producer has never emitted.

      Re-measuring widened it twice. `GraphMetadataSchema` declared only `label` and `edges`, so
      `properties` and `queries` were dropped in silence rather than refused. And the three tests
      covering these schemas asserted the fiction rather than the record — one of them pinned a
      `direction` default, which is why the divergence survived a suite that passes. All four
      schemas now mirror the SDK records component-for-component, `.optional()` wherever
      `@JsonInclude(NON_NULL)` drops a null off the wire.

      **`direction` is now absent by design**, not overlooked: it is one of the eleven attributes
      below with no component to carry it, so no metadata document contains it and a schema default
      would report `OUTGOING` for every edge in the pipeline.

      **Eleven of the annotation's attributes have no component to carry them** — `direction`,
      `bidirectional`, `inverseType`, `weighted`, `weightField`, `description`, `properties`,
      `propertyMappings`, `staticProperties`, `computedProperties`, and `target`/`targetName` beyond
      the label rule above. Same shape as the saga family: an SDK record change is the prerequisite,
      so they are recorded rather than half-read. A sibling gap stays open alongside them:
      `@GraphProperty` / `@GraphQuery` are not extracted and are among the annotations C0 reports as
      unread. `GraphMetadata.properties` and `queries` are both written `null`, which
      `@JsonInclude(NON_NULL)` keeps off the wire as "not carried", and the TS schema keeps them
      absent rather than defaulting them to `[]`.

      Evidence: 108 processor tests, up from 103; full reactor `clean install` green. Two
      perturbations: restoring the empty edge literal fails the tests that assert an edge and leaves
      the no-edge case passing, as it should; removing `GraphEdge` from `EXTRACTED_ANNOTATIONS`
      fails the strict-mode guard and nothing else.

      *Counting note.* Earlier entries and PR bodies in this train said "115 processor"; that is
      Codegen Core. The modules are Annotation Processor 107, Codegen Core 115, Codegen Java 429,
      Maven Plugin 53, E2E 28. The totals were real and the label was wrong.

      *State in 0.11.0 (row J2).* SDK 0.13's `GraphEdgeMetadata` carries `field`, `direction`,
      `bidirectional`, `inverseType`, `description`, `weighted`, `weightField` and `staticWeight`;
      the processor writes them, accepts more than one edge on a field (each named after the field
      and its relation type, sharing the field), and `EXT-PROC-1013` is retired. The graph sync
      emits direction, weight and `@GraphProperty` values. The refusal, the eleven-attribute gap and
      the absent `direction` above describe 0.8.0–0.10.x. `properties`, `propertyMappings`,
      `staticProperties` and `computedProperties` still have no component.
- [ ] **`@SagaTransition` — the flip is deferred to 0.10 (founder decision 2026-09-26).** "Flipping"
      it means processor extraction into `SagaMetadata.transitions` and the SDK `-io` reader landing
      together (ADR-042 lockstep), then `KernelSagaGenerator` emitting the declared edges instead of
      today's linear chain. The annotation and its carrier have existed since SDK 0.9.0; the gate is
      the kernel. Kernel 0.12's flow plan (`CoreFlowPlanFactory`) precomputes exactly one next step
      per step — the `"default"`-tagged transition, else the first declared one, else the following
      step — and the runtime never evaluates a condition tag. Of `FlowOutcome`'s four values,
      `CONTINUE` takes that one precomputed step, `COMPLETE` and `PARK` take none, and `FAIL` unwinds
      the compensation stack rather than following an edge. So only an unguarded SUCCESS edge
      (back-edges and self-loops included) is expressible; a FAILURE, TIMEOUT or COMPENSATED edge, a
      guard, or a second SUCCESS edge out of one step is not.

      The architect weighed a partial flip in 0.9.0 — compile the SUCCESS edges, refuse the rest at
      the declaration — against leaving it unread, and recommended the partial flip only if the SDK
      reader could land in lockstep before SDK 0.12 is cut. The costs it listed: that lockstep
      against an unreleased SDK, the annotation's own Javadoc examples becoming build errors, and a
      change to the saga-test generator's linear-chain assertion. The founder deferred it to 0.10. The
      processor's strict-mode note now names the kernel as the gate (it used to blame the
      generator), and a standalone `@Saga` class — the annotation's documented home — is audited at
      all. **Kernel ask:** outcome/tag routing for saga transitions. The L6 row of
      [generation-expansion plan](https://github.com/exeris-systems/exeris-tooling/blob/d85967f5d889277c8a2b5012d35ead7c6cd1a670/docs/generation-expansion-plan.md), which said the
      annotation did not exist, is corrected.
- [x] **C0 — strict mode audited the wrong half, and that is why the list above exists.** *Shipped
      0.8.0.* `-Aexeris.strict` reported only *extracted-but-unconsumed*, from two hand-maintained
      denylists driven by the extraction call sites. That made it structurally blind exactly where
      the gap was largest: an annotation the processor never reads has no extraction, therefore no
      `warnInert*` call site, therefore no entry in either registry could ever fire for it. **16 of
      the SDK's 35 annotations were in that state** — `@Derived`, `@EventHandler`, `@GraphEdge`,
      `@GraphProperty`, `@GraphQuery`, `@NavMenu`, `@Projection`, `@QueryParam`, `@Rule`,
      `@SagaTransition`, `@Tab`, `@UIGroup`, plus the four `@Repeatable` containers.

      **The fix inverts the registry.** `EXTRACTED_ANNOTATIONS` is an allowlist of what the
      processor reads; anything present on a visited element and absent from it is reported without
      anyone having had to notice it first, and a new extraction must join the set in the same
      change. That is the mirror image of the delete-your-entry rule `INERT_ATTRIBUTES` already
      carries, and it closes the class rather than the instances.

      Two passes now, answering different questions and never both: pass 1 is the old
      *extracted-but-unconsumed* audit; pass 2 is *never-read*. They use different sentences on
      purpose ("no code generator consumes it" vs "this processor never reads it") so the two counts
      stay separable and no test can mistake one for the other.

      Three things the implementation had to get right:

      - **A `@Repeatable` container is detected structurally, not from a list.** The first
        implementation keyed a registry on simple names and covered only the SDK's plain-plural
        idiom (`@Rules`, `@SagaSteps`), so the nested one slipped through: an entity with two
        `@DomainEvent` triggers — ordinary, encouraged, and already exercised six-deep by the
        existing tests — drew a false "never read" warning about `@DomainEvent.DomainEvents`, an
        annotation the processor fully extracts. **Caught in review, and the instance fix was the
        wrong one**: adding one entry would have left the next repeatable annotation to rediscover
        it, in a change whose whole thesis is closing classes. `containedAnnotationName` now applies
        the JLS 9.6.3 test (a `value()` element returning an array of an annotation type, every
        other element defaulted), which also handles the two `.List` containers that share a simple
        name and that no name-keyed scheme could have told apart.
      - **The allowlist must not lie.** `@Blob` and `@Schedule` are unextracted *and* already have
        rich `INERT_ANNOTATIONS` entries. Listing them as "extracted" would have silenced the
        duplicate while making the set assert something false; `isAlreadyAudited` derives the
        registry half instead, so the set means exactly "the processor reads it".
      - **A `@Repeatable` container is not an annotation an author wrote.** Two `@SagaStep` methods
        make `javac` synthesise `@SagaSteps`; warning about it would be a diagnostic about a type
        the author has never seen. Containers report under their member's name, and a container
        whose member *is* extracted reports nothing.
      - **The parameter sweep had to sit outside the `@ActionParam` gate**, or `@QueryParam` on an
        otherwise-unannotated parameter — the exact shape C0 exists to report — stays invisible.
        Same reasoning D6 already applied to the field and method sweeps.

      Notes are optional by design: an unread annotation is reported whether or not `UNREAD_NOTES`
      has an entry, which is what makes the allowlist sufficient on its own. Where a note exists it
      carries a distinction worth the words — `@Derived`, `@Rule`, `@EventHandler` and `@Projection`
      are **reserved** and design-gated on the behavioural corpus, while `@NavMenu` and `@Tab` are
      simply unbuilt. Both are "no effect on output" and an author deserves to know which one they
      hit. All 12 unread singles have a note today, so the generic sentence is a safety net with no
      current instance — it exists for the annotation the SDK adds next.

      Evidence: 100 processor tests pass, 7 of them new; full reactor `clean install` green.
      Perturbations, both confirmed: commenting out the pass-2 call fails exactly the 3 tests that
      assert a warning and leaves the pass-1 counts untouched; making `containedAnnotationName`
      return `null` (the name-keyed scheme's behaviour on a nested container) fails the
      `@DomainEvent` test and nothing else.
- [~] **C1 — `annotation.system.*` (10 field-level).** *Nine shipped 0.9.0; `@PrimaryKey` is held
      back deliberately.* `DomainMetadata.systemFields` was populated only from `@ExerisDomain`'s
      override attributes (`extractSystemFieldsOverrides`), never from the field-level annotations —
      so annotating a field said nothing about emitted output.

      The nine now resolve from the field they are declared on, and reach the schema:
      `KernelFlywayGenerator.sysCol` maps all nine, `KernelRepositoryGenerator` resolves five.
      **They rename a column; they do not add one** — whether the audit, soft-delete and version
      columns exist at all is still decided by `@ExerisDomain(audited/softDelete/versioned)`.
      Whether declaring `@AuditCreatedAt` should *imply* `audited = true` is a separate decision,
      recorded rather than taken.

      **Two refusals, both at the declaration**, on the T57 principle that metadata which builds here
      and contradicts itself downstream is worse than a diagnostic: several fields carrying one role
      (the record holds one name per role), and an `@ExerisDomain` override naming a different field
      than the annotation does. The first reports **once per role, naming every field** — an author
      cannot pick the single survivor from a list that repeats the same "first" field against each
      later one.

      **`@PrimaryKey` is not extracted, and that is the point of the slice rather than an omission.**
      `SystemFieldsMetadata.primaryKeyField` is the one component no generator honours, so
      extracting it would move the annotation out of C0's never-read audit while leaving its effect
      at zero — the "extracting into nothing" failure mode 0.8.0 spent itself removing. It keeps its
      warning, now with a specific reason, until the slice that renames a key across the SQL, the
      repository and the route template.

      **The nine joined `EXTRACTED_ANNOTATIONS`, and their 19 unread attributes joined
      `INERT_ATTRIBUTES` in the same change.** Without the second half the annotations would have
      moved from "reported by C0" to silent, taking 19 attributes with them — `@TenantId.autoPopulate`,
      `@Version.useForETag`, `@SoftDelete.retentionPeriod` and the rest. That is the audit escaping
      through a change meant to improve it.

      Every one of the ten has a carrier — `SystemFieldsMetadata` declares exactly ten components,
      one per annotation — so this is genuine extraction, unlike the saga and graph families. The
      consumers are ready too: `KernelRepositoryGenerator` and `KernelFlywayGenerator` read the
      record on the Java side, and six TypeScript generators read it on the other.

      **Its prerequisite shipped first (0.9.0): four of the ten keys did not exist on the TS side.**
      Measured before starting the extraction, because C1 populates `systemFields` on far more
      entities and would have multiplied the defect. `SystemFieldsMetadataSchema` declared
      `idField` and `deletedAtField` against a record serialising `primaryKeyField` and
      `softDeleteTimestampField`, and had no declaration at all for `softDeleteField` /
      `softDeletedByField`. Six names agreed, four did not, and Zod strips unknown keys — so the
      four were dropped in silence while `idField`'s own `.default('id')` supplied a plausible
      wrong answer in their place.

      **That reached emitted code.** An entity declaring the soft-delete overrides got a create
      DTO whose omit set came out **empty**, so three columns the server owns were client-writable.
      Proven by regenerating the sample app in both directions.

      **The primary key is the one component to leave alone, and finding out why was the review's
      doing.** The first version of the fix wired `primaryKeyField` into identity — and
      `primaryKeyField` is honoured by *nothing*: `KernelFlywayGenerator` emits
      `id UUID PRIMARY KEY` unconditionally and its `sysCol` switch maps the other nine names only,
      `KernelRepositoryGenerator` resolves five system fields and identifies every row through the
      constant `" WHERE id = ?"`, every by-id handler binds the `{id}` path variable, and
      `extractSystemFieldsOverrides`'s own Javadoc says it outright ("generators leave the primary
      key as the literal `id`"). Honouring it on the TypeScript side alone would have made the
      emitted app request an identifier the router does not serve — a runtime break no `tsc`,
      `ng build` or unit test can see, since none of them talk to a kernel. The six read sites use
      the literal `id`, each carrying the reason, and eight tests that had pinned the override
      *moving* the identity now pin it **not** moving.

      **`@ExerisDomain.primaryKeyField` joined `INERT_ATTRIBUTES`** in the same change. It is the
      reverse of the registry's usual direction — an attribute that stopped being consumed rather
      than started — and without it the author of `primaryKeyField = "invoiceNo"` gets silence and
      an `id`. Renaming the primary key is one change across the SQL, the repository and the route
      template; that is this item's scope, and the entry is deleted in the change that lands it.

      **Nothing could have caught any of it**: every unit fixture was written from the schema rather
      than the record, and neither FE gate declared a `systemFields` block at all. The sample app
      now carries `Invoice`, which declares `id` *and* `primaryKeyField = "invoiceNo"` — pinning
      both halves of the real contract, the honoured overrides and the ignored one.

      **Superseded in 0.10.0 by ADR-104 (wave J5).** `primaryKeyField` now names the key across the
      migration, the repository, the foreign-key target, the Java and TypeScript models and the
      OpenAPI schema; the route variable stays `{id}`. Its `INERT_ATTRIBUTES` entry is deleted, the
      processor refuses a non-UUID key (`EXT-PROC-1018`) and a renamed key beside a field `id`
      (`EXT-PROC-1019`), and the sample app's `Invoice` is keyed by the UUID `invoiceNo` with no
      `id`. The `@PrimaryKey` marker itself stays unextracted until J5b.
- [x] **C2 — `annotation.security.*` (27 attributes) — won't-build: no carriers will land.**

      **`@Encrypted` (11 attributes, `@Target(FIELD)`) has no carrier.** `FieldMetadata` declares no
      security component at all — no `encrypted`, no `pii`, no `maskInLogs`. By the T57 rule that puts
      it with the saga and graph families, behind an SDK record change, not in the extractable set.
      And a carrier alone would not be enough: the kernel's `crypto` package is **TLS transport
      crypto** (`KernelCryptoProvider`, `TlsEngine`, the OpenSSL FFM bindings). There is no
      field-level encryption-at-rest seam and no key registry to resolve `keyId` against, so an
      emitter would have to invent a scheme — which tooling must not do for cryptography.

      **`@RowLevelSecurity` (16 attributes, `@Target(TYPE)`) has no carrier either**, and the overlap
      that motivated the design call is one value out of seven: `Policy.TENANT_ISOLATION` against
      `DataScope.TENANT`, which is already emitted. `DomainMetadata` carries `dataScope`,
      `tenantScoped`, `roles`, `permissions` and `sensitive`; none of the sixteen maps.

      **The other five policy values are blocked at the kernel's Wall, not by a gap.** `OWNER`,
      `TEAM`, `HIERARCHY`, `DEPARTMENT` and the typical `CUSTOM` predicate all need a principal
      identity readable inside a PostgreSQL policy. The kernel publishes exactly two session
      variables, both tenancy, and `StorageContext` exposes `isolationKey` / `schemaName` /
      `dataSourceKey` / `sharedScopeKey` — no principal. Its attribute map is `String`-typed
      deliberately: *"to enforce the 'Invisible Wall' — it is impossible to accidentally smuggle
      identity or security objects (e.g. `PrincipalContext`) across the persistence boundary."*
      A label may cross as a string, but no SPI contract turns one into a session variable, so an
      emitted `OWNER` policy would read a variable nothing sets. `current_setting` returns NULL, the
      policy matches no row, and the app builds green and returns empty result sets — invisible to
      `javac`, to `ng build` and to every gate here.

      So C2's actionable content is not extraction: it is a **kernel ask** (a contracted principal
      session key, which the Wall may well refuse on purpose) and an **SDK ask** (carriers). What is
      left that is ours — `readRoles` / `writeRoles` / `bypassRoles` — is role-based authorization,
      the same subject as **T51**, so it belongs in that RFC rather than in a C2 slice of its own.

      **Closed in 0.11.0 as won't-build: no carriers will land (kernel ADR-012 §4c.1, exeris-sdk#207,
      exeris-sdk#165).** Kernel ADR-012 §4c.1 rules out a principal session key at 1.0, and rules
      field-level encryption at rest outside kernel scope in every tier. SDK 0.13.0 deprecates
      `@RowLevelSecurity`, `@Encrypted` and `@Field.encrypted` for removal at 1.0.0; tenant isolation
      is `@ExerisDomain(dataScope = TENANT)` and role authorization is `roles` / `permissions` /
      `@RouteAccess`. `-Aexeris.strict` reports the ruling and the replacement under `INERT_ANNOTATIONS`
      and `INERT_ATTRIBUTES` (row J9, #435).
- [x] **Registry entries are unverified strings.** `INERT_ATTRIBUTES` and `UNREAD_NOTES` are keyed by
      hand-written `Annotation#attribute` names that nothing checks against the SDK. A typo does not
      fail a build — it silently disables the `-Aexeris.strict` warning for that attribute, forever,
      which is the one failure the audit cannot report on itself. Only a handful of the ~200 entries
      are pinned by a test that compiles the attribute. Closeable in one test: the annotation
      *types* are on the processor's test classpath (`@Retention(SOURCE)` erases the *use*, not the
      class file), so each key can be resolved reflectively to a declared method. Raised on the C1
      review; registry-wide, so not folded into C1. Closed by `StrictAuditRegistryKeysTest`, which
      resolves every key to a declared attribute.

Deliberately **not** debt: `@Projection`, `@EventHandler`, `@Derived`, `@Rule` — AST carriers and
`DomainMetadata` components exist, filled and read by nobody, and that reservation is design-gated on
the behavioural corpus rather than overlooked.

### Dog-food reconciliation (T-namespace) — 2026-08-18

The `T*` numbers in this file and the `T*` numbers in the Stellar-Tactics dog-food log
(`dogfooding-findings.md`, in the showcase repo) are **one namespace**, not two. This file carries
T1–T26 because that is as far as the backlog had been transcribed; the log continues to **T50**, and
adds `V1–V3` (the `@View` emitter), `S1–S5` (SDK), `K1–K7` (kernel) and `D1–D3` (DX). *(2026-09-26:
the log now reaches **T52**, `S1–S6` and `K1–K9`; `V1–V3` and `D1–D3` are unchanged. The one `T*`
past the log's end is this file's **T53**, which took the next free number.)* *(Later on 2026-09-26:
"T1–T26" above overstated the overlap — this file's own T26 was a collision with the log's T26, not
a transcription of it, and it is now **T54**. The `T*` numbers past the log's end are T53, the
four the numbering below assigned (T54–T57), **T58**, PATCH/PUT parity, which took the next
free number after them, and **T59**, stream routes without a tenant guard.)* Findings are
numbered *there*, by the consumer that hits them; this file records the tooling-owned subset and its
disposition. That direction is deliberate — a finding is minted by whoever measures it, and tooling
does not get to renumber somebody else's evidence.

#### Numbering — 2026-09-26

Founder decision, 2026-09-26: **a finding keeps the number of whoever measured it first.** Five
series in this file collided with IDs that the Stellar log, or this file itself, had already given to
something else. In each case the later series moved. Old citations in merged PRs, commit messages,
the log and earlier revisions of this file resolve through this table.

| Was | Now | What it names | Collided with (kept its number) |
|---|---|---|---|
| T26 (tooling, 2026-08-02) | **T54** | a versioned entity with a wrapper `Long version` NPEs on its first `save()` | log T26 (`@Derived` / `@Rule`) |
| S1 / S2 / S3 (tooling, 2026-08-12) | **T55 / T56 / T57** | `@Saga.version` never extracted / a repeated `@SagaStep` yielded zero steps / the `@GraphEdge` processor half | log S1–S6 (SDK findings) |
| G0–G3 (0.7.0 gateway-caps slices) | **GC0–GC3** | release-pin bump / cap-tier Wall guard / SKU bootstrap emitter / e2e composition proof | Stellar corpus G1–G6 (`@View` binding gaps, 2026-06-25), as used by view-gen, RFC-2026-06-28 and ADR-047 |
| U0–U3 (upstream catch-up, 2026-08-12) | **UP0–UP3** | release pins / JDK 25 LTS baseline / CI matrix / SDK 0.11.0 pin | this file's U1–U8 UI cluster (2026-06-28) |
| C1–C4 (bucket headings, 2026-09-02) | **C-none / C-kernel / C-tier2 / C-kernel-shaped** | the no-carrier sub-buckets of the annotation-surface measurement | the C0–C2 items (2026-08-12) |

**Unchanged:**
- `S1–S6` wherever this file cites the log: the reconciliation paragraph above, and the Codegen
  completeness backlog's pairings (T4↔S2, T5↔S1, T3↔S3). The TypeScript waves of the
  [0.10.0 release plan](https://github.com/exeris-systems/exeris-tooling/blob/e0265c0d405b88190c279deb217812d9fda75e71/docs/0.10.0-release-plan.md) are a separate series, cited here as
  "TS wave S1" to "TS wave S6".
- `G1–G6` in every `@View` context, including the `TODO(@View G1)` markers view-gen emits.
- `U1–U8`; the `C0`, `C1` and `C2` items; `B0`; `K*`, `V*`, `EV*`, `L*`; and `T20a–d`.
- This file's `D4–D11` collide with nothing, because the log owns only `D1–D3`. The log's next DX
  finding should take `D12`; that note is for the log to carry.

**Where it landed:**
- this file and `docs/MIGRATION-0.x-to-1.0.md`;
- the ADR-015, 054, 055, 058, 059, 070 and 072 citations;
- the code that cites these IDs: processor strict notes and Javadoc, generator comments, test display
  names, and the BOM, e2e pom and CI workflow comments.

No generated artefact carries any of these IDs, so emitted output is byte-identical. One text a user
can see did change: the `-Aexeris.strict` notes for `@GraphProperty` and `@GraphQuery` now say "since
T57". The Stellar log and its CLAUDE.md cite `U1` in both senses (ui-kit, and the JDK 25 descent), so
they need their own cross-reference note. That text is theirs to edit.

Everything below was **re-verified against this tree** rather than transcribed. The log is a good
document and it says so itself: it records three occasions where it published an inferred cause as a
measured one (the OpenAPI determinism claim, the T19 re-grade, the T43 cause). So a status is listed
here only with the `path:line` that settles it, and anything not re-checked in this pass is marked.

**Closed by the 0.8.0 dog-food batch (#166), with the log's numbering:** T31 (`REFERENCES tenants(id)`
against a table nothing emits), T33 (RLS enabled but never forced — the owner role read every
tenant's rows), T34 (`current_setting(…, true)` returns `''` after a pool `RESET`, so `''::uuid`
raised on every recycled connection), T35 (the policy read `app.tenant_id`; the kernel publishes
`exeris.tenant_id`), T38 (client requested `/api/<version>/…` against a router serving the entity
path), T39 (`findAll()` decoded `List<LinkedHashMap>` under a `@SuppressWarnings`), T41 + T45 (the
tenant guard, and its extension past CRUD to actions), T44 (`@Action.path` registered inert),
V1–V3 (the emitted `@View` did not parse, bound a `current()` no generator produced, and did not
iterate). Plus one the batch itself introduced and the FE gate caught: wiring `StoreGenerator` made a
never-invoked emitter start emitting, and its output did not build.

**Open and tooling-owned.** These enter the 0.8.0 backlog:

- [x] **T49 — the generated composition root is closed.** *Shipped 2026-08-18 (ADR-070).* A third
      bootstrap file, `RuntimeComponents`, owns the construction of every generated repository,
      service, handler and stream handler behind a `protected create*` factory with a memoising
      public accessor; `RuntimeLifecycle` calls `new` on no generated type and offers its
      `HttpRouter.Builder` to a `configureRoutes` hook after the last generated route.
      `Application#components(TransactionalExecutor)` is the installation point, and it is invoked
      inside the boot callback so a factory body can resolve `KernelProviders.flowEngine()` /
      `eventEngine()`. The emitted `main()` now states that it is **not** polymorphic — a subclass
      overriding a hook is not reached through it — because a seam whose obvious entry point ignores
      it silently is the failure class this backlog keeps recording.

      **The residual closed in 0.9.0: the HTTP handler had no wrap hook.** ADR-070 opened every
      *component* and left the one thing between the router and the socket shut — `RuntimeLifecycle`
      published the router into the handler slot with nothing to override, so a deployment needing a
      per-request scope (a tenant binding, a decoder registry, an allocator) had to reimplement
      `run()`. That is paid **per application**, not once: the dog-food carries three such wrappers
      and each copy stops tracking the generated original silently. `RuntimeComponents.decorate(
      HttpRouter) -> HttpHandler` is the sibling of `configureRoutes`, called one line later on the
      same object, defaulting to the router unchanged.

      **What made it a design question rather than a one-liner:** the kernel resolves a stream route
      only when the bound handler *is* an `HttpRouter` (`handler instanceof HttpRouter`), which is
      the whole content of T23. Any wrapper erases that type, so a hook that simply accepted one
      would have re-broken every `streamRoute` — and re-broken it *silently*, because registration
      succeeds either way and only a real boot notices. So wrapping and streaming are mutually
      exclusive until the kernel resolves streams through something a wrapper can carry, and the
      emitted app **refuses to boot** when a stream-bearing application returns a wrapper, naming
      both halves in the message. Apps that stream nothing — the common case, and the one the hook
      exists for — carry no guard at all.

      **That exclusivity is a kernel ask, not a tooling limitation**, and it is the second finding
      (after T23 itself) to be caused by `instanceof` on a concrete router type. Worth raising
      upstream: a stream route that resolved through an interface a decorator could delegate would
      remove the trade-off entirely.

      **Correction, 2026-09-26 — the guard protects a property the generated boot does not have.**
      The two paragraphs above assume that a stream-bearing app which leaves `decorate` alone serves
      its streams. It does not (**T23, reopened** — entry below). The kernel is bound to the
      `forwardingHandler` lambda `Application.run()` installs, never to what `RuntimeLifecycle` puts
      in the slot, so `handler instanceof HttpRouter` fails on every real boot of the generated app,
      decorated or not. The emitted guard (`KernelApplicationGenerator.java:961-975`) therefore
      refuses a wrapper and buys nothing: it would bite only in a launcher that composes through
      `RuntimeLifecycle` and then binds the slot's content as the server handler itself, which no
      generated path does. The dog-food pays for it — both of its services stream, so
      `DevTenantBinding` still sits in a copied bootstrap instead of in `decorate` (the log's K9).
      The guard's message and the `decorate` Javadoc (`:769-773`) blame the wrapper for a failure
      that happens without one.

      **Planned change: the guard becomes a pass-through when the kernel resolves a stream through
      an interface a wrapper can delegate** — K9's kernel ask, which also asks that the resolved
      stream handler run inside the wrapper's scope, so a tenant bound for the request stays bound
      for its stream. Until then, what tooling can honestly do is narrow: correct the emitted
      wording (an emitted-output change, so it takes a MIGRATION note), and decide whether the
      interim refusal stays. Keeping it blocks a wrapper to protect a property nobody has; dropping
      it costs nothing today, and would have to come back if T23 were ever closed by a shape a
      wrapper could erase again. That interim call is an architect decision, not this entry's. What
      tooling cannot do is make a stream resolve on the generated boot — T23 records why binding the
      router instance is not available to it.

      **Resolved 2026-09-26 (ADR-070 Amendment 2):** the guard is deleted; `decorate` applies to
      respond-once routes and streams resolve on the edge router, outside the wrapper. What tooling
      could not do was bind the *composed* router; T23's slice B1 binds one built before boot
      instead. Original finding below.

      **T49 — the generated composition root is closed.** `KernelApplicationGenerator` emits
      `public final class RuntimeLifecycle` (`KernelApplicationGenerator.java:493-494` **in the
      pre-ADR-070 tree** — the line moved with the fix), constructing every service inline. `Application` exposes three `protected` hooks, all infrastructure
      (`subsystems()`, `transactionalExecutor()`, `capManifest()`); none admits application logic. So
      a consumer's hand-written service subclasses — the arrangement this repo's own rule 1
      prescribes — cannot be installed into the running app at all. The seam has to admit
      *construction*, not just configuration: a saga needs the `FlowEngine`, a publisher the
      `EventEngine`. **Highest-leverage item in this list**: T48 and T50 are both downstream of it,
      and it is the difference between an app that serves CRUD and an app that runs.
- [x] **T23 — generated stream routes resolve on a real boot. Re-closed in tooling 2026-09-26
      (slice B1, ADR-070 Amendment 2).** `Application` now binds `RuntimeLifecycle.edgeRouter(
      handlerSlot, componentsSlot)` — an `HttpRouter` built before boot from the stream routes, which
      are known at generation time, each resolving its handler from `componentsSlot` when a stream
      opens; `notFound` forwards everything else to the composed (and decorated) router in
      `handlerSlot`, `503` while empty. Composition stays inside the boot callback. The `decorate`
      guard is deleted. `GeneratedAppBootE2ETest` boots the emitted `Application.run()` on kernel
      0.12.0 and reads a frame (`event: BeaconPinged` / `data: {"label":"alpha"}`), not just the head;
      restoring the forwarding lambda brings back the measured `400`. Two latent defects it surfaced
      are fixed with it: the EV1 stream handler read `KernelProviders.eventEngine()` on the stream
      thread (now constructor-injected), and an entity whose events no handler publishes never built
      its publisher, so the bus rejected every live-view subscription (publishers are now built at
      boot). **Still kernel-side (K9, narrowed):** a `streamRoute` registered in `configureRoutes`
      does not resolve, and `decorate`'s scope does not cover streams. Reopening history below.
      *K9 consumed (ADR-070 Amendment 3): `edgeHandler(handlerSlot)` replaces `edgeRouter`; a
      `configureRoutes` stream resolves, a delegating `decorate` wrapper covers streams, and a wrapper
      that would hide one fails the boot. It lands with the pin move to the final kernel 0.12.0.*

      **Reopened 2026-09-26, before B1 — kept as measured.** The backlog table below had it shipped
      in 0.6.0 (#106). The dog-food measured it open on kernel 0.12, and the generator and kernel
      sources agree with the measurement.

      **What 0.6.0 fixed, and what it left.** The original finding named *two* lambdas between the
      router and the kernel — `RuntimeLifecycle` put `router::handle` in the handler slot, and
      `Application` binds a `forwardingHandler` that reads the slot — and its needed-update asked for
      both. 0.6.0 replaced the first with the router instance and left the second, which is the only
      one the kernel ever holds. `Application.run()` binds `forwardingHandler` as
      `HTTP_SERVER_HANDLER` (`KernelApplicationGenerator.java:378-387`, `:507`);
      `CommunityHttpSubsystem.start()` reads that binding once and hands it to the engine; the stream
      dispatcher (`CommunityHttpStreamDispatcher.resolveStreamHandler`) resolves only when the handler
      it holds `instanceof HttpRouter`. A lambda never is, so every `streamRoute` misses and the
      request falls through to respond-once dispatch. The log's measurement, on kernel 0.12 with the
      generated galaxy router behind the forwarder's exact shape: `GET /era/stream` answers `400` —
      it lands on the `/era/{id}` template with `stream` as the id — where the bare router answers
      `200 text/event-stream`; `GET /deposits` is `200` either way.

      **Why nothing caught it.** `KernelApplicationGeneratorTest` asserts emitted *text*: in
      `RuntimeLifecycle`, `handlerSlot.set(handler)` and no `router::handle`
      (`KernelApplicationGeneratorTest.java:159-167`); separately, that `Application` carries the
      forwarding lambda (`:130`). Both are true. No test relates them, and none asks which object
      reaches the http subsystem. `KernelCodegenCompileTest` compiles and does not boot;
      `CapCompositionE2ETest` boots a kernel but reads the emitted `Application` as a file. The
      dog-food's proof of closure (`GeneratedAppHttpBootTest.generatedBootServesStreamRoute`) handed
      the router straight to `KernelBootstrapHttpEngineFixture`, which binds whatever it is given as
      `HTTP_SERVER_HANDLER` — past the generated `Application` entirely. The missing guard is a real
      boot of the emitted `Application` with a stream route; it does not exist in this repo.

      **Tooling cannot close it by binding the router instead of the lambda.** The router does not
      exist when the kernel reads the binding. `KernelBootstrap` runs the subsystems' `start()` —
      where the http subsystem reads `HTTP_SERVER_HANDLER` — and only then the boot callback, and
      composition has to run inside that callback because the factories resolve boot-bound
      providers (`MEMORY_ALLOCATOR`, `eventEngine()`, the persistence engine — T43-follow-up,
      ADR-070 obligation 4). Handing the engine a new handler afterwards is refused by contract
      (`HttpServerEngine.setHandler` throws after `start()`, pinned by the kernel TCK), and the
      forwarder cannot *be* a router: `HttpRouter` is `final` with a private constructor.

      One shape stays open in principle and is recorded, not planned: route paths are known at
      generation time, so `Application` could build an `HttpRouter` *before* boot whose generated
      routes target late-bound slots, with `notFound(...)` forwarding to a second router that
      carries the `configureRoutes` additions. It would serve generated streams but not
      consumer-registered ones, and `decorate` could wrap only the fallthrough — both changes to
      ADR-070 obligations 5 and 6, so it is an architect decision, not a fix to land under this
      number. The fix the log names is the kernel half of **K9**: resolve through an interface a
      forwarder or a wrapper can delegate. *(Taken later the same day as slice B1, with the
      architect's call on obligations 5 and 6 — see the header and ADR-070 Amendment 2. Only the
      consumer-registered half is left to K9.)*

      **Knock-on:** EV1-stream's per-action driver and U7 are transport-complete and
      kernel-unblocked, and stay unreachable on a generated boot until this closes. ADR-070 carries
      a dated amendment; the 0.9.0 `decorate` MIGRATION entry carries a correction. *(After B1 both
      are reachable: the edge router carries every generated stream route, per-action ones included.
      The per-action producer itself is still a keep-alive loop.)*
- [x] **T48 — emitted event publishers are never invoked.** *Shipped 2026-08-27 (ADR-075).* The
      publisher is a component in `RuntimeComponents` and a constructor argument of
      `<Entity>Handler`; the processor extracts the trigger triple SDK 0.11.0 shipped; and
      `handleCreate` / `handleUpdate` / `handleDelete` / each action handler publish the events whose
      trigger they satisfy, after the mutation and before the response.

      **Neither option this entry recorded was taken, and the measurement is why.** An action is
      invoked on the *entity, by the handler*, and never reaches the service — so a publisher held by
      the service, whether as a constructor argument or as a generated decorator, is structurally
      unable to see the `ACTION` trigger, which is the case this finding names. Both options would
      have closed the CRUD half and left the half that motivated it.

      Three consequences stated rather than designed around: publishing is coupled to the HTTP
      transport (a saga calling the service directly publishes nothing); the publish runs after the
      commit, since the transaction boundary is in the repository, so `FLAG_PERSISTENT` makes
      delivery durable but not the publish; and `FIELD_CHANGED` / `STATE_TRANSITION` / `SCHEDULED` /
      `MANUAL` / `SNAPSHOT` publish nothing, each needing a source of truth the handler does not
      have.

      **The publish is where the composed chain stops — recorded 2026-09-26.** The log's T48 is
      wider than this entry's title ("every saga is unreachable from the running application"), and
      its saga half is still true: no generated code constructs a subscriber or a saga flow. Tracked
      as **T48-follow-up**, the next entry. Original finding below.

      **T48 — emitted event publishers are never invoked.** `KernelServiceGenerator`'s javadoc
      (`KernelServiceGenerator.java:24-27`) says publishing is "intentionally out of scope" and that
      the emitted `*EventPublisher` "is wired separately by the application bootstrap". No emitter
      performs that wiring. The declared chain `@Action` → `@DomainEvent` → saga is generated at every
      link except the call, so an action whose real work lives in a saga returns `200` and does
      nothing. Worth stating precisely: the emitted code *documents* a step nothing does.
      **Now has somewhere to land** (ADR-070): a consumer can already close the chain by overriding
      `createOrderService()` to return a publishing subclass built with
      `new OrderEventPublisher(KernelProviders.eventEngine())`. Doing it in the pipeline is what
      remains, and the design question the seam does not answer is whether the publisher becomes a
      constructor argument of the generated service — changing every consumer's tree — or a
      generated decorator installed by the default factory.
- [x] **T48-follow-up, slice C1 — subscribers and saga flows are composed and started. Shipped
      2026-09-26 (ADR-075 Amendment 2).** `RuntimeComponents` gains `create<Entity>EventSubscriber()`
      and `create<Flow>()`; `RuntimeLifecycle.run()` calls `initialize()` on every saga (the plan is
      registered at boot — ADR-064 resumes a parked saga only on a registered version) and
      `subscribe()` on every subscriber before the app serves, `unsubscribe()` in reverse after the
      latch. Payload-bearing publishers capture the event codec registry at composition; resolved per
      publish on the request thread, every payload had shipped empty (measured: `data: ` → `data:
      {"label":"alpha"}`). **Open — slice C2 (declared `@Saga(trigger = EVENT)` → `FlowEngine
      .registerChoreographyMapper`):** blocked on SDK `Saga.TriggerType` / `SagaMetadata.TriggerType`
      alignment and on unpinned duplicate-`Start` semantics in the kernel choreography TCK (both in
      the ask lists under 0.9.0 sequencing).

      **The follow-up as recorded, before C1.** Recorded 2026-09-26 from the log's T48, re-read
      against this tree. ADR-075 closed the publisher half; from the bus onward nothing generated
      receives the event:

      | Artefact | Emitted by | Constructed in the running app | Started in the running app |
      |---|---|---|---|
      | `<Entity>EventPublisher` | `KernelEventGenerator` | yes — `RuntimeComponents.create<Entity>EventPublisher()` (`KernelApplicationGenerator.java:689-694`) | invoked by the handler for `CREATE` / `UPDATE` / `DELETE` / a matching `ACTION` (`KernelHandlerGenerator.java:346-352`) |
      | `<Entity>EventSubscriber` | `KernelEventHandlerGenerator` | **no** — no factory, no field | **no** — no emitted code calls `subscribe()` |
      | `<Saga>Flow` | `KernelSagaGenerator` | **no** | **no** — only the emitted `<Saga>FlowTest` calls `schedule(...)` (`KernelSagaTestGenerator.java:132`) |

      Two facts make it more than a missing factory. The subscriber would not start a saga if it
      were composed: its default handlers log and close the payload, and the generator names saga
      triggering "application-level wiring" (`KernelEventHandlerGenerator.java:47-51`). And nothing
      the processor writes says which event starts which saga — `SagaMetadata.trigger` (`type` /
      `source` / `topic`) exists in the SDK AST, and `extractSagaMetadata` does not read it
      (`ExerisDomainProcessor.java:2456-2482`).

      **Who composes subscribers and sagas is undecided**, and with the options still open it is an
      RFC question, not an ADR. Three candidate owners:
      - **the generated `RuntimeComponents`** — a `create*` factory per subscriber and per flow,
        which ADR-070 obligation 1 already asks of any new emitted component type. Settles
        construction and substitution, not the event→saga edge, which has no carrier.
      - **the generated `Application` / `RuntimeLifecycle`** — subscribe and initialize at boot,
        unsubscribe at shutdown. Owns lifecycle as well as wiring, and needs the same carrier.
      - **the application** — today's behaviour made explicit: the artefacts stay unwired, the
        emitted code says so, and the chain is completed in a `RuntimeComponents` subclass.

      *(Decided later the same day: the first two together — construction in `RuntimeComponents`,
      activation in `RuntimeLifecycle` — which is slice C1 above. The event→saga edge still has no
      carrier; that is slice C2.)*

      ADR-075 carries a dated amendment saying the chain is emitted end to end and composed only as
      far as the publish.
- [x] **T29 — `DataScope.UNIVERSE` fails the build on the one shape it describes.**
      *Shipped 2026-08-18.* The processor now refuses a `UNIVERSE` declaration with an ERROR
      naming what would have been emitted (the TENANT shape, binding `getTenantId()`), why it
      breaks (a shared-world row has no tenant property), and the one thing the author can do
      today (`dataScope = TENANT`, and there is no cross-tenant read-widening from this build
      yet). The emitter policy is **unchanged** — `isTenantPartitioned` stays fail-closed,
      because metadata also reaches the emitters from the `-io` reader and from the Maven
      plugin reading metadata JSON, neither of which passes the processor's diagnostics.
      A contradicted declaration still reports the contradiction only, so one line never
      raises two errors. Original finding below.

      **T29 — `DataScope.UNIVERSE` fails the build on the one shape it describes.**
      `DataScopeSupport.isTenantPartitioned` is fail-closed ("not GLOBAL"), which is the right policy
      (`DataScopeSupport.java:63`). The defect is the consequence: an entity with no tenant
      system-field block — which is what a shared-world row *is* — gets a `tenant_id` column and a
      `getTenantId()` call, so the build fails with `cannot find symbol` inside generated code the
      consumer is told not to edit. Fix is a processor **ERROR** refusing the declaration, not a
      change of policy. (The stale "this repo does not pin 0.11 yet" rationale is corrected in the
      same change; UP0 pinned it.)
- [x] **T29 slice B — `DataScope.UNIVERSE` is transcribed.** *Shipped 2026-09-26 on the B0 pins
      (kernel 0.12.0, SDK 0.12.0-SNAPSHOT).* **Premise correction first:** a UNIVERSE row is *owned*.
      Kernel ADR-012 §4b.2 makes a shared-scope key without an isolation key unrepresentable, and SDK
      `@SharedScope` accompanies `@TenantId` rather than replacing it — so T29's "a shared-world row
      has no tenant property" was wrong about the tier, and the 0.8.0 refusal was replaced by precise
      checks at the declaration, not deleted: exactly one `@SharedScope` field, `UUID` or `String`,
      not `required`, not the owner field — and a declared owner field.
      `DataScopeSupport.isTenantPartitioned` keeps answering "not GLOBAL", which is now simply
      correct.
      - The processor scans `@SharedScope` into `SystemFieldsMetadata.sharedScopeField`, on a
        UNIVERSE entity only (any other tier: a warning, no carrier, byte-identical JSON). Joins
        `EXTRACTED_ANNOTATIONS`.
      - The CREATE migration stays byte-identical to the TENANT twin; the widening is a separate,
        additive `V4<nnnnnn>__shared_scope_<table>.sql` (`KernelSharedScopeMigrationGenerator`), so
        TENANT→UNIVERSE is a forward migration, never an edit of an applied one.
      - **The policy is an additive `FOR SELECT` policy, not the kernel's single `FOR ALL`
        reference.** Measured on PostgreSQL 16 as a `NOSUPERUSER NOBYPASSRLS` non-owner: the
        reference shape let a tenant delete and re-own a partition-mate's shared row (1 row each),
        because a `FOR ALL` `USING` also governs UPDATE/DELETE. The additive shape reads identically
        and refuses both (0 rows).
      - The repository stamps an absent shared scope from the bound `StorageContext` on
        INSERT/UPDATE.
      - TS: zod declares `sharedScopeField`; it is server-owned in `systemFieldNames` and the form.
      - Tests: processor rules, generator snapshots, compile gate for UUID + String keys against
        kernel 0.12, `SharedScopeSqlE2ETest` (session-key drift guard against the kernel constants),
        `GeneratedTestsE2ETest`, and an opt-in `@Tag("postgres")` access matrix
        (`SharedScopePostgresE2ETest`, `-Dexeris.e2e.postgres.url`).
      - Open, kernel-owned: the reference `WITH CHECK` does not pin the scope tag (k1); the
        generated repository refuses a foreign tag for a bound request (T36). Kernel asks: adopt the per-command policy shape in
        the `RlsConnectionInterceptor` Javadoc; add a mutation-denial cell to
        `AbstractSharedScopeAccessMatrixTck` and make its keys UUID-capable. SDK ask: the
        `DataScope.UNIVERSE`, `ExerisDomain.dataScope` and `@SharedScope` Javadoc still say
        "refused" / "RESERVED" / "no owner". Both are carried in the ask lists under 0.9.0
        sequencing.
- [x] **T43 — a missing binding is reported as the caller's bad request.** *Shipped 2026-08-18 —
      the refusal half. Two corrections to this entry came out of doing it, both below.*
      `parseBody` now bound-checks `MEMORY_ALLOCATOR` and throws `IllegalStateException` naming the
      wiring, which the existing dual-catch re-throws unchanged, so it surfaces as 5xx exactly like
      the unbound-registry case one line above. The generator comment that listed "or the allocator"
      among the *intended* 400 sources is gone — that comment was the defect, written down as a
      decision.

      **Correction 1: the "resolve lazily" half is not implementable as filed.** It read "the
      community JSON decoder null-checks the context and then ignores the allocator", so deferring
      resolution would cost nothing. But the context is constructed before the decoder ever sees it,
      and `HttpRequestDecodingContext`'s compact constructor does
      `Objects.requireNonNull(allocator, "allocator must not be null")`. A null allocator is refused
      by the SPI, one frame earlier and still inside the same `try`. There is nothing to defer.

      **Correction 2: the likely root cause is a capture-site difference, not a missing subsystem —
      inferred, not measured.** `MEMORY_ALLOCATOR` is supplied by the `memory` subsystem, and the
      default selector does boot it: `CommunityHttpSubsystem.dependsOn()` returns `["memory"]`, so
      it arrives transitively even though the emitted list
      (`http,persistence,graph,flow,events,crypto`) does not name it. Adding `memory` to that list
      would therefore change nothing. What differs from the working reference is *where the
      allocator is read*: `CommunityBenchmarkRuntimeLifecycle.java:100` resolves it **once, at
      composition time, inside the boot callback** and passes it into its handler as a constructor
      argument, whereas the generated handler calls `.get()` **per request**, on whatever thread the
      transport dispatches. A `ScopedValue` binding is visible only within its dynamic scope, which
      is consistent with the dog-food probe finding it unbound at request time — and with the T41
      guard in the same file existing at all, since `STORAGE_CONTEXT` has the same shape. Not
      verified by running a generated app, so it is recorded as the leading hypothesis rather than
      as the cause. **The follow-up is now cheap:** capture the allocator in
      `RuntimeComponents.createOrderHandler()` and pass it to the handler — the T49 seam is exactly
      the place that construction belongs, and it is the reference's shape. Original finding below.

      **T43 — a missing binding is reported as the caller's bad request.** `parseBody` resolves
      `KernelProviders.MEMORY_ALLOCATOR.get()` eagerly when building `HttpRequestDecodingContext`
      (`KernelHandlerGenerator.java:553`). An unbound allocator raises inside the `try` that maps
      everything to **400**, so a deployment fault is blamed on the request body. Two independent
      fixes: give it the T41 treatment (refuse, naming the missing binding), and resolve lazily —
      the community JSON decoder null-checks the context and then ignores the allocator.
- [x] **T43-follow-up — capture the allocator at composition time.** *Shipped 0.8.0. The
      measurement this entry demanded came back confirming the theory, with a mechanism the kernel
      documents rather than the inference it was filed on.*

      **What was measured, before changing anything.** The entry said the capture-site theory was
      inferred from a reference app and a dog-food probe, and that a fix aimed at the wrong cause
      would be worse than the honest 5xx T43 emits. Four facts settle it, all read off the kernel
      tree:

      - `KernelProviders.MEMORY_ALLOCATOR` is a `ScopedValue`, supplied by a subsystem through
        `Subsystem.providerBindings()`.
      - `KernelBootstrap` binds the enriched carrier around `orchestrator.start(config)` and
        `kernelMain.run()`, and the generated `RuntimeComponents` factories run inside that
        callback — so **the binding is live at composition time**.
      - `StructuredScope` states the propagation rule: a `StructuredTaskScope` fork inherits the
        bindings in effect, and a thread that is not such a fork reads back `isBound() == false`.
      - `PaqsScheduler` spawns **one virtual thread per admitted stream with
        `Thread.ofVirtual().start()`**, and documents it as *"the sole deliberate exception to the
        STS mandate"* — because `fork()` must be called from the thread that opened the scope, and
        the carrier threads dispatching streams own no shared scope.

      So a request runs on a thread that inherits nothing, and the per-request `.get()` could only
      ever have failed. Not a missing subsystem, not a selector gap: a capture site, exactly as
      filed. One kernel-side doc defect fell out of it — `KernelBootstrap`'s comment claims *"Every
      VT spawned from here inherits MEMORY_ALLOCATOR"*, which is true only for STS forks and not
      for the path that serves requests. Reported as measured; theirs to confirm and own.

      **The change.** `RuntimeComponents.create<Entity>Handler()` resolves the allocator and passes
      it in; the handler holds it as a final field and `parseBody` uses that. T43's bound-check and
      its message are gone from `parseBody` — not because the fault stopped mattering, but because
      it can no longer reach a request: an unwired allocator now fails at boot with the composition
      on the stack, which is strictly better than a 5xx on the first request carrying a body.

      Three consequences worth naming, all of them things the gates caught rather than review:

      - **The emitted handler stopped importing `KernelProviders` on the CRUD path.** That import
        existed for this one read.
      - **Every emitted handler test had to supply an allocator.** `RecordingRequestBody` already
        implements `MemoryAllocator` — the support doubles are emitted unconditionally — so the
        validation tests hand the handler the *same* double they stage, and the bodyless routes get
        a throwaway through a `newHandler(service)` overload.
      - **The emitted tests stopped binding the `MEMORY_ALLOCATOR` slot.** Nothing reads it now, so
        binding it would be setup nothing consumes — the emitted-and-read-by-nobody shape this
        backlog keeps finding, and it would have shipped inside a change that removes an instance
        of it.

      Two of the generator tests asserted `doesNotContain("ScopedValue")` as a proxy for "binds no
      provider slot", and the new Javadoc explaining why the allocator is a constructor argument
      tripped them by saying the word. Retargeted at `ScopedValue.where` — the binding is the
      invariant; a word in a comment is not.

      **One behaviour change to be aware of, raised in review and deliberate.** The field, the
      constructor parameter and `parseBody` are emitted unconditionally, so *every* handler now
      resolves the allocator in its factory — including entities whose routes never decode a body.
      That widens an unbound-allocator failure from "the first body-carrying request against an
      entity that decodes" to "boot, for every entity". That is the trade this entry exists to
      make: the fault is a wiring fault, and a wiring fault belongs at boot with the composition on
      the stack. Worth knowing before someone reads a boot failure as a regression.

      Evidence: full reactor `clean install` green — 429 codegen-java tests, 115 processor, 53 core,
      28 e2e including `GeneratedTestsE2ETest`, which **runs** the emitted tests rather than
      compiling them. Perturbation: restoring the per-request `.get()` fails exactly the two tests
      that pin the capture, and nothing else.

- [x] **T36 — the repository stamps three system fields and not the fourth.** *Shipped 2026-08-26.
      Stamped, not documented — two corrections to this entry came out of doing it, both below.*
      `save` and `update` now fill an absent tenant from the ambient `StorageContext` before binding
      it, exactly as `save` has always filled an absent `id`. A tenant the caller **did** set is left
      alone: whether that value is one this deployment may write is the RLS `WITH CHECK` predicate's
      decision, and re-deciding it in emitted Java would be a second implementation of a rule the
      database already enforces. The resolver reads `KernelProviders.storageContext()` — the accessor
      documented for request-scoped code, which throws rather than falling back to the system scope —
      and raises `IllegalStateException`, never `IllegalArgumentException`, on both an empty
      isolation key and a non-UUID one, so a deployment fault cannot reach the handler as the 400
      that `UUID.fromString` would otherwise have produced (ADR-036 §2; T43, same lesson).
      The generated `<Entity>RepositoryTest` binds a tenant around each write and gains two cases
      proving the fill and the non-overwrite; `GeneratedTestsE2ETest` executes them.

      **Correction 1: "forget it" understates it — nothing upstream ever supplied the value.** The
      entry reads as a caller mistake. It is not: the emitted handler decodes a request body straight
      into the entity (`KernelHandlerGenerator.java:408`), and the emitted Angular form lists the
      tenant among the system fields it never renders or sends (`form-gen.ts:90`). So the value bound
      was `null` on every create, and on every update built from a request body rather than from a
      read — which is what the emitted `PUT` path does. The emitted stack, end to end, could not
      write a row to a tenant-scoped table. That also settles the entry's third option: "say the
      caller owns it" was not available, because on the generated path the caller has no way to.

      **Correction 2: the carrier is not a `UUID`, and the conversion is not a new assumption.**
      `StorageContext.isolationKey()` is `Optional<String>`, while the tenant column is `UUID` and
      binds through `bindUuid`. The bridge is `UUID.fromString` — and it imposes nothing new, because
      the RLS policy this pipeline's own migration emits already casts the session key
      (`NULLIF(current_setting('exeris.tenant_id', true), '')::uuid`, `KernelFlywayGenerator.java:88`).
      A non-UUID isolation key was already fatal one layer down; it now fails at the write, named.
      Original finding below.

      **T36 — the repository stamps three system fields and not the fourth.** `save` stamps
      `setId(randomUUID())` and both audit timestamps (`KernelRepositoryGenerator.java:620`) and never
      touches `tenantId`, although the kernel has it bound as a `ScopedValue`. The asymmetry is the
      trap: forget it and the write is refused by the RLS `WITH CHECK`, reported as a security
      violation rather than the omission it is. Either stamp it from the ambient `StorageContext` or
      say in the emitted javadoc that the caller owns it — silence is the worst of the three.
- [x] **T36, decided — a write naming another tenant answers 400, and the owner is never updated.**
      *Founder decision 2026-09-26. The 400 is the kernel's rule for a caller fault (kernel
      ADR-083, `FaultOrigin.CALLER`); tooling only raises the refusal. Reverses the 0.8.0 rationale
      above.* Leaving a contradicted tenant to RLS held only where RLS holds: a
      `SUPERUSER`/`BYPASSRLS` role skips even a forced policy, a non-RLS engine has none, and where
      the policy fires its violation reached `catch (RuntimeException)` as a 500 for a caller's
      mistake. And the `UPDATE … SET` list carried the owner — on a UNIVERSE table, a takeover.
      - With a tenant bound (a `StorageContext` with an isolation key), `save`/`update` refuse a
        foreign owner with `<Entity>TenantMismatchException`; the handler answers **400** on create,
        update and every action. With none bound, nothing changes — RLS decides, seeders keep
        working.
      - The owner is dropped from the `UPDATE … SET` list: no update can move a row, on any engine.
      - Same rule for a UNIVERSE entity's caller-writable `@SharedScope` field
        (`<Entity>SharedScopeMismatchException`, 400); that field stays updatable.
      - OpenAPI: owner (and scope field) `readOnly: true`, absent from the DTOs. TS DTOs match,
        except that the owner of an entity with no `systemFields` block stays in them for one
        release, marked deprecated (see "Removals due in 0.10.0").
      - Required role model documented: `NOSUPERUSER`, `NOBYPASSRLS`, non-owner or `FORCE`d tables.
      - Found on the way: a tenant-partitioned entity's emitted handler test bound no tenant, so
        every case failed on the T41 guard (500); it now dispatches with one, and
        `GeneratedTestsE2ETest` runs it.
- [x] **T40 — an entity named `Component` breaks its own generated Angular code.** Shipped 0.8.0.
      The finding named `form-gen.ts:141,144` and guessed at the blast radius — "`Directive`,
      `Injectable`, `Pipe`, `Input`, `Output`, `Signal` and `Type` are the same shape". Generating
      an app per candidate name and reading the emitted modules back said otherwise: `Directive`,
      `Pipe`, `Input`, `Output`, `Signal` and `Type` are **not** imported by any emitted module and
      never collided, while `Page` and `PageRequest` — helper types the emitted *service* declares,
      not framework names at all — collided in four files each. The measured set is 22 names, and
      the two the finding could not have guessed are the ones this repo emits itself.

      So the fix is neither the finding's "alias unconditionally" nor a reserved-word list against
      Angular releases. `modelTypeName` renames the entity's own type **only** when the name is one
      an emitted module already binds, and `model-naming.spec.ts` derives the candidate set *from
      freshly generated output* — every identifier the emitted app imports from a package, plus the
      helpers it declares — and asserts no module binds a name twice. A new import or helper type
      enters that set on its own. Emitted output for an ordinary entity is byte-identical (verified
      by diffing a full generated app against `main`), and the sample app in CI now carries an
      entity literally named `Component`, so `ng build` proves it rather than a substring assertion —
      and it earned its place immediately: it failed on the first CI run over a site the unit spec
      could not see, the emitted `src/app/index.ts` barrel, which **re-exports** `<Entity>Filter`
      rather than importing it. The spec now reads a re-export clause the same way it reads an
      import, and runs the check for a colliding name as well as the suffix case.

      A second bug of the same shape fell out and is fixed here: `DslMapper.toInterfaceName` stripped
      a trailing `Entity` from the **declared** interface name only, so an entity named
      `CustomerEntity` had its types module declare `Customer` while every other emitter imported
      `CustomerEntity` from it. Unreachable behaviour — an app with a `*Entity` domain never
      compiled — visible only to a unit test that pinned it in isolation. The strip is gone, the
      helper with it, and one function now decides the name for declarer and importer alike. No ADR:
      neither half had a working consumer to migrate. Original finding below.

      **T40 — an entity named `Component` breaks its own generated Angular code.** `form-gen` emits
      `import { Component, … } from '@angular/core'` and `import { <Entity>, … } from '../services/…'`
      unaliased (`form-gen.ts:141,144`), so an entity called `Component` collides with the decorator
      in the file it decorates. `Directive`, `Injectable`, `Pipe`, `Input`, `Output`, `Signal` and
      `Type` are the same shape. Alias unconditionally rather than maintaining a reserved-word list
      against every Angular release.
- [x] **T52 — a decoder fault escaped the handler unanswered and unlogged.** Shipped 0.9.0. The
      finding files two failures under one number, and only one of them was ours.

      *The caller-fault half needs no change here.* The log predicts that when kernel 0.12 ships
      `RequestBodyDecodeException`, "an unmodified generated handler will let it escape exactly as
      today". Measured against this tree, it will not: `parseBody` already converts every non-`ISE`
      `RuntimeException` into `IllegalArgumentException`, and the new exception extends
      `ExerisKernelException extends RuntimeException` without passing through
      `IllegalStateException` — so it lands on the existing `catch (IllegalArgumentException) → 400`
      of its own accord. That half closes on **B0**, the pin bump, with no emitter change. The log
      was written against an older emission and its premise did not survive re-measurement.

      *The deployment-fault half was real and is what shipped.* `parseBody` re-throws
      `IllegalStateException` unchanged so an absent decoder registry is never downgraded to 400
      (ADR-036) — and nothing caught it either. Both call sites guarded only
      `IllegalArgumentException`, so the exception left the handler, the dispatcher answered a bare
      500 with an empty body, and no line was logged anywhere. Right status, no diagnosis: the same
      shape as the `200 []` that `respondTenantUnbound` replaced, which is why the fix is built to
      match it — a `respondDecoderUnavailable(exchange, cause)` that answers 500 and logs a message
      naming `HTTP_REQUEST_BODY_DECODER_REGISTRY` rather than the request, because a caller whose
      body was never read has nothing to correct. Both call sites are covered: the shared CRUD
      `appendBodyParseGuard` and the action handler's own inline decode, which is a second site a
      one-place fix would have missed exactly as T41 missed the action handlers before T45.

      Adds no import to emitted code (`IllegalStateException` is `java.lang` and already in
      `parseBody`), so it creates no new requirement on the consumer build (ADR-060).

      **Numbering collision — resolved 2026-09-01.** This file had minted its own **T51** ("five
      layers of an authorization story") while T51 in the log is "a hand-wired composition inherits
      an unpublished list of required scopes" — two findings, one number, in a space the
      reconciliation below declares to be single. Ours moved to **T53**, because that rule says a
      finding is minted by whoever measures it and tooling does not renumber somebody else's
      evidence; the log's T51 and T52 were already taken, so T53 was the next free number. The
      log's T51 now has its own entry here (below), which it never had.

- [x] **The `codegen-java` `dsl` package is deleted.** *Done 2026-10-02 (0.9.0).*
      `DomainMetadataGenerator`, `EntitySchemaGenerator`, `FormDslGenerator`, `PageDslGenerator`,
      `TableDslGenerator` and `DslTypeMapper` had zero production call sites — no `CodegenPipeline`
      registration, no Maven-plugin path, no `META-INF/services` entry — and nothing read the
      `<entity>.meta.json` they would write; the processor↔generator contract is
      `exeris-metadata/<entity>.json`. `DomainMetadataGenerator` also wrote
      `"generatedAt": Instant.now()`, a timestamp in an emitted artefact (hard constraint 3), so
      wiring the package would have reintroduced a determinism regression. The Atom-UI DSL target it
      served has no consumer in this ecosystem, so it is deleted rather than wired, with its tests
      and the test-only `json-schema-validator` dependency only its form test used.
      `LocaleIndependenceTest` now covers the main and generated-test trees. The `-Aexeris.strict`
      reasons for `@Action.httpMethod` and `@Action.permissions` say that no generator reads the
      field. MIGRATION 0.9.0 records the removal, since the classes were in the published jar.

- [x] **T51 — the required scopes are published. Shipped 2026-09-26.** `RuntimeComponents
      .COMPOSITION_SCOPES` (`MEMORY_ALLOCATOR`, `EVENT_ENGINE`, `FLOW_ENGINE`, each only when read)
      and `REQUEST_SCOPES` (`HTTP_REQUEST_BODY_DECODER_REGISTRY`, and `STORAGE_CONTEXT` for
      tenant-partitioned entities) are derived from the branches that emit each read, with Javadoc
      naming every reader; the optional `EVENT_PAYLOAD_CODEC_REGISTRY` is named, not listed.
      Stream threads now read nothing (B1/C1 capture at composition). `ScopeLedgerE2ETest` scans five
      generated corpora for every `(Http)?KernelProviders` read and fails in both directions when the
      derivation drifts. Original finding below.

      **T51 — a hand-wired composition inherits an unpublished list of required scopes.** The log's
      T51, recorded here for the first time on 2026-09-01 (this file previously used the number for
      something else — see the T52 entry above). Generated code reads `ScopedValue`s the kernel binds
      during `KernelBootstrap.boot(...)`. A test or tool that composes `RuntimeLifecycle` directly —
      which ADR-070 now makes possible, and which is the point of a fast integration harness — has to
      bind them itself, and **the set is written down nowhere**. It is discovered one failed request
      at a time:

      | scope | read by | discovered when |
      |---|---|---|
      | `KernelProviders.MEMORY_ALLOCATOR` | `RuntimeComponents.create*Handler()` | composition throws — the right time, and T43 made it so |
      | `KernelProviders.eventEngine()` | `RuntimeComponents.create*EventPublisher()` | composition throws |
      | `HttpKernelProviders.HTTP_REQUEST_BODY_DECODER_REGISTRY` | the emitted `parseBody` | first `POST` — now a named 500 rather than a silent one (T52) |
      | `KernelProviders.storageContext()` | the emitted repository's `actingTenantId()` | first write, as a 500 |

      The first two fail at composition; the last two fail per-request, long after the thing that
      could have prevented them ran. **The generator knows exactly which providers the code it writes
      will read**, so the ask is to emit the list — a `RuntimeRequirements` constant, or a documented
      block in `Application`'s Javadoc — turning a sequence of runtime surprises into something a
      harness satisfies in one pass. Cheap, and it pairs naturally with the T49 `decorate` seam,
      since a wrapper is usually what supplies the missing binding.

- [x] **T50 — the build fails when the generated app has no driver to run on (ADR-078).** Shipped
      0.8.0, taking the finding's own second option. Checking the premise against the **published
      jars** rather than the source tree sharpened it: `exeris-kernel-core-0.11.0.jar` carries
      **zero** `META-INF/services` entries, and subsystems are not resolved one SPI at a time —
      `BootstrapSelector` selects *by name* from `ServiceLoader<SubsystemProvider>`, and Core
      registers no `SubsystemProvider` at all. So SPI + Core alone is not "a subsystem that fails to
      start", it is an application in which no requested name can resolve. That is also what makes
      the gate non-vacuous: Core cannot satisfy it.

      New goal `exeris:verify-runtime` at `process-classes`, `requiresDependencyResolution = RUNTIME`
      so Maven injects the set the application actually starts with. It scans that classpath for a
      `META-INF/services/<spi>` registration — a file read, no consumer class loaded, no dependency
      added beyond `java.nio.file` and `java.util.zip`.

      The required SPIs come from **what the pipeline emitted**, never from the `subsystems()`
      string: repositories and handlers always (so `SubsystemProvider`, `PersistenceProvider`,
      `HttpProvider`), plus `EventProvider` / `GraphProvider` / `FlowProvider` where a
      `@DomainEvent`, graph metadata or a saga made the corresponding artefact exist. Crypto is
      absent even though the default string names it — the emitted javadoc invites the consumer to
      override that string, so a check driven by it would fail correct builds.

      **Named rather than discovered later:** an unbound goal is silent, exactly like an unbound
      `verify-capabilities` — the same shape as a config flag read by nobody. A plugin cannot bind
      itself into a consumer's lifecycle, so the migration entry leads with the execution block
      instead. Original finding below.

      **T50 — the emitted app declares no runtime driver.** `Application.main()` boots subsystems by
      name and every provider behind those names is in `exeris-kernel-community`; nothing in the
      emitted build says so, and the failure is a bootstrap error naming a subsystem rather than a
      jar. This is **T30 one phase later** and it fails worse. Tooling emits no `pom.xml`, so the
      honest options are a documented requirement or — smaller and better-timed — failing the *build*
      when a selected subsystem has no provider on the runtime classpath.
- [x] **T30 — an emitted import is a requirement on the consumer's compile classpath that nothing
      declares.** Transcribed 2026-09-26; ADR-078 cross-referenced a T30 entry this file did not
      have. Tooling emits no `pom.xml`, so every import the consumer's build does not already carry
      must still resolve at their `javac` — and when it does not, `javac` names a package rather
      than the artefact. The log's instance: a composed build's `Application` imports
      `eu.exeris.sdk.composition.runtime.CompositionConductor` (`KernelApplicationGenerator.java:137-138`,
      emitted only when `composed`), so `eu.exeris:exeris-sdk-composition-runtime` is a compile
      requirement — and therefore a runtime one too — from 0.7.0 on.

      **Mitigated, not closed.** ADR-060 removed the largest instance (slf4j), the emitted
      `Application` Javadoc names the composition-runtime artefact, and so does the 0.7.0 MIGRATION
      entry. Nothing yet makes the *failure* name the artefact. The runtime half of the same defect
      is T50, closed by ADR-078; a check for this half would have to run before `compile`, which
      `exeris:verify-runtime` (bound to `process-classes`) cannot. Two sites described it with the
      wrong phase: the 0.7.0 MIGRATION line said "runtime classpath" (corrected 2026-09-26), and the
      emitted `Application` Javadoc still lists the conductor under "Runtime classpath requirements"
      (`KernelApplicationGenerator.java:473-483`) — an emitted-output fix, left for the change that
      next touches that Javadoc.

      **2026-09-26: emitted half done.** The `Application` Javadoc has a "Compile classpath
      requirements" paragraph naming kernel-spi/-core and, for a composed build,
      `exeris-sdk-composition-runtime` (the conductor import); "Runtime classpath requirements" lists
      only the persistence provider — the Javadoc fix the paragraph above left open. A second
      instance was found: a repository for an entity with a `List<X>` field imports Jackson 3
      (`tools.jackson.databind` / `.core`), which kernel SPI and core do not bring — only
      `exeris-kernel-community` does, and a runtime-scoped driver does not reach the compile
      classpath. That repository's Javadoc now says so (`KernelRepositoryGenerator.importsJackson`),
      and the `Application` Javadoc names Jackson 3 only when a repository in the tree imports it:
      `generateAll` computes the same predicate and hands it to `buildApplication`, so a tree with no
      `List<X>` field names no dependency it does not have. Recorded, not measured: encode `List<X>`
      columns through a kernel codec (the ADR-060 shape) — needs a check that kernel 0.12 exposes a
      JSON codec usable outside HTTP/event bodies and that it round-trips existing rows. Still open:
      nothing makes the *failure* name the artefact.

      **2026-10-04: declared by the starter; still open for builds not on it.** `exeris-app-starter`
      (ADR-091, 0.9.0) declares every artefact emitted main code imports, at the scope it needs:
      kernel-spi/-core, `exeris-sdk-composition-runtime` and `jackson-databind` at compile scope, the
      Community driver at runtime scope. The `exeris-app-starter-it` invoker fixture is composed and
      has a `List<String>` field, compiles the generated tree against the starter, and `verify.groovy`
      asserts both the `CompositionConductor` and the `tools.jackson` import are present, so the two
      known instances are under a reactor gate. The `Application` Javadoc now names every requirement
      by coordinate, separates compile from runtime-only (driver, JDBC driver), says what the starter
      covers, and names JUnit 5 / AssertJ as the generated tests' test-scope imports, which the
      starter does not carry. Not ticked: the starter is opt-in, and a build that does not use it
      still fails at `javac` with a missing package, not an artefact. The fixture also boots no
      graph, saga or domain event, so a new import from those emitters would not fail it; none of
      them imports anything outside the JDK and kernel SPI/Core today. `exeris:generate` runs at
      `generate-sources`, before `compile`, and knows what it emitted. It is the one existing goal
      that could check the compile classpath and name the missing artefact.

      **2026-10-08: closed.** `exeris:generate` warns `EXT-PLUG-2004`, naming a compile
      dependency the generated code imports and the build lacks (#341).
- [x] **T58 — PATCH/PUT parity: a generated client's update never reached a generated server.**
      Numbered 2026-09-26, the next free T after the renumbering. Measured the same day. The
      generated router serves update on `PUT` and the OpenAPI document publishes `PUT`
      (`OpenApiPathsBuilder`), but the generated TypeScript service and Java client sent `PATCH`; the
      kernel router matches methods exactly, so the request fell through to the not-found handler.
      The emitted TS service spec pinned `PATCH`. TS `softDelete`/`restore` PATCHed `/{id}/archive`
      and `/{id}/restore`, which nothing serves.

      **TS half shipped (0.9.0 train, 2026-09-26):** update sends `PUT`; `softDelete` sends `DELETE
      {base}/{id}` (on a `@SoftDelete` entity that route is the archive). No route, handler or
      repository method un-sets the flag, so `restore()` on the service and the store is deprecated
      for one release: it sends no request and fails with that reason, and 0.10.0 stops emitting it
      (see "Removals due in 0.10.0"). The emitted spec asserts `PUT`. **Gate:** `exeris-e2e-tests`
      `contract/crud-routes.json` is the one route table both builds test against —
      `CrudRouteParityE2ETest` (router, OpenAPI, Java client)
      and `crud-route-parity.spec.ts` (TS service, emitted spec). The e2e `KernelWebClient` stub,
      which shadowed the real facade in the compile gate, is gone.

      **Java half shipped (0.9.0, on the final kernel 0.12.0 from Central):** `*Client.update` calls
      `KernelWebClient.put` (the kernel ask, exeris-kernel#579, is answered), and
      `CrudRouteParityE2ETest` asserts `PUT` with no exemption.

      **Body shape (0.10.0, #349):** the server's update is a full replacement. The handler decodes
      the whole entity, and the repository writes every domain column, so a partial body over `PUT`
      nulls the omitted ones; the key, the owner and the audit and soft-delete columns keep their
      stored value (ADR-090 Amendment 1), and a `PUT` keeps the read-only fields and the
      `inUpdate = false` fields an action writes (ADR-090 Amendments 2 and 3). The TS
      `<Entity>Update` is the entity record without those server-owned, read-only and
      `inUpdate = false` fields, plus the version when the entity is versioned, and the update
      schema follows it; the edit form sends the loaded record less them (#375). The create body
      is the fields the server does not set: the TS `<Entity>Create` and `<Entity>CreateSchema`
      leave out every system-role field (key, owner, shared scope, audit, version and soft-delete
      fields, under their role names), the read-only fields and the `inCreate = false` fields
      (ADR-090 Amendment 4). The entity read type lists the version of a versioned entity and the
      stamps of an audited one when the entity declares none. The Java OpenAPI `<Entity>UpdateDto`
      lists what the update writes from the body and `<Entity>CreateDto` what the create
      validates. The entity schema, `<Entity>CreateDto` and `<Entity>UpdateDto` each have a
      property set equal to the TS entity type, `<Entity>Create` and `<Entity>Update` (local and
      peer) for every metadata shape in `exeris-e2e-tests/src/test/resources/contract/update-parity/`.
- [x] **Locale determinism — shipped 0.9.0 (2026-09-26).** Nineteen `toLowerCase()` calls in
      codegen-java used the JVM default locale. Under `tr-TR`: table `ınvoices`, column `item_ıd`,
      `ınvoice-api.yaml`, and an `InvalidPathException` writing `V…__create_lıne_ıtems.sql` on a
      non-UTF-8 path encoding. All now pass `Locale.ROOT`; `LocaleIndependenceTest` generates the
      main tree and the test tree under ROOT and `tr-TR` and requires identical
      bytes. Processor, codegen-core, maven plugin and codegen-ts had no site. The SDK half:
      `DomainMetadata.effectivePath()` / `effectiveTableName()` and
      `FieldMetadata.effectiveColumnName()` lower-case under `Locale.ROOT` on SDK `main`
      (exeris-sdk#150). `LocaleIndependenceTest`'s fixture declares no `path`, so the defaulted
      route, which every generator reads through `effectivePath()`, is covered too.
- [~] **T59 — stream endpoints carry no tenant guard.** *Found by reading 2026-09-26; measured and
      numbered 2026-10-04.* The tenant guard (T41, extended past CRUD to actions by T45) is emitted into
      no stream handler, and the entity-level EV1 producer subscribes to the event bus with no filter
      (`KernelStreamScaffold.eventProducerScaffold`, whose callback never reads its `descriptor`)
      while kernel `EventDescriptor` carries no tenant (event id, stream id, type ordinal, flags,
      timestamp). So `realTimeApi = true` on a TENANT entity sends every tenant's events to every
      subscriber. The dog-food is unaffected (`GalacticEra` is GLOBAL).

      **Measured:** a `dataScope = TENANT`, `realTimeApi = true` entity with one `@DomainEvent`,
      generated through processor and pipeline, its `<Entity>StreamHandler` driven against the
      kernel testkit's events engine (`EmbeddedKernelFixtures.eventsOnH2()`) by two streams, each
      bound to a different tenant's `STORAGE_CONTEXT`. One publish through the generated publisher
      under tenant A, of a tenant-A row: both streams received the frame with tenant A's payload,
      the tenant-B stream while its own context was bound.

      **Per-action streams (`@Action(streaming = true)`):** the handler runs the action under the
      tenant guard, loads the row under RLS and forwards only events whose stream id is the row's
      id (J4-1, #360).

      **0.9.0, the stopgap (founder decision 2026-10-04):** the processor refuses `realTimeApi = true`
      on a tenant-partitioned entity (`TENANT`, `UNIVERSE`, or the deprecated `tenantScoped = true`)
      with `EXT-PROC-1014`, also when the entity declares no `@DomainEvent`. Streaming actions are not
      refused. `exeris-codegen-ts` emits no live view for a tenant-partitioned entity. Metadata
      JSON that reaches `exeris:generate` without the processor is not checked.

      **0.10.0, the fix:** the tenant guard in every stream handler and an isolation key on stream
      events, with the ADR-044 amendment (see **0.10.0**). It removes the refusal.
      **Decided 2026-10-08 (ADR-044 Amendment 2):** per-action and spectate streams carry the
      guard, load the row under RLS and forward only events whose stream id is the row's id, with
      no kernel key. The entity-level refusal (`EXT-PROC-1014`) stays until exeris-kernel#600 gives
      events an isolation key. The per-action half is implemented (J4-1).
- [x] **T42 — the mesh has no generated frontend contract.** Types slice shipped 0.8.0 (ADR-048).
      `codegen-ts` was single-service by construction: one metadata directory in, one app out. A mesh
      consumer retyped the other service's vocabulary by hand across a language boundary with no
      compiler between.

      **What shipped:** `--peer <name>=<path>` (repeatable; also `peers` in the config file) reads a
      peer's **contract artifact** — its `cap-manifest.json` plus the `DomainMetadata` of the
      entities it provides — and emits that peer's DTOs under `src/app/peers/<name>/`: the entity
      interface, its `Create`/`Update` shapes, its Zod schemas under `generateZod`, its own enum
      module and its own barrel. No client, no registry, no saga dispatch — those are the 0.9.0
      slice, and the client half is the one pinned to a final kernel 0.12.

      Three things the implementation had to settle that the ADR left to it. **The manifest is
      required even though nothing reads its body yet** — it is what makes a directory a contract
      rather than a pile of JSON, and accepting a manifest-less directory would ship exactly the
      input model ADR-048 rejects, with no way to take it back once consumers adopt it. **`Filter`
      and `ListResponse` are not emitted for a peer**, unlike the local emitter: they describe this
      app's own list/query surface, and for a peer whose client arrives in 0.9.0 they would describe
      a query nobody can make — the inert-emitted-surface failure mode D10, D11 and the unwired
      templates each record. **Peer entities are sorted by name**; the local path inherits
      `readdirSync` order, which is stable for one tree on one machine, but a published artifact is
      unpacked by tools we do not own onto filesystems we do not own.

      The guarantee is a compile, not a substring: `verify:generated` now runs a
      `two-peers-same-entity` case where the app and two peers each declare `Order` and one peer
      declares an enum with the app's own enum name, and a hand-written consumer module imports all
      three `Order`s into one namespace under distinct local names. Perturbed both ways — merging the
      peer namespaces gives TS2307, re-exporting a peer from the app's `types/` barrel gives TS2308
      on `Order` — which is the T40 break at mesh scale. The CI `ng build` sample carries the same
      three-`Order` shape plus a peer entity named `Component`; a deliberate type error in an
      unreferenced peer file was confirmed to fail it, so that gate is not vacuous either.

      One measurement worth carrying: the contract artifact has **two independently-versioned
      `schemaVersion` fields** — an integer on `cap-manifest.json` (`CapabilityGraph.SCHEMA_VERSION`,
      today 2) and a *string* on each entity JSON (`SchemaVersion.CURRENT`, today `"0.11.0"`, the
      ADR-042 baseline-trust stamp). ADR-048's "floor 2" can only be the manifest's. The entity
      stamp is a *skew* check, not a floor, and enforcing it as equality here would require every
      peer to have been built with the consumer's exact SDK version — which contradicts ADR-048's
      own "apps stay independently built and versioned". Left unchecked in this slice, deliberately;
      it belongs with the registry slice that actually reads the peer's contract for trust.

      Original finding below.

      **Blocked on the mesh RFC being accepted, not on effort** (established 2026-08-28 on picking it
      up). The entry's own "cheap honest version" — *point the CLI at a second metadata directory and
      emit `types/`* — contradicts two things
      [`RFC-2026-06-29`](docs/rfc/RFC-2026-06-29-cross-app-contract-mesh-tooling.md) has already
      decided, and that RFC is the design gate for the reserved **ADR-048**: the contract source is
      the **published contract artifact** (cap-manifest + provided-entity `DomainMetadata`,
      `schemaVersion` floor 2, ADR-042 baseline trust), with peers-in-one-build as the *degenerate
      same-build case* — which is exactly what "a second metadata directory" is. Building it that way
      would ship a second input model the artifact model then retires, and skip the trust check that
      makes a peer contract worth importing. The RFC also pins the peer DTO emitter as Java∪TS, so a
      TS-only emission needs its parity story stated rather than assumed.

      Recorded as **Amendment 1** on the RFC: T42 becomes the RFC's **first slice** — *peer types, no
      peer client* — emitted per peer under its own namespace with its own enum module and barrel,
      never merged into the app's own `types/` barrel (two peers may both call an entity `Order`, and
      **T40** is the record of what happens when two identifiers meet in one namespace). It needs
      neither K4 addressing nor the T17 capability twin, so it can ship while those stay gated. The
      peer-namespace scheme and DTO dedup are the two questions it cannot settle by itself; the ADR
      does.

      **Amendment 2, same day:** checking the RFC against kernel `development/0.12.0` before
      accepting it falsified one of its premises. Kernel **ADR-074 is ACCEPTED** — the addressee now
      rides on `HttpRequest` as an `authority`, and `KernelWebClient.withAuthority(String)` addresses
      a peer while sharing engine and retry policy. So "`KernelWebClient` is single-host today" is
      false on 0.12, the client+DTO slice stops waiting on addressing, and the RFC's proposed
      `PeerAddressResolver` should be **dropped rather than stubbed**: the kernel deliberately holds
      the `ServiceResolver` seam post-1.0, and ADR-074 records that a future resolver's output simply
      *becomes* the authority. Emitting our own resolver interface would stand up a second addressing
      vocabulary one train before the platform's. Cost to carry: `HttpRequest` is a `stable` carrier
      and ADR-074 takes a binary break on it behind a bridge constructor, so the client slice needs
      the kernel pin moved to a **final** 0.12. T42 itself is untouched — peer types need no client,
      no authority and no resolver.

      **T42 is not gated on kernel 0.12** — worth stating plainly, because Amendment 2 makes it easy
      to assume otherwise. Peer types are `DomainMetadata` in, TypeScript types out: no client, no
      authority, no resolver, no kernel version at all. The 0.12 pin belongs to the **client+DTO**
      slice, which ADR-074 turned from kernel-free-with-a-stub into kernel-pinned. Which release
      carries T42 is therefore a scheduling choice, not a dependency.

      **RFC ACCEPTED 2026-08-28**, with the artifact-format ruling taken at acceptance: **full
      `DomainMetadata`, no pruning**. Ratified as
      [`ADR-048`](docs/adr/ADR-048-cross-app-contract-mesh.md), which also settles the two questions
      the slice could not: a peer is **named by the consumer** (measured: nothing in the emitted
      artefacts carries an app identity — `CapabilityModuleDescriptor` names a *module*), and peer
      DTOs are **per-consumer copies** rather than a shared package. T42 is unblocked and gated on
      nothing: next action is the types slice itself.

- [x] **`npm start` proxies a prefix the emitted client no longer requests.** Measured while
      fixing the CLI-override defect (which had every generated app calling `/api/<path>` at a
      router serving `/<path>`). With `apiBasePath` correctly empty, the emitted service requests
      `/orders`; the emitted `proxy.conf.json` still declares a single rule for `/api` with **no**
      `pathRewrite`, and `package.json` wires it as `ng serve --proxy-config proxy.conf.json`. So
      the rule now matches nothing and `npm start` cannot reach the backend at all — before the
      fix it matched and forwarded `/api/orders` verbatim to a server serving `/orders`, i.e. it
      404'd. Both states are broken; the prefix fix changes which way.

      Not folded into that fix deliberately: `generateProxyConfig()` takes no arguments and cannot
      know the entity paths, so making it correct is a **design** choice (one rule per
      `effectivePath()`, or a single catch-all) rather than a one-line correction, and it wants its
      own evidence — including what `ng serve` does with a path that collides with an Angular
      route. `generateAppStructure` already has `domains` at the call site, so the input is there.

      **That collision is real, and it rules out the one-rule-per-path answer.** Measured 0.9.0 on
      a generated sample app: `app.routes.ts` routes `orders`, `orders/new`, `orders/:id` and
      `orders/:id/edit`, while the emitted service requests `/orders` and `/orders/{id}` — the API
      path and the SPA route are the *same string*, because both derive from `effectivePath()` and
      the app is served same-origin. A `proxy.conf.json` rule for `/orders` therefore forwards a
      browser navigation to `http://localhost:4200/orders` to the backend, which answers JSON:
      deep-linking or refreshing the list page stops working. The first attempt at this item
      shipped exactly that trade, and was reverted before it landed rather than after.

      Trimming the rule set does not help — `/orders` and `/orders/{id}` overlap their route twins
      almost completely, and the two paths that do *not* collide (`/orders/stream`,
      `/orders/{id}/actions/…`) are not the ones being missed. **The only discriminator between the
      two requests is the header**: a navigation sends `Accept: text/html`, an `HttpClient` call
      does not. A JSON proxy config cannot express that, so the remaining shape is `proxy.conf.js`
      with a `bypass`, wired as `ng serve --proxy-config proxy.conf.js` — and it needs verifying
      against a real `ng serve`, since Angular 22 runs the Vite dev server and it is the builder's
      translation of the config, not Vite's own `bypass` support, that is in question.

      **Closed in 0.10.0 (S2).** The scaffold writes `proxy.conf.js`: one rule per
      `apiBasePath + effectivePath()`, sorted, each with a `bypass` returning `/index.html` when
      `Accept` includes `text/html`. Measured on `@angular/build` 22.2.2: the builder passes the
      entry through to Vite unchanged (`load-proxy-config.js` rewrites only glob keys and
      `pathRewrite`), and against a real `ng serve` of the full sample a `text/html` GET of
      `/orders` or `/orders/{id}/edit` returns `index.html` while a JSON GET, a POST and an
      `EventSource` request reach the backend; under `render: 'ssg'` the navigation gets the client
      shell. `proxy.conf.json` stays a seed path, so an existing copy is released, not deleted.
      The `event-gen.ts` endpoint below is a separate decision, settled in S4 (#383).

      **Three more `/api` sites survive the same fix** (found in the #191 review, verified against
      real CLI output). None reproduces the 404 today; all three are the same `''`-vs-`/api`
      confusion and would resurrect it:

      - [x] `app-structure-gen.ts` `resolveApiSettings` — `apiUrl: config.apiBasePath ||
        clientConfig.baseUrl || '/api'` used `||`, so the now-correct `''` was falsy and fell
        through to the strategy's hardcoded `/api` (`backend-strategy.ts:222`). A real CLI run
        emitted `environment.ts` declaring `apiUrl: '/api'` while the services beside it called
        `/orders` — a generated artefact contradicting its own siblings. Harmless only because
        **nothing imports it**: grepping the emitted tree for an `environment` import returns zero
        hits, so it is also an instance of the "emitted and read by nobody" class this list already
        tracks. The contradiction was *introduced* by the #191 prefix fix on the CLI path — before
        it, both said `/api`. It now reads `config.apiBasePath` and nothing else, which is the
        value `service-gen` interpolates into every emitted `baseUrl`.
      - [x] `generator-registry.ts:308` — `apiBasePath: config.apiBasePath ?? '/api'`, a second,
        drifted declaration of the old default. **The "dormant" reading above was measured wrong.**
        It holds for the production path — `orchestrator.ts` passes a fully-resolved config where
        the value is `''`, never `undefined` — and fails for every other caller:
        `createGeneratorContext` takes a `Partial`, and some thirty test contexts across this
        package are built from `{}`. So the whole TS suite generated against `/api` while the
        shipped default generates against `''`, and twelve assertions — three of them named
        "byte-for-byte with the kernel streamRoute" — pinned URLs no `exeris-gen` run has produced
        since #191. Now `?? ''`, and those twelve fixtures assert what the tool emits.
      - [x] `event-gen.ts` — the emitted `EventBusService` defaulted to
        `endpoint: '/api/v1/events/stream'`. A fourth site, raised in the #209 review and confirmed
        against the Java side: this one is **not** a prefix problem and stripping `/api/v1` would
        not fix it. The kernel registers stream routes per entity — `KernelStreamHandlerGenerator`
        emits `effectivePath() + "/stream"`, and `KernelApplicationGenerator` registers
        `basePath + "/stream"` — so there is **no app-wide event stream to point at**, at any
        prefix. The emitted bus connects to a route the emitted server never serves. What it should
        connect to (fan-in over the per-entity streams, a consumer-supplied aggregate endpoint, or
        nothing until the kernel serves one) is a design question, not a transcription, which is
        why it is filed here rather than folded into the prefix fix. Decided in ADR-044
        Amendment 2 and landed in #383: the consumer supplies `eventBusEndpoint`, there is no
        default, and `EventBusService` is not emitted without it.
      - [x] `backend-strategy.ts:310` — `KernelStrategy.generateClientCode` builds
        `transformPath('/api', entityPath)` with the prefix hardcoded past any config. It has **no
        production caller at all** (only its own two tests), making it a third emitter wired by
        nobody, alongside `enum-gen.ts` and the D10 bearer path. Re-measured 0.9.0:
        `getRealTimeConfig` is in the same state — no caller but its own test, which pins
        `/api/events/stream`, an endpoint no emitted route serves. Both belong with the
        delete-or-wire decision, not with a prefix correction. Both are deleted in 0.10.0, with
        `RealTimeConfig`; `getDefaultHeaders` stays for T53 (D10).

- [x] **Three config flags were declared, default `true`, and read by nothing — all wired in
      0.8.0.** `generateDetails`, `generateEvents` and `generateSagas`, each in its own change with
      its own evidence (`generateStores` was read only since #166, `orchestrator.ts:164`). Every one
      of them turned out to be hiding output that had never compiled, because a flag nobody reads is
      a generator nobody builds.

      **`generateSagas` (done).** The costly one, and not because of the compile errors. Wiring it
      would have shipped, into every generated app, a `providedIn: 'root'` service whose entire
      public API pointed at a contract that does not exist: `POST /api/v1/sagas/<entity>/start`,
      `/{id}/cancel`, `/{id}/retry` and a `GET /{id}/status` polled once a second. Measured before
      touching anything — `KernelApplicationGenerator` registers **no** saga route (its own Javadoc
      hands saga routing to the consumer: `routes.route(POST, "/checkout", new
      CheckoutHandler(saga)::handle)`), `KernelOpenApiGenerator` contains **zero** occurrences of
      "saga", and the string `sagas` appears **nowhere** in `exeris-codegen-java/src/main/java/`.
      Nor could the consumer have served it by hand from what the pipeline gives them: the kernel
      flow SPI has no per-execution handle at all — `FlowEngine` exposes
      `plans/scheduler/registry/capabilities/stats` and nothing else, so there is no execution id
      to cancel, no status to read, no retry to call. The advertised-but-dead defect class of
      T20/T23 and the EV1-stream re-gate, except this one would have arrived with a poll loop
      attached.

      So the transport went and the tracking stayed. The emitted machine keeps everything the
      metadata really supports — the declared steps in order with their compensations, status,
      progress, estimated time remaining, a11y announcements — and takes its updates from the
      caller: `begin(entityId, executionId)`, `applyStatus(SagaStatusSnapshot)`,
      `failToStart`/`cancelling`/`retrying`/`reset`. The consumer's code is the binding point,
      which is the TS reading of the same seam ADR-070 fixed on the Java side. Java-side saga
      *orchestration* is unaffected: `KernelSagaGenerator` still emits `<Entity>SagaOrchestrator`
      against the flow engine, and it never had an HTTP surface to lose.

      Beyond that, wiring exposed the predicted compile break and two smaller things:

      - **14 × `TS2304`** from `$localize` — announcements, the unknown-error fallback, and one per
        declared step. Same rule, fourth time: `store-gen.ts:12-25`, then `detail-gen`, `event-gen`,
        now `saga-gen`. This was the last reachable `$localize` in the emitter tree; `enum-gen` still
        has them but is composed by nobody (the orchestrator emits the enum module from
        `enum-module-gen.ts`), so it is unreachable rather than pending.
      - **`effect` was imported from `@angular/core` in every emitted saga file and called
        nowhere** — dead since the generator was written in 0.3.0, invisible because nothing had
        ever compiled its output.
      - **The barrel cannot `export *` from a saga file.** Each one declares its own `SagaState`,
        `StepStatus`, `SagaStep`, `SagaExecution` and `SagaStatusSnapshot`, so starring two would
        make every shared name ambiguous — and TypeScript drops an ambiguous star export silently
        rather than reporting it. Named exports, with the shared types taken from the first saga
        only, exactly as `Page`/`PageRequest` already work in the services section. The fixture now
        declares two sagas, because one could never have shown this.

      `tsSingleQuoted` was extracted to `generators/angular/ts-literal.ts` in the same change:
      `event-gen`, `detail-gen` and `app-structure-gen` each carried a byte-identical private copy
      and saga-gen would have been the fourth (strong-default #2).

      **Raised in the #195 review, twice mis-graded, and finally measured — `@SagaStep.order` is
      consumed, and always was.** Withdrawn as a finding; only a documentation gap and one SDK
      question survive it.

      The claim went out twice and was wrong both times. #195 recorded it as a T11
      `INERT_ATTRIBUTES` candidate ("a required attribute nothing reads"); #196 re-graded that to
      "an attribute with a load-bearing meaning both emitters silently override", and scheduled an
      SDK-0.12 / tooling-0.9.0 split to fix it. The #196 review asked for the third check, and it
      settles it: **`ExerisDomainProcessor.extractSagaSteps` already sorts —
      `steps.sort(Comparator.comparingInt(SagaStepMetadata::order))`, at the end of the method,
      before the metadata is ever serialised.** So `order` is honoured
      end-to-end, with declaration order as a stable tie-break (`List.sort` is stable), which is
      exactly the semantics the SDK Javadoc describes for equal orders.

      Both earlier passes checked the same two places — `KernelSagaGenerator` and `saga-gen.ts` —
      found `steps` walked in list order, and concluded the attribute was dropped. Neither checked
      the producer of that list. `KernelSagaGenerator`'s Javadoc even says who sorts ("callers
      wanting non-list ordering must sort their step list before passing it to the AST"); the
      processor is that caller, and nothing said so on the processor side. **That is the whole
      remaining defect: a correct sentence at the emitter that reads as "`order` is ignored" unless
      you already know where the sort lives.** Two independent readers took it that way in
      consecutive PRs, which is evidence enough that the comment is the problem.

      *Second correction, from the SDK-side audit (exeris-sdk#115) and re-measured here.* Two more
      claims in the paragraph this replaces were wrong, and one of them was mine three times over.

      **`@Saga` does not carry only `name()`. It declares 77 elements.** Measured on the tree:
      `name()` is the only one **without a default**, and that is the whole story of the error —
      the check behind the claim was `grep "();"`, which matches an element declaration only when
      nothing follows the parentheses. It found required attributes and got reported as attributes.
      `@Saga.compensationOrder()` and `@Saga.compensationStrategy()` are both there, both defaulted,
      both settable by an author.

      So there is nothing for the SDK to add and nothing for the record to shed — `SagaMetadata`
      carries them too. The missing link is the middle one: **neither producer extracts them.**
      Measured across both: `ExerisDomainProcessor` 0 hits, `SourceModelReader` 0 hits.

      **And `order` has a second producer.** `SourceModelReader.sagaSteps`
      (`exeris-sdk-source-model-io`) reads and sorts by it exactly as `extractSagaSteps` does, with
      a Javadoc saying so. Whichever entry path a build takes, the list reaching an emitter is
      already ordered — which is what makes "alive end-to-end" true rather than incidental.

      **`order()` stays without a default — founder ruling, and the reason is worth keeping.** A
      default would let every step share one value, and a stable sort would then hand ordering to
      position in the file: an innocent method move becomes exactly the ADR-062 break, with no
      trace in the source. That is what separates it from `@Action.path` (T44), whose default is
      derivable and carries no ordering semantics. The forced-value objection from #195 is
      answered: the value is load-bearing, so requiring it is correct.

      **The real defect the three passes kept circling is `parallel`.** Extracted in
      `ExerisDomainProcessor.extractSagaSteps`, carried by `SagaStepMetadata.parallel()`,
      read by **nothing** — verified against both emitters, where the only textual matches are the
      English word in unrelated comments. The emitted flow is a strict linear chain, so two steps with equal
      `order` and `parallel = true` execute one after the other while two Javadocs promise they may
      not. That is a real contradiction between declared and emitted behaviour, and it is the one
      the `order` hunt was standing next to the whole time.

      **Measured surface, ten attributes.** The report that opened this carried one candidate; the
      SDK-side audit made it six; measuring here gives ten, in three shapes:

      | attribute | annotation | carrier | extracted | reaches output |
      |---|---|---|---|---|
      | `@SagaStep.order` | required | yes | **both producers** | **yes — the sort** |
      | `@SagaStep.parallel` | default `false` | yes | processor | no |
      | `@SagaStep.waitForAll` | default `true` | **none** | no | no |
      | `@SagaStep.failFast` | default `false` | **none** | no | no |
      | `@Saga.compensationStrategy` | default | yes (+ TS schema) | no | no |
      | `@Saga.compensationOrder` | default | yes (+ TS schema) | no | no |
      | `@Saga.compensationTimeout` | default | yes (+ TS schema) | no | no |
      | `@Saga.compensationMaxRetries` | default | **none** | no | no |
      | `@Saga.compensationRetryDelay` | default | **none** | no | no |
      | `@Saga.compensationDlq` | default | **none** | no | no |

      Three shapes, and they are not one job: *alive* (row 1, off the list); *declared and carried,
      never extracted* (rows 2, 5–7 — an extraction gap on this side, whether the emitter can then
      act on the value is a separate question); *declared with no carrier at all* (rows 3–4, 8–10 —
      the source model has no field to put it in).

      **None of them goes into `INERT_ATTRIBUTES`, and that is a decision, not an oversight.** For
      the parallelism family the cause is upstream: the kernel `FlowDefinition` has no way to
      express concurrent steps, so a strict linear chain is the only correct compilation available
      and registering the attributes would record a missing kernel contract as generator neglect.
      Noted in the registry's own Javadoc so the next reader does not add them in good faith.

      A second reason, measured while answering the #197 review, and it is the stronger one: **an
      entry would not fire at all.** `warnInertAttributes` is called for exactly four annotations —
      `ExerisDomain`, `Field`, `Action`, `ActionParam` — and never for `Saga` or `SagaStep`;
      `@SagaStep` is in `EXTRACTED_ANNOTATIONS`, so C0's pass 2 is silent about it too. So **no
      strict-mode diagnostic exists for `@SagaStep.parallel` today**, and adding a registry entry
      would produce nothing: the unreachable-entry trap the registry Javadoc already documents.
      Two `warnInertAttributes` call sites are therefore missing — `Saga` and `SagaStep` — which is
      a real gap, independent of whether any of these ten attributes ever earns an entry.

      The
      compensation family is not blocked the same way, but its ownership question — what an emitter
      would do with `BEST_EFFORT` or `PARALLEL` against the kernel's compensation surface — is one
      this pass did not measure, so it is left open rather than assigned.

      What still survives from the first correction:

      - **A comment, ours, free.** Name the processor as the sorter at
        `KernelSagaGenerator`'s Javadoc and at the sort site. Fold into the next change that
        touches either.
      - **`saga-gen.ts` sorts nothing** — harmless for real builds, since it consumes the JSON the
        processor already sorted, but it means hand-built metadata (every TS unit test) is ordered
        by whatever the fixture wrote. An instance of the untested processor↔emitter seam, not a
        shipping defect.

      Two method notes, because this cost three rounds across two repositories:

      1. **"No emitter reads X" is not "X has no effect."** The pipeline has three stages and a
         check that skips one can invert the answer. Both `order` mis-gradings skipped the producer.
      2. **Grep for the shape you mean, then say what you measured.** `grep "();"` finds required
         attributes, not attributes. The claim that came out of it — "`@Saga` carries only
         `name()`" — reached a ROADMAP entry, a PR body, a PR comment and a chat summary before
         anyone checked, because nothing in it looked like a measurement with a filter in it.
      3. **A line number is a measurement with an expiry date — so do not put one here.** The
         `parallel` citation first went in as `:1960`, correct on `2893f0e` and wrong by the time it
         was written down. The fix restated it as `:2086` and that was wrong on arrival too: the
         same commit inserted an eight-line Javadoc paragraph above it, and above the five other
         citations it had just added, moving all six by exactly 8. A seventh, predating this entry,
         had drifted by 6. Three rounds, same defect, twice while correcting it.

         So the citations in this entry name **symbols, not lines** — `extractSagaSteps`,
         `warnInertAttributes`, `SagaStepMetadata.parallel()`. A symbol survives every edit above it
         and is greppable; a line number in a document that outlives a release is a claim with a
         short half-life and no way to tell whether it has expired. `path:line` stays right for a
         review comment or a PR body, which are read once against a known commit.

      And the pattern both of these sit inside: a cross-repo report describes what is visible from
      one side of a boundary and names the other side as the cause. Twice now the diagnosis was
      worth having and the ownership split was not — treat that section as a hypothesis to verify in
      the target repo, which has cost minutes each time and changed the scope of the work every time.

      **`generateEvents` (done).** Two call sites, not one — the only flag in this group with that
      shape: the per-entity handler (`events/<kebab>.events.ts`) and the app-wide
      `events/event-bus.service.ts` that every handler imports. Wiring the first alone emits a
      dangling import; confirmed by doing exactly that and watching `ng build` return `TS2307` ×3
      plus cascading errors.

      Wiring exposed one defect, the predicted one: three `$localize` announcer strings →
      `TS2304` ×4 on the first build. Dropped per the rule `store-gen.ts` recorded and `detail-gen`
      followed. **`enum-gen` and `saga-gen` still emit `$localize`**; `enum-gen` is itself wired to
      nobody (`EnumGenerator` is exported and composed by no one — the orchestrator emits the enum
      module from `enum-module-gen.ts` instead), so `saga-gen` is the one that will meet it.
      *(It did — 14 of them; see the `generateSagas` block above. `enum-gen`'s remain unreachable.)*

      Also fixed a reachability gap rather than only a compile one: both emitted classes are
      `providedIn: 'root'` and nothing in the emitted app injects them — they exist for the
      *consumer's* code, exactly like the generated services — but neither was exported from the
      app barrel, which is how that code reaches them without knowing internal paths.

- [x] **`<Entity>Store` is generated, injectable, and had no barrel path.** *Shipped 0.9.0.*
      Raised in the #193 review. `store-gen` emits a `providedIn: 'root'` signal store per entity —
      the signal-first surface the pipeline advertises — but `generateBarrelExport` had no Stores
      section at all, so a consumer's own code could only reach one by internal relative path.
      `view-gen` reaches it that way for the pages it generates; nothing else could. Exactly the
      reachability gap the events slice closed, on the shape that arguably matters most.

      Not folded into #193, because the question underneath is whether the store or the service is
      the consumer's intended entry point, and exporting both without answering it is how a surface
      ends up with two ways to do one thing.

      **The tree answers it: they are layered, not alternatives.** The store *injects*
      `<Entity>Service` and adds signal state over it (entities, selected, loading, filter,
      pagination). The emitted CRUD components — list, detail, form — inject the **service**; the
      emitted `@View` components inject the **store**. So the pipeline already uses both, at
      different levels, and both are consumer-facing in the same sense `EventBusService` and the
      saga machines are — which this same function exports for exactly that stated reason. Two
      levels, one entry point each.

      **Named exports, not `export *`** — and this is where the "trivial" version would have gone
      wrong silently. The emitted store file declares its own `<Model>Filter`, the name the
      services section already exports; starring both makes it ambiguous, and an ambiguous star
      export is **dropped without a diagnostic**. The section therefore exports `<Entity>Store` and
      the `<Entity>StoreState` type only, and the filter type keeps coming from the service alone.
      The sagas section carries the same constraint for the same reason.

      **`barrel-resolves.spec`'s `generateStores` case is no longer vacuous.** It was kept as the
      guard that fires if a Stores section lands ungated; pointing the new specifier at a file the
      store generator does not write now fails eight of its thirteen cases. Its header said the
      case asserted nothing — that note is corrected in the same change rather than left to drift.

      **`generateDetails` (done).** Wiring it was not cosmetic: the emitted **list** already linked
      to the two routes a detail component owns — `[routerLink]="[item.id]"` labelled *View* and
      `[routerLink]="[item.id, 'edit']"` labelled *Edit* (`list-gen.ts:299,300`) — while the route
      table sent `:id` to the **form** and had no `:id/edit` entry and no wildcard. So in every
      generated app, *View* opened an editor and *Edit* navigated to nothing. `DetailGenerator`
      existed, complete and unreachable, for exactly the route the list was asking for.

      Wiring it exposed three defects in output nothing had ever compiled, all caught by the
      `ng build` gate and each confirmed by putting it back:

      - `$localize` in every field label → `TS2304`. Dropped, per the rule `store-gen.ts:12-25`
        already recorded: the emitted app declares `"polyfills": []` and no `@angular/localize`, so
        an emitted symbol requiring one is an undeclared requirement on the consumer's build — the
        same rule ADR-060 applied to slf4j on the Java side. `enum-gen`, `event-gen` and `saga-gen`
        still emit `$localize` and will hit this when they are wired.
      - `createdAt`/`updatedAt` rendered unconditionally → `TS2339` for any entity not declaring
        them. Now driven by the declared field list, honouring a `systemFields` rename, with
        `DatePipe` imported only when a stamp is actually rendered.
      - `rawValue()` (typed `unknown`) fed to the `currency`/`percent` pipes → `TS2769`. Angular
        type-checks every `@switch` branch whether or not a field selects it, so this failed for
        **every** entity, with or without a currency field.

      One more thing it surfaced: `Router` is the first identifier an emitted module imports from
      `@angular/router`, so it joined `RESERVED_MODULE_IDENTIFIERS`. `model-naming.spec` derives
      that set from freshly generated output and failed on exactly this name — the T40 mechanism
      working rather than a surprise. That a flag can default to `true` and be honoured by
      nobody is worth more than any of the three individually — it is the same silent-failure shape
      as an inert annotation, one layer out, and it is exactly how `view-gen` came to bind a
      `current()` that no generator produced. Each wiring changes every consumer's tree, so each
      needs its own change with its own evidence.
- [x] **The inert registries were far smaller than the unread surface.** *Closed by C0 (0.8.0).*
      `INERT_ATTRIBUTES` held four entries and `INERT_ANNOTATIONS` three, against **16** annotations
      the processor never reads (re-counted during C0 — the earlier "~23" counted the capability
      annotations, which `ExerisDomainProcessor` does read, through
      `eu.exeris.sdk.annotation.capability.*`). `@Derived`, `@Rule` and `@NavMenu` reached no
      generator, none was registered, and `-Aexeris.strict` was silent about all three. All 16 are
      now reported without a registry entry, which is the point: the audit no longer depends on
      somebody having noticed first. The dog-food log remains the corpus that sizes the *value* —
      `@NavMenu` is decorative on most of a real domain.

**Open, verified, and deliberately not scheduled here:**

- **T6 (naive plural) is centralised but unchanged.** `KernelTableNaming` exists precisely so the
  repository and the migration cannot disagree, and it deliberately returns
  `toSnakeCase(entityName) + "s"` because changing it would change default output for every existing
  consumer (`KernelTableNaming.java:15,42`). The seam for a fix now exists in one place; the fix is a
  breaking regeneration and wants a migration note, not a quiet edit. Fresh evidence that it still
  bites: a downstream hand-copied DDL said `reassemblies` while the generator emits `reassemblys`.
- **OpenAPI key order is toolchain-dependent, not per-run.** The log filed this as hash-seed churn and
  then corrected itself: five consecutive fresh-JVM runs are byte-identical, and the order moved once,
  across a toolchain change. Still worth sorting the keys — every toolchain bump emits a large
  content-free diff on a committed L1 tree — but it is a per-bump cost, not the determinism violation
  first reported.

  **Re-checked 2026-09-26 against D9 — narrowed, not closed.** The keys the log saw moving were the
  null-valued swagger `Schema` siblings, and D9 (0.8.0) stopped writing them: `Yaml31.mapper()`
  omits unset fields (`OpenApiGenerator.java:49-51`). D9 did not give the remaining keys an order.
  The model's maps are `LinkedHashMap`s filled in metadata order
  (`OpenApiComponentsBuilder.java:22-70`), but property order on the swagger model classes is
  whatever the serializer derives — the log traced it to reflective enumeration — and nothing in
  this repo pins it: the mapper is taken unmodified, and whether swagger's own mixins fix an order
  was not checked. `OpenApiGeneratorTest.emissionIsDeterministic` compares two emissions inside one
  JVM, which by construction cannot see a cross-toolchain difference. What would close it: a
  committed golden document compared on both CI rows (JDK 25 and 26, UP2) — the existing matrix then
  *is* the cross-toolchain check — and, if the rows disagree, an explicit order in the writer.
  **Closed 2026-10-08:** `KernelOpenApiGoldenDocumentTest` compares a committed golden document
  byte for byte on both rows (#342).

**Re-verified 2026-09-26.** These four were carried from the log unchecked in the 2026-08-18 pass.
Each now has the status the code settles, and every other mention in this file agrees with it:

- **T5 — shipped (0.5.x), and it holds.** The repository resolves the tenant, created, updated,
  soft-delete and version names from `SystemFieldsMetadata` (`KernelRepositoryGenerator.java:355-363`);
  Flyway does the same for columns and the RLS predicate (`KernelFlywayGenerator.java:241-251`); the
  processor fills the record from the `@ExerisDomain` overrides and, since C1, from the field-level
  markers (`ExerisDomainProcessor.java:1589-1629`). The one override still without effect is
  `primaryKeyField`, recorded under C1 — not a T5 regression.
- **T20b — not a pruner defect; closed, with the residue case named.** The TS pruner deletes every
  file the previous run recorded in `.exeris-codegen-manifest` that this run does not produce,
  whatever made the entity leave (`exeris-codegen-ts/src/output/manifest.ts:27-67`, called on every
  non-dry run at `src/index.ts:224-228`). `manifest.spec.ts` pins that case and its converse: a file
  no manifest ever listed is never deleted, which is what protects hand-written files. The log's
  orphans — `galaxy-presence.*` and the pre-#101 duplicate tree — fit the converse. *Inferred, not
  measured*: we have not seen that tree's manifest history. The cost falls once, on a tree generated
  before it carried a manifest.
- **T25 — two of three asks closed by U1 (2026-06-28); the third is G6, open.** (a) The emitted
  `styles.css` imports the ui-kit v4 token entry and carries no boilerplate theme
  (`app-structure-gen.ts:748-777`). (b) The v4-dead `tailwind.config.js` was kept valid and wired to
  the ui-kit v3 preset for v3 toolchains (`:716-736`) — though the emitted file does not itself say a
  v4 build ignores it. (c) A token/theme binding for `@View` is **G6**, emitted today as a
  `TODO(@View G6)` marker (`view-gen.ts:40,247`) and corpus-gated with the rest of the full emitter.
- **T30 — closed, with its own entry** (above): ADR-060, the emitted Javadoc and the 0.9.0 starter
  (ADR-091) mitigated it, and `exeris:generate` now warns `EXT-PLUG-2004` naming the missing
  artefact (#341).

- [x] **T20d — a boolean form control held a string.** Shipped 0.9.0, and re-measuring it widened
      the finding. The log reports two `TS2352`s from a missing boolean branch in the submit-time
      coercion, and proposes adding one. The cause is upstream of the coercion: **three** sites
      shaped a boolean control and all three tested the literal `'java.lang.Boolean'`, so a
      *primitive* `boolean` — whose DTO type is `boolean` just the same — fell through every one.
      It rendered as `type="text"`, seeded `''`, and only then produced the cast the log counted.

      So the fix is not a coercion. `isBooleanField` keys off `DslMapper.mapType(...).tsType`, which
      is the doctrine `isNumericField`'s own comment already states — mirror the DTO type, never a
      hand-rolled java-type list — and a checkbox has no empty state, so the control can simply be
      **seeded with a real boolean**. A `boolean | null` control overlaps the DTO's `boolean` and
      casts cleanly; the coercion a numeric field needs exists only because `''` must stay
      distinguishable from `0`, which does not arise here. A declared `defaultValue` is emitted
      unquoted for the same reason (`'true'` is a string). Adding the coercion instead would have
      left the text input and the wrong control type in place and put `Number(true)` on the path.

      **The gate could not have caught it, and now can.** Neither the `tsc` data-layer gate nor the
      `ng build` sample carried a boolean field *of either kind* — which is why this type-checked
      for two trains. `gen-sample-app.mjs` now emits a primitive `boolean`, so the AOT gate is a
      real regression test rather than a fixture that happens to agree.

- [x] **T2 — the FE spec slice.** Shipped 0.8.0. Delivered in one piece as the entry demanded: a
      `test` target on `@angular/build:unit-test` (Vitest), a `tsconfig.spec.json`, the two
      devDependencies the runner needs, the opt-in `generateTests` / `--tests` flag, both spec
      emitters, and a CI gate that **runs** them.

      Both ADR-058 constraints were live, not ceremonial. **Doubles, never mocks**: the service spec
      drives the real service through `provideHttpClientTesting()`, which ships inside
      `@angular/common` — already a dependency — so the specs add nothing beyond the runner.
      **The double must not drift from its subject**: the spec asserts the service's URL, so the
      path derivation moved into one exported `serviceApiPath()` that both call. A re-derived path
      would agree only until one side changed.

      The two consumer-build requirements were measured, not assumed: `vitest` is an **optional**
      peer of `@angular/build` (the builder is inert without it), and the builder refuses to start
      without a DOM implementation, naming `jsdom` or `happy-dom` itself. Specs are excluded from
      `tsconfig.app.json` so a production `ng build` never needs either — without that, `include`
      covers `src/**/*.ts` and a test-only dependency leaks into the build path.

      Two things worth keeping. **The emitted service spec is a regression test for the defect that
      shipped twice**: reintroducing the `/api` prefix into a generated service fails all four URL
      assertions, so every consumer's app now carries that guard. And **assertions are derived from
      metadata, never assumed** — the first hand-written probe for this slice asserted that an empty
      object fails the entity schema, and it passed, because that entity declares no required field.
      The fixture is keyed off the **zod** type rather than the TS type for the same reason: a
      `BigDecimal` is `string` in TypeScript but `z.string().regex(...)` in the schema, and the first
      generated run emitted a spec that failed on exactly that.

      With the flag off, emitted output is **byte-identical** to an app generated before the slice
      existed — verified against `main` across `src/`, `package.json`, `angular.json` and
      `tsconfig.app.json`.

      One correction from review, worth keeping because it splits a rule the slice had applied too
      broadly. "Inventing a value that fails is worse than omitting one" holds for an **optional**
      field — the schema tolerates absence. For a **required** one it does not: omitting it makes the
      fixture incomplete by construction, and the round-trip assertion then ships red. A required
      enum now takes the first member of its own emitted enum module; a required field with no
      derivable literal at all (an author-owned `pattern`) drops the assertion and says so in the
      emitted comment. Note the `ng test` gate **cannot** catch this class — a silently-dropped
      assertion is still green — so the guards are content assertions in `spec-gen.spec.ts`.

      Original finding below.
      **T2 — the FE spec slice.** The half of the generated-test story that did not ship in 0.7.0
      (the Java half is complete — slices a–f, ADR-058). Deferred at the 0.7.0 cut on 2026-08-18.
      It is not "emit some spec files": the emitted app declares `"test": "ng test"` and ships
      **no runner and no test dependencies**, so a spec alone would be unrunnable. The slice owes,
      in one piece: a `test` target on `@angular/build:unit-test` in the emitted `angular.json`
      (Vitest, founder-ruled 2026-07-31), a `tsconfig.spec.json`, the matching devDependencies, an
      opt-in flag that is the TS-side counterpart of `-Dexeris.tests=true`, the spec emitters
      themselves, and a CI gate that **runs** them rather than only type-checking them — the same
      ruling ADR-058 made for the Java half, for the same reason.
      Two constraints carry over from that ADR and are worth restating before anyone starts: tooling
      emits no `package.json` dependency the consumer did not ask for, so whatever a generated spec
      imports becomes a hard requirement on their build; and the emitted doubles must not drift from
      the surface they double — on the Java side that was solved by emitting double and subject from
      one source of truth, and the FE side has the same trap in `service-gen.ts`.
- [ ] **T12 + T17 — the cross-app contract mesh epic.** Deferred out of 0.7.0 by the gateway-caps
      plan; ADR-048 is reserved and RFC-2026-06-29 is the design gate that must close first.
- [ ] Generator output adjustments based on real budgetHQ + IDP-cap consumer feedback
- [ ] Remaining items from the **Codegen completeness backlog** below — High-severity items
      (T1, T8, T10, T12) are pulled forward into earlier milestones; the rest land here
- [ ] Performance: large-corpus generation profiling + fixes
- [ ] Memory: stream metadata loading instead of slurping all `*.json` upfront

## 1.0.0 GA — stable codegen + plugin

> Goal: any 1.x release produces source-compatible output; user apps' generated code keeps compiling across 1.x bumps.

What 0.11.0 does not place — the remaining annotations, every attribute that reaches no emitted
output, and the SDK withdrawals due before its freeze — is placed in
[`docs/1.0.0-annotation-coverage-plan.md`](docs/1.0.0-annotation-coverage-plan.md).

- [ ] **Annotation-surface coverage — every SDK annotation the kernel makes buildable reaches emitted
      output.** Founder scope call, 2026-08-18. Measured the same day against `exeris-sdk` `main`:
      **51 annotation types** are declared (55 files under `annotation/**` less four `package-info`),
      and `ExerisDomainProcessor` references **21** of them by FQN — the four roots
      (`@ExerisDomain`, `@Saga`, `@CapabilityModule`, `@View`) plus the members it walks. Of those 21,
      exactly one — `@EventSourced` — is registered in `INERT_ANNOTATIONS`, i.e. extracted and
      consumed by no generator.

      **One was excluded until kernel 0.12, because the kernel could not host it**, verified rather
      than assumed:

      - `@Blob` — the v0.11 blob SPI shipped with two Community drivers, but there is **no
        `CommunityStorageSubsystem`**: the ten bootable subsystems are crypto, events, flow, graph,
        http, memory, persistence, scheduling, security, transport. `Application.main()` boots
        subsystems *by name*, so a generated app has no name to declare. Kernel-side ask (K6).
        SDK 0.11.0 shipped the design-time half (`@Blob` + `FieldMetadata.blob`, ADR-072) — see
        [`docs/adr/ADR-072.link.md`](docs/adr/ADR-072.link.md), which also carries the build-time
        rejection this repo owes: `@Blob` on a `dataScope = GLOBAL` entity is unstorable by
        construction, because an absent `isolationKey` is a terminal deny in `BlobStore` and `GLOBAL`
        is exactly the tier that leaves it empty.

        **The "no subsystem to name" reading is the smaller half of K6 — corrected 2026-08-27** from
        a kernel-side reading, then re-verified here against the tag this repo pins (`v0.11.0`), not
        transcribed. Three things a transcription slice would otherwise walk into:

        1. **A subsystem name alone would emit an app that does not boot.** Both drivers
           (`CommunityFilesystemBlobStorageProvider`, `CommunityS3BlobStorageProvider`) register at
           the same Community priority, and the kernel's disposition is that an unset selection key
           with more than one provider present is a **startup failure, not a default** — by design.
           So whatever K6 delivers, the emitter's obligation is a name *plus* a configuration key, or
           forcing the author to supply one. This is the exact asymmetry against `@Schedule`, and it
           is why K6 exists at all: scheduling has one provider and can fall back
           (`JobSchedulerConfig.DEFAULT_NAME`); storage has two, so a fallback is not available to it.
        2. **There is no `KernelProviders` slot to bind, and the obvious name is taken.** At `v0.11.0`
           the slot list carries `JOB_SCHEDULER` + `JOB_SCHEDULER_PROVIDER` for scheduling and
           **nothing** for blobs — while `STORAGE_CONTEXT` already exists and is the ADR-012
           isolation-key carrier (the one T36's emitted `actingTenantId()` reads), not a store. K6
           should name its slot unambiguously; "storage" is spoken for.
        3. **Blob storage is invisible to kernel introspection.** `CommunityProviderInventory.discover`
           sweeps nine SPIs — memory, crypto, telemetry, persistence, events, flow, transport, graph,
           security — and `BlobStorageProvider` is not among them despite being `ServiceLoader`-
           registered. Measured here at `v0.11.0`, and one addition to the kernel-side report:
           **`JobSchedulerProvider` is missing from that sweep too**, so the gap is not blob-specific.
           This matters to us specifically if tooling ever probes kernel capability through
           `exeris-ai-bridge`'s `kernel:list_providers` (D4's neighbourhood): it would report "no
           storage backend" for the wrong reason — the SPI is there, the inventory does not look. A
           cheap, independent kernel-side ask, and the only one that unblocks introspection *before*
           the subsystem exists. Unnumbered here on purpose: the kernel mints K-numbers.

        **The subsystem exists at kernel 0.12, the line 0.9.0 pins.**
        `exeris-kernel-community` contains `CommunityStorageSubsystem` — `name()` returns
        `"storage"`, `dependsOn()` is `["memory"]`, phase `SERVICES` — and `KernelProviders` carries
        `BLOB_STORE` and `BLOB_STORAGE_PROVIDER`. That is what K6 asked for, so the ask is answered
        and the blocker is gone. (`exeris-kernel/docs/subsystems/storage.md` still opens with
        "Post-1.0 per the ROADMAP's narrowed-core decision"; its Status line is behind its own jar,
        which is a kernel-side note rather than a condition here.)

      *(`@EventSourced` sat here as a second kernel-gated exclusion until 2026-08-18. That was
      wrong — see the correction below the table; the target moved from 49 to 50.)*

      Everything else in the unread 30 is buildable against the kernel as it stands today, and most
      needs no kernel surface at all:

      | Family | Count | What it needs |
      |---|---|---|
      | `system.*` — `@PrimaryKey`, `@TenantId`, `@Version`, `@SoftDelete*`, `@Audit*` | 10 | nothing new; the columns are already emitted, just derived from `@ExerisDomain`'s override attributes instead of these markers (**T5 / C1**). *2026-09-26: C1 shipped nine of the ten in 0.9.0 — the processor now reads them from the field; `@PrimaryKey` is held back on purpose, because no generator honours `primaryKeyField` (see C1). SDK 0.12 adds an eleventh marker, `@SharedScope`, which nothing reads yet; T29 slice B will* |
      | presentation — `@Tab`, `@UIGroup`, `@NavMenu` | 3 | frontend emission only, no kernel involvement |
      | behavioural — `@Derived`, `@Rule`, `@Rules`, `@EventHandler`, `@Projection` | 5 | pure emission + the events subsystem; design-gated, not capability-gated |
      | graph — `@GraphEdge`, `@GraphEdges`, `@GraphProperty`, `@GraphQuery` | 4 | `CommunityGraphSubsystem` + the existing `KernelGraphSyncGenerator` (**T57**) |
      | saga — `@SagaSteps`, `@SagaTransition`, `@SagaTransitions` | 3 | `CommunityFlowSubsystem`; `FlowDefinitionBuilder` already carries transitions (**T56**) |
      | `security.*` — `@Encrypted`, `@RowLevelSecurity` | 2 | `CommunityCryptoSubsystem` exists; RLS overlaps the `dataScope`-driven predicate, so it is a design call (**C2**) |
      | `@QueryParam`, `@Schedule` | 2 | the HTTP layer and `CommunitySchedulingSubsystem`, both present — but `@Schedule` carries one open question that is not ours (below) |
      | `@EventSourced` | 1 | **re-measured 2026-08-18: not kernel-gated** — the replay SPI is on the pinned line; see below (**EV2**) |

      **`@EventSourced` is tooling debt, not a kernel ask — corrected 2026-08-18.** It was excluded on
      the reasoning that event sourcing needs a replayable per-aggregate stream read and the kernel
      had none. The evidence for that was
      `eu.exeris.kernel.spi.persistence.EventStore`, which is the **transactional outbox** (`append` /
      `pollPending` / `markPublished`) and genuinely is not the SPI — but concluding *absence* from
      the wrong type being wrong is not a measurement. Enumerating
      `eu.exeris.kernel.spi.events` at the tag this repo already pins (**kernel `0.11.0`**, per the
      BOM) finds both halves: `EventStreamReader.replayFromVersion(StreamId, long)` is the replayable
      per-aggregate read, `EventStreamAppender.append(StreamId, expectedVersion, …)` the
      optimistic-concurrency write, with `JdbcEventStream{Reader,Appender}` and Kafka Community
      bindings and a TCK IT. One real constraint survives and belongs in the design:
      `KernelProviders.eventStreamReader()` returns an `Optional` — a broker may not support replay —
      so emitted code must handle absence rather than assume a binding.

      **`@Schedule` has its subsystem and is refused at build time** (`EXT-PROC-1030`, row J9 of
      [`docs/0.11.0-release-plan.md`](docs/0.11.0-release-plan.md)). `CommunitySchedulingSubsystem`
      is bootable, so the table row above is right about capability and incomplete about readiness.
      `JobScheduler.submit(…)` captures the ambient `PrincipalContext` and `StorageContext` and
      **fails a job closed at dispatch** when neither is bound, and a declared schedule has no
      submission event, hence no principal to capture. Kernel ADR-057 Amendment A1 issues no service
      principal at 1.0, so the processor refuses every `@Schedule` instead of emitting a job that
      fails on every fire. See [`docs/adr/ADR-072.link.md`](docs/adr/ADR-072.link.md).

      **Neither mints a K-number.** The two exclusions are different kinds. `@Blob` was excluded
      because the platform could not host it: `Application.main()` boots subsystems by name, and
      until kernel 0.12 there was no name to declare, which no design in this repo could fix.
      `@Schedule` has its subsystem and is gated on the identity a declared job runs as, which the
      kernel answers at 1.0 by issuing none.

      **So the 1.0 target is the SDK's 1.0 freeze, not a count.** `@Blob` is in the freeze since
      kernel 0.13.0 (ADR-072 obligation 29). `@Schedule` is Preview and refused at build time, so it
      is answered rather than covered. The target is measured in
      [`docs/1.0.0-annotation-coverage-plan.md`](docs/1.0.0-annotation-coverage-plan.md). Reachable
      is not covered — an annotation counts when it reaches emitted output. `@Blob` reaches it in
      0.11.0 (rows J3 + S2 of [`docs/0.11.0-release-plan.md`](docs/0.11.0-release-plan.md), ADR-108),
      in four pieces:

      1. **Extraction.** The processor reads `@Blob` on an entity field, and it has left
         `INERT_ANNOTATIONS`. It refuses `@Blob` on a `GLOBAL` entity (`EXT-PROC-1031`) and on a
         field whose type is not `BlobRef` (`EXT-PROC-1032`).
      2. **Population.** The processor writes `FieldMetadata.blob`.
      3. **Emission.** The Java handler serves each `@Blob` field on its own upload, download and
         delete routes, and OpenAPI declares them; the TS side emits a file control and the
         service calls for those routes.
      4. **Boot.** `RequiredSubsystems` adds `storage` when an entity declares a `@Blob` field, and
         the store binds when `storage.blob.provider` names a driver.

      The ask moved owner — kernel → this repo — and it was a slice rather than a line. Two rules that
      follow from the shape of this list, and matter more than the count: an annotation is "covered"
      when it **reaches emitted output**, not when the processor extracts it — `@EventSourced` is
      still the standing counter-example, now as pure tooling debt. And every one that lands must
      have its `INERT_ATTRIBUTES` / `INERT_ANNOTATIONS` entry deleted in the same change, or
      `-Aexeris.strict` starts lying in the other direction.

      Sequencing lives in the **S/C** entries under 0.8.0–0.9.0; `C0` comes first because it closes
      the defect class (strict mode audits extracted-but-unconsumed, and is structurally blind to the
      30 the processor never reads) rather than the instances. `@EventSourced` keeps its own track
      (**EV2**) — it is the one item here that is a subsystem rather than an extraction.
- [ ] Generated-code golden snapshot suite (per generator, per scenario)
- [ ] `exeris-codegen-maven-plugin` API frozen (mojo parameters, lifecycle phase semantics)
- [ ] `KernelArtifactGenerator` SPI frozen (third-party generators can plug in)
- [ ] `MIGRATION-0.x-to-1.0.md`
- [ ] Maven Central release (processor + codegen-core + codegen-java + plugin) — first published in
      0.9.0
- [ ] npm registry release for `@exeris/codegen-ts` — npmjs, `@exeris` scope, first published in
      0.9.0 on the same tag as the Maven artefacts

---

## Codegen completeness backlog

> Tooling gaps surfaced by exercising the full pipeline (processor + codegen + `javac` + the
> Angular emitter) against a larger, multi-aggregate, multi-service domain than the `Order` sample.
> Each item is the gap plus the concrete *needed update*; SDK/kernel/DX halves of these findings are
> owned and tracked in their own repos. Where a tooling fix has an SDK/kernel counterpart
> (T4↔S2, T5↔S1, T3↔S3, T12↔S5/K3/K4) the dependency is named but the cross-repo half is out of
> scope here. Stable handles (`T*`) are kept so cross-references resolve.

| # | Finding | Severity | Recommended target |
|---|---|:---:|---|
| T1  | `@Action` endpoints advertised (OpenAPI + Angular) but no kernel route serves them — 404 | **High** | ✅ 0.6.0 (#92) |
| T20 | Generated Angular frontend doesn't compile (`npm run build` fails) — two parallel TS emission paths; the `src/app` sourceRoot ships an empty enum stub that shadows the real `types/enums.ts`, so enum-typed code fails (TS2304/2305) | **High** (latent) | ✅ 0.6.0 (#101/#102; FE gate + POSIX-path determinism fix 2026-06-28) |
| T23 | Stream-route boot-reachability — the generated boot hands the kernel a lambda, not the `HttpRouter` the stream dispatcher resolves via `instanceof`, so every generated `streamRoute(...)` misses on a real boot and falls through to respond-once dispatch. Two lambdas were named: `RuntimeLifecycle`'s `router::handle` in the slot, and `Application`'s `forwardingHandler` bound as `HTTP_SERVER_HANDLER` | **High** | ✅ **Re-closed 2026-09-26 in tooling (B1).** `Application` binds a pre-boot edge `HttpRouter` (`RuntimeLifecycle.edgeRouter`); `GeneratedAppBootE2ETest` reads an SSE frame over a real boot. Residual K9 (`configureRoutes` stream routes, scope around streams) consumed on kernel 0.12.0 (ADR-070 Amendment 3). *(Reopened earlier the same day: 0.6.0 (#106) fixed the slot and left the forwarder, the only handler the kernel reads; see the T23 entry in the T-namespace section.)* |
| T8  | No generated finders/indexes for FK + `filterable` fields → O(n) `findAll().filter()` everywhere | **High** | ✅ 2026-06-28 (finders + FK/filterable indexes; T9 constraints deferred) |
| T10 | `@Validation` enforced client-side (Zod) but dropped server-side (handler/service/DB) | **High** | ✅ 0.6.0 (#103) |
| T12 | N generated apps can't form a mesh — client is own-app/relative-host, saga step is local, no cross-app contract | **High** | **T42 (types) SHIPPED 0.8.0**, no kernel gate; client+registry 0.9.0 — split by ADR-048; the client half needs a final kernel 0.12 — not for a binary break (the 2026-09-01 readiness measurement found `HttpRequest` additive, re-checked 2026-09-26), but because a peer-addressed client needs ADR-074's `defaultAuthority` / `withAuthority`, which exist only from 0.12 (K8) — and because its update must first reach the generated server (T58, whose `put` dependency is answered by kernel 0.12.0) |
| T58 | PATCH/PUT parity — the generated router serves update on `PUT` (and OpenAPI publishes `PUT`) while the generated TS service and Java client sent `PATCH`, so a generated client's update never reached a generated server | **High** | ✅ 0.9.0 — TS half 2026-09-26 (cross-build `crud-routes.json` gate); Java half on kernel 0.12.0 `KernelWebClient.put` |
| T17 | Capability-graph validation is closed-world per app — a legitimate cross-service `@Requires` hard-fails the build | **High** | **0.9.0** — ships with the client+registry slice per ADR-048 |
| —   | Repository encodings measured on PostgreSQL 16 (pgjdbc default `stringtype`): `BigDecimal` and `LocalDate` bound as text into `DECIMAL` / `DATE` failed every write, finder and list filter (`42804` / `42883`); `Short` / `Byte` / `Float` likewise; `Instant` / `LocalDateTime` finders compared `toString()` with `TIMESTAMPTZ` (`42883`); a wrapper `Long` / `Integer` / `Boolean` / `Double` threw NPE on `save` with `null`; a `List` finder compared `List.toString()` with the JSON column and never matched. H2 converts silently, so no H2 test saw any of it | **High** | ✅ 0.9.0 — text-bound placeholders are cast to the migration's column type (`CAST(? AS DECIMAL(19,4))`, `CAST(? AS DATE)`, one shared mapping `SqlColumnTypes`); typed binds for the narrow numerics; finders bind as writes do; wrapper scalars bind `NULL` and read `NULL` back as `null`; `List` fields get no finder. `PostgresTypeMatrixE2ETest` (opt-in, `@Tag("postgres")`) holds every cell; `FieldTypeStorageE2ETest` runs the same paths on H2 in every build. Open: the matrix is opt-in, so CI does not run it |
| T54 | *(was T26)* A `@ExerisDomain(versioned = true)` entity whose `version` field is the **wrapper** `Long` throws NPE on the first `save()` of a fresh entity: `buildColumnLayout` hardcodes the VERSION column's type as `Long` and the emitter binds it by unboxing (`stmt.bindLong(i, entity.getVersion())`), with no null guard — and no guard is possible while the column type is a constant, since a primitive `long version` field cannot be null-compared. `update()` has the same unboxing (`long expected = entity.getVersion()`). Every other nullable system column (`createdAt`/`updatedAt`) *is* guarded, so this is the one gap. Fix is to read the declared field type into the column instead of assuming, which makes it a repository-emitter change rather than a test one | **Medium** (latent; primitive-`long` entities were unaffected) | ✅ 0.7.x — found 2026-08-02 by the T2 slice-d system-column fixture, fixed the same day: both the version bind and `update()`'s expected-version read go through a boxed local with a null default, so a wrapper-typed field behaves exactly like the primitive it shadows. The e2e fixture keeps the **wrapper** declaration (a primitive would pass either way) and the generated repository test no longer pre-stages the version, which makes every consumer's emitted test a regression test for it |
| T2  | Zero tests generated for the generated surface | Medium | 🔶 0.7.0 slices a–f — the **Java half is complete** (handler bodyless routes + body-route guards + service delegation + repository round-trip + saga wiring + `@Validation` boundary pairs, ADR-058); **FE spec slice → 0.8.0** |
| T3  | Action identity = method name, not `@Action(name=…)` → bean-setter collisions | Medium | ✅ 0.5.x — `extractActionMetadata` takes `@Action(name=…)`, the method name only as a blank-value fallback (re-verified 2026-09-26) |
| T4  | `@Relationship` target derived from field Java type, not `targetEntity` | Medium | ✅ 0.5.x — `resolveTargetEntity` prefers `targetEntity`, the field type only when it is absent or `void.class` (re-verified 2026-09-26) |
| T5  | System-field overrides (`tenantIdField`, …) ignored by the repository generator | Medium | ✅ 0.5.x — repository + Flyway honour the overrides (re-verified 2026-09-26); `primaryKeyField` is the one still without effect, tracked under C1 |
| T9  | Generated schema has no inter-entity foreign keys — zero referential integrity | Medium | ✅ 0.6.0 (constraints, with T8) + 0.7.0 (`relationshipType`/cascade extraction) |
| T11 | No fidelity/strict mode — annotation attributes set but consumed by no generator fail silently | Medium | 0.5.x |
| T13 | Codegen emits per-entity output but never prunes it — a removed/renamed entity breaks the build | Medium | ✅ 0.5.x — `.exeris-codegen-manifest` pruner in both emitters, `CodegenPipeline` and the TS CLI (re-verified 2026-09-26) |
| T18 | Capability validation × two-pass build deadlock; `mvn clean` + T13 prune wipes the committed L1 tree | Medium | ✅ 0.6.0 (#129 + `exeris:verify-capabilities` deferred-validation gate) |
| T19 | Repository binds `Instant` as ISO string but DDL declares `TIMESTAMPTZ` — round-trip latent-broken on real Postgres | Medium | **Done 0.6.0** (native `bindInstant`/`getInstant`, kernel 0.10 SPI) |
| —   | Repository field types outside its type switch were written through `toString()` and read through `X.valueOf(String)`: an `OffsetDateTime` / `ZonedDateTime` field emitted a repository that did not compile (the migration already declared `TIMESTAMPTZ`), and a parameterised non-`List` field (`Map`, `Set`, `Optional`) failed generation inside `ClassName.bestGuess` with no field named | Medium | ✅ 0.9.0 — `OffsetDateTime` / `ZonedDateTime` bind and compare their instant (`bindInstant`) and read back at `ZoneOffset.UTC`; a parameterised non-`List` type or `BigInteger` is refused before anything is written (`EXT-GEN-3003`). `ZonedTemporalFieldE2ETest` round-trips both on H2. ✅ 0.9.0, the rest of the path — `Short` / `Byte` / `Float` (both spellings) bind through `bindShort` / `bindFloat`; `LocalTime`, `Duration`, `Period`, `java.util.Date`, the other `java.time` value types, `char` / `Character` and arrays are refused (`EXT-GEN-3003`), and so is a `List` whose element type is itself parameterised (`List<Map<String, String>>`, `List<List<X>>`, `List<Optional<X>>`). Open: a non-enum type of the application's own without a static `valueOf(String)` still emits a repository that does not compile — generation sees a type name, not the type, so only the processor could tell (a `DomainMetadata` field) |
| —   | `EXT-GEN-3003` is raised by the Java pipeline only (owner: exeris-tooling, `exeris-codegen-java`) | — | Decided 2026-10-06 (founder): it stays Java-only. The limit is the Java repository's column encoding over the kernel SPI, which has no decimal, date or time-of-day bind for these types; the TypeScript emitter can type such fields. A generated application with such a field fails at `exeris:generate` for the Java tree, so no application ships with one emitter's output generated and the other's refused. Recorded in ADR-096 Amendment 2 |
| —   | List-route sort and filter parity in the TypeScript emitter for `Short` / `Byte` / `Float`, and sort for `OffsetDateTime` / `ZonedDateTime` (ADR-096 Amendments 1–2) (owner: `exeris-codegen-ts`) | Medium | ✅ 0.9.0 — #303; `list-query-contract.spec.ts` holds the TS lists to `contract/list-query.json` |
| T7  | TS app-structure seams — per-entity path vs `app.routes` import mismatch breaks the build; hardcoded title/redirect | Medium | ✅ 0.6.0 (routes fix + `--app-name` title/redirect, #120) |
| T6  | Naive English pluralization (`colony → colonys`) in SQL tables + Angular routes | Low | ✅ 0.9.0 — tables take the SDK `effectiveTableName()`, the processor extracts `@ExerisDomain.tableName` and warns where a default table moves, Angular routes take the SDK plural (see "Follow SDK 0.12.0") |

### High severity

- [x] **T14 — Repository column de-dupe.** `KernelRepositoryGenerator.buildColumnLayout` emitted a
      hardcoded `id` PK + *every* instance field + the system columns with no de-dupe, so an entity
      that declares its own `id` (or a `version`/`createdAt`/… field on a versioned/audited entity)
      produced the column twice — an invalid `SELECT`/`INSERT` and a double bind. *Done (0.5.x, PR #86):*
      de-dupe by SQL column name; the PK + active system columns are reserved and a shadowing domain
      field is dropped (system semantics win). No-collision entities stay byte-identical. Surfaced by
      a larger multi-aggregate trial; previously uncovered by any test.

- [x] **T15 — Boolean bind accessor.** `emitBindDomain` hardcoded `get` for every domain field, so a
      primitive `boolean onVacation` bound via `getOnVacation()` — absent on the entity
      (JavaBean/Lombok emit `isOnVacation()`), breaking the generated repository's compile. *Done
      (0.5.x, PR #86):* primitive `boolean` binds via `isX()` (matching the system `DELETED` column);
      `Boolean` wrappers keep `getX()`. Surfaced by the same multi-aggregate trial; previously uncovered.

- [x] **T16 — ADR-042 baseline-trust fields (`sourceDigest` + `schemaVersion`).** Codegen did not emit
      the two fields ADR-042 obligation #5 requires into `exeris-metadata/<entity>.json`, so the `-io`
      conflict reader could not validate its baseline (always `NO_BASELINE`). *Done (0.5.x, PR-G):* the
      processor stamps both as siblings of the serialized `DomainMetadata` in the same JSON object —
      `sourceDigest` = SDK `SourceDigest.of` over the entity's raw source-file text (read via the javac
      Compiler Tree API; the identical input the `-io` reader recomputes, so the concurrency token agrees
      byte-for-byte), `schemaVersion` = SDK `SchemaVersion.CURRENT`. A `DomainMetadata` read ignores the
      two (unknown-field tolerant); a `BaselineTrust` read of the same file picks up just them. The digest
      contract was the gating decision — resolved by **exeris-sdk** owning `SourceDigest.of` (textual
      normalize: LF + trailing-whitespace strip), so both sides compute it identically. Off-javac
      environments degrade to a `schemaVersion`-only stamp. The metadata JSON is a build intermediate
      (not committed) → no committed churn from the source-dependent digest.
      *Still open (separate, cross-repo):* coordinated population of `@Field.dataType` (B5) + the new
      `@UI` i18n keys / `customComponent` into metadata, matched by the `-io` reader for parity; and the
      ADR-037/038 `.link.md` stubs.

- [x] **T1 — Serve custom actions (Java/TS parity restored).** `@Action` methods reached the OpenAPI
      spec and the Angular service, but the generated `RuntimeLifecycle` wired **CRUD only** — no route
      or handler for any action, so a generated frontend `POST`ed endpoints the backend answered with 404.
      *Done (0.6.0, PR #92):* full Entity-First dispatch — `KernelHandlerGenerator` emits a
      `handle<Action>(HttpExchange)` per action (extract id → decode `@ActionParam` body via the ADR-036
      codec SPI → invoke the real entity method via `ActionMetadata.effectiveMethodName()` → persist →
      respond with the updated aggregate), and `KernelApplicationGenerator` registers
      `POST {base}/{id}/actions/{kebab(name)}` routes; the TS service posts the same path; a shared
      `NameCasing` (PR #92 review) keeps the route segment and handler-method name in sync. Required the
      SDK `ActionMetadata.methodName` (exeris-sdk#58) so the action identity (`@Action(name)`, **T3**) and
      the JVM method can diverge. *v1 limits (tracked):* non-void return not surfaced; `@Action(httpMethod)`
      not yet honoured (POST everywhere); domain exceptions map to 500.

- [x] **T20 — Generated Angular frontend didn't compile (`npm run build` failed). DONE (0.6.0, #101/#102).** The FE analog of
      **T14**: the generated frontend is L1-committed but the codegen e2e never *builds* it (it asserts
      emitted *text* only, as the Java side did before `KernelCodegenCompileTest`), so the breakage stayed
      latent. **Root cause: `exeris-codegen-ts` runs two parallel, conflicting emission paths in `main()`.**
      The CLI loop writes a *real* `types/enums.ts` (values + `DisplayNames` + Zod, `index.ts:329`) plus
      type/barrel artefacts at `<out>/`, while `generateAppStructure` emits the full per-entity tree the
      app actually **builds from** under `<out>/src/app/{components,services,types,schemas}` (`index.ts:260`,
      `app-structure-gen.ts:92-113`) — and *its* `types/enums.ts` is an **empty stub**
      (`export enum X { // TODO … }`, `app-structure-gen.ts:646`). Since `src/app` is the Angular
      `sourceRoot`, the build never sees the real top-level `enums.ts`; it resolves enum-typed fields and
      action-method signatures to the stub's absent members → **TS2304/TS2305**. The metadata *does* carry enum constants
      (`ExerisDomainProcessor.java:254`) and the CLI path emits them fully — so this is **not** "enum
      extraction unimplemented"; it is the duplicate `src/app` path **shadowing** the real output with a
      stub, plus the full `EnumGenerator` (`api/enum-gen.ts`) left unwired. (The service *does* emit
      `import … from '../types/enums'` (`service-gen.ts:182`) — it just resolves to the stub.)
      *Done (#101/#102):* collapsed to **one** emission path — the `src/app` (sourceRoot)
      tree is the canonical output of the real per-entity generators, and the `app-structure-gen` enum stub
      was dropped in favour of the real `generateEnumTypes` / `EnumGenerator`. Unifying the path fixed the
      enum-stub and the import-resolves-to-stub symptoms together. **The permanent catch is the 0.6.0
      "generated workspace compiles + `ng build` green" gate** — a
      `tsc --noEmit`/`ng build` over a generated sample, the FE analog of `KernelCodegenCompileTest`.
      (FE orphan-pruning — the other suspected FE-twin — is **already done**: the **T13** manifest pruner
      runs on the TS CLI path, `index.ts:302` — `:228` as of 2026-09-26, plus `:164` for a run with
      no metadata.) Surfaced by a larger multi-entity, multi-service frontend trial.

- [x] **T8 — Generate finders + FK/`filterable` indexes. DONE (2026-06-28).** Repositories exposed only
      `findById/findAll/save/update/deleteById/count`; every cross-aggregate lookup forced a
      `findAll().stream().filter(...)` — O(n) per call — and FK columns weren't indexed (only
      `tenant_id` + `searchable` fields got indexes). The intent was already in the annotations
      (`@Field(filterable=true)`, the FK relationships).
      *Done:* `KernelRepositoryGenerator` emits `findBy<Field>(…)` for every `filterable()` field and
      `findBy<Rel>Id(UUID)` for every `MANY_TO_ONE` relationship (same kernel-SPI read shape as `findAll`,
      soft-delete filter, trailing `ORDER BY id` for deterministic row order); `KernelServiceGenerator`
      delegates them for parity; `KernelFlywayGenerator` emits the FK column + a `CREATE INDEX` per
      filterable/FK column. The FK-column convention strips a trailing `Id` so both the explicit-UUID-FK
      style (`UUID customerId` → `customer_id`/`findByCustomerId`) and the entity-typed style
      (`@Relationship Customer customer`) normalise correctly. Deterministic (sorted by name; generate-twice
      tests). `KernelCodegenCompileTest` fixture grew a `filterable` field + a `MANY_TO_ONE` relationship so the
      finders/indexes are javac-compiled against the real kernel SPI — which surfaced and fixed a harness gap:
      `InMemoryJavaCompiler` then passed `--enable-preview --release 26` (it previously couldn't load the
      Java-26-preview kernel-spi 0.10 classes). Server-side only — no HTTP/client finder (would need a served
      route; no TS surface, parity-neutral). **T9 FK *constraints* also ship here** as a single trailing
      `V3000000__foreign_keys` migration (`KernelApplicationGenerator.generateForeignKeys`, wired in
      `CodegenPipeline`) — `ALTER TABLE … ADD CONSTRAINT … FOREIGN KEY` per `MANY_TO_ONE` to a generated
      target, `ON DELETE` policy from cascade, external targets skipped. The trailing-`ALTER` shape avoids the
      migration-ordering hazard (a `REFERENCES` to a table created in a later migration would fail); it sorts
      after every `CREATE TABLE` tier. Deterministic (sorted; generate-twice test).

- [x] **T10 — Emit server-side validation (handler/service) + `CHECK` constraints. DONE (0.6.0, #103 + DB half).**
      `@Validation(min/max/pattern/minLength/…)` flowed into the Angular Zod schemas but the generated
      server handler/service enforced nothing — a malformed request the UI rejects sailed into the
      backend; the DB got only `NOT NULL` + `VARCHAR(255)`. Same contract honoured on one emitter,
      silently dropped on the other.
      *Done (#103):* the generated handler enforces `@Validation` server-side from `ValidationMetadata`
      (reject → `400`), restoring Java/TS parity on the request-validation contract.
      *Done (DB half):* `KernelFlywayGenerator` now emits named `CHECK` constraints inside the
      `CREATE TABLE` — numeric `min`/`max` and string `minLength`/`maxLength` (via `char_length`) —
      as defense in depth for rows inserted around the handler (bulk load, another service, manual
      `psql`). `pattern` is intentionally **not** a DB `CHECK`: the handler validates it with Java
      `String.matches` (full-match), whereas Postgres `~` is a POSIX partial match — the dialects
      diverge, so it stays enforced at the handler + client (Zod) edges only.

- [ ] **T12 — Cross-app contract registry + generated remote dispatch (the mesh story).** The
      pipeline already emits the *seams* of a distributed system — a typed sync client, async domain
      events, saga orchestration *intent* — but flattens every cross-service edge to a local call:
      (a) each `*Client` wraps `KernelWebClient` with a **relative** `BASE_PATH` and only for *this*
      app's own entities — no way to import a peer app's `DomainMetadata` and generate a client/DTOs
      against *its* contract; (b) `@SagaStep(service=…, command=…)` is captured in `SagaStepMetadata`
      then dropped — the generated `*SagaFlow` wires **local** lambdas, no remote dispatch /
      await-on-peer-events; (c) the capability graph (`@Provides`/`@Requires`/`@CapabilityModule`)
      is inert end to end (**S5**, SDK-side).
      *Update (tooling, with SDK + kernel halves):* a contract-registry stage in
      `exeris-codegen-core` that resolves `@Requires` / `@SagaStep.service` against a set of peer
      `DomainMetadata` (multi-app reactor, or a published contract artifact), then (1) generates a
      typed remote client + shared DTOs against the *peer's* contract, (2) emits saga steps that
      dispatch `command` to the resolved service and park on its `@DomainEvent`s, (3) emits the
      capability wiring (depends on **0.5.0** capability pass + **S5**). Keep Java/TS parity — a TS
      app calling a Java service needs the same generated client. Runtime half is **K4** (logical
      service-name → endpoint discovery; kernel `KernelWebClient` is single-host).
      *Note:* generating N independent apps already works — a second app runs the same pipeline and
      emits its complete `Application`/`RuntimeLifecycle`/handler/repository/service/client/Flyway/
      OpenAPI in its own base package with no tooling change. The missing piece is strictly the
      *cross-app* edge: importing another app's contract and turning a saga `service`/`command` into
      a remote dispatch instead of a local no-op.

- [ ] **T17 — Make capability resolution mesh-aware (the capability-axis twin of T12).** The **0.5.0**
      capability pass resolves `@Requires`→`@Provides` within a *single app's* closed world, so the one
      legitimate cross-service edge — a consumer app's `@Requires(SomeService)` satisfied by a *peer*
      app's `@Provides(SomeService)` — looks unprovided and **hard-fails the build**
      (`no @CapabilityModule provides it`). The provider lives in a *different* generated app. This is
      the same closed-world-per-app limitation that breaks generated saga dispatch (**T12**), seen on
      the capability axis. Surfaced by a multi-service trial; worked around by marking the edge
      `@Requires(… optional = true)` so the validator warns (`optional → skipped`) instead of failing —
      but that misrepresents a hard cross-service requirement as optional.
      *Update:* feed the resolver a **union of the per-service `cap-manifest.json`s** (the artifact the
      0.5.0 pass already emits is the natural carrier), or let `@Requires` declare an external/
      mesh-provided provider, so a cross-service edge resolves against the *other* service's `@Provides`
      instead of failing. Pairs with **T12** (the contract registry that union feeds) — same input,
      same milestone.

### Medium severity

- [~] **T2 — Generate tests for the generated surface (opt-in flag).** *In progress (0.7.0) — the
      current slice status lives in the 0.7.0 milestone entry above; this is the finding as first
      recorded.* The pipeline emits handlers,
      services, repositories, clients, sagas, events, Flyway, OpenAPI — and **zero tests**. Mirror the
      existing `*Generator` / scaffold structure + determinism + parity rules:
      Java — `Kernel*TestGenerator` per entity (repository CRUD round-trip, handler request/response
      shape, service delegation; saga step-wiring for `@Saga` entities; reuse the kernel TCK patterns).
      TS — `*.service.spec.ts` (HTTP) + `*.schema.spec.ts` (Zod) under the generated workspace's
      `ng test` runner (the emitted Angular 21 `package.json` uses `"test": "ng test"` — **not** the
      Vitest the `exeris-codegen-ts` package itself runs). Output stays deterministic and committed
      alongside the code it covers.

- [x] **T3 — Use `@Action(name=…)` as action identity.** `extractActionMetadata` set
      `name = method.getSimpleName()` and ignored the (required) `name` attribute, so a
      `@Action(name="…")` on a bean-setter-shaped method (e.g. `void setFormation(Formation)`)
      collided with the generated setter (`method … is already defined`).
      *Done (0.5.x):* `extractActionMetadata` now prefers `@Action(name=…)` (required, always
      present), falling back to the method name only defensively for a blank value.
      Pairs with **S3** (SDK-side: the attribute is otherwise inert).

- [x] **T4 — Honour `@Relationship.targetEntity`.** `extractRelationshipsMetadata` called
      `extractTargetEntityFromType(field.asType())` and never read `targetEntity`, so a
      `@Relationship private UUID ownerId` recorded its target as `UUID` — the annotation only worked on
      entity-typed fields, a poor fit for the explicit-UUID-FK style.
      *Done (0.5.x):* a new `resolveTargetEntity` prefers the explicit `targetEntity` (required;
      a `TypeMirror`), falling back to the field type only when it is absent or `void.class`.
      Pairs with **S2** and feeds **T9**'s relationship graph.

- [x] **T5 — Honour system-field override attributes in the repository (+ Flyway) generators.**
      `KernelRepositoryGenerator` hard-coded `getTenantId()/getCreatedAt()/getUpdatedAt()/
      getVersion()`, so renaming or omitting any of those fields failed compile
      (`cannot find symbol method getUpdatedAt()`).
      *Done (0.5.x):* the processor now extracts `SystemFieldsMetadata` from the `@ExerisDomain`
      `*Field` overrides (only when explicitly set — default-case JSON unchanged). The repository
      derives column/accessor names (`get/set/is`+`<Field>`, snake-cased columns) from those names,
      and Flyway derives the matching SQL columns + RLS predicate. Default case is byte-identical
      (`tenantId`→`tenant_id`/`getTenantId`, …) so determinism holds. Pairs with **S1**.

- [x] **T9 — Cross-entity relationship pass → `FOREIGN KEY` constraints. DONE (0.6.0 constraints +
      0.7.0 extraction).** Each entity's Flyway used to be generated in isolation; the only
      `REFERENCES` emitted were the tenant FKs, so an `owner_id` column was a bare `UUID NOT NULL` —
      no referential integrity, no cascade, no cross-entity awareness. Same blind spot as **T4**: the
      pipeline had no relationship graph.
      *Done (0.6.0, with T8):* a cross-entity pass over `@Relationship` emitting `FOREIGN KEY`
      constraints + an `ON DELETE` policy as one trailing `V3000000__foreign_keys` migration (which
      sorts after every `CREATE TABLE`, so no ordering hazard), feeding the join-aware finders.
      *Done (0.7.0):* the pass could not actually see relationship kind or cascade until the
      processor read `relationshipType`/`cascadeDelete` — see the T4-follow-up entry in the 0.7.0
      milestone.

- [~] **T11 — Strict mode / generation report for inert annotation attributes.** The systemic root
      behind T1/T3/T4/T5 (and S1–S5): an attribute set from the rich annotation Javadoc silently does
      nothing because no generator consumes it; the only way to learn it's inert is to read
      processor/generator source. The processor knows what it read; the generators know what they
      emit; the difference is computable.
      *Done (0.5.x):* an opt-in `-Aexeris.strict=true` processor flag (parallel to `-Aexeris.verbose`)
      emits a `javac` WARNING whenever an author sets an annotation attribute — or applies a whole
      annotation — that no generator consumes, turning silent no-ops into actionable diagnostics. This is
      well-defined because **every SDK annotation is `@Retention(SOURCE)`**: it is erased by the compiler
      and absent from bytecode, so the kernel runtime / SPI / Core *cannot* read any of them — the
      build-time pipeline is the only possible consumer, and an unconsumed attribute has literally zero
      effect (no runtime escape hatch). Two hand-maintained, conservative registries in
      `ExerisDomainProcessor`:
      - `INERT_ATTRIBUTES` (per-attribute): each entry verified (a) to be a real annotation attribute
        (not merely an AST record accessor with no matching element — e.g. `RelationshipMetadata.valueField()`
        has no `@Relationship.valueField`) and (b) unconsumed by **both** Java and TS emitters (consumption
        is their union). Seeded with `@Field.dataType`, `@ActionParam.description`, `@ActionParam.required`.
      - `INERT_ANNOTATIONS` (whole-annotation, reported once per entity): seeded with `@EventSourced` —
        the processor extracts `EventSourcedMetadata` into the JSON but **no generator emits it yet** (a
        build gap: the event-sourcing generator is unbuilt). `@Saga` and `@Graph` are NOT here — their
        generators (`KernelSagaGenerator`, `KernelGraphSyncGenerator`) do consume them.

      Default builds stay quiet (flag opt-in). When the event-sourcing generator lands, delete the
      `@EventSourced` registry entry in the same change.
      *Done:* the `@DomainEvent` call site under `-Aexeris.strict` (#352).
      *Deferred:* broadening the registry to the `@UI` surface (a prime offender) rides with **U4** (UI
      fidelity end-to-end) in the **UI fidelity & theming** cluster — it needs the processor to emit the
      full `uiMetadata` first, otherwise the warning would fire on attributes that are dropped upstream
      rather than merely unconsumed.

- [x] **T13 — Generation must own its output tree (prune orphans).** Codegen *wrote* per-entity files
      but never *deleted* them: removing or re-homing an entity left its stale
      `Repository/Handler/Service/Client` + OpenAPI/Flyway referencing the deleted type
      (`cannot find symbol: class …`) until removed by hand. Worse, the *app-wide* files
      (`RuntimeLifecycle`, `Application`) **are** regenerated and drop the entity, leaving the tree
      internally inconsistent and un-compilable. Renaming/re-homing an entity is a normal refactor.
      *Done (0.5.x):* each run records the relative path of every file it writes; a manifest
      (`.exeris-codegen-manifest`) under the output root persists that set. The next run deletes any
      path that was in the previous manifest but is not re-emitted (the orphan), prunes the now-empty
      directories, and rewrites the (sorted, deterministic) manifest. Only previously-emitted files
      are ever deleted — a user-authored file is never in the manifest, so it is never touched.
      Implemented in both emitters: Java `OutputWriter.pruneOrphansAndWriteManifest()` (wired into
      `CodegenPipeline`) and TS `src/output/manifest.ts` (wired into the CLI). Pairs with the
      committed-L1 model (**D3**) — a stale orphan removal is a real, reviewable diff. (Distinct from
      the `exeris:detach` prune in **0.3.0**, which prunes the *emptied* source tree, not the
      *generate* mojo's per-entity output.)

- [x] **T18 — Two-pass build hazards from the capability pass (deadlock + clean-wipes-L1). FIXED (0.6.0).** Adopting
      the **0.5.0** capability pass surfaced two coupled interactions with the `generate-sources`-before-
      `compile` ordering (**D2**) on L1-committed-output repos:
      (a) **Validation deadlock.** Graph validation runs in `generate-sources`, *before* the `compile`
      phase where the processor (re)emits `capability_*.json`. So a *stale* capability metadata file is
      validated first and **hard-fails before the processor can refresh it** — an edit to a `@Requires`
      (e.g. adding `optional=true`) can't take effect because the build dies on the old metadata; the
      only way through is a manual `rm` of the stale `capability_*.json`. (The domain two-pass merely
      emits stale *code*; the capability two-pass *aborts* — worse.)
      (b) **`clean` + T13 prune wipes the committed tree.** After `mvn clean`, the metadata dir is empty
      at `generate-sources` time, so codegen emits zero files and the **T13 orphan-pruner** deletes the
      entire prior `.exeris-codegen-manifest` set — i.e. the committed `src/main/generated` tree —
      leaving hand-written subclasses uncompilable. A plain `mvn clean compile` is no longer safe here.
      *Update:* (a) capability validation must tolerate/refresh its own input within one build, or run
      *after* the processor (it already depends on processor output) — a phase-ordering fix or a
      "no metadata yet → skip, don't fail" guard; (b) the T13 pruner must distinguish "no inputs this
      run" (a clean two-pass first build) from "entity genuinely deleted" — gate pruning on a non-empty
      generation. Both want a documented safe-build recipe (don't `clean` then `compile` in one shot),
      or an `exeris:bootstrap` mojo that seeds metadata first.
      *Done (0.6.0), both halves.* **(b)** in #129: a run that loads zero `@ExerisDomain` entities while
      a prior manifest owns files the prune would delete now refuses (`EmptyMetadataException`, actionable
      message with the metadata-seed recipe `mvn compile -Dexeris.codegen.skip=true`); the genuine
      teardown opts in via `-Dexeris.codegen.allowEmpty=true`. **(a)** deferred validation + a fresh-input
      gate: the new `exeris:verify-capabilities` goal (default phase `process-classes`, i.e. right after
      the `compile` phase in which the processor re-emits `capability_*.json`) re-validates the graph
      against FRESH metadata and hard-fails on a genuine problem. When — and only when — that gate is
      bound in the same project, `exeris:generate` degrades a capability-graph failure at
      `generate-sources` to a WARNING and preserves the prior `cap-manifest.json` (T13 ownership intact,
      refreshed on the next successful generate — the same freshness contract the domain two-pass has),
      so the stale-input hard-fail no longer deadlocks the build. Without the gate bound, behaviour is
      unchanged (fail-closed): leniency exists exactly where the authoritative re-validation is
      guaranteed. Safe-build recipe documented on `GenerateMojo` (bind both goals; seed metadata after a
      `clean` before generating).

- [x] **T19 — Repository binds `Instant` as an ISO string against a `TIMESTAMPTZ` column (latent). FIXED (0.6.0).**
      The generated `*Repository` writes timestamps with `bindString(…, instant.toString())` and reads
      them back with `getString(…)` + `Instant.parse(…)`, but the generated Flyway DDL declares those
      columns (`created_at`/`updated_at` + any `Instant` `@Field`) as `TIMESTAMPTZ`. On a `VARCHAR` the
      string round-trips, but on the **real Postgres DDL** the read does `getString` on a `TIMESTAMPTZ`,
      which returns Postgres timestamp text (`2026-06-16 00:00:00+00`) that `Instant.parse` (expecting
      `…T…Z`) rejects — the round-trip is latent-broken on the very database the DDL targets. Same class
      as **T14**: hidden because the generated repositories are *compiled but never executed* (the unit
      suite uses hand-written in-memory stores). Surfaced downstream by the first integration harness to
      run a generated repository against a real DB (H2 via a kernel-SPI→JDBC double) — which is exactly
      the generated-repo-against-a-DB coverage **T2** would add.
      *Done (0.6.0):* the kernel-SPI gate cleared — kernel 0.10 added `PersistenceStatement.bindInstant` +
      `RowCursor.getInstant`. The repository generator now binds/reads `Instant` columns (audited
      `created_at`/`updated_at` + any `Instant` `@Field`) natively (`bindInstant`/`bindNull` write,
      `getInstant` read), so the `TIMESTAMPTZ` column round-trips through the driver — no ISO-String
      format mismatch. `LocalDate`/enum columns still String-round-trip (no typed SPI for those).
      *Follow-up — T19b (0.6.0):* `LocalDateTime` was classified `INSTANT_LIKE` too, so after the native
      switch it emitted `setX(row.getInstant(i))` into a `LocalDateTime` setter — uncompilable (and the
      pre-T19 `Instant.parse` path had the same mismatch: a latent parity hole, not a T19 regression).
      The SPI has no typed `LocalDateTime`, so it now bridges through the native `Instant` at the UTC
      offset (`ofInstant(…, UTC)` read / `toInstant(UTC)` write, null-guarded). The compile-gate gained a
      `LocalDateTime` field so javac guards it permanently. (PR #115.)
      `KernelCodegenCompileTest` compiles the new repo against the real 0.10 SPI (the validated `id` +
      audited-timestamp columns exercise the path). *Still tracked:* a generated-SQL-against-a-DB
      round-trip in the e2e suite (pairs with **T2**) — the strongest catch for this class; the codegen
      e2e still asserts on emitted *text* + compile-only.

- [~] **T7 — TS app-structure seams (`exeris-codegen-ts`).** *Route resolution — done:* per-entity files
      now emit under `src/app/{components,services,types}` and `app.routes.ts` imports `./components/…`
      consistently (`app-structure-gen.ts:92-104,257`), so the route-import mismatch no longer breaks the
      build. *Still open:* the app title is hardcoded (`'… - Exeris Foundation'`, `app-structure-gen.ts:257`)
      and the default `redirectTo` (first entity alphabetically) is not metadata-driven; and this same
      `generateAppStructure` path is half of **T20**'s duplicate emission.
      *Update:* make the default route + app title configurable (CLI flag / config); collapse the duplicate
      tree together with **T20**. Extended by **U5** (configurable detail/branding) in the **UI fidelity &
      theming** cluster below.

### Low severity

- [x] **T6 — Real pluralization (or honour overrides).** `colony → colonys` in both
      `V*__create_colonys.sql` and the Angular route `path: 'colonys'`; `construction_order` worked only
      by luck.
      *Done (0.9.0):* `KernelTableNaming.effectiveTable` is the single source for the repository
      `TABLE`, the Flyway `CREATE TABLE` and migration filename, the foreign-key targets, the
      shared-scope migration and the graph-sync node descriptor. Its default is the SDK's
      `DomainMetadata.effectiveTableName()` (snake-cased `pluralName()`); an explicit
      `@ExerisDomain.tableName` wins, trimmed and lower-cased. The processor extracts `tableName` and
      warns once per entity whose default table moves. `exeris-codegen-ts` takes the same plural
      (`DslMapper.pluralName`) for Angular route segments, labels and the derived-path fallbacks.
      Details under "Follow SDK 0.12.0".

### codegen-ts track — contract parity with the emitted backend

`@exeris/codegen-ts` is versioned in lockstep with this reactor and released on the same tag, to
npmjs under `@exeris`. Its plan: [codegen-ts track plan](https://github.com/exeris-systems/exeris-tooling/blob/2d33bcac5c6e95b65abb4b1330f91233bc640153/docs/codegen-ts-track-plan.md).
It measures what the front reads from `DomainMetadata` against what the Java side acts on, and
lists the TS scope the 0.9.0 cut waits for (P1–P21 there): lockstep version, field-schema and
strict-audit honesty, backend-less emission, the TS output-stability and Signal Forms ADRs, the
ADR-047 amendment, `FieldRenderModel` and on it U2 / U5 / U3 with a relationship picker, the
ui-kit from npmjs, the npm release step, nested schemas that follow the processor, the entity-level
`@UI` view flags taking effect, emitted headers without a per-release value, the kit's styles on
Tailwind v4, generated components styled through the kit's component classes, and the list query
of ADR-096 (server paging, sort and equality filters).

- [x] **Stage 1 — contract parity.** The emitted edit route edits (#235) · a `versioned` update
      carries its version (#236) · ADR-076 status mapping (#239) · `audited` panel (#240) ·
      `MANY_TO_ONE` UUID-FK link (#238). Route guards stay with **T53**.
- [x] **Stage 0 — parity gate.** Every `DomainMetadataSchema` field is `READ`, `JAVA_ONLY`,
      `RESERVED` or `GAP`, measured at generation time, top-level and nested.
- [x] **`realTimeApi` parity** — the orchestrator composes the TS stream clients the Java side's
      SSE routes serve: the live-view client listens for each `@DomainEvent` by name, a streaming
      action gets its stream client and no respond-once service method, and
      `contract/stream-routes.json` pins the routes on both sides.
- [x] **TS output-stability ADR** — ADR-092 (emitted TypeScript) and ADR-093 (Signal Forms),
      exeris-tooling #255.
- [x] **TS 0.9.0 scope** — P1–P21 in the plan, all merged; every breaking change to
      `@exeris/codegen-ts` or its emitted output since 0.8.0 is recorded in
      `exeris-codegen-ts/api/accepted-api-changes.json`.

### UI fidelity & theming (`exeris-codegen-ts`)

Three layers diverge: the SDK *declares* a rich UI contract, the pipeline *carries* only a thin
slice of it, and the tokenized ui-kit theme is *not wired* into the generated app. This is a
fidelity/wiring gap — kin to **T11** (set-but-unconsumed) and **T7** (frontend seams) — **not** an
SDK gap.

- **SDK (declaration) — rich.** `@UI` with 21 control types (`TEXT_AREA`, `SELECT`, `DATE_PICKER`,
  `AUTOCOMPLETE`, `SLIDER`, `TOGGLE`, `RICH_TEXT`, `FILE_UPLOAD`, `COLOR`, …), `@UIGroup`
  (sections, columns), `@Tab`, `@NavMenu` (badge/role/icons), `@Relationship`
  (`displayField`/`displayTemplate` → picker), plus per-field `format`, `gridSpan`, `width`,
  `placeholder`, `helpText`, `dataType` (currency/percent/url…). All declarable today.
- **Pipeline (processor → JSON → emitter) — carries only a shallow, entity-level slice.** The
  processor reads type-level `@UI` only, into seven view flags (`listView`, `detailView`,
  `createForm`, `editForm`, `searchable`, `filterable`, `exportable`); the TS `UIMetadataSchema`
  (`domain-model.ts`) declares those plus `icon` / `color` (never written), all optional. The TS
  emitter honours six of the flags — which list, detail and form pages, routes, links and list
  controls an entity gets (P17 in the codegen-ts plan); `exportable` is read by nothing, as no export
  is emitted. There is **no per-field UI surface**: field-level `@UI`, `@UIGroup` and `@Tab` are not
  extracted in 0.9 (ADR-047 Amendment 1) — `componentType`, `gridSpan`, sections and tabs arrive with
  `@View`'s 1.x field facet.
- **ui-kit (theme) — tokenized but unwired.** `exeris-sdk/exeris-sdk-ui-kit` has a real token
  system — `tailwind.preset.js` exporting `exerisPreset`, `--exeris-primary` (+ spacing/radius/
  shadow), `.exeris-btn`/`.exeris-card`/`.exeris-table`, dark mode, re-skin by overriding CSS vars.
  But the generated app doesn't use it: the emitted `tailwind.config.js` ships the default
  (`theme.extend:{}`, `plugins:[]`, **no `exerisPreset`**), `styles.css` hardcodes
  `bg-gray-100 text-gray-900`, and component templates hardcode `bg-indigo-600`/`text-gray-900`
  (~32 occurrences). So a re-skin means editing generated code — which the next regen overwrites
  (against the committed-L1 model, hard-constraint #6).

Proposals, highest return-on-effort first:

| # | Proposal | Where the fix lives | Effort | Target |
|---|---|---|:---:|---|
| U1 | **Wire ui-kit into the generated app** — ✅ **DONE 2026-06-28.** Emitted `styles.css` now `@import "@exeris-systems/ui-kit/theme"` (the v4 `@theme` token entry); hardcoded `bg-indigo-600`/`hover:bg-indigo-700` etc. across the emitted templates → `bg-exeris-primary` token utilities (evidence-checked against `theme.css`); `@exeris-systems/ui-kit` added to the emitted `package.json`; `presets:[exerisPreset]` added to the (v4-vestigial) `tailwind.config.js` for v3 consumers; the boilerplate `.btn-primary`/`.input-field` + `bg-gray-100 text-gray-900` body removed. **Finding (B1 twin):** the generated app is Tailwind **v4**, whose ui-kit `@theme` entry ships **tokens only, not the `.exeris-*` component classes** (those are v3 `index.css`), and has **no neutral surface/text token** — so token utilities were used (not component classes) and neutral `gray-*` were left as standard Tailwind (no token to map to). Also added a configurable `appName` (CLI `--app-name`) replacing the hardcoded `'Exeris Foundation'` (closes the **T7/U5** title remainder). The tooling-side fix for dog-food finding **T25**'s first two asks (a neutral theme entry; the dead v4 config kept valid for v3) — its third, a `@View` token/theme binding, is **G6** and stays open (re-verified 2026-09-26). | codegen-ts (ui-kit is ready) | small | ✅ 2026-06-28 |
| U2 | **Universal lists** — column types from metadata (enum→badge w/ `@UI.color`, number→`format`+align, bool→icon, date, FK→link/`displayField`, currency/percent from `dataType`); wire sort to headers (logic exists, only the `(click)` is missing); real filters for `filterable` fields (string/enum/date-range — today only bool + 2 fields); configurable `pageSize`; row actions | codegen-ts (+ processor emits `format`/`dataType`/`sortable`/`filterable`) | medium | codegen-ts track, stage 3 |
| U3 | **Forms from metadata, not the Java type** — read `@UI.componentType` (textarea/select/date/slider/toggle/rich-text/file/color), `@UIGroup`→sections, `@Tab`→tabs, `gridSpan`→multi-column, `placeholder`/`helpText`, `@Relationship`→autocomplete picker (today a UUID FK = `type="text"`); fix type mapping (`long→number`, `UUID→picker`) | codegen-ts (+ processor + TS schema) | med–large | codegen-ts track, stage 3 |
| U4 | **Fidelity end-to-end** — processor emits the full `uiMetadata` / per-field `UIFieldMetadata`, the TS Zod schema models it, and strict-mode (**T11**) warns when a `@UI` attribute is declared but dropped | processor + codegen-ts | medium | codegen-ts track, stage 3 |
| U5 | **Configurable detail / branding** — sections/tabs in the detail view, related-entity panels; app name/titles/icons from metadata (today a hardcoded `"Exeris Foundation"` + an emoji-by-entity-name map) | codegen-ts | small–med | codegen-ts track, stage 3 |
| U6 | **New view shapes** — dashboard/cards/kanban/calendar from `@Projection`, charts from `@Graph` (deferred), master-detail, inline-edit, bulk-actions | SDK (light) + codegen-ts | large | 0.7.0–0.9.0 |
| U7 | **Live-view** (e.g. a battle preview) — a round stream pushed to the client. Transport SHIPPED (ADR-043/044 — Slice 1 #104 + Slice 2 #106: `HttpStreamHandler` + `streamRoute` + `EventSource`/RxJS clients); the **entity-level** producer now binds the `@DomainEvent` bus (real feed, #125) — the **per-action** driver stays a keep-alive scaffold (open slice) | ~~kernel (K2, done)~~ → codegen-java/-ts (**EV1-stream**) + kernel (stream-route `{id}` templates, v0.11 ask) | large | entity-level feed shipped 0.6.0 (#125); per-action driver still scaffold → 0.7.0 (kernel-gated, see EV1-stream) |
| U8 | **Genuinely missing in the SDK** — custom-component registration (plugin), per-role field visibility (RLS-aware), i18n labels, icon-set abstraction | SDK + codegen-ts | large | SDK-led |

> **Recommendation:** highest return for least motion is **U1** (wire ui-kit) + **U2** (universal
> lists) — the theme already exists tokenized, and lists already know more than they show
> (sort/filter are half-there). Together: re-skin the whole UI via one set of CSS tokens without
> touching generated code, and get lists with real column types — inventing nothing in the SDK.
> **U7's kernel blocker (K2) is now cleared** — the SSE transport landed (kernel 0.10, ADR-043) and the
> emitter ships it (Slice 1 #104 + Slice 2 #106); the **entity-level** remainder was generator-side and
> shipped (#125). The **per-action** path is kernel-gated again (2026-07-02 finding): the kernel
> stream-route table is exact-path only — no `{id}` template match (W7 #224 covers `route(...)` only) —
> so the emitted `streamRoute(POST, "<base>/{id}/actions/…")` cannot match a concrete request. Template
> matching on the stream table is filed as a kernel ask (v0.11 plan); see **EV1-stream** for sequencing.
> U6/U8 have SDK halves owned in `exeris-sdk`.

### Presentation views (`@View`) — first slice (NEW, 2026-06-28)

> The framework-neutral presentation IR (`@View` / `ViewMetadata`, SDK [RFC-2026-06-25](https://github.com/exeris-systems/exeris-sdk/blob/main/docs/rfc/RFC-2026-06-25-presentation-front-model.md), ACCEPTED) shipped **reserved** in the SDK with generation **gated** on (1) the Angular 22 emitter being authored in tooling and (2) a page/composition corpus. This entry **opens condition (1)**.

- [~] **`@View` → Angular 22 signal-first page emitter — first slice DONE (2026-06-28); full emitter gated.**
      Shape fixed in **[RFC-2026-06-28 — Presentation View Emitter (tooling)](docs/rfc/RFC-2026-06-28-presentation-view-emitter-tooling.md)** (DRAFT, sibling to the SSE emitter RFC-2026-06-22; the RFC the SDK RFC's build gate names).
      **Processor (DONE):** `ExerisDomainProcessor` extracts `@View` types via the RFC-fixed **class-structure-derived walk** (`@Region` members in declaration order → regions; a region class's `@Block`+`@Bind` members → components; nested block classes → recursive `children`; path-scoped cycle guard) into `view_<Name>.json` — app-wide, parallel to `DomainMetadata`, mirroring the `capability_*.json` precedent. Covered by `ViewExtractionTests`.
      **codegen-ts (DONE):** a `ViewMetadataSchema` (recursive, mirrors the SDK records), `view_*.json` discovery in `index.ts` (mirrors `enum_*`), and a `ViewGenerator` (`generators/angular/view-gen.ts`) emitting one **standalone, OnPush, signal-first** component per view under `pages/<kebab>.component.ts` + a lazy route. `BlockType`→element mapping (HERO/CARD/GRID/LIST/CONTAINER/RICH_TEXT/NAV/IMAGE/SLOT/CUSTOM/FORM), ui-kit token utilities (U1). Bindings honoured: `STATIC`/`NONE` (authored), `ENTITY` (`inject(<Ref>Service)` + signal read), `ACTION` (click handler stub). Route assembly threads views into `app.routes.ts` (PAGE-first default redirect + sidebar links). Verified end-to-end (real CLI on a `view_*.json` → faithful component).
      **Inert-honesty:** `@View` is consumed via the Java∪TS union (the codegen-ts ViewGenerator), so it is **not** registered in `INERT_ANNOTATIONS` — the processor extraction + the generator land together (the strict test asserts `@View` is not flagged).
      **Gated / follow-ups (the full emitter):** **G1** parameterised/relational binding (the corpus's defining "X of the current Y" — currently `expression` is a TODO passthrough) · **G2** `STREAM` source (pairs with ADR-044) · **G3** mesh binding (T12) · **G6** token/theme binding · leaf-field `FORM` emission ([ADR-047 — the `@UI`→`@View` leaf-facet migration](docs/adr/ADR-047-view-leaf-field-facet-and-ui-subsumption.md)) · the `@UI`→`@View` unification. Build of the *full* emitter stays gated on the Headless CMS SKU corpus (RFC condition 2); a downstream dog-food app's view-IR corpus is the early validating stand-in.
- [x] **`@View` STATIC misdiagnosis — shipped 0.9.0 (2026-09-26).** view-gen classified bindings
      by attribute: any `expression` → `TODO(@View G1)`, any `language` → `TODO(@View G2) STREAM`,
      whatever the source. Now by source: STATIC/NONE carrying `ref`/`path`/`expression`/`language`
      emits a wrong-attribute comment pointing at `@Block(props)` (`ref` exempt on a SLOT block,
      where it names the slot), and the processor warns at the `@Bind`; an expression on a data
      source keeps the G1 marker, with its language. The language-keyed G2 branch is deleted —
      `BindSource` has no STREAM constant, so G2 has nothing to emit until the SDK record changes.
      G1/G2 themselves unchanged.

### Events & event sourcing

> Grounded in a kernel-side audit (2026-06-16). The open-core kernel already ships a **mature
> transactional-outbox pipeline** with **two swappable broker backends behind one Core port**
> (`OutboxBrokerPort`; impls `KafkaEventBrokerPort` + `CommunityEventBusOutboxBrokerPort`, **both
> open-core** in `exeris-kernel`, selected at bootstrap). The "Kafka vs internal" choice the founder
> recalls is real, but it is a **kernel bootstrap concern, already swappable** — not something codegen
> branches on.

- [x] **EV1 — `@DomainEvent` payload realization (codec-resolved, ships real data).**
      `KernelEventGenerator` emits a per-entity `*EventPublisher` whose
      `publish<Event>(UUID streamId)` calls `eventEngine.bus().publish(descriptor, …)` with
      `FLAG_PERSISTENT`, so events flow through the kernel's transactional outbox transparently.
      **Swappability is already solved and must stay codegen-invisible:** generated code binds to the
      backend-agnostic EventEngine SPI and **never names Kafka** — the broker is chosen below the SPI at
      bootstrap. A Kafka-specific (or RabbitMQ-specific) generator would violate single-target discipline
      (hard-constraint #1); do **not** add one.
      **DONE (#123, [ADR-046](docs/adr/ADR-046.link.md)):** the payload is no longer
      `EventPayload.empty()` — the generator emits **codec-resolved field-projection** into the payload,
      honouring `@DomainEvent.includeFields/excludeFields/includeComputed/sensitiveFields`.
      **DONE (topic, [ADR-050](docs/adr/ADR-050.link.md)):** `@DomainEvent.topic` now has a kernel
      counterpart — the generator lands it on the per-type `EventTypeSpec` via
      `ofPersistent(name, ordinal, topic)` (binding-agnostic; broker bindings honour it, the in-memory bus
      treats it as advisory), so it is no longer dropped to a Javadoc-only reference. The remaining knobs
      with no kernel counterpart (partitionKey, schema/Avro, headers, exchange/routingKey, retention)
      stay inert — `-Aexeris.strict` (**T11**) is the right surface to flag them, once each is verified
      per-attribute against the union of Java+TS emitters.

- [~] **EV1-stream — replace the SSE keep-alive scaffold with a real `@DomainEvent` → `StreamEvent`
      projection.** ADR-043/044 Slice 1 (entity-level `@ExerisDomain(realTimeApi)`, #104) and Slice 2
      (per-action `@Action(streaming)`, #106) ship the streaming **transport** end-to-end — the kernel
      `HttpStreamHandler` + `streamRoute` (Java) and the `EventSource` / RxJS-over-fetch clients (TS).
      ADR-044 obligation 3 names the `@DomainEvent` bus as the producer seam.
      **DONE — entity-level (Slice 1, #125):** `KernelStreamHandlerGenerator` now emits a real producer
      (`KernelStreamScaffold.eventProducerScaffold(...)`) — a long-lived subscription to the entity's
      `@DomainEvent` bus that projects each event into `StreamEvent` (reusing the **EV1** codec-resolved
      payload), with a bounded drop-on-full hand-off queue; it falls back to the keep-alive scaffold only
      when the entity declares no `@DomainEvent`. The TS clients already parse NAMED SSE frames, so named
      domain events flow with **no client reshape** (strong-default #4 parity holds for free).
      Per-action driver: done in J4-1 (#360); the GET **spectate** route is J4-2 (`EventSource` is
      GET-only).
      **Re-gated on the kernel (2026-07-02):** the kernel stream-route table is exact-path only
      (`HttpRouter.Builder.streamRoute` documents "exact request path"; W7 #224 added `{id}` template
      matching to `route(...)` only), so the emitted per-action
      `streamRoute(POST, "<base>/{id}/actions/<kebab>")` can never match a concrete request — the route
      404s on a real boot (same defect class as T20/T23: advertised-but-dead). Stream-route template
      matching was filed as a kernel ask and shipped in kernel 0.11. The per-action slice is 0.10.0 (see
      the 2026-10-02 note below).
      Pairs with `@Projection` as the natural event→DTO shape. **Closes U7** on the entity-level path.
      **Measured 2026-10-02 — moved to 0.10.0 with an ADR-044 amendment.** `POST <base>/{id}/actions/<kebab>`
      for an `@Action(streaming = true)` never runs the action: `KernelHandlerGenerator` skips
      streaming actions for respond-once dispatch, and the per-action handler emits only
      `keepAliveScaffold(...)`, so the call changes nothing in the domain. The action→event link the
      driver needs already exists — an `ACTION`-triggered `@DomainEvent` names its action in
      `actionName`, which `KernelHandlerGenerator.triggered(...)` reads — so no SDK widening is owed.
      0.9.0 ships an always-on processor warning on each streaming action and states the fact in the
      emitted handler. Open questions for the amendment:
      (1) invoke-then-stream semantics and the completion rule — when the stream closes after the
      action has run; (2) the in-stream error frame shape when the action fails after the response
      head is written; (3) frame naming — `streamEventType` against the `@DomainEvent` names the
      action triggers; (4) `EventDescriptor` carries no correlation id, so frames from concurrent
      invocations on the same aggregate interleave on a bus subscription; (5) obligation 4 says no
      heap-queue buffering, while the shipped entity-level producer hands off through a bounded
      `ArrayBlockingQueue` — the amendment either admits a bounded drop-on-full queue or the
      per-action driver avoids one; (6) tenant isolation (**T59**) — no stream handler carries the
      tenant guard and `EventDescriptor` carries no isolation key, so the entity-level producer
      forwards every tenant's events; 0.9.0 refuses `realTimeApi` on a tenant-partitioned entity
      (`EXT-PROC-1014`) until the amendment settles the guard and the key.
      **Answered in ADR-044 Amendment 2 (founder, 2026-10-08):** all eight questions of
      the [0.10.0 release plan](https://github.com/exeris-systems/exeris-tooling/blob/e0265c0d405b88190c279deb217812d9fda75e71/docs/0.10.0-release-plan.md), with four items left open for the implementation PRs.
      Implementation order: J4-1 (driver, guard, RLS load, stream-id filter), J4-2 (the
      `GET {base}/{id}/stream` route), S4 (TS clients).
      **J4-1 implemented:** `KernelActionStreamHandlerGenerator` runs the action and streams its
      `ACTION`-triggered events, filtered on the row id, closing on completion or at
      `STREAM_DEADLINE_MILLIS`; refusals are `stream-error` frames; `EXT-PROC-1107` is retired and
      reserved frame names are refused (`EXT-PROC-1016`, `EXT-PROC-1017`). No result frame until
      exeris-sdk#191 fills `ActionMetadata.resultType`.
      **J4-2 implemented:** `realTimeApi` also emits `GET {base}/{id}/stream`
      (`KernelSpectateStreamHandlerGenerator`): one row's events, filtered on the row id, with a
      keep-alive and no deadline; described in the emitted OpenAPI. `message`, `open` and `error`
      join the reserved frame names. S4 emits the TS spectate client of a `GLOBAL` entity (#384) and
      the per-action TS clients of tenant-partitioned entities (#385). Open: the tenant-partitioned
      live view and spectate route (T53, exeris-kernel#600).

- [ ] **EV2 — `@EventSourced` aggregate generator — log substrate delivered (kernel 0.10, ADR-049);
      aggregate surface still missing.** No generator emits event-sourced aggregates today; **T11 strict
      mode surfaces `@EventSourced` as inert** (extracted into the JSON, consumed by nobody — and
      SOURCE-retained, so no runtime reader either).
      *Delivered by kernel 0.10 (ADR-049):* the log-level seam is real now —
      `EventStreamAppender.append(streamId, expectedVersion, descriptor, payload)` (fail-closed
      `EX-EVENT-6008` on version conflict, `ANY_VERSION` opt-out) + `EventStreamReader.replayFromVersion`
      with contractually ascending replay, **implemented and bound on two Community bindings**
      (JDBC/Postgres + Kafka, both TCK'd), resolvable via
      `KernelProviders.eventStreamAppender()/eventStreamReader()`.
      *Still missing at the aggregate level:* no `EventSourcedAggregate` base class, no snapshot store,
      no typed read surface (`EventStream` yields raw `EventPayload` bytes; decode-side codec wiring is
      deferred per ADR-046), and the Kafka binding's OCC is single-writer best-effort (strict OCC =
      JDBC binding only). Codegen emitted today would have to hand-roll load-fold-rehydrate +
      snapshotting against raw bytes.
      *Sequencing for 1.0.0:* (1) ~~kernel implements + binds the aggregate-event-store SPI~~ — **done
      at the log level (0.10, ADR-049)**; whether the aggregate-level remainder (base class / snapshot
      store / typed read) is kernel-owned or codegen-emitted is exactly the step-2 question; (2) an
      RFC/ADR fixes the codegen target shape — **now actionable** (touches the processor↔generator
      contract and the kernel-target surface → ADR-triggering per this repo's CLAUDE.md); (3) build
      `KernelEventSourcedGenerator` and **delete the `@EventSourced` entry from `INERT_ANNOTATIONS`**
      in the processor in the same change. Until (3), the strict-mode warning is the honest signal.

### Build & DX — tooling-owned halves

> The full D1–D3 findings are DX-tracked; the parts with a tooling fix are captured here.

- [x] **D1 — `requireJavaVersion` enforcer + README up-front. DONE (0.6.0).** `exeris-codegen-maven-plugin`
      classes are class v70 and load into Maven's JVM, so on JDK 21/25 the build dies at *plugin load*
      with an opaque classworlds `UnsupportedClassVersionError` realm dump — before
      `maven.compiler.release` matters.
      *Done (0.6.0):* root-POM `maven-enforcer` execution (`requireJavaVersion [26,27)` — exactly 26,
      preview compilation rejects a non-current release — plus `requireMavenVersion [3.9,)`), failing
      with one clear line at `validate`; README **Requirements** section moved up-front and rewritten
      ("Maven on JDK 26 — exactly", Node floors for generator vs generated app, released-pin resolution
      via GitHub Packages or the `v0.8.0` / 0.10.0 release tags).
      *Superseded in 0.7.0 by UP1:* the range widened to `[25,)` and the plugin's classes are v69. The
      failure mode D1 exists to catch is unchanged — only the floor moved, and it moved down.

- [x] **D2 — Document the two-pass first build.** *Done in #253: the README quick start documents both passes.* The processor writes
      `target/classes/exeris-metadata/*.json` during `compile`, which runs *after* the plugin's
      `generate-sources`, so a from-scratch build needs two passes (already noted in `GenerateMojo`;
      `build.sh` encodes it). Worth a line in the plugin quick-start / an archetype.

- [x] **D3 — Document the committed-L1 expectation for hand-written glue.** *Done: README quick
      start, "Commit the generated tree once your own code depends on it".* A hand-written class that
      `extends` a generated `*SagaFlow` references generated types that only exist *after* generation,
      so `rm -rf src/main/generated && mvn compile` fails on the first pass. Committed-L1 resolves it;
      `exeris:detach` (L2) makes it moot.
      *Update:* document that "delete and regenerate from scratch" is not a safe loop once glue exists,
      until detach lands.

- [x] **D4 — Stable diagnostic IDs. Inbound ask from `exeris-ai-bridge` 0.7.0** (its `build:explain_diagnostic`
      tool; recorded in that repo's cross-repo asks table). *Shipped (0.9.0),
      [ADR-095](docs/adr/ADR-095-stable-diagnostic-identifiers.md).* One registry,
      `eu.exeris.tooling.diagnostics.DiagnosticId`, in a new zero-dependency artefact
      `eu.exeris.tooling:exeris-diagnostics` (`java.lang` only, no service file), holds 43 identifiers:
      25 `EXT-PROC-1xxx` for the processor, 13 `EXT-PLUG-2xxx` for the four plugin goals and 5
      `EXT-GEN-3xxx` for the code-generation pipeline (`CodegenPipeline`'s `System.Logger` warnings
      and the `CodegenMain` command line). `TS` and the 4xxx block are reserved for the TypeScript
      emitter. Every message prints as `[Exeris] EXT-…-NNNN: <text>`, found anywhere in a line by
      `\[Exeris\] (EXT-[A-Z]+-\d{4}): ` (Maven puts `[ERROR] Failed to execute goal …: ` ahead of it).
      The processor, `exeris-codegen-java` and the plugin each depend on `exeris-diagnostics`; the
      processor's permitted dependency set names it. The processor's `note` / `warning` / `error` /
      `reportProcessingFailure` take a required `DiagnosticId` and reach `Messager` through one
      method, so a diagnostic without an identifier does not compile, and a test fails if a
      `printMessage` call appears anywhere else. Plugin pass-through messages keep the wrapped
      exception's text after the identifier; I/O failures end with the cause. `DiagnosticIdTest` pins
      every value, the format, the uniqueness, the reserved `TS` block and the match with the
      reference table in [`docs/diagnostics.md`](docs/diagnostics.md), retired identifiers included.
      Owed: the `ADR-095.link.md` stub in `exeris-ai-bridge`, whose `build-explain_diagnostic` moves
      from text anchors to the identifier.
      Original finding below.

      Processor diagnostics were prefixed free text: one `[Exeris] ` prefix constant in
      `ExerisDomainProcessor` was applied at **all 9** `Messager.printMessage` sites, so a consumer
      could tell an Exeris diagnostic apart from a plain
      `javac` one, but not *which* one. The kernel's `KernelErrorCodes` single-source-of-truth
      is the precedent to copy. Without IDs the bridge tool degrades to substring matching on message text
      that no gate holds stable, and every message reworded here silently breaks it.
      *Two corrections to the ask as stated, measured 2026-08-26:*
      **(a) 9 sites is not 9 diagnostics.** Six sites carry one message each (`tenantScoped` deprecation,
      the T29 `UNIVERSE` refusal, unknown `@Validation.validateOn`, deprecated `@Validation` attribute, and
      the two `-Aexeris.strict` inert warnings). The other three are the helpers `note` / `error` /
      `reportProcessingFailure`, which fan out to 11 / 5 / 5 call sites. The error+warning path therefore
      needs ~16 identifiers, not 9 — and giving those three helpers a required ID parameter is what forces
      each call site to name one, so the count is the design input, not a detail.
      **(b) The prefix covers the `javac` half only.** `exeris-codegen-maven-plugin` raises 14 further
      user-facing diagnostics (`VerifyCapabilitiesMojo`, `GenerateMojo`, `DetachMojo`) and **none** carries
      the prefix — several are bare `e.getMessage()` pass-throughs of a `CapabilityGraphException` or an
      ADR-055 Wall violation. A developer pasting "my build failed" is at least as likely to paste one of
      those as a processor warning, so scoping the registry to `ExerisDomainProcessor` would leave the more
      opaque half of the surface dark.
- [x] **D5 — half the `-Aexeris.strict` inert registry could never fire.** *Fixed 2026-08-27.* The audit
      is driven by `warnInertAttributes(...)` call sites, not by `INERT_ATTRIBUTES` itself, and only two
      call sites existed: `@Field` and `@ActionParam`. Two of the four registered entries —
      `@Action.path` and `@ExerisDomain.apiVersion` — were therefore unreachable. A strict build never
      reported either, and nothing noticed, because no test had ever asserted either warning. Both call
      sites are added. The gate against a repeat is a reachability test that sets all four registered
      attributes in one compilation unit and asserts four warnings by name, so an entry added without its
      call site fails there rather than going quiet; the registry javadoc gains criterion (3) —
      *the annotation's extraction path must call `warnInertAttributes` with the same simple name* —
      alongside the two it already stated.

      Surfaced while pinning SDK 0.11.0 (UP3). `@Action.path` gained a default there, which made its
      registry note ("it has no default, so every author is required to write a path the server will not
      answer on") stale; writing the correction is what exposed that the warning carrying it could not
      fire. Worth naming as a class: this is D4's problem from the other end — D4 is about diagnostics a
      consumer cannot identify, D5 about diagnostics a consumer never receives.
- [x] **D6 — D5 fixed the instance; the class is one registry wider.** *Shipped 2026-08-27.*
      `warnInertAnnotations` takes an `Element`, and the field and method traversals that already
      hosted the twin `warnInertAttributes` sweep now host this one too — in the *loops*, so a
      warning's reachability does not depend on whether `@Field` or `@Action` is also present. The
      gate is a second reachability test, over `INERT_ANNOTATIONS`: one fixture places all three
      registered annotations at their declared targets and asserts three warnings by name. Proven by
      deleting the two new call sites — exactly the three new tests fail, nothing else.

      `@Blob` (`FIELD`) and `@Schedule` (`METHOD`) are registered in the same change, which is what
      makes the two new sweeps non-vacuous: before them neither registry held an entry outside type
      level, so a gate written without them would have covered code nothing exercised. Registration
      is **not** extraction — nothing is written to the AST, so the ADR-042 lockstep stays unarmed
      and the `-io` reader owes nothing. What changes is that an author who writes either annotation
      and runs `-Aexeris.strict` is told it has no effect, instead of hearing nothing. Original
      finding below.

      **D6 — D5 fixed the instance; the class is one registry wider.** Opened 2026-08-27, from a
      kernel-side reading of the `@Blob` disposition. The failure class D5 closed is *a registry whose
      entries are reachable only through call sites, with no gate proving reachability*. There are
      **two** such registries and only one has a gate: D5's test is literally named "reaches every
      registered inert attribute" and asserts four `@X.y` warnings, all from `INERT_ATTRIBUTES`.
      `INERT_ANNOTATIONS` has no equivalent, and is correct today only because it holds a single entry
      (`@EventSourced`) that happens to be `@Target(TYPE)` — which is what `warnInertAnnotations`
      inspects, taking a `TypeElement` at both call sites. `@Blob` is `@Target(FIELD)` and `@Schedule`
      is `@Target(METHOD)`; either added today would be a dead entry.

      **This is due independently of whether `@Blob` extraction happens**, because the registry is
      currently right by accident rather than by construction. The work: extend criterion (3) and a
      reachability gate to `INERT_ANNOTATIONS`, and widen `warnInertAnnotations` from `TypeElement` to
      `Element`. That last part is cheap — `findAnnotation` already takes `Element`, and the
      per-element traversals already exist and already host the twin `warnInertAttributes` sweep, so
      no new traversal is added.

      **One placement trap, recorded before anyone hits it:** the field-level sweep belongs in the
      field *loop*, not inside `extractFieldMetadata`, which sits behind a `@Field` gate. A `@Blob`
      field with no `@Field` is a real shape — `@Blob` describes a byte carrier, not a column — and
      the loop's `else` branch already admits such a field to the AST via `FieldMetadata.simple(...)`.
      Gating the sweep on `@Field` would inherit somebody else's condition, which is D5 again, shifted
      by one call.
- [x] **D7 — a write against a row that is not there answers 404 (ADR-076).** Shipped 0.8.0. What
      the finding named — an emitted test asserting `204` where production answers `500` — turned
      out to be one of *three* answers the emitted app gave to one question, and fixing only the
      double would have made the test agree with a wrong handler. The measured spread:
      `KernelRepositoryGenerator` threw `RuntimeException("<Entity> not found: " + id)`, so the fact
      existed as a message substring; `KernelHandlerGenerator#appendServerErrorCatch` closed every
      route with one `catch (RuntimeException)` → **500**; `OpenApiPathsBuilder#buildResponses`
      declared **404** on every operation and **500** on none; the emitted handler test asserted
      **204**. Meanwhile `GET /{id}` and every action route already answered **404** for the same
      fact, so the resource's by-id surface disagreed with itself.

      The fix is the smallest thing a `catch` can act on: a type. `KernelErrorGenerator` emits
      `<Entity>NotFoundException` per entity and `<Entity>VersionConflictException` for a versioned
      one, into the generated repository package — per entity because a shared type would live under
      `basePackage`, which a per-domain emitter cannot resolve (it is a pipeline input, explicit or
      auto-detected), and in the *repository* package because the domain package is the consumer's
      own and `OrderNotFoundException` is a name they may already have written there. `DELETE` and
      an unversioned `PUT` answer `404`; a versioned `PUT` and every action route answer `409`,
      because the update matches on `id` **and** version in one statement and `409` is true of both
      outcomes where `404` would lie about one. The spec now declares `500` everywhere and `409`
      where it can occur. The stub service gained `rowExists`, so the emitted test says which side
      of the branch it is on.

      Perturbation found a defect in the *new tests* before it found anything else: a
      `containsSubsequence` over the whole emitted file matched catch clauses belonging to a
      different handler method, so deleting the delete route's catch still passed. Rewritten as
      contiguous indentation-normalised blocks. Two follow-ups fell out and are recorded as **D8**.
      Original finding below.

      **D7 — the emitted handler test asserts a delete status production does not give.** Found
      2026-08-27 while checking a review challenge on T48, and it is the same class as the
      stub-service `id` gap that T48 itself closed. The emitted `<Entity>HandlerTest`'s
      `Stub<Entity>Service.delete` records the id and returns; the real service delegates to
      `deleteById`, which **throws** when `rowsAffected == 0`
      (`KernelRepositoryGenerator#buildDeleteById`). So the emitted `handleDelete` test deletes an id
      the stub has never seen and asserts `204`, while the same call against a real repository
      answers `500`. The test is not wrong about the handler's routing — that is what it is for — but
      it is the only place a reader can look for "what does DELETE do on an unknown id", and it
      answers the opposite of production.

      Two things to settle in the slice, not here: whether the double should track existence and
      throw (making the emitted test assert 500, which documents the real behaviour), and whether a
      `DELETE` on an absent id **should** be a 500 at all — an idempotent-delete endpoint answering
      `404`, or `204`, are both defensible, and the current answer was never chosen so much as
      inherited from a `rowsAffected == 0` guard written for a different reason.
- [x] **D8 — the emitted OpenAPI promises an authentication the emitted app does not have
      (ADR-079).** Shipped 0.8.0. The `grep` that found it — no emitter answers `401` — is not by
      itself proof, because in this architecture the *kernel* answers `401`, not the handler. So the
      claim was measured against kernel 0.11, and the measurement is what settled both open
      questions. `CommunityHttpRequestProcessor` reads `HttpKernelProviders.httpRoutePolicy()`, an
      `Optional` over a `ScopedValue` the application binds; with nothing bound the dispatcher
      resolves every route to `RouteRequirement.permitAll()` ("an application that declares nothing
      carries no edge authorization at all"), and a `PERMIT_ALL` route is admitted **without running
      the `SecurityInterceptor`** — no token read, no `PRINCIPAL_CONTEXT`, and the `401` the
      dispatcher can otherwise write is unreachable. No emitter binds `HTTP_ROUTE_POLICY`; the
      emitted `Application` binds exactly one HTTP slot, `HTTP_SERVER_HANDLER`.

      **Removed, not gated**, because gating fails twice: the declaration exists but is inert
      end-to-end (corrected 2026-08-28 — the first write-up said no declaration existed, having
      searched annotation *type* names and missed attributes: `@ExerisDomain` and `@Action` both
      carry `roles` and `permissions`, `DomainMetadata` has fields for them, and the processor
      extracts neither, so every one of those lists is empty in every build), and the one case that
      looked like it justified a gate — a tenant-partitioned entity, which truly cannot serve
      without a bound context — answers `500` from the tenant guard, not `401`. A gated claim would
      have named the wrong status for its own best case. The cheap half landed with it: response
      sets are now per route (`GET` collection `200/500`; `POST` `201/400/500`; by-id `GET`,
      unversioned `PUT`, `DELETE` `…/400/404/500`; versioned `PUT` `200/400/409/500`, agreeing with
      ADR-076's emitted catch instead of declaring both). Carried in the same change: the emitted
      tenant-guard message told the consumer to "install the kernel SecurityInterceptor ahead of
      this router", inoperative at 0.11 — the interceptor is already in the dispatcher and runs only
      for a route that demands identity. Two follow-ups recorded as **T53** (was T51) and **D9**.
      Original finding below.

      **D8 — the emitted OpenAPI promises an authentication the emitted app does not have.** Found
      2026-08-27 while auditing `buildResponses` for D7, and left out of ADR-076 deliberately: it is
      the same *family* of defect — a spec claiming what no emitted code can do — but it is a claim
      about authentication rather than about write rejection, and merging them would have made
      ADR-076 decide something it never measured.

      `OpenApiSecurityBuilder.buildSecurity` attaches a `bearerAuth` requirement to **every**
      operation of **every** entity, unconditionally, and `buildSecuritySchemes` describes it as
      JWT bearer. `grep -rn UNAUTHORIZED exeris-codegen-java/src/main/java/` returns nothing: no
      emitter answers `401`, and no emitter enforces any scheme. So a consumer who hands the spec to
      a client generator, or to a reviewer, gets an API that documents authentication it does not
      perform — the most consequential shape of the "spec over-promises" defect, because the reader
      most likely to trust it is the one deciding whether the endpoint is safe to expose.

      Second, smaller half: `buildResponses` puts `404` on routes that have no id to miss — the
      collection `GET` and the create `POST`. Harmless next to the first half, same root cause (one
      response set for every operation shape), and worth fixing in the same pass.

      Two things to settle in the slice: whether the security block should be **removed** until an
      auth story exists, or **gated** on something the author declares (there is no annotation for
      it today — which is itself the answer to whether it can be gated); and whether the response
      set should become per-operation-accurate while it is being touched, which is the cheap half.

- [x] **D9 — the emitted OpenAPI document is mostly `null`.** Shipped 0.8.0. Measured before
      touching anything: one entity with two fields, one action and `versioned` emitted **1664
      lines, 1479 of them `: null`** — 89% of the document. The one-line `NON_NULL` fix the finding
      predicted works for those, and is not enough: `exampleSetFlag` survives it. That field is
      swagger-model bookkeeping, not an OpenAPI field, and the 3.1 schema's
      `unevaluatedProperties: false` rejects it — so the hand-configured mapper was emitting an
      invalid document, not merely a noisy one. The fix is to stop hand-configuring: swagger ships
      `Yaml31.mapper()` for exactly this model, and it drops both. 1664 → 167 lines, and array
      indentation moves to swagger's canonical style, which is a visible diff in every regenerated
      spec.

      The gate is a **round-trip**, not a text assertion: dropping fields from the writer is only
      safe if the reader still gets a whole document, so the emitted YAML is parsed back with
      `OpenAPIV3Parser` and asserted to yield zero messages with its paths and schemas intact.
      `swagger-core` and `swagger-models` are now declared rather than used as swagger-parser
      transitives — this module imports their types directly, and an undeclared compile dependency
      breaks the moment a transitive is reshuffled. No ADR: the document's *content* is unchanged
      and the round-trip proves it; what changed is the serializer. Original finding below.

      **D9 — the emitted OpenAPI document is mostly `null`.** Found 2026-08-28 while asserting on
      the emitted YAML for D8. `OpenApiGenerator`'s YAML mapper writes every unset field of the
      swagger model: a single-entity spec carries `termsOfService: null`, `contact: null`,
      `externalDocs: null`, `security: null`, and per-operation `callbacks: null`, `deprecated: null`,
      `servers: null`, plus roughly thirty `null` keys inside every schema (`multipleOf`,
      `exclusiveMaximum`, `uniqueItems`, …). The document is valid YAML and parses, so nothing has
      broken; what it costs is a spec no human reads by choice and a diff nobody can review. The
      fix is one mapper configuration (`setSerializationInclusion(NON_NULL)`), which makes it a
      one-line change with a large emitted-output diff — hence a slice of its own rather than a
      rider on D8. Worth checking while there: whether the emitted spec is byte-identical across
      runs once the nulls are gone, and whether any downstream consumer (the TS client, a
      generator a user points at it) reads a field that is currently emitted as explicit `null`.

- [ ] **T53 — five layers of an authorization story, none of them joined.** *Scheduled: 0.10.0.*
      Split out of D8, then
      re-measured on 2026-08-28 because D8's own account of it was wrong. *Renumbered from T51 on
      2026-09-01: the log had already minted T51 and T52, and the reconciliation rule below says
      tooling does not renumber somebody else's evidence — so ours is the one that moves.* The declaration is not
      missing; almost everything else is. What exists, and what each layer actually does:

      | Layer | State |
      |---|---|
      | `@ExerisDomain(roles, permissions)`, `@Action(roles, permissions)` | declared in the SDK, with Javadoc saying "**declared but not extracted**" (kernel v0.11, ADR-061) |
      | `DomainMetadata.roles/permissions`, `ActionMetadata.permissions`, and the TS Zod schema | fields exist, `@JsonProperty` and all — always empty |
      | processor extraction | **absent**: `grep -rn "roles\|permissions" exeris-processor/src/main` returns nothing |
      | `-Aexeris.strict` completeness audit | **silent** — no `INERT_ATTRIBUTES` entry, so an author sets a permission and is told nothing (fixed alongside this entry) |
      | backend enforcement | nothing binds `HTTP_ROUTE_POLICY`, so every emitted route is `PERMIT_ALL` (ADR-079) |
      | a generator that reads it | **none** — no generator reads `ActionMetadata.permissions` (the unwired `dsl` package that copied it into a `.meta.json` read by nothing was deleted 2026-10-02). Closing the extraction alone would still produce no effect |
      | frontend enforcement | `guard-gen` emits `canView<Entity>` etc. checking `auth.hasPermission(<ENTITY>_PERMISSIONS.READ)` against **invented** constant names, and `app-structure-gen` attaches them to **no route** |

      The last row is the sharpest: the generated frontend guards on permissions the generated
      backend does not check and the author did not declare, and then does not install the guards.

      **The vocabulary question is already settled upstream, and not by us.** The kernel's
      `RouteRequirement` decides on **scopes** (`PERMIT_ALL` / `AUTHENTICATED` / `ANY_SCOPE` /
      `ALL_SCOPES`); `RouteAuthorizationEnforcer` consults `PrincipalContext.scopes()` and never
      `roles()`. The SDK's Javadoc rules out mapping `roles` onto scopes by a `ROLE_x` convention —
      it would stand up a second, silently diverging authority model at the edge — and points roles
      at the kernel's method-level `@RequiresRole` (kernel ADR-014, its own build-config processor)
      instead. So **`permissions` is the half with a destination** and `roles` is deliberately not.

      What is left for us is a design with real forks, hence an RFC before an ADR: how a path
      template matches the concrete path the dispatcher passes; what an *undeclared* route gets
      (today's `PERMIT_ALL`, or `HttpRoutePolicy.unmatched()`'s `AUTHENTICATED`, which would lock
      down every route of every existing app); whether an entity's permissions are `ANY_SCOPE` or
      `ALL_SCOPES`; how `@Action` permissions compose with the entity's; where the policy binds,
      given that `HTTP_ROUTE_POLICY` is a `ScopedValue` bound around boot and ADR-070's
      `RuntimeComponents` reaches neither; and what the FE guards should read once the names are
      declared rather than invented. Restoring ADR-079's security block is the last step, not the
      first.

      **Decided 2026-10-08:** RFC-2026-10-08 accepted as
      [ADR-105](docs/adr/ADR-105-generated-route-policy-emission.md);
      implementation J3-1 to J3-4.

      *Landed:* J3-2 (#369), the seam: the generated `Application` binds `HTTP_ROUTE_POLICY` through
      `routePolicy()`, `applicationPolicy()` and `unmatchedRoutes()`, and a generated
      `GeneratedRoutePolicy` abstains on every route. Behaviour is unchanged. Extraction, the table,
      the conformance test, the TypeScript guards and the OpenAPI security block remain.

- [ ] **D10 — the TS side has a bearer-token code path that reaches no emitted output.**
      *Scheduled: 0.10.0, with T53.* Surfaced by
      the review of the D8 PR and verified: `KernelStrategy.getDefaultHeaders`
      (`exeris-codegen-ts/src/core/backend-strategy.ts:231`) sets
      `` headers['Authorization'] = `Bearer ${context.accessToken}` `` at `:251`, and the method is
      declared on the `BackendStrategy` interface at `:111` — but its only caller in the repository
      is its own spec (`test/core/backend-strategy.spec.ts`). No `*-gen.ts` generator invokes it, so
      no emitted Angular service ever sends the header. It is the same defect ADR-079 removed from
      the OpenAPI document, in the other emitter: a code path that describes an authentication the
      generated app does not perform, kept honest only by a test that calls it directly. The
      question the slice settles is which way it resolves — delete it as dead (the `@Retention`-style
      argument: nothing reads it, so it has no effect), or wire it, which is a T53 question because
      a header is worth sending only once a route requires one. Related to the standing
      "emitters wired by nobody" pattern; do not fix it in isolation from T53.
      **Decided 2026-10-08:** RFC-2026-10-08 accepted as
      [ADR-105](docs/adr/ADR-105-generated-route-policy-emission.md);
      implementation J3-1 to J3-4.
      *Landed (S3, obligation 23):* `getDefaultHeaders` is deleted. An emitted `HttpInterceptorFn`
      (`core/auth.interceptor.ts`) sends `AuthService.token()` and `app.config.ts` registers it,
      both only when a route-requirement row demands identity (`demandsIdentity`,
      `core/route-requirements.ts`). The TS side derives no row until J3-3 extracts declared access,
      so no output changes; `route-policy-parity.spec.ts` holds the derived rows to
      `contract/route-policy.json`.

- [x] **D11 — three Handlebars templates and the `templatesDir` config option are wired to nothing.**
      Shipped 0.8.0, deleted rather than wired. The measurement made the choice easy: nothing calls
      `Handlebars.compile` anywhere in the package, so the three `.hbs` files were never rendered by
      anything, and the four helpers `service-gen` registered at module load existed for templates
      that no code loads. The templates had also drifted — the list template still emitted the
      pre-T40 `{{entityName}}Filter` — which is what a parallel implementation nobody runs always
      does.

      Removed with them: `resolveTemplatesPath` (no callers), the `templatesDir` config key (read
      only by that function), the `handlebars` runtime dependency, and the two test blocks that
      existed to cover the dead code — one of which said so in its own comment ("the inline renderer
      doesn't invoke them today"). Emitted output is byte-identical; the schema strips unknown keys,
      so a consumer config that still sets `templatesDir` keeps building, exactly as silently as it
      did when the key existed and did nothing.

      One consequence worth recording, because it looks like a coverage dodge and is not: deleting
      well-covered dead code *lowered* `service-gen.ts` branch coverage below its gate, since the
      file's remaining uncovered arms became a larger share. Two real tests closed it — a
      fully-qualified known Java type and a PascalCase domain type with no enum suffix, both of
      which must **not** produce an enum import. The one arm still uncovered is unreachable while
      every non-primitive entry in `KNOWN_JAVA_TYPES` carries both its simple name and its FQN; it
      now carries a comment saying so, rather than inviting the next reader to write a test that
      cannot pass. Original finding below.

      **D11 — three Handlebars templates and the `templatesDir` config option are wired to nothing.**
      Found 2026-08-28 while tracing the T40 barrel failure. `src/templates/angular/` holds
      `entity.service.ts.hbs`, `form.component.ts.hbs` and `list.component.ts.hbs` — a second,
      parallel implementation of three generators — and `config.ts` exposes `templatesDir` plus
      `resolveTemplatesPath` to locate them. `grep` for `.hbs` outside that directory returns
      nothing, and `resolveTemplatesPath` has **no callers**: the emitters build their output with
      `lines.push(...)`, and the templates have drifted from them (the list template still emits
      `{{entityName}}Filter`, which T40 has just corrected in the live path). The config option is
      the worse half — it invites a consumer to point at a template directory that nothing reads.
      Same family as the `generateDetails` / `generateSagas` / `generateEvents` flags and **D10**:
      code that describes a capability the pipeline does not have. Decide per artefact — delete, or
      wire and keep in step — but do not leave a documented knob attached to nothing.

---

## 0.8.0 — shipped

Cut 2026-09-01. The train's own entries carry the evidence; this is the close-out.

**What it was about.** Two defect classes, both found by looking rather than by being reported.
*Surface emitted and reachable by nobody* — three `codegen-ts` config flags that defaulted to `true`
and were read by nothing, a detail route the emitted list already linked to, an event bus with no
barrel path, a saga machine calling four URLs no layer of this stack serves. And *metadata declared
and carried by nobody* — a saga step dropped whenever it was repeated, a `@Saga.version` that always
reported 1, a graph edge list hardcoded empty while the generator consuming it was already written
and already compile-gated.

**Shipped:** T42 (peer types, ADR-048) · the `generateDetails` / `generateEvents` / `generateSagas`
wirings · T2 FE (the generated app tests itself, ADR-058) · C0 (strict mode audits the half it was
structurally blind to) · T43-follow-up (the allocator is captured where its binding is live) ·
T55 processor half · T56 · T57 · plus the CLI `--api-base` prefix fix.

**Two things the train taught, both recorded in the entries above.** A check that skips a pipeline
stage can invert its answer — "no emitter reads X" is not "X has no effect", and that mistake cost
three rounds on one attribute. And a green gate is not evidence until you know what it counted: this
train produced a `BUILD SUCCESS` on zero executed tests, a CI monitor reporting a previous commit's
results, and a line-number citation that expired between being measured and being written down.

**Not in it, and why:** everything gated on a final kernel or SDK `0.12.0` — neither exists yet.

## 0.9.0 — shipped

Release PR 2026-10-06; the tag and the Central and npm publication follow it (Versioning policy).
The train's own entries carry the evidence; this is the close-out.

**What it was about.** Catching up with kernel 0.12 and SDK 0.12, and making the first publication
on Maven Central something a consumer can build on without hand-writing a POM. Every Exeris
dependency is a final release on Central (B0): kernel `0.12.0`, SDK `0.12.0`.

**Shipped:**
- *Catch-up:* T6 (table names), the `@RouteAccess` refusal, `@Channel` reserved, S6, K9 (decorate
  and stream routes through `StreamRouteResolver`, ADR-070 Amendment 3), K6, `SUBSYSTEMS` derived
  from metadata, `FaultOrigin` read on body decode (ADR-083), and the 0.12 MIGRATION notes (#227).
- *Starter and publication:* `exeris-app-bom`, `exeris-app-parent` and `exeris-app-starter`
  (ADR-091) behind an invoker fixture; Maven Central release profile and tag-triggered workflow;
  `@exeris/codegen-ts` in lockstep and published to npmjs from the same tag.
- *Contracts:* stable diagnostic identifiers in `exeris-diagnostics` (D4, ADR-095); a write naming
  another tenant answers `400` (T36, ADR-090); `realTimeApi` on a tenant-partitioned entity is
  refused until stream events carry an isolation key (T59, ADR-044 Amendment 1); the list route
  pages, sorts and filters on the server in both emitters (ADR-096 and its two amendments).
- *Storage:* every field type the generator accepts saves, reads, finds, filters and sorts on
  PostgreSQL 16 (`PostgresTypeMatrixE2ETest`, opt-in), and the types it cannot store are refused
  with `EXT-GEN-3003` instead of emitting code that does not compile.
- *Cleanups:* the unreachable `dsl` package removed; unused test dependencies dropped; the emitted
  `Application` Javadoc names each requirement by coordinate and phase (T30, still open for builds
  not on the starter).

**Regenerating changes the output.** 0.9.0 carries breaking changes to both emitters: the Java
ones are recorded in MIGRATION's 0.9.0 sections under ADR-015 and in ADR-090, ADR-095 and ADR-096;
the TypeScript ones are the `since 0.9` entries of `exeris-codegen-ts/api/accepted-api-changes.json`
(ADR-092). A consumer regenerates and reads the MIGRATION 0.9.0 sections before upgrading.

**What the train taught, recorded in the entries above.** A green suite on H2 said nothing about
PostgreSQL: every string-bound typed column passed there and failed on the real engine, which only
an opt-in matrix against a real server showed. And a change to one emitter's contract is a change to
both: each list-route rule landed with the contract file both builds read, or it drifted within a day.

**Not in it, and why:** the EV1-stream per-action driver and T53 (authorization) are 0.10.0 scope;
`search`, range filters and multi-property sort are outside ADR-096; a stream isolation key needs a
kernel change first; CI does not yet run the PostgreSQL matrix.

## 0.10.0 — shipped

Release PR 2026-10-14; the tag and the Central and npm publication follow it (Versioning policy).
The train's own entries carry the evidence; this is the close-out.

**What it was about.** Compiling route authorization, making a streaming action run and stream its
events, removing what 0.9.0 deprecated, and making the `@View` pages exeris-web needs compile and
ship. It cuts on the `0.12.0` pins: neither kernel `0.13.0` nor SDK `0.13.0` is final on Central,
so every Exeris dependency is still kernel `0.12.0` and SDK `0.12.0`. From 0.10.0 every tooling
module is published as `eu.exeris:<artifactId>` (ADR-091 Amendment 4, ADR-095 Amendment 1).

**Shipped:**
- *Authorization, the seam (J3a):* the generated `Application` binds `HTTP_ROUTE_POLICY` through
  `routePolicy()`, `applicationPolicy()` and `unmatchedRoutes()`, and `GeneratedRoutePolicy`
  abstains everywhere (ADR-105); the bearer interceptor is emitted only when a route demands
  identity, and the guard generator emits no invented permission and no role bypass.
- *Streaming (ADR-044 Amendment 2):* a streaming action runs and streams the events it triggers
  (`EXT-PROC-1107` retired); a `realTimeApi` entity serves `GET {base}/{id}/stream`, and `message`,
  `open` and `error` are reserved frame names; the live view writes keep-alive frames; the TS
  spectate client of a `GLOBAL` entity, the per-action clients of tenant-partitioned entities and
  the consumer-supplied event-bus endpoint.
- *Keys and bodies:* `@ExerisDomain(primaryKeyField)` names a `UUID` key across both emitters
  (ADR-104); the create and update bodies follow the published schemas and leave every
  server-owned column as stored (ADR-090 Amendments 1 to 4).
- *Removals:* T6's default-table-change warning (`EXT-PROC-1104` retired); in `exeris-codegen-ts`,
  `restore()` (T58), the DTO `tenantId` of a tenant-partitioned entity with no `systemFields`
  block (T36) and the environments' `apiVersion` (T38).
- *`@View` pages (TS wave S6):* CUSTOM blocks with their props, LIST items as `<li>`, an optional
  `<h1>`, pages-only output into an existing app with manifest-owned rewrites, a views-only
  `init`, and opt-in SSG.
- *Debts and contracts:* `EXT-PROC-1015` (no key field), `EXT-PLUG-2004` (T30), `EXT-GEN-3104`
  (metadata load order), a golden OpenAPI document, the strict-audit registry keys resolved
  against the SDK, `@DomainEvent` in the strict audit (T11), and CRLF-preserving rewrites in
  `exeris-codegen-ts`.
- *Build and bridge:* Checkstyle, PMD, ArchUnit and the javadoc gate enforce on the tooling's own
  Java, and emitted Java compiles under `-Xlint:all` (J0); the generator catalogue and
  `eu.exeris:exeris-codegen-cli` (ADR-097); `eu.exeris:exeris-initializr` (ADR-091 Amendment 5);
  SonarCloud analysis from CI.

**Regenerating changes the output.** 0.10.0 carries breaking changes to both emitters, recorded in
MIGRATION's "0.10.0 train — regeneration deltas", which this release assembles from its fragments,
and, for the TypeScript emitter, in the `since 0.10` entries of
`exeris-codegen-ts/api/accepted-api-changes.json` (ADR-092). A consumer regenerates and reads that
section before upgrading.

**Found before the cut (#371, closed).** The end-to-end matrix booted the emitted application on
H2 and PostgreSQL and found four generator defects, each fixed in 0.10.0: a declared `Integer`
version (#399), the route policy's path without the query string and `HEAD` as `GET` (#395), an
absent `inCreate` / `inUpdate` read as `false` (#402), and a foreign-key violation answering `422`
or `409` (#403). Follow-ups it left open: #401 (the absent-flag rule, once a pinned SDK writes both
keys), #405 (the migration assembler accepts a link between fragments), #406 (accepted ADRs name
fragment paths the assembly deleted), #407 (generated-test coverage) and #408 (opt-in generated
integration tests).

**Not in it, and why:** the route policy's data half (J3-3, J3-4, S3's guards) waits on
exeris-sdk#161 in a final SDK 0.13, and moves to 0.11.0; the tenant guard on the entity-level live
view and the tenant-partitioned spectate route wait on an isolation key on `EventDescriptor`
(exeris-kernel#600), so `EXT-PROC-1014` stands; a per-action stream's result frame waits on
exeris-sdk#191; the `@PrimaryKey` marker (J5b), Track C, `@SagaTransition` and T48 slice C2 wait
on upstream releases; the mesh (T12 + T17) was the stretch wave; HERO's look waits on
`@exeris/ui-kit` 0.5.

## 0.11.0 — shipped

Release PR 2026-11-09; the tag and the Central and npm publication follow it (Versioning policy).
The train's own entries carry the evidence; this is the close-out.

**What it was about.** Bringing the annotations SDK 0.13 reads back to emitted output, binding
`exeris-sdk-tck` to the processor and closing every facet it checks, and closing the correctness,
coverage and hygiene debts of the 0.11.0 plan. It cuts on SDK `0.13.3` and kernel `0.13.1`, both
final on Maven Central (#447, #464, #496), so no Exeris dependency is a SNAPSHOT.

**Shipped:**
- *Extractions on the SDK 0.13 reader half (ADR-042):* the `@PrimaryKey` field marker (#461,
  ADR-104); `@GraphProperty`, `@UIGroup` and the 0.13 `GraphEdgeMetadata` (#462), with edge
  direction, weight, node properties and collection edges in the graph sync (#474, #495), and the
  graph sync registered at boot and called from the generated service (#511); `@QueryParam` (#464),
  `@NavMenu` and `@Tab` (#477); `ActionMetadata.resultType` (#472); saga trigger and compensation
  with the `@SagaStep` order checks (#475); `@Action.label` as the action's `displayName` (#467).
- *`@Blob` (ADR-108):* the extraction, the upload, download, `HEAD` and delete routes on the kernel
  blob store, `storage` among the required subsystems, and the TS file control (#479, #470).
- *Authorization, the data half (ADR-105 J3-3, J3-4, S3):* declared route access compiled into the
  generated route policy with `route-policy.json` and its conformance test (#478), bearer security
  in the OpenAPI document where a route demands an identity (#483, ADR-079), and the TS guards and
  the `fetch`-based stream client for such a route (#481).
- *Conformance kit:* the producer, reader and reader-parity bindings of `exeris-sdk-tck` with a
  shrink-only facet ratchet (#464); `unsupportedFacets()` is empty since `BLOBS` (#479). The SDK
  example corpus is generated and built at the pinned SDK tag (#485, #496).
- *Correctness:* generated files stay inside the output directory (#452); static and transient
  fields are not entity fields (#451); an `@Action` parameter without `@ActionParam` is refused
  (`EXT-PROC-1020`, #459); the tenant policy raises for an absent tenant and pins the scope tag
  (#466); `@Schedule` is refused (`EXT-PROC-1030`, #476); an entity outside a `.domain` package or
  without an accessor it needs is refused (#490), as is a field typed as another entity
  (`EXT-GEN-3003`, #486); a system-role field whose flag is off is an ordinary column, request
  member and view field (#504, #509); a `mappedBy` collection holds no column (#510); a body-bound
  `@ActionParam.defaultValue` applies (#507); the SDK-example gaps (#513, #514).
- *List route search (ADR-096 Amendment 4):* server-side search on the generated list route and
  the relationship picker (#515).
- *`@View` page gaps (TS wave S6):* the view's name in its route (#456), the prerender list under
  `scaffold: false` (#458), `viewHeading` per view (#457), CUSTOM block props with their literal
  types (#460).
- *Coverage:* generated Java tests for actions, versioning, soft delete, the stream handlers and the
  route policy (#473, #505); generated TS store, form, guard and interceptor specs (#463, #506);
  opt-in generated integration tests on H2 (#512, ADR-058 Amendment 1); a per-file vitest
  threshold for every generator (#453); processor-compiled fixtures for `@GraphEdge`,
  `@RouteAccess`, `@UI` and `@View` (#495, #522).
- *Hygiene and documentation:* the migration assembler refuses a link between fragments (#450);
  accepted ADRs point at MIGRATION steps (#508); committed generated trees pinned to LF (#454,
  #455); `ng build (generated sample app)` a required check; the documentation set and the
  developer guides on the SDK example corpus (#494, #497).

**Regenerating changes the output.** 0.11.0 carries breaking changes to both emitters, recorded in
MIGRATION's "0.11.0 train — regeneration deltas", which this release assembles from its 50
fragments, in the `since 0.11` entries of the root `accepted-api-changes.json` for the processor and
the Java pipeline, and in those of `exeris-codegen-ts/api/accepted-api-changes.json` for the
TypeScript emitter (ADR-092). A consumer regenerates and reads that section before upgrading.

**Follow-ups, open at the cut:**
- *In this repository:* #489 (the layout and accessor refusals for a standalone `@Saga`), #493 and
  #526 (code and docs drifts found while writing and re-verifying the documentation), #516 (an
  initializr option for the generated integration tests), #517 (a migration index on a `List`
  column the repository never queries), #518 (generated integration tests on PostgreSQL and tenant
  scopes, the #408 second slice), #524 (TS event interfaces declare fields the Java publisher never
  sends), #441 (a whole static site from the View IR), #412 and #417 (the S6 stretch items: SEO
  fields, `customBlocks`), #438 (`@Channel` only) and #425 (event `STATE_TRANSITION` and
  `condition`).
- *Upstream:* exeris-sdk#276 (the `Employee` example's Javadoc), exeris-sdk#277 (the `@Version`
  and audit markers' Javadoc), exeris-sdk#278 (the 1.0 freeze withdrawal list);
  exeris-kernel#825 (the graph document's L1/L2 rollback claim), exeris-kernel#826 (a
  tenant-scoped graph write on the Community driver), exeris-kernel#827 (a JWKS from a file or
  inline configuration), exeris-kernel#828 to #831 (the coverage plan's kernel asks K1 to K4);
  exeris-ai-bridge#91 (the generator catalogue's `integration-test` output root).

**Not in it, and why:** `@Channel` (J4, S3): SDK 0.13 has no reader half for it and the kernel's
WebSocket SPI is preview; generated integration tests on PostgreSQL and tenant scopes; `@Encrypted`
and `@RowLevelSecurity` wait on exeris-kernel#585, then exeris-sdk#165; `@GraphQuery` waits on a
decision between the kernel and the SDK. Wave 0's `customBlocks` (#417) stays a stretch item.

**Next scope.** [`docs/0.12.0-release-plan.md`](docs/0.12.0-release-plan.md) is the 0.12.0 scope.
[`docs/1.0.0-annotation-coverage-plan.md`](docs/1.0.0-annotation-coverage-plan.md) places every SDK
annotation and attribute the 1.0 freeze holds across 0.12.0, 0.13.0 and the 1.0.0 cut, starting
with the 0.12.0 disposition registry and its catalogue test (G1).

## 0.12.0 — shipped

Release PR 2026-12-22; the tag and the Central and npm publication follow it (Versioning policy).
The train's own entries carry the evidence; this is the close-out.

**What it was about.** Holding every SDK annotation and attribute to one recorded disposition,
generating a whole static site from views, and making several generated services one system:
each publishes its contract, calls a peer through a generated client, receives a peer's events
through a broker, and is scaffolded and run with one command. It cuts on SDK `0.13.3` and kernel
`0.13.2`, both final on Maven Central (#556), so no Exeris dependency is a SNAPSHOT.

**Shipped:**
- *Coverage guard (ADR-110):* the disposition registry, held to the pinned SDK's
  `annotation-catalog.json` by a test (#565, #566), and every unread attribute registered with
  `-Aexeris.strict` (#574).
- *Attributes that reach emitted output:* `@ActionParam.description` and `required` (#578);
  `@Field.indexed` as a migration index, and no index on a `List` column (#582); saga and step
  descriptions (#586); `@ExerisDomain.restApi` and `internalClient` (#588, ADR-112);
  `@Saga.trigger` for `EVENT` and `API`, with `SCHEDULED` refused (#589, ADR-113); the `@Tab` and
  `@NavMenu` presentation attributes, action labels and the list search box (#564).
- *A static site from views (ADR-111, #441):* routes, navigation and server routes in files the
  generator rewrites on every run (#572); a not-found page and `404.html` (#580); typed props on
  the built-in blocks (#581); CUSTOM blocks found by selector (#583); a shell from `@View.layout`
  with one `<main>` (#585); `sitemap.xml` and `robots.txt` (#563); a processor-compiled view built
  through `ng build` in CI (#571).
- *Services (ADR-048 Amendment 3, ADR-091 Amendments 8 to 10):* every backend publishes its
  contract in its jar (#573); Java and TS peer types and clients (#590), from a directory, a jar
  or a Maven coordinate (#579); a `@Requires` on a kernel SPI type is satisfied by the kernel
  (#595); `exeris-initializr` writes a launchable jar and a compose file (#603), a workspace of
  several services (#608), a Kafka broker (#613) and, with `--durable-saga`, a saga that outlives
  its process (#625).
- *Events across services (ADR-115):* `events.json` in the contract (#605), a generated subscriber
  for a declared peer's events on `EventEngine` SPI types (#609), and an end-to-end test of two
  generated services and a broker (#612).
- *Generated tests:* the initializr option for the generated integration tests (#516, #603), and
  integration tests on PostgreSQL for the tenant scopes, with tenant isolation and row-level
  security suites (#604, ADR-058 Amendment 2).
- *Correctness:* initializr input that scaffolds an unbuildable project is refused (#560);
  `exeris:generate` refuses metadata older than the entity sources (#587); a standalone `@Saga` is
  a flow and not an entity (#594); an absent `inCreate` or `inUpdate` reads as false (#591); TS
  event interfaces declare the fields the publisher sends (#570); metadata and ZIP bytes do not
  depend on the machine (#626, #627); a service that only receives a peer's events boots the
  events subsystem (#628); list types keep their element and a required action parameter takes no
  null (#629); a `writeOnly` field on an entity with routes and a `static` `@Action` are refused
  (#644); a `POST` body does not set a read-only field (#645, ADR-090 Amendment 9).
- *Dependencies and hygiene:* the newest npm dependencies with an escaped sidebar label (#643),
  the newest Maven plugins and libraries with JUnit 6 in the scaffold (#646, ADR-091 Amendment
  11), zod 4 in the emitted app (#559); a build that fails on a Java API break no ledger entry
  accepts (#619); the `DomainMetadata` schema held to the pinned SDK's AST schema (#615); the
  documentation set verified against the 0.12.0 code (#624, #630).

**Regenerating changes the output.** 0.12.0 carries breaking changes to both emitters, recorded in
MIGRATION's "0.12.0 train — regeneration deltas", which this release assembles from its 54
fragments, in the `since 0.12` entries of the root `accepted-api-changes.json` for the processor,
the Java pipeline and the starter, and in those of `exeris-codegen-ts/api/accepted-api-changes.json`
for the TypeScript emitter (ADR-092). A consumer regenerates and reads that section before
upgrading. `exeris-gen` runs on Node 22.12 or newer.

**Follow-ups, open at the cut**, all in the 0.13.0 milestone:
- *In this repository:* #631 (migrations that rewrite an applied file), #632 (`@Field(unique)`),
  #633 (`STATE_TRANSITION` and `FIELD_CHANGED` events), #634 (`@Action.httpMethod`), #635 (the
  first page of an entity-bound view `LIST`), #636 (two measurements), #637 (nested and generic
  entities), #638 (TS event interfaces for `null` and `BigDecimal`), #642 (honouring `writeOnly`,
  and the disposition of `@Action(bulk)`), #412 (SEO per view), #441 (entity pages and build-time
  data in a prerendered site), #438 (`@Channel`) and #425 (a replicated table of a peer's entity,
  `@Projection`, `@EventHandler`).
- *Upstream:* exeris-sdk#282 (SEO fields on `ViewMetadata`), exeris-sdk#283 (a stability field in
  `annotation-catalog.json`); exeris-kernel#828 to #831 (the coverage plan's kernel asks K1 to
  K4), and the outbox on the Kafka binding (ADR-101 Ruling 3).

**Not in it, and why:** the coverage rows that wait on a carrier or a reader half SDK 0.13.3
lacks, `@Channel` among them; SEO per view, which waits on exeris-sdk#282; a `@Requires` satisfied
by a declared peer (ADR-048 Amendment 3 item 11); #443 and #445, which go with the SDK 1.0 pin.
The reasons are in [`docs/0.12.0-release-plan.md`](docs/0.12.0-release-plan.md), *Not in 0.12.0*.

**Next scope.** The 0.13.0 section of
[`docs/1.0.0-annotation-coverage-plan.md`](docs/1.0.0-annotation-coverage-plan.md): the attributes
that wait on an SDK half, and behaviour.

## 0.9.0 sequencing

### Scope — set 2026-09-30

0.9.0 has no date; its scope is what closes it. **Catch up with SDK 0.12 and kernel 0.12, give an
application a starter instead of a hand-written POM, and cut on the final 0.12 pins, published to
Maven Central.** *(Revised 2026-09-30, the same day: Central is back in 0.9.0, because kernel and SDK
0.12 publish there. 0.10.0 is expected to pair with kernel 0.13, and with SDK 0.13 if one is
needed.)*

**1. SDK 0.12 catch-up**
- [x] **T6** — `@ExerisDomain.tableName` extraction, `KernelTableNaming` on `effectiveTableName()`,
      and the same plural rule for TS route segments (see "Follow SDK 0.12.0"). Must land before the
      cut.
- [x] **`@RouteAccess`, minimum: the refusal, not the extraction.** Refuse `PUBLIC` together with a
      non-empty `permissions` on the same element at compile time. The SDK annotation names that
      refusal as tooling's job, because a permit-all route binds no `PrincipalContext` and a scope
      check on it can never pass. Nothing is written to `DomainMetadata.routeAccess` /
      `ActionMetadata.routeAccess`: the SDK `-io` reader does not read them (ADR-042, the reader
      reads what the processor writes), so a 0.9.0 processor that wrote them would ship the pair
      diverged. `@RouteAccess` gets an `INERT_ANNOTATIONS` entry until T53 compiles it into
      `RouteRequirement` in 0.10.0, together with the reader half.
- [x] **`@Channel`, registered as reserved.** An `UNREAD_NOTES` entry: the processor never reads
      the annotation, so C0 already reported it generically, and `-Aexeris.strict` now gives the
      reserved-surface reason instead. The WebSocket emitter over kernel ADR-084 is 0.12.0 scope.
- [x] S6 (`SystemFieldsMetadata.builder()`) and the semver-gate flag, under "Follow SDK 0.12.0".

**2. Kernel 0.12 catch-up**
- [x] The MIGRATION notes issue #227 still owes: `crypto.tls.client.trustFile`, the
      `UnscopedRequestSession` JFR event, no stream route over h2, and the `StreamMatch` package move.
      Plus the `@Blob` inert reason, which still names a kernel gate, and MIGRATION's
      `eu.exeris.kernel:exeris-kernel-community` coordinate, whose groupId is `eu.exeris`. Done in #243;
      ADR-078 records the coordinate as a dated amendment.
- [ ] The EV1-stream per-action driver → **0.10.0** (moved 2026-10-02, with an ADR-044
      amendment; see **EV1-stream**). 0.9.0 ships an always-on processor warning on every
      `@Action(streaming = true)`: the generated stream route sends keep-alives and does not run the
      action.
- [x] **T59, the stopgap:** `realTimeApi = true` on a `TENANT` or `UNIVERSE` entity is a processor
      error (`EXT-PROC-1014`). The tenant guard and the isolation key → **0.10.0**.
- [x] `SUBSYSTEMS` derived from `DomainMetadata` (#261; "Every generated app boots three subsystems it may
      never use").
- [x] Measure whether the emitted error mapping should read `ExerisKernelException.faultOrigin()` *(#262:
      only `parseBody` disagreed; it now answers 400 only for a `FaultOrigin.CALLER` decode failure)*
      rather than re-derive CALLER vs SYSTEM (0.12 readiness, below).
- [x] **K9, consumed** (ADR-070 Amendment 3). Kernel 0.12.0 ships `StreamRouteResolver`, through
      which a handler that wraps or forwards a router delegates stream resolution. The emitted
      `decorate` wrapper and stream routes now work together, and a `configureRoutes` stream
      resolves. A plain wrapper is refused only when the router `servesStreams()`; covered by
      `GeneratedAppBootE2ETest`.
- [x] Kernel 0.12 ships `CommunityStorageSubsystem` (K6); the `@Blob` inert reason now states what the
      kernel binds (#243).

**Upstream issues this scope depends on** (filed 2026-09-30):
- **Blocks the cut.** Each is an ADR-042 divergence: the processor writes something the SDK `-io`
  reader does not read, so the released pair would disagree. Each lands in SDK 0.12.0, or the release
  records an exception.
  - exeris-sdk#158: the reader never builds `SystemFieldsMetadata` (C1's nine markers,
    `sharedScopeField`).
  - exeris-sdk#159: the reader leaves `GraphMetadata.edges` empty. This one has been in the released
    pair since tooling 0.8.0 / SDK 0.11.0.
- **Wanted for 0.9.0:**
  - exeris-kernel#579: `KernelWebClient.put` — *answered by kernel 0.12.0 and consumed (T58, #264).*
  - exeris-kernel#580: the reference shared-scope RLS policy and its TCK cells (T29 slice B).
  - exeris-sdk#160: annotation status notes that tooling 0.9.0 makes false.
- Later (0.10.0 or unplaced): exeris-kernel#581–#585, exeris-sdk#161–#166.

**3. Application starter**

A consumer application writes its whole build by hand today: the SDK annotations, kernel SPI and Core
at compile scope, a runtime driver, a JDBC driver, conditionally Jackson 3 and the composition
runtime, the processor on `annotationProcessorPaths`, and the plugin with three goals bound to the
right phases. No POM in the ecosystem declares that whole set (the `exeris-caps-*` POMs bind
`generate` and `verify-capabilities`, but neither `verify-runtime` nor a driver), and the Maven plugin
itself has no end-to-end test: `exeris-e2e-tests` drives the pipeline in-process.
`exeris-tooling-bom` cannot serve as a starter: its parent is the reactor root, it pins build-internal
libraries (JavaPoet, swagger, Jackson 2, H2) and it manages neither the plugin nor a driver.
- [x] **ADR first.** ADR-091 (reserved in `exeris-docs/adr-index.md`) records the module layout and
      the obligations; ADR-078's premise is narrowed, not superseded.
- [x] **`exeris-app-bom`**: the tooling + kernel + SDK triple that is known to work together, the
      kernel's Jackson 3 line, and the plugin. Tooling releases last, so its version names the pair.
- [x] **`exeris-app-parent`**: inherits `exeris-app-bom` (ADR-091 obligation 4). Sets `release 25` and the JDK/Maven enforcer rules,
      puts the processor on `annotationProcessorPaths`, and binds `generate` + `verify-capabilities` +
      `verify-runtime`. Adds a `<resource>` for the migrations and OpenAPI that are generated under
      the `src/main/generated/java` source root, which Maven does not copy to the classpath.
- [x] **`exeris-app-starter`** (packaging `pom`): SDK annotations, kernel SPI + Core, the community
      driver at runtime, the composition runtime, Jackson 3. The JDBC driver stays the application's.
- [x] None of the three is parented on `exeris-tooling-root`, so no internal pin reaches a consumer.
- [x] **A `maven-invoker-plugin` fixture application** built on the parent and the starter. It is the
      Maven plugin's first end-to-end test, and it fails when an emitter starts importing something
      the starter does not carry.
- [x] README quick start and D2 (the two-pass first build), with the starter (#253).
- [x] D3 (committed L1 for hand-written glue): the README quick start says so.

**4. Maven Central**
- [x] A `release` profile with `maven-gpg-plugin` and `central-publishing-maven-plugin`, following the
      kernel 0.12 release profile. CI deploys nothing today.
- [x] A javadoc jar and a sources jar for every published module, the Maven plugin and the three
      starter modules included.
- [x] `exeris-e2e-tests` and `exeris-coverage-aggregate` kept out of the deploy.
- [x] No GitHub Packages `<repositories>` in a published POM: every dependency resolves from Central.
- [x] A tag-triggered release workflow.
- [x] Order: kernel → SDK → tooling, because a tooling POM on Central declares both.

**4b. The list route pages on the server** *(added 2026-10-04 by founder decision: the response
shape changes from an array to an envelope, and that break is cheaper before the first Central
release)*
- [x] **Java half.** `GET {base}` reads `page` / `size` (default 20, at most 100; out of range is a
      `400`, not a clamp) / `sort=<property>,<asc|desc>` / one equality filter per
      `@Field(filterable)` property and per `MANY_TO_ONE` foreign key — never a system field or the
      primary key, which is the tiebreak only — refuses an unknown or repeated
      parameter with `400`, and answers `{content, totalElements, totalPages, size, number, first,
      last}`. Per-entity `<Entity>ListQuery` and `<Entity>Page` in the repository package; the
      repository's `findPage` binds every value and maps `sort` through a fixed column table, with
      `id` as the tiebreak; RLS stays the only tenant read filter, as on `findAll`. Client, OpenAPI
      and generated tests follow. Pinned in `contract/list-query.json`
      (`ListQueryContractE2ETest`); run on a real boot over H2 (`ListRouteBootE2ETest`).
      ADR-096 records the contract; ADR-079 Amendment 1 the list operation's response set.
- [x] **TS half (codegen-ts track, #298; shipped in #299 and #303).** The list sends its sort, filters and page to the route
      instead of working on loaded rows; the detail view's related-record links become panels that
      fetch `?<base>Id=<uuid>`; `service-gen.ts` and `store-gen.ts` stay on `Page<T>`, read
      `contract/list-query.json` in a spec, and send a filter only for a property of a type in its
      `filterableScalarTypes` or an enum. **Gates the cut together with the Java half**: a list that
      pages in the browser now holds only the first page.
- Not in this slice, and not in 0.9.0: `search` (the front sends it; the route refuses it as an unknown
      parameter until a server-side search exists), range filters for dates and numbers, multi-column
      sort.

**5. Alongside, no gate:** the `warnInertAttributes` call sites for `Saga` / `SagaStep` shipped
(#260), and the `dsl` package is deleted (2026-10-02). The `npm start` proxy prefix
(`proxy.conf.js` with a `bypass`), codegen-ts lint in CI (`npm run lint` has no `eslint.config.*`
and is not in `build.yml`) and the delete-or-wire decision for `KernelStrategy.generateClientCode`
and `getRealTimeConfig` did not ship in 0.9.0 and are placed in 0.10.0 (wave S2 of the
[0.10.0 release plan](https://github.com/exeris-systems/exeris-tooling/blob/e0265c0d405b88190c279deb217812d9fda75e71/docs/0.10.0-release-plan.md)).

**6. The cut:** kernel `0.12.0` and SDK `0.12.0` final on Central → pins move → release PR at
`0.9.0` → tag → deploy to Central → Publish in the Central Portal → `@exeris/codegen-ts@0.9.0` to
npmjs from the same tag → `0.10.0-SNAPSHOT` (Versioning policy, including the one-time npm setup the
first npm release needs). *The first two steps are done: both are final on Central, and the BOM pins
both (B0). The release PR sets the reactor, `exeris-app-bom` and `@exeris/codegen-ts` to `0.9.0`;
next is the tag.*

### Gate groups, carried forward (placement: Scope above and 0.10.0)

0.9.0's defining property is that a large share of it was not this repo's to unblock: it waited on
a final `0.12.0` of both `exeris-kernel` and `exeris-sdk`, and the no-cross-repo-SNAPSHOT rule below
applies to pinning as much as to tagging. Both are final on Central now and B0 pins them. Four
groups, by what blocks them —

- **No external gate:** D10 (whose *resolution* is a T53 question — do not settle it before that
  RFC), the `npm start` proxy prefix, C1, C2, T53. *(2026-09-30: D10 and T53 are 0.10.0; C1 shipped
  as #213; C2 is two asks on other repos; the proxy prefix is 0.10.0 (wave S2).)* The TS `GraphEdgeMetadataSchema` parity gap, two
  of the three residual `/api` sites and the `<Entity>Store` barrel question shipped from this
  group; the proxy prefix now carries its measurement and the one shape left open to it
  (`proxy.conf.js` with a `bypass`, verified against a real `ng serve`).
- **Behind a final kernel 0.12:** the pin bump, `@Saga.version`'s emitter half, T12's client half +
  T17. **Not** the EV1-stream per-action driver — see the readiness measurement below.
  *(2026-09-26: the pin bump and the `@Saga.version` emitter half are applied on the working branch
  as **B0**, below, now on the final 0.12.0 releases of both. T12's client
  half also waited on T58's Java half, which shipped once kernel 0.12.0 gave `KernelWebClient` a
  `put`.)*
- **Behind an SDK record change:** the `GraphEdgeMetadata` field/identity split, the six
  `@Saga.compensation*` attributes, `@SagaStep.waitForAll` / `.failFast`. Each is a carrier that does
  not exist; extracting into nothing is the failure mode 0.8.0 spent itself removing.
- **Behind a kernel contract:** `@SagaStep.parallel` — the reason it stays out of `INERT_ATTRIBUTES`
  is recorded at that registry, so nobody adds it in good faith. And, since 2026-09-26,
  `@SagaTransition`: the kernel routes no outcome or tag, so the flip is deferred to 0.10 (its entry
  under the annotation-surface debt).

Independent of all four, and shipped: the `warnInertAttributes` call sites for `Saga` and `SagaStep`
(#260), and a comment naming the processor as the saga-step sorter (#276).

- [x] **B0 — the 0.12 pin bump. Final on both halves.**
      `exeris.sdk.version` → `0.12.0` and `exeris.kernel.version` → `0.12.0`, both final releases
      on Maven Central (tags `v0.12.0`); CI resolves both from there with no source build. The bump
      was applied on the working branch on 2026-09-26 against the pre-release builds, SDK `main`
      (`0.12.0-SNAPSHOT`) and kernel `development/0.12.0` (code cut 2026-09-03), and the dog-food
      measured this reactor green against that pair on 2026-09-25,
      `KernelCodegenCompileTest` against kernel 0.12 included, with the S6 rider below as its only
      source change. Three riders, each forced by the new line rather than chosen:
      - **S6** — `SystemFieldsMetadata` grew a trailing `sharedScopeField`, a positional break with
        no builder to route around it; the processor passes `null`. That is today's true value, not a
        placeholder: nothing scans `@SharedScope` yet, and `UNIVERSE` is still refused at the
        declaration (T29). *Later the same day, T29 slice B made the processor scan
        `@SharedScope`: a UNIVERSE entity now carries `sharedScopeField`, every other entity still
        writes `null`, and its JSON is unchanged. SDK `main` (exeris-sdk#150) restores the
        ten-argument constructor and adds `SystemFieldsMetadata.builder()`, so the positional break
        is gone.*
      - **K8** — the generated `*Client` Javadoc shows the peer named through `defaultAuthority` or
        `KernelWebClient.withAuthority`. Kernel ADR-074 made an unaddressed CLIENT request fail at its
        first send without changing a signature, so the emitted Javadoc is the only place the
        generated code can say it.
      - **K5** — the generated `*SagaFlow` calls `.version(n)` on its `FlowDefinitionBuilder`,
        carrying the `@Saga.version` the processor has extracted since 0.8.0 (T55's emitter half).
      One rider is chosen rather than forced:
      - **T38** — the processor stops reading `@ExerisDomain.apiVersion`, which SDK 0.12 deprecates
        for removal with no replacement (founder decision 2026-09-29). No generator read it, so no
        emitted file changes; with SDK 0.12.0 the metadata carries no `apiVersion`. The
        `INERT_ATTRIBUTES` entry stays while the attribute exists.
      Rides along with no emitter change: T52's caller half (see T52). Carried with the pins and
      invisible to emitted code: Jackson 3 `3.1.5` → `3.2.2`, the kernel's own pin (left at 3.1.5,
      the BOM forced the kernel down a minor on the e2e classpath). CI no longer checks out or builds
      the SDK: the final `0.12.0` resolves from Central.
      The ADR-066 baseline was re-read at this pin: the spi, core, community and community-testkit
      jars are all class-file major 69 with zero preview stamps, as at 0.11.0 (0.10.2 had 9 in core),
      so the e2e surefire JVM stays without `--enable-preview`.

      **Final:** both pins are the `0.12.0` releases, which is what lets 0.9.0 be cut — no
      cross-repo SNAPSHOT at a cut, and the tag's own POM is final (Versioning policy). A consumer
      building this branch resolves both from Central.

### Kernel asks from this train — 2026-09-26

Each is recorded where it was measured; this is the one list to hand to the kernel.

- **K9** — *answered by kernel 0.12.0 and consumed (ADR-070 Amendment 3):* `StreamRouteResolver`, a
  builder that refuses a duplicate stream registration, and `HttpRouter#servesStreams()`.
- **`KernelWebClient.put`** (T58) — *answered by kernel 0.12.0 (exeris-kernel#579) and consumed.*
- **The reference RLS policy admits cross-tenant `DELETE` and re-own of shared rows** (T29 slice
  B). Measured on PostgreSQL 16 as a `NOSUPERUSER NOBYPASSRLS` non-owner. With the single `FOR ALL`
  shape the `RlsConnectionInterceptor` Javadoc gives, a tenant deleted a partition-mate's shared row,
  and re-owned it with `UPDATE … SET owner = self` (1 row each), because a `FOR ALL` policy's
  `USING` also governs `UPDATE` and `DELETE`. Ask: adopt the per-command shape tooling now emits (the
  owner-pinned policy for writes, plus an additive `FOR SELECT` widening). Add a mutation-denial
  cell to `AbstractSharedScopeAccessMatrixTck`, and make its keys UUID-capable. Related and still
  open: the reference `WITH CHECK` does not pin the shared-scope tag, pending a ruling on ADR-012
  §4b.4 (k1).
- **Outcome/tag routing for saga transitions** (`@SagaTransition`, deferred to 0.10). The plan
  precomputes one next step per step, and no outcome or condition tag selects an edge.
- **Duplicate-`Start` semantics in the choreography TCK** (T48 slice C2). What a second `Start`
  for a running correlation does is unpinned, and C2 would register choreography mappers against
  it.
- **A boot-time check that the persistence role is `NOSUPERUSER NOBYPASSRLS`** (T36). Either
  attribute makes every policy inert, and only the kernel or the driver owns the connection.

### SDK asks from this train — 2026-09-26

- **`ExerisDomain.tableName`'s Javadoc and the `-io` reader's comment** say the tooling processor
  does not extract the attribute. From 0.9.0 it does (T6).
- **Align `Saga.TriggerType` with `SagaMetadata.TriggerType`** (T48 slice C2). The annotation
  declares `COMMAND`, `EVENT`, `SCHEDULE`, `HTTP` and `MANUAL`. The AST it maps onto declares
  `EVENT`, `SCHEDULED`, `MANUAL` and `API`. So `COMMAND` has no counterpart, and two names differ.
  C2 cannot compile a declared trigger until the two agree.
- **The `DataScope.UNIVERSE`, `ExerisDomain.dataScope` and `@SharedScope` Javadoc** still say
  "refused", "RESERVED" and "no owner". Tooling transcribes the tier since T29 slice B, and a
  UNIVERSE row is owned (kernel ADR-012 §4b.2).
- Also noticed: `@TenantId`'s Javadoc describes `autoPopulate`, `validateOnMutation` and
  `exposeInApi` as working switches, and generated code honours none of them (T36, and the
  strict-mode notes). `@SagaTransition`'s Javadoc says extraction is pending tooling, but the gate
  is the kernel.

### Follow SDK 0.12.0

SDK 0.12 landed on SDK `main` on 2026-09-29 (exeris-sdk#150) and is released as `0.12.0` on Maven
Central, which is what the BOM pins and CI resolves (B0).
It brings the S6 compatibility constructors and `SystemFieldsMetadata.builder()`, T38, T6, and an
opt-in semver gate.

- [x] **T6 — table and route plurals.** The SDK's `effectiveTableName()` returns `tableName` when
      set, and otherwise the snake-cased English `pluralName()` under `Locale.ROOT`. The SDK's `-io`
      reader already reads `@ExerisDomain.tableName`. Three tooling changes:
      1. **Extract `@ExerisDomain.tableName` into `DomainMetadata.tableName`**, replacing the
         processor's "no tableName attribute" comment. **This must land before tooling's 0.9.0
         release.** The SDK reader already reads the attribute, so a 0.9.0 processor that does not
         would ship the released pair diverged: the K5 shape, an ADR-042 divergence.
      2. **`KernelTableNaming` delegates its default to `DomainMetadata.effectiveTableName()`**
         instead of `toSnakeCase(entityName) + "s"`. The processor warns once per entity whose
         default changes, naming the override that keeps the old table:
         `Colony: default table changes from 'colonys' to 'colonies'; set @ExerisDomain(tableName =
         "colonys") to keep the existing table and migration`. Entities whose plural is a bare "s"
         are unchanged; only consonant+y and s/x/z/ch/sh endings move. The override is already
         lower-cased under `Locale.ROOT`, since the locale fix.
      3. **`exeris-codegen-ts` `app-structure-gen.ts` takes the same plural rule** for Angular route
         segments, porting `pluralName()` (+es after s/x/z/ch/sh, consonant+y → ies, else +s) in
         place of `entityName.endsWith('s') ? entityName : entityName + 's'`. Server routes do not
         move, because `@ExerisDomain.path` is required. Only metadata built without a path sees
         `effectivePath()`'s new plural.
      *Done:* all three. The processor stores `tableName` as written (blank derives, as in the
      `-io` reader). `KernelGraphSyncGenerator`'s node descriptor, which derived its own
      `+ "s"` table, now reads `KernelTableNaming` too. On the TS side `DslMapper.pluralName` is the
      port; `routePlural`, the nav/title labels, the list heading fallback and the derived-path
      fallbacks of the service and both stream clients go through it. `tableName` was already
      optional in the TS `DomainMetadataSchema`; no TS emitter reads it, because the table is a
      server-only concept.
- [x] **T38 — the processor no longer reads `@ExerisDomain.apiVersion` (B0).** SDK 0.12 deprecates
      it for removal, with no replacement, together with `DomainMetadata.apiVersion()` and
      `DomainMetadata.Builder.apiVersion(String)`. No SDK producer carries it either
      (exeris-sdk#156): the `-io` reader leaves it unread and the builder has no default, so the
      metadata has no `apiVersion`. The TS emitter's environment files mark their `apiVersion`
      deprecated (exeris-tooling#224) and 0.10.0 stops emitting it (see "Removals due in 0.10.0").
      A source that sets the attribute draws javac's `[removal]` warning. What
      remains for the 1.0.0 pin: delete the `INERT_ATTRIBUTES` entry, the `apiVersion` field in
      `exeris-codegen-ts` `domain-model.ts`, and `KernelClientGeneratorTest`'s `.apiVersion("v2")`
      case, which pins that a value a caller sets reaches no client path.
- [x] **S6 — nothing is forced.** SDK 0.12 keeps `SystemFieldsMetadata(10)`, `DomainMetadata(39)`
      and `ActionMetadata(17)` as delegating constructors, and this repo already passes the eleventh
      `SystemFieldsMetadata` argument. Optional and recommended: build the record with
      `SystemFieldsMetadata.builder()` in `extractSystemFieldsOverrides`. The builder names each of
      the eleven same-typed `String` components instead of relying on their order.
- [x] **Semver gate.** On SDK `main`, japicmp runs only under `-Psemver`. Drop
      `-Djapicmp.skip=true` and its comment from `.github/workflows/build.yml` (the "Install
      exeris-sdk to local Maven repo" step). Leaving it is harmless.
- [x] **The locale pin flips.** SDK `main` lower-cases `effectivePath()`, `effectiveTableName()` and
      `effectiveColumnName()` under `Locale.ROOT`. The pin test is gone, and `LocaleIndependenceTest`'s
      fixture declares no `path`, so the main case covers the defaulted route.
- [x] **The `-io` reader reads `@Saga.version`** on SDK `main` (K5's SDK half), which closes T55's
      last open line.

### 0.12 readiness — measured 2026-09-01, against the installed snapshots

The four groups above were written from the plan, not from the jars. Measured against
`exeris-kernel-*:0.12.0-SNAPSHOT` and `exeris-sdk-*:0.12.0-SNAPSHOT` in the local repository, three
of their premises are wrong and one large item is not blocked at all.

| premise | measured |
|---|---|
| "the EV1-stream per-action driver is behind kernel 0.12" | **Wrong — it is unblocked at 0.11.0, which this repo already pins.** `StreamRouteTable` with a `TemplateEntry`, `PathTemplateRoute`, `PathParamStreamExchange` and `HttpRouter.resolveStream(...)` are all present in `exeris-kernel-core-0.11.0`. The log's T28 records the same thing from the consumer side. **This moves to the no-external-gate group**, where it is the largest available item |
| "ADR-074 takes a binary break on `HttpRequest` behind a bridge constructor" | **Overstated.** `javap` diff 0.11 → 0.12 shows only *additions*: `authority()`, `withAuthority(String)`, and a 6-arg constructor. The 5-arg constructor is retained, nothing is removed, so no consumer of ours breaks. `KernelTestSupportGenerator` is our only emitter that names `HttpRequest`, and it is unaffected |
| "`@Saga.version`'s emitter half waits on the kernel" | **Ready.** `FlowDefinitionBuilder.version(int)` exists as a `default` method in `exeris-kernel-spi-0.12.0-SNAPSHOT`. The processor half shipped in 0.8.0, so this is one emitted call once the pin can move |
| "Track C waits on an SDK record change" | **Unchanged, and the SDK cannot be pinned yet anyway.** The 0.12 annotation surface is *shape-identical* to 0.11 — same 51 annotation types, and a per-annotation element-count diff is empty — so no new extraction is owed. More practically: `exeris-sdk-source-model` and `-source-model-io` have **no 0.12 artefact** installed at all, only `annotations` / `parent` / `root`, so an SDK bump is not merely ungated-by-policy, it is currently impossible |

The `UNIVERSE` transcription is gated on the 0.12 pin too. An emitted RLS policy names a
PostgreSQL session variable, and at `v0.11.0` `exeris.shared_scope` is named only in
`exeris-kernel-community` while `exeris.tenant_id` is named in SPI, Core and the TCK; the driver
is swappable, so a migration the consumer commits may not rest on one driver's literal. 0.12
promotes both to constants on `ConnectionInterceptor`, so slice B sits behind **B0** — plus one
SDK ask, `@SharedScope` + `SystemFieldsMetadata.sharedScopeField`, which wants to land before
SDK 0.12 cuts. The column itself is not the gap: `shared_scope TEXT NOT NULL DEFAULT ''` is
canonically named and fail-safe, but with no field carrier the repository binds nothing on
INSERT and every row keeps `''`.

**Whole-SPI delta, for scope:** **five API types** added to `exeris-kernel-spi` between 0.11.0 and
0.12.0-SNAPSHOT and **none removed** — `FaultOrigin`, `RequestBodyDecodeException`,
`HttpConfigValidation`, `TimeSource`, and the nested `RouteRequirement.Execution`, plus two
synthetic `TimeSource$1`/`$2`. So the bump itself is additive; the work is in what we choose to
consume, not in repair.

`FaultOrigin` is the one with a bearing on emitted behaviour: `ExerisKernelException.faultOrigin()`
now classifies `CALLER` against `SYSTEM`, which is the distinction ADR-036 §2 makes by hand in the
generated handler — a deployment fault answers 5xx and is never downgraded to 400. Whether the
emitted mapping should read it rather than re-derive it is a slice to measure, not a fix.

**Two of the five are opportunities rather than obligations:**

- **`TimeSource` (`nanoTime()` / `wallTime()` / `asClock()`, with a `SYSTEM` default).** The emitted
  repository stamps `createdAt` / `updatedAt` with `Instant.now()`, which is correct but makes a
  generated app's audit fields untestable — a consumer cannot freeze the clock. Stamping through the
  kernel's `TimeSource` would fix that with no change to the emitted shape. Note this is about the
  *runtime* behaviour of emitted code, not about emission determinism, which forbids a clock at
  generation time and is unaffected either way.
- **`RouteRequirement.Execution`** joins the scope vocabulary T53 has to compile into, and adds a
  long-running variant (`PERMIT_ALL_LONG_RUNNING`, `AUTHENTICATED_LONG_RUNNING`) that a streaming
  route plausibly wants. Worth reading before the T53 RFC fixes the URL-to-policy table's shape,
  because it changes what a row in that table can say.

**B0 landed ahead of the releases.** *(This paragraph was replaced on 2026-09-26. It said that B0
had to wait for a final kernel `0.12.0` and for a 0.12 source model. B0 did not wait; what waits is
the 0.9.0 cut.)* The BOM pins SDK `0.12.0` and kernel `0.12.0`, both final releases on Maven
Central, so UP0 holds with no exception. What B0 unblocked:
- T55's emitter half (shipped);
- the ADR-074 note in the emitted `*Client` (K8, shipped);
- T29 slice B, shipped the same day: the processor scans `@SharedScope` (see T29).

Both upstream gates that slice B named, the SPI session-key constants and the SDK carrier, are
available.

#### Re-checked 2026-09-26, against the effective sources

The table above was measured against installed snapshots on 2026-09-01 and stands as the record
of what was true then. Re-read against kernel `0.12.0` (`development/0.12.0`, code cut 2026-09-03
per its CHANGELOG) and SDK `main` (`0.12.0-SNAPSHOT`):

| 2026-09-01 premise | 2026-09-26 |
|---|---|
| the EV1-stream per-action driver is unblocked at 0.11.0 | **Still unblocked, still unshipped** — `KernelActionStreamHandlerGenerator` still emits `keepAliveScaffold(...)` (`:185`). A new gate has appeared on the boot side rather than in the kernel's table: the generated `Application` resolves no stream route at all (**T23, reopened**), so the driver would be correct and unreachable until T23 closes |
| ADR-074 is additive on `HttpRequest` | **Holds at the code cut.** `HttpRequest` is a six-component record with `authority` second, and keeps the five-argument constructor as an overload that delegates with `null`; `withAuthority` is `@since 0.12`. Only a record pattern over `HttpRequest` would break, and no emitter writes one. **What a signature diff cannot show is K8**: a CLIENT-mode `HttpConfig` built through the ten-argument overload has no default peer, so its first unaddressed request is refused. B0 answers it in the `*Client` Javadoc |
| `@Saga.version`'s emitter half is ready | **Taken in B0.** `FlowDefinitionBuilder.version(int)` is a `default` method at `0.12.0` |
| Track C unchanged; the SDK cannot be pinned | **Track C is still unchanged** — `GraphEdgeMetadata` is still `(name, targetLabel, relationType)`, and `SagaStepMetadata` carries no `waitForAll` / `failFast`. **Both reasons given for "cannot be pinned" are gone.** SDK `main` builds `exeris-sdk-source-model` and `-source-model-io` at `0.12.0-SNAPSHOT`, and both are in the local repository. The surface is no longer shape-identical to 0.11: **54 top-level annotation types, not 51** (`@RouteAccess`, `@Channel`, `@SharedScope`), with trailing AST components `DomainMetadata.routeAccess` / `.channel`, `ActionMetadata.routeAccess` and `SystemFieldsMetadata.sharedScopeField`, and `SchemaVersion.CURRENT` at `0.12.0`. All four are reserved SDK-side, and none has to be extracted for a 0.12 build to be correct. What remains is the rule, not the artefact: the SDK is still a SNAPSHOT |

**`UNIVERSE`, re-read:** both halves it waited on have landed. `SESSION_KEY_TENANT_ID` and
`SESSION_KEY_SHARED_SCOPE` are constants on `ConnectionInterceptor` at `0.12.0`, and the SDK ask
shipped as `@SharedScope` (`eu.exeris.sdk.annotation.system`) + `SystemFieldsMetadata.sharedScopeField`.
Slice B now waits only on this repo — the processor scanning `@SharedScope` (B0 writes `null`
meanwhile), the repository binding the column, and lifting T29's refusal — plus B0 becoming final.
*(All three shipped later the same day as T29 slice B.)*

**Whole-SPI delta, re-read:** not re-measured member by member (no `javap` pass this time). One
addition the five-type count does not contain is visible at source: `eu.exeris.kernel.spi.websocket`,
ten source files plus `package-info` (kernel ADR-084; the SDK CHANGELOG records it at tier
`preview`). Treat "five added" as a lower bound for the final 0.12.0; "none removed" was not
re-checked.

**What still cannot be done, re-read:** the SDK's second blocker (no source model) is gone. The
first, a final release for both, is what the 0.9.0 cut waits on. B0 itself is applied ahead of it.

## 0.10.0 — scope set 2026-09-30

Expected to pair with kernel 0.13, and with SDK 0.13 if one is needed; if neither is final before
the cut, 0.10.0 cuts on the `0.12.0` pins. Order, gates and the Java/TS pairing of every item below
are in the [0.10.0 release plan](https://github.com/exeris-systems/exeris-tooling/blob/e0265c0d405b88190c279deb217812d9fda75e71/docs/0.10.0-release-plan.md). T12 + T17 is the stretch wave
there, and does not hold the cut. Track C, `@SagaTransition` and T48 slice C2 are conditional: each
enters only if its upstream half is final first.

- [x] **J0 build hygiene** (no gate, does not hold the cut): Checkstyle and PMD on the tooling's own
      Java (warn-only first, then enforcing per module), ArchUnit policy tests, the javadoc gate in diff
      mode, and lint of emitted Java in the e2e compile gate.
      *Landed:* the warn-only lint and its baseline (#321), the ArchUnit policy tests and the enforcer
      dependency ban (#325), the javadoc gate over modules brought to it (#326), enforcement in
      `exeris-diagnostics`, `exeris-codegen-core` and `exeris-codegen-maven-plugin` (#327) and then
      in `exeris-codegen-java` and `exeris-processor` (#340), so all five modules enforce, and the
      lint gate over emitted Java (#353); SonarCloud analysis runs from CI after `mvn verify` with the
      JaCoCo and vitest lcov coverage, and the root POM excludes `src/it` from copy-paste detection
      (#377, which replaces automatic analysis and drops `.sonarcloud.properties`).
- [x] **T53, the seam (J3a)** (RFC accepted as ADR-105; founder ruling 2026-10-13: 0.10.0 cuts with
      the seam only): J3-1 (ADR-105, #359) and J3-2 (#369). The extraction, the table, the OpenAPI
      security block and the data half of S3 move to 0.11.0 (see **0.11.0**). D10 resolves with S3's
      data-independent half.
      *Landed:* J3-2 (#369), the seam: `Application` binds `HTTP_ROUTE_POLICY` and a generated
      policy abstains everywhere; J3-1 is ADR-105 itself (#359).
      *Moved to 0.11.0:* J3-3 (processor extraction, the obligation-12 table, `route-policy.json`
      and its conformance test), J3-4 (the ADR-079 OpenAPI security block) and the data half of S3,
      gated on exeris-sdk#161 in a final SDK 0.13; the latest final SDK is 0.12.0, which 0.10.0 pins.
      *Landed (S3, the data-independent half, ADR-105 obligations 22 and 23):* the invented
      `<ENTITY>_PERMISSIONS` constants and the role bypass are deleted (#388); the bearer
      interceptor is emitted only when a route demands identity, none does yet, and
      `KernelStrategy.getDefaultHeaders` is deleted (#389).
- [x] **TS wave S6 — `@View` pages for exeris-web:** CUSTOM blocks compile with their props, LIST
      items are `<li>`, the generated `<h1>` can be omitted, pages-only output into an existing app with
      manifest-owned rewrites, a views-only `init`, and opt-in SSG. HERO's look waits on `.exeris-hero`
      in `@exeris/ui-kit` 0.5; SEO fields, a per-view heading switch and typed block props wait on the
      SDK presentation IR.
      *Landed:* #334 (CUSTOM blocks, props, LIST, heading), #335 (pages-only, owned writes, init), #337
      (SSG).
      *Open, upstream or conditional:* the HERO look (`@exeris/ui-kit` 0.5), SEO metadata and the
      per-view heading switch, and typed block props (SDK presentation IR).
- [ ] Track C (SDK record changes), `@SagaTransition`, T12 + T17.
- [ ] **EV1-stream per-action driver** (ADR-044 amendment first): the streaming action runs, and its
      triggered events stream back. Moved from 0.9.0 on 2026-10-02; the open questions are under
      **EV1-stream**. The 0.9.0 streaming-action warning is removed (J4-1).
      *Landed:* J4-1 (#360): the handler runs the action and streams its triggered events; J4-2
      (#372): `realTimeApi` emits `GET {base}/{id}/stream`, and `message`, `open` and `error` join the
      reserved frame names.
      *Landed (S4):* the TS spectate client of a `GLOBAL` entity (#384); the per-action TS clients
      for tenant-partitioned entities (#385).
      *Open:* the result frame, which waits on exeris-sdk#191; the live view and spectate route of a
      tenant-partitioned entity wait on exeris-kernel#600 (T59).
- [ ] **T59 — tenant isolation on stream routes** (the same ADR-044 amendment): the tenant guard in
      the entity-level and the per-action stream handler, an RLS `findById` before a per-action stream
      opens, and an isolation key on the events a live view forwards, so a stream delivers only its
      own tenant's events. The key is a kernel ask: `EventDescriptor` carries none. If the kernel adds
      the key, removes the 0.9.0 `EXT-PROC-1014` refusal; `exeris-codegen-ts` then extends the live
      view and the spectate client, which a `GLOBAL` entity already gets, to tenant-partitioned
      entities.
      *Landed:* the per-action half, J4-1 (#360); the spectate route, J4-2 (#372), `GLOBAL`-only
      while `EXT-PROC-1014` stands. *Open:* the entity level and the tenant-partitioned spectate
      route wait on exeris-kernel#600. The TS per-action clients for tenant-partitioned entities
      are emitted (wave S4); each answers `stream-error` until the route policy binds the storage
      context (T53).
- [x] **Bridge contracts (wave J2b, ADR-097):** a committed generator catalogue that maps every path
      the Java pipeline writes to its generator, held to the code by a completeness test and an
      end-to-end conformance test; and `exeris-codegen-cli`, a launchable shaded jar of the Java
      generator, in `exeris-tooling-bom` only. For `exeris-ai-bridge`'s `build-explain_artefacts`
      and `build-preview_generation`. Does not hold the cut.
      *Landed:* ADR-097 and the catalogue, with `docs/generators.md` (#328); `exeris-codegen-cli`
      (#333); the bridge's `ADR-097.link.md` stub (exeris-ai-bridge#54).
- [x] **`@PrimaryKey` rename (wave J5, ADR-104):** `@ExerisDomain(primaryKeyField)` names the key
      across the migration, the repository, the foreign-key target, the Java and TS models and the
      OpenAPI schema; the route variable stays `{id}`. The key is a `UUID`.
      *Landed:* J5-1 (#354), J5-2 (#357) and J5-3 (#363, the switch-over). J5-2, the TypeScript
      resolver (`exeris-codegen-ts/src/core/primary-key.ts`): every emitter that writes the entity
      key reads it from `primaryKeyField`. The view `@for` track key and the form's foreign-key
      picker helper read the default key name, since neither holds the bound entity's metadata.
      J5-1, the Java resolver: every Java site reads the key through `PrimaryKeys`.
- [ ] **J5b, the `@PrimaryKey` marker (ADR-104):** the processor reads the field marker into
      `primaryKeyField`. Conditional on exeris-sdk#187 item 1, the `-io` reader half (ADR-042).
- [x] **Maven coordinates move to the `eu.exeris` group** (founder decision 2026-10-06). Every
      module is published as `eu.exeris:<artifactId>`, the group of the kernel and SDK artefacts; the
      artifactIds and the Java packages (`eu.exeris.tooling.*`) are unchanged. 0.9.0 and earlier stay
      under `eu.exeris.tooling`, with no relocation POM. Recorded in ADR-091 Amendment 4 and ADR-095
      Amendment 1; consumer steps in `docs/MIGRATION-0.x-to-1.0.md`, 0.10.0 train.
- [x] **The 0.10.0 release PR switches the README quick start to `eu.exeris` and `0.10.0`.**
- [x] **Carried from 0.9.0 "Alongside, no gate"** (TS wave S2): the `npm start` proxy prefix
      (`proxy.conf.js` with a header-based `bypass`, verified against a real `ng serve`), codegen-ts
      lint in CI, and deleting `KernelStrategy.generateClientCode` / `getRealTimeConfig`, which have
      no production caller.
      *Landed:* the dead `KernelStrategy` methods are deleted (#323); codegen-ts has an
      `eslint.config.mjs` and `build.yml` runs `npm run lint` before vitest (#348); and `npm start`
      proxies the entity paths through `proxy.conf.js` with the `bypass` (#351).
- [x] **Issues placed in 0.10.0:** #304 (form gaps, closed by #350 and #366), #271 (one header
      helper, done in #322), #309 (`GraphMetadata.queries` written `null` when not extracted, done in
      #317), #310 (an entity with no `id` field — a processor error, done in #316 as
      `EXT-PROC-1015`; the TS model carries the key `primaryKeyField` names, done in #363).
      *Landed:* #304 items 1-3 (#350): an `inCreate = false, inUpdate = true` field gets an edit
      control, a self-referencing picker skips the record being edited, a failed options request
      shows an error. *Decided:* #304 item 4, the 100-row picker, is a recorded limit: the picker
      lists one page of the ADR-096 list route (`MAX_SIZE` 100) and says so beside the select when
      the response reports rows beyond it (`last` false). Server-side search on the list route (an
      ADR-096 amendment, Java and TS) and a combobox on it, once `@angular/aria` is stable, are
      0.11.0 work (#366).
- [x] **Debts with no gate** (Java wave J2, TS wave S2): the `@DomainEvent` strict-mode call site
      (T11), the T30 classpath check in `exeris:generate`, a golden OpenAPI document compared on
      both JDK rows, a reflective check of the inert-registry keys against the SDK, the T58 residue
      (`Partial<Create>` sent over `PUT`), and the `TODO` that `form-gen.ts` writes into generated
      code. *Landed:* the `form-gen.ts` TODO (#323); a debt this list did not name: metadata is
      read in a defined order, so the auto-detected base package does not depend on the
      filesystem (#320, `EXT-GEN-3104`); the T58 residue, TS side: `<Entity>Update` is the whole
      record (#349); T30: `exeris:generate` warns `EXT-PLUG-2004` naming a compile dependency the
      generated code imports and the build lacks (#341); the OpenAPI golden, compared byte for
      byte, with every schema typed and each action's request schema defined (#342); the
      registry-key check, every strict-audit key resolved against the SDK annotations jar (#339);
      T11, the `@DomainEvent` call site under `-Aexeris.strict` (#352); a composed `Application`
      registers its conductor as an unnamed resource (#355).
      *Landed after:* the Java update keeps `created_at` and every other server-owned column
      (ADR-090 Amendment 1); a `PUT` keeps the read-only fields through `updateFromRequest` while
      an action's `update` writes them, and the `<Entity>UpdateDto` describes the body the update
      writes from (ADR-090 Amendment 2, #374); the same two decisions for the Java update (#367) and
      the TS update type, schema and edit body (#368, #375); the create and update bodies follow the
      published schemas, and the create body leaves out every server-owned field (ADR-090
      Amendments 3 and 4, #380, #382, #381); `-Aexeris.strict` reports a name written on a
      nested-class `@DomainEvent` (#370, closes #358).
- [x] **Jackson pins and a release-readiness check** (#346): Jackson 3.2.3 and 2.18.11, with a
      check that the pins are consistent before a release.
- [x] **ADR-044 Amendment 2** also decides the GET route for a per-action stream (`EventSource` is
      GET-only) and the `EventBusService` default endpoint, which no server route serves.
      *Landed:* the GET route, J4-2 (#372); the endpoint, S4 (#383): the consumer supplies it as
      `eventBusEndpoint`, there is no default, and `EventBusService` is not emitted without it.
- [x] **Triage two dog-food findings this file does not record yet:** the repository's
      `save`/`update` split with no upsert, and codegen-ts writing LF into a CRLF tree (triaged
      below).
      *Upsert disposition (#313), founder decision 2026-10-08: none in 0.10.0.* The REST contract is
      `POST` = create and `PUT` = update of an existing row, `404` when it is absent (ADR-076); an
      upsert would change what `PUT` means. A consumer that needs one adds it by hand in its
      repository. A repository-only upsert method may be reconsidered for 0.11.0.
      *CRLF disposition: a tooling defect, placed in TS wave S2.* Read from the source: every
      emitted string is `\n` (the only `\r` in `exeris-codegen-ts/src` is a regex that strips one),
      and `writeGeneratedFiles` writes with `writeFileSync(full, content)`, no conversion. The
      rewrite decision is `planWrites` in `src/output/writer.ts`:
      `onDisk.equals(Buffer.from(content))`, a byte comparison. A file the consumer keeps as CRLF
      never equals the LF content, so every owned, non-seed file is `rewrite` on every run, however
      little changed: the run reports them as rewritten and touches the working tree. Under git
      `core.autocrlf=true` the checkout is CRLF, so each regeneration rewrites the whole tree to LF;
      git normalizes on `add`, so `git diff` is mostly empty and the cost is mtime churn, watcher
      rebuilds and a misleading rewrite count; where CRLF is committed (`autocrlf=false`), the diff
      is the whole tree. Seed files are unaffected (an owned seed that differs is `keep-seed`), and
      the manifest reader (`split('\n')` then `trim`) and `carriesGeneratorMarker` already tolerate
      CRLF. The Java `OutputWriter` writes every file unconditionally with `Files.writeString`,
      never compares, and is LF too, so it has no equal-content decision to get wrong. Neither the
      scaffold nor the Java output includes a `.gitattributes` or `.editorconfig`, so nothing tells
      git or the editor what the tree's line endings are. The fix is small and local: compare with
      CRLF folded to LF, so an unchanged file stays `unchanged`, and when a differing file on disk
      is CRLF write the content as CRLF, keeping the consumer's convention. Row "Line endings" in the
      [0.10.0 release plan](https://github.com/exeris-systems/exeris-tooling/blob/e0265c0d405b88190c279deb217812d9fda75e71/docs/0.10.0-release-plan.md), wave S2. Landed in #361: a file is
      compared with CRLF folded to LF, and a replaced file that is CRLF on disk (a line ending, every LF
      preceded by CR) is written as CRLF; a mixed file is written as LF.
- [x] The removals below.
- [x] **Pre-cut end-to-end matrix** (#371, closed): the generated sample app's `ng build` and `ng test` now
      also cover a UNIVERSE entity (`Listing`, with its `@SharedScope` field `scopeId` and a foreign
      key into `Product`), a `readOnly` field (`Product.sku`) and a `required` + `readOnly` field
      (`Product.catalogCode`) (#394); the booted Java matrix and the Java-side parity fixtures
      landed in #395, #396 and #400, the PostgreSQL boot as the `e2e-postgres` CI job. The matrix
      found four generator defects, fixed before the cut: a declared `Integer` version (#399), the
      route policy deciding on the path without its query string and on `HEAD` as `GET` (#395), an
      absent `inCreate` / `inUpdate` read as `false` in both loaders (#402), and a foreign-key
      violation answering `422` or `409` instead of `500` (#403).
- [x] **`exeris-initializr`** (ADR-091 Amendment 5, #393; does not hold the cut): a launchable jar that writes
      a new project on `exeris-app-parent` and `exeris-app-starter`, backend-only or e2e, PostgreSQL by
      default, with the two-pass first build scripted, and two invoker fixtures that build what it
      writes. Frontend-only waits on #391.

**Not placed in a milestone**, because the next step belongs to another repository:
`@SagaStep.parallel` (a kernel contract for concurrent flow steps, getting a milestone when its
upstream half lands). C2 (`@Encrypted` / `@RowLevelSecurity`) is closed as won't-build (row J9, #435).

**`@exeris/codegen-ts` → npmjs** ships in 0.9.0, in lockstep with the reactor; the 0.9.0 cut
waits for the TS scope in the [codegen-ts track plan](https://github.com/exeris-systems/exeris-tooling/blob/2d33bcac5c6e95b65abb4b1330f91233bc640153/docs/codegen-ts-track-plan.md) (P1–P21).
The TS side is further behind than the Java side, and it is what a `@View` front end is generated
from.

### Removals due in 0.10.0

Each of these is deprecated in 0.9.0 and kept for that one release, so an app regenerated on 0.9.0
keeps compiling where it still uses one. 0.10.0 removes them.
- [x] **The default-table-change warning (T6).** It exists for the 0.8 → 0.9 regeneration, and it
      warns on every build of an entity whose derived table moved, including in a project that never
      had the old table. Delete `warnDefaultTableChange` and its tests.
- [x] **`restore()` on a soft-delete entity's `<Entity>Service` and `<Entity>Store` (T58).** Delete
      its emission from `service-gen.ts` and `store-gen.ts`, the conditional `throwError` import,
      and `RESTORE_UNSUPPORTED`.
- [x] **`tenantId` in the DTOs of a tenant-partitioned entity with no `systemFields` block (T36).**
      Delete `deprecatedDtoOwner` and `DEPRECATED_OWNER_DOC`, and add the owner to
      `systemFieldNames`' no-block branch, so the `…Create`/`…Update` types and the create schema
      omit it as the OpenAPI does.
- [x] **`apiVersion` in the emitted environment files (T38).** Delete it from
      `generateEnvironmentFile`, `resolveApiSettings` and the KERNEL strategy's `ClientConfig`.

## 0.11.0 — SDK annotations to emitted output, scope set 2026-10-07

Pins SDK 0.13.3 and kernel 0.13.1, both final on Maven Central. Order, gates and the Java/TS
pairing are in [`docs/0.11.0-release-plan.md`](docs/0.11.0-release-plan.md). Every extraction row
reads an SDK 0.13 half: the `-io` reader half under ADR-042 (exeris-sdk#187, exeris-sdk#161) or a
carrier (exeris-sdk#186).

- [x] **A1 pins** (#447): SDK 0.13.0 and kernel 0.13.0 in both BOMs, and the 0.13 shapes that need no
      extraction (both lifecycle flags written, `SchemaVersion` 0.13.0, `pluralName`, #431).
- [ ] **Wave 0, decisions**: RFC/ADR for the `@Blob` routes; ADR-058 amendment for the generated
      integration tests (#408); ADR-096 amendment for list route search (#365); the `@ActionParam`
      refusal (#422); the graph-property payload encoding (kernel ask); `customBlocks` (#417,
      stretch); the `@GraphQuery` decision between the kernel and the SDK.
      *Landed:* ADR-108 and RFC-2026-11-01 for the `@Blob` routes (#470); ADR-058 Amendment 1
      (#512); ADR-096 Amendment 4 (#515); the `@ActionParam` refusal, `EXT-PROC-1020` (#459); the
      graph-property payload encoded as UTF-8 JSON, the Community driver's encoding, recorded in #474.
      *Open:* `customBlocks` (#417, stretch) and the `@GraphQuery` decision.
- [x] **T4 TCK binding**: `exeris-sdk-tck` bound to the processor, every extraction removing its
      facet; at the cut `unsupportedFacets()` is empty. Gate: exeris-sdk#249 (the corpus declares
      no primary key) in a final 0.13.x.
      *Landed:* the producer, reader and reader-parity bindings with the facet ratchet (#464), and
      the last facet, `BLOBS` (#479): `unsupportedFacets()` is empty.
- [x] **JB1–JB4 correctness**: writer path traversal (#430), static fields (#421, done in #451),
      the `@Action` parameter refusal (#422), the generated tenant policy (#429, #428).
      *Landed:* #452 (JB1), #451 (JB2), #459 (JB3), #466 (JB4).
- [x] **J1 `@PrimaryKey`**: the field marker, read into `primaryKeyField` (ADR-104).
      *Landed:* #461.
- [x] **J2 + S1 `@GraphProperty`, `@UIGroup`**: graph node properties in the graph-sync upsert and
      the 0.13 `GraphEdgeMetadata` (#444, #437, #438); grouped sections in the generated forms and
      detail views.
      *Landed:* the extraction in the SDK 0.13 shape (#462); edge direction, weight and node
      properties in the graph sync (#474); the `@UIGroup` sections (#471). #438 stays open for
      `@Channel`, which is 0.12.0.
- [x] **J7, J8, J9**: saga trigger, compensation and retry (#432, #434, #433, #446);
      `ActionMetadata.resultType` (#436); the strict audit against SDK 0.13 (#435, #442).
      *Landed:* J7 (#475), J8 (#472), J9 (#476).
- [x] **J3 + S2 `@Blob`**: after its wave 0 ADR.
      *Landed:* the extraction, the field routes, the `BLOBS` facet and the TS client (#479), on
      ADR-108 (#470).
- [x] **J5 + S4 `@QueryParam`, `@NavMenu`, `@Tab`** (#440).
      *Landed:* `@QueryParam` on both sides (#464); `@NavMenu` and `@Tab` (#477).
- [x] **J6 + S5 T53 route policy, the data half** (#439): processor extraction of `permissions` and
      `routeAccess`, the obligation-12 table, `route-policy.json` with its conformance test, the
      OpenAPI security block (ADR-079), and the TS guards that read the declared names
      (ADR-105 J3-3, J3-4 and S3).
      *Landed:* the extraction, the table and `route-policy.json` (#478); the OpenAPI security block
      (#483); the TS guards and the `fetch`-based stream client for a route that demands an identity
      (#481).
- [x] **J10 + S8 list route search** (#365), after its ADR-096 amendment.
      *Landed:* #515, with ADR-096 Amendment 4.
- [x] **S6 `@View` page gaps** left open by 0.10.0 wave S6: the view's name in its route (#413), the
      prerender list under `scaffold: false` (#414), `viewHeading` per view (#415), typed CUSTOM block
      props (#416); stretch: SEO fields (#412, upstream: SDK presentation IR), no hand-maintained
      `customBlocks` map (#417).
      *Landed:* #456 (#413), #458 (#414), #457 (#415), #460 (#416).
      *Open, stretch:* #412 and #417, which do not hold the cut.
- [x] **T1–T3, T5, T6 coverage**: generated Java and TS tests (#407); the first slice of opt-in
      generated integration tests on H2 (#408); per-file vitest thresholds; processor-compiled e2e
      fixtures for `@UI`, `@View`, `@GraphEdge`, `@RouteAccess`.
      *Landed:* T1, generated Java tests for actions, versioning and soft delete (#473), and for the
      stream handlers and the route policy (#505); T2, TS store and form specs (#463) and route guard
      and interceptor specs (#506); T3, the integration-test channel (#512, ADR-058 Amendment 1); T5
      (#453); T6, `GraphEdgeSyncE2ETest` (#495) and the `@RouteAccess`, `@UI` and `@View` fixtures
      (#522).
- [x] **Hygiene**: #405 (done, #450); #406; #314, LF line endings for the committed generated tree;
      `fe-app-build` a required check.
      *Landed:* #405 (#450); #406 (#508); #314 (#454, and #455 for a new project); `fe-app-build`
      (`ng build (generated sample app)`) is a required status check on `main`, a repository setting.

Not in 0.11.0: `@Channel` (J4, S3 — SDK 0.13 has no reader half for it; 0.12.0, with its RFC/ADR),
generated integration tests on PostgreSQL and tenant scopes (0.12.0), `@Encrypted` /
`@RowLevelSecurity` (C2) and `@GraphQuery`, with the reasons in the plan.

## 0.12.0 — the coverage guard, static sites and services, scope set 2026-11-20

Pins SDK 0.13.3 and kernel 0.13.2, both final on Maven Central. Order, gates and the Java/TS
pairing are in [`docs/0.12.0-release-plan.md`](docs/0.12.0-release-plan.md). It does not wait for
an SDK release: the coverage rows that need a carrier or a reader half SDK 0.13.3 lacks are in
0.13.0 ([`docs/1.0.0-annotation-coverage-plan.md`](docs/1.0.0-annotation-coverage-plan.md)).

- [x] **A0, A1 pins**: the 0.12.0 cycle (#530); kernel 0.13.2 in both BOMs, with Jackson 3.3.0 and
      the PostgreSQL driver its BOM manages.
- [x] **Wave 0, decisions**: the disposition registry ADR (W1); RFC-2026-06-28 accepted and the
      view emitter-shape ADR, `customBlocks` included (W2, W3, #417); ADR-048 Amendment 3 for the
      contract of a backend without `@CapabilityModule` (W4, #391); an ADR-091 amendment for the
      service workspace and run (W5, #423); the RFC and ADR for events across services (W6); the
      event-envelope ADR (W7, #524); the API-surface ADR (W8); the `@Saga.trigger` ADR (W9); the
      rules of #401, #489, #424, #409 and #517 (W10).
- [x] **G1, G2 coverage guard**: the disposition registry and its catalogue test against the
      pinned SDK's `annotation-catalog.json`; the registry repair, with an audit call for every
      annotation family that has none.
- [x] **J1, J2, J6, J14 + S2, S4, S7**: `@ActionParam.description` and `required`;
      `@Field.indexed`; saga descriptions and `@Saga.trigger`; `@ExerisDomain.restApi` and
      `internalClient`; the `@Tab` and `@NavMenu` presentation attributes, action labels from
      `displayName` and the list search box.
- [x] **B1–B10 defects**: initializr input (#532); TS event interfaces (#524); an entity-bound
      `LIST` without children; a form with no editable field (#492); an index on a `List` column
      (#517); the two-pass build (#424); a standalone `@Saga` (#489); absent `inCreate` and
      `inUpdate` (#401); `zod`; a nested `<main>`.
- [x] **B11–B15 pre-cut defects**: metadata and ZIP bytes that depend on the machine (#627); a
      service that only receives events (#628); list types and required action parameters (#629);
      `writeOnly` and a `static` `@Action` (#641); a read-only field set by a `POST` body (#640).
- [x] **V1–V8, V10 static site from views** (#441): a view added after the first generation; a
      not-found page; content blocks with typed props; a site shell from `@View.layout`;
      `sitemap.xml` and `robots.txt`; custom blocks without a hand-kept map (#417); unread `@View`
      attributes in the strict audit; a processor-compiled view through to `ng build`.
- [x] **M1–M7 services**: every backend publishes its contract (#391); Java peer types and the
      peer client, the client slice of ADR-048 (T12); a `@Requires` on a kernel
      SPI type (#409); an initializr workspace of several services; one command to run a generated
      backend, with Dockerfiles and compose services (#423); a broker in the scaffold; an npm
      consumer of a peer's contract (#391).
- [x] **M8 an example saga that outlives its process** (#621, ADR-091 Amendment 10):
      `--durable-saga` writes an entity whose saga waits for a decision, the application code that
      resumes it at boot and a script that kills the container while sagas wait.
- [x] **R1–R3 events across services**: the event specification in the contract; a generated
      subscriber for a peer's events, on `EventEngine` SPI types only; an e2e test of two generated
      services and a broker.
- [x] **T1, T2, H1**: the initializr option for the generated integration tests (#516);
      integration tests on PostgreSQL and tenant scopes (#518); fragment paths in accepted ADRs
      (#528).
- [x] **H2**: the code and documentation drifts (#526, #493), with a compatibility gate on the
      public Java API.
- [x] **H3**: the npm and Maven dependencies at their newest versions (#643, #646).

Not in 0.12.0: the coverage rows that wait on an SDK half, `@Channel` among them (#438); a
replicated table of a peer's entity, `@Projection` and `@EventHandler` (#425); entity pages and
build-time data in a prerendered site (#441); SEO per view (V9, #412), which is in 0.13.0 and
waits on the SDK fields of exeris-sdk#282; a `@Requires` satisfied by a declared peer (T17,
ADR-048 Amendment 3 item 11); #443 and #445, which go with the SDK 1.0 pin. The reasons are in
the plan.

## Versioning policy

- **0.x** — generated code shape may change in any release; consumers regenerate after every tooling bump
- **1.x** — generated code shape changes only via additive minors; deprecation cycle for breaking changes
- Output artifact compat is the headline contract — Maven plugin API is secondary
- **A release tag carries a final version in the POM.** `v0.7.0` is the first one that does: `v0.5.0`
  and `v0.6.0` were both tagged with the reactor still at `X-SNAPSHOT`, which no sibling repo does
  (`exeris-sdk` `v0.10.0` → `0.10.0`, `exeris-kernel` `v0.11.0` → `0.11.0`). A tag pointing at a
  mutable coordinate is a tag nobody can resolve. The cut is: release PR sets the final version →
  tag that commit → deploy (Maven Central, from 0.9.0) → a follow-up PR opens the next cycle at `X+1-SNAPSHOT`. Separately and still
  binding: no cross-repo dependency may be a SNAPSHOT at a cut — release upstream first, pin the
  final, then tag.
- **The Java API baseline moves at the cut.** `japicmp.baseline.version` in the root POM names the
  release the `java-api` job compares the published jars with. The next-cycle PR sets it to the
  version just published and deletes the `<exclude>` entries of the module `semver` profiles, which
  accept breaks against the old baseline only; `release-readiness.sh` fails a baseline that is a
  SNAPSHOT or the version being released.
- **MIGRATION's open train is assembled at the cut.** Each change writes its consumer step as one
  file under `docs/migration/<version>/` instead of editing `docs/MIGRATION-0.x-to-1.0.md`, so open
  pull requests do not conflict on it ([format](docs/migration/README.md)); `build.yml` checks every
  fragment. The release PR runs `python3 tools/migration/assemble-migration.py --release <version>`,
  which inlines the fragments into the train in filename order and deletes them, and
  `tools/release-readiness/release-readiness.sh` fails a release whose fragments remain. The
  next-cycle PR opens the next train's heading and marker block.
- **`@exeris/codegen-ts` versions in lockstep with the Maven reactor.** One tag `vX.Y.Z` releases
  both, so `exeris-codegen-ts/package.json` (and its `package-lock.json`) carries the root POM's
  project version at every commit, `-SNAPSHOT` line included. Both the release PR and the
  next-cycle PR set it alongside the POM: `mvn versions:set -DnewVersion=X -DgenerateBackupPoms=false`
  plus, in `exeris-codegen-ts/`, `npm version X --no-git-tag-version --ignore-scripts`. Three checks
  hold it: `npm run check:version` in the `vitest run --coverage (exeris-codegen-ts)` job on every
  PR, the tag check in `release.yml` (a tag whose version differs from `package.json` releases
  nothing), and `tools/release-readiness/release-readiness.sh`.
- **The npm half of a cut goes second, and it is staged.** `release.yml` stages `@exeris/codegen-ts`
  on npmjs from the same tag, in a job that needs the Maven job and runs in the `npm-publish`
  environment. Maven goes first because it is the half with an undo: an unpublished Central
  deployment can be Dropped, an npm version can never be reused. The cut therefore continues: tag →
  Maven deployment uploaded and gated → **Publish in the Central Portal** → approve the
  `npm-publish` job → it waits until the release's POM is on Maven Central, runs the tests, and runs
  `npm stage publish` with provenance → **approve the staged version with 2FA** (`npm stage approve
  <stage-id>`, or the package's Staged Packages tab on npmjs.com), and only then is it live. This is
  the model `exeris-sdk` uses for `@exeris/ui-kit` (ADR-094 Amendment 1): CI holds a token that can
  only stage, never make a version live. A Dropped deployment leaves npm untouched; if the npm job
  fails after Maven is published, re-run it (it skips a version npm already has). A
  `workflow_dispatch` never stages to npm: it packs, uploads the tarball as a run artifact and runs
  `npm stage publish --dry-run`. Every PR runs `npm pack --dry-run` and fails on a tarball holding
  anything beyond `dist/**/*.js`, `package.json`, `README.md` and `LICENSE`; the readiness gate
  checks the publication metadata (`repository`, `files`, `publishConfig.access`, the bin, LICENSE)
  and refuses a `-SNAPSHOT`.
- **npm setup the job relies on.** On npmjs, the `exeris` organisation owns the `@exeris` scope. The
  repository secret `NPM_TOKEN` is a granular access token with "Read and write (stage only)" on
  `@exeris`, as in `exeris-sdk`. On GitHub, the `npm-publish` environment has the founder as a
  required reviewer, which makes the approval the hold point between Publish in the Central Portal
  and staging the npm half.

## Tracking

- Per-milestone follow-ups: see open issues with `milestone: 0.X.0` label
- Round-1/round-2 review deferrals: [issue #2](https://github.com/exeris-systems/exeris-tooling/issues/2)
