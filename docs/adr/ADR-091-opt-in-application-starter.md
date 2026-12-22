---
title: "ADR-091 — Publish an opt-in application starter, so a consumer does not hand-write its build"
type: adr
visibility: public
owning-repo: exeris-tooling
status: active
slug: adr/ADR-091
---

# ADR-091 — Publish an opt-in application starter, so a consumer does not hand-write its build

- **Status:** ACCEPTED (2026-09-30) · amended 2026-10-01 (Amendment 1 — backend, frontend and backend + frontend; Amendment 2 — starter scope, publication metadata, starter version) · amended 2026-10-02 (Amendment 3 — the release profile list) · amended 2026-10-06 (Amendment 4 — Maven coordinates move to the eu.exeris group) · amended 2026-10-13 (Amendment 5 — a new project, written by exeris-initializr) · amended 2026-10-30 (Amendment 6 — a new project pins its generated trees to LF) · amended 2026-11-07 (Amendment 7 — the app BOM manages H2 and the parent runs the generated integration tests) · amended 2026-12-15 (Amendment 8 — a workspace of several services, a launchable jar, containers, and the application's migrations before start) · amended 2026-12-15 (Amendment 9 — the app BOM manages the PostgreSQL module of Testcontainers) · amended 2026-12-17 (Amendment 10 — an example saga that survives the death of its process) · amended 2026-12-22 (Amendment 11 — the plugin versions an application gets are the parent's pins)
- **Deciders:** the founder (scope); `exeris-tooling` (module layout)
- **Repo:** `exeris-tooling`
- **Scope:** tooling / build (consumer-build contract)
- **Visibility:** public
- **Milestone:** 0.9.0, published to Maven Central (`ROADMAP.md`, "0.9.0 sequencing", Scope group 3)
- **Relates to:** ADR-078 (narrows its premise; does not supersede it)
- **Supersedes / superseded by:** —

## Context and Problem Statement

`exeris-tooling` emits a generated application's sources, migrations and OpenAPI, and no build file.
Every consumer therefore writes the following by hand:

| What | Scope / binding | Why it is needed |
|---|---|---|
| `eu.exeris:exeris-sdk-annotations` | `provided` | The annotations are `@Retention(SOURCE)` (`exeris-sdk/exeris-sdk-annotations/src/main/java/eu/exeris/sdk/annotation/ExerisDomain.java:72`), so they are needed by javac and the processor, never at run time. |
| `eu.exeris:exeris-kernel-spi`, `exeris-kernel-core` | `compile` | The generated sources import them (`KernelApplicationGenerator.java:548-549` writes this into the emitted `Application` Javadoc). |
| A runtime driver — `eu.exeris:exeris-kernel-community` | `runtime` | Every subsystem provider arrives from it through `ServiceLoader`; Core registers none. ADR-078 gates its absence. |
| A JDBC driver | `runtime` | The application's database. |
| `tools.jackson.core:jackson-databind` (Jackson 3) | `compile`, conditional | A repository for an entity with a `List<X>` field imports `tools.jackson.databind.ObjectMapper`, `tools.jackson.core.JacksonException` and `tools.jackson.core.type.TypeReference` (`KernelRepositoryGenerator.java:124-128`, condition at `:178`). |
| `eu.exeris:exeris-sdk-composition-runtime` | `compile`, conditional | With at least one `@CapabilityModule`, the emitted `Application` imports `eu.exeris.sdk.composition.runtime.CompositionConductor` (`KernelApplicationGenerator.java:160`, `:550-554`). |
| `eu.exeris.tooling:exeris-processor` | `annotationProcessorPaths` | Writes `DomainMetadata` JSON during `compile`. |
| `eu.exeris.tooling:exeris-codegen-maven-plugin` | `generate` at `generate-sources`; `verify-capabilities` and `verify-runtime` at `process-classes` | `GenerateMojo.java:72`, `VerifyCapabilitiesMojo.java:42,46`, `VerifyRuntimeMojo.java:41-47`. A goal nobody binds does nothing (ADR-078, Trade-offs). |
| `release 25`, Maven 3.9 | compiler / enforcer | The reactor's own floor (`pom.xml:107-109`, `pom.xml:179-196`); the plugin loads into Maven's JVM. |
| A `<resource>` for generated migrations and OpenAPI | build | See below. |

The last row is a defect a consumer meets without being told. Every generated file is written under
one root, `${project.basedir}/src/main/generated/java` (`GenerateMojo.java:82`;
`CodegenPipeline.java:656` writes each file at `GeneratedFile.relativePath()`,
`GeneratedFile.java:39-42`). Flyway migrations are emitted into package `db/migration`
(`KernelFlywayGenerator.java:125`, also `KernelSharedScopeMigrationGenerator.java:126`,
`KernelApplicationGenerator.java:350`) and OpenAPI into `openapi`
(`KernelOpenApiGenerator.java:36`). The plugin registers that root as a **compile source root**
(`GenerateMojo.java:220-221`) and as nothing else. Maven compiles `.java` files from a source root
and copies nothing else from it to `target/classes`, so the generated `.sql` and `.yaml` files are not
on the application's classpath unless the consumer adds a `<resource>` entry.

**No POM in the ecosystem declares the whole set.** The fourteen `exeris-caps-*` capability modules
bind `generate` and `verify-capabilities`; none binds `verify-runtime` and none declares
`exeris-kernel-community`. `exeris-e2e-tests` drives the pipeline in-process
(`KernelCodegenE2ETest`, `KernelCodegenCompileTest`, `GeneratedTestsE2ETest` call the pipeline and
`javax.tools.JavaCompiler` directly) and does not depend on `exeris-codegen-maven-plugin`; the plugin
module's own tests are unit tests (`exeris-codegen-maven-plugin/src/test/java/.../*MojoTest.java`)
and it has no `src/it`. **The Maven plugin has never been run end to end by any test.**

**`exeris-tooling-bom` cannot be handed to a consumer.** Its parent is the reactor root
(`exeris-tooling-bom/pom.xml:6-10`); it manages build-internal libraries — JavaPoet (`:75`),
Jackson 2 (`:78`), swagger-parser and swagger-core (`:88`, `:95`), compile-testing (`:104`), H2
(`:113`) — and it manages neither `exeris-codegen-maven-plugin` nor any `pluginManagement`. Importing
it would pin a consumer's Jackson 2 and H2 to tooling's internal choices while leaving the plugin
unmanaged.

ADR-078 lists "emitting a `pom.xml` or a dependency fragment" as out of scope, on the premise that
"tooling does not own the consumer's build".

**The question this ADR answers:** how does a consumer get a correct build for a generated
application — the dependency set, the processor, the three bound goals and the resource wiring —
without tooling emitting a build file?

## 🏁 The Decision

**`exeris-tooling` publishes three opt-in POM modules — `exeris-app-bom`, `exeris-app-parent` and
`exeris-app-starter` — that a consumer may build on. The generators never emit any of them, nor any
other build file.**

**Concrete obligations:**

1. **`exeris-app-bom` (packaging `pom`) names a tested triple.**
   - `dependencyManagement` for `exeris-processor` and the kernel (`exeris-kernel-spi`,
     `exeris-kernel-core`, `exeris-kernel-community`, `exeris-kernel-community-testkit`) and SDK
     (`exeris-sdk-annotations`, `exeris-sdk-composition-runtime`) artefacts, at exactly the versions
     this tooling release was built and tested against — the values of `exeris.kernel.version` and
     `exeris.sdk.version` in `exeris-tooling-bom` (`exeris-tooling-bom/pom.xml:72`, `:44`) at the
     release commit — and Jackson 3 (`tools.jackson.core:jackson-databind`) at the kernel's line,
     the value of `jackson3.version` (`exeris-tooling-bom/pom.xml:87`).
   - `pluginManagement` for `exeris-codegen-maven-plugin` at the tooling version.
   - **Every tooling, kernel and SDK version in it is a literal, or a property whose value is a
     literal** — never `${project.version}` or any expression derived from it. Values that
     `exeris-app-parent` passes on by inheritance are interpolated in the *consumer's* model, where
     `${project.version}` is the consumer's own version. (An imported BOM is interpolated in its own
     context, so the import route would be safe either way; the parent route is not.)
   - `exeris-kernel-community-testkit` is managed for the application's own tests only. The generated
     tests do not import it — `Kernel*TestGenerator` emits imports from `eu.exeris.kernel.spi.*`,
     `org.junit.jupiter.api` and `org.assertj.core.api` alone — so an application declares it only
     to boot a kernel in tests it writes itself.
   - It manages nothing else: no JavaPoet, swagger, Jackson 2, H2, compile-testing, JUnit or
     AssertJ entry. *(Amended: see Amendment 2.)*
   - Release order is kernel → SDK → tooling, so the tooling version is the last of the three to be
     fixed and names the triple. A tooling release whose BOM names a `-SNAPSHOT` kernel or SDK
     version violates this obligation.

2. **`exeris-app-parent` (packaging `pom`, parent `exeris-app-bom`) wires the build.**
   - `maven.compiler.release` 25.
   - `maven-enforcer-plugin`: JDK `[25,)` and Maven `[3.9,)`.
   - `maven-compiler-plugin` with `exeris-processor` on `annotationProcessorPaths`.
   - `exeris-codegen-maven-plugin` with `generate` (`generate-sources`), `verify-capabilities` and
     `verify-runtime` (`process-classes`) bound.
   - A `<resource>` entry that exposes the generated `db/migration` and `openapi` directories under
     the generated root, so migrations and the OpenAPI document reach the classpath.
   - `maven-surefire-plugin` at 3.2.5 or later (the version the reactor uses, `pom.xml:154-155`),
     configured to run JUnit 5, the runner the generated-test channel requires (ADR-058).
   - It blanks `url`, `licenses`, `developers` and `scm` (the `spring-boot-starter-parent`
     precedent), so a consumer's effective POM does not claim Exeris's project metadata as its own. *(Amended: see Amendment 2.)*
   - It inherits from `exeris-app-bom` rather than importing it, because properties of an imported
     BOM do not reach `<build><pluginManagement>` (`pom.xml:111-114` records this for the reactor
     itself); inheritance carries the plugin version.

3. **`exeris-app-starter` (packaging `pom`, parent `exeris-app-bom`) carries the dependency set.**
   - `exeris-sdk-annotations` (`provided`), `exeris-kernel-spi` and `exeris-kernel-core` (`compile`),
     `exeris-kernel-community` (`runtime`), `exeris-sdk-composition-runtime` (`compile`), and
     Jackson 3 `jackson-databind` (`compile`). Jackson 3 and the composition runtime are `compile`
     because emitted **main** code imports them. *(Amended: see Amendment 2.)*
   - `exeris-kernel-community` is the **default** driver, not the only one. An application on another
     driver (for example an enterprise one) excludes it from `exeris-app-starter` and declares its
     own; `exeris:verify-runtime` checks for registered providers, not for a particular artefact, so
     it accepts any driver (ADR-078).
   - It declares **no JDBC driver** and **no logging backend**. Generated code logs through
     `System.Logger` and binds no facade (ADR-060); which backend, if any, routes it, and which
     database driver the application talks to, are the application's choices.
   - Test libraries are not in the starter: the generated tests' contract is JUnit 5 + AssertJ in the
     consumer's `test` scope (ADR-058 §2), declared by the application.

4. **None of the three inherits `exeris-tooling-root` or `exeris-tooling-parent`.** Inheriting
   either would hand a consumer the reactor's enforcer messages, its `pluginManagement`, the JaCoCo
   gate and, through `exeris-tooling-parent`'s import of `exeris-tooling-bom`, every internal pin.
   - `exeris-app-bom` has **no parent**. A publish-only parent above it would itself be inherited by
     every consumer of `exeris-app-parent`, so there is none. It carries the publication metadata
     Central requires (`name`, `description`, `url`, `licenses`, `developers`, `scm`).
   - **A consumer inherits no publishing.** `exeris-app-bom` declares **no `distributionManagement`**,
     and its publishing profile mirrors the reactor root's `release` profile (`pom.xml:215` onward:
     sources, javadoc, `maven-gpg-plugin`, `central-publishing-maven-plugin`) under an id no consumer
     uses, **`exeris-tooling-release`**. `.github/workflows/release.yml` activates it beside `release`
     (today it passes `-P 'release,!github-packages'`, `release.yml:221,223`). A consumer that runs
     its own `-P release` therefore activates nothing from this chain.
   - With that, `central-publishing-maven-plugin` is declared twice in one reactor — in the root's
     `release` profile and in `exeris-tooling-release` — each with its own `excludeArtifacts`.
     `tools/release-readiness` is extended to check both lists.
   - `exeris-app-parent` and `exeris-app-starter` inherit from `exeris-app-bom`. This parentage is the
     module layout `exeris-tooling` chose inside the scope the founder accepted.
   - All three remain **modules of the tooling reactor** and are versioned with it: a release sets
     one version across every module, these three included.
   - None of the three is in `central-publishing-maven-plugin`'s `excludeArtifacts`
     (`pom.xml:312` onward); all three publish.

5. **Two supported ways to consume, both documented in the README quick start.**
   - **As parent:** `<parent>exeris-app-parent</parent>` plus a dependency on `exeris-app-starter`
     with `<type>pom</type>`.
   - **For an application that already has a parent:** import `exeris-app-bom` in
     `dependencyManagement` and copy the plugin block — compiler with the processor, the three bound
     goals, the `<resource>` entry — from the README quick start. Importing a BOM brings
     `dependencyManagement` only; Maven does not import `pluginManagement` or bindings from it, which
     is why the block is copied.

6. **ADR-078's gate is unchanged.** `exeris:verify-runtime` stays exactly as ADR-078 states it.
   `exeris-app-parent` binds it; a build that does not use the starter binds it itself and keeps
   the gate's full behaviour. This ADR does not supersede ADR-078. It narrows the premise stated in
   ADR-078 §What is NOT in scope — "Tooling does not own the consumer's build" — to **"tooling emits
   no build; it publishes an optional one."** The out-of-scope item that premise is attached to,
   "Emitting a `pom.xml` or a dependency fragment", still holds: no generator writes one.

7. **Verification: a `maven-invoker-plugin` fixture application in the reactor.** It is built on
   `exeris-app-parent` and depends on `exeris-app-starter`, declares only what the starter leaves to
   the application, and runs the real plugin end to end: `generate` → `compile` →
   `verify-capabilities` → `verify-runtime` → the generated tests. It fails when an emitter starts
   importing a type the starter does not carry. The fixture is not deployed.

## Consequences

### ✅ Positive Outcomes

- **[+] A one-file build.** A consumer's POM is a parent, one starter dependency, a JDBC driver and
  its own code.
- **[+] A tested triple.** The tooling version names one kernel version and one SDK version that this
  release's suites ran against, instead of a consumer choosing three versions independently.
- **[+] The Maven plugin's first end-to-end test.** The invoker fixture exercises the goals in a
  real Maven lifecycle, phase binding and classpath resolution included, which the in-process e2e
  suite cannot reach.
- **[+] The resource defect is fixed for starter users.** Migrations and OpenAPI reach the classpath
  without the consumer discovering that a source root is not a resource root.
- **[+] The starter turns emitter imports into a checked contract.** An emitter that adds a
  third-party import fails the fixture, rather than a consumer's build after release.

### ⚠️ Trade-offs

- **[-] Another published surface to version.** Three more POMs go to Central with every release and
  must stay consistent with what the emitters import.
- **[-] The parent occupies the single `<parent>` slot.** An application with its own corporate or
  framework parent cannot use `exeris-app-parent`; the BOM-import route exists for that case and
  costs a copied plugin block that can drift from the README.
- **[-] Starter versions lag a kernel patch.** A kernel or SDK patch release reaches a starter user
  only when tooling re-releases. A consumer can override a managed version locally, outside the
  tested triple.
- **[-] The starter carries conditional dependencies unconditionally.** Jackson 3 and
  `exeris-sdk-composition-runtime` are on the classpath of an application with no `List<X>` field
  and no `@CapabilityModule`.
- **[-] The two-pass first build (D2) is not solved by the parent.** The processor writes
  `target/classes/exeris-metadata/*.json` during `compile`, after `generate-sources`
  (`GenerateMojo.java:28`; `ROADMAP.md`, D2), so a from-scratch build still needs two passes. The
  README quick start documents it.
- **[-] Kernel and SDK versions are declared in two BOMs.** `exeris-tooling-bom` (what the reactor
  builds and tests against) and `exeris-app-bom` (what a consumer gets) each declare them, and the
  tooling version itself is a literal in the parentless `exeris-app-bom`. `tools/release-readiness`
  fails the release when the kernel or SDK versions in the two BOMs differ.

### 📋 What is NOT in scope

- **Gradle.** No Gradle plugin, platform or convention plugin.
- **The TypeScript / npm side.** `exeris-codegen-ts` packaging is a separate plan.
- **A Maven archetype.** Later; it would generate a consumer POM from these modules, not replace them.
- **Emitting any build file** from the generators — `pom.xml`, dependency fragment or otherwise.
- **Choosing a JDBC driver or a logging backend** for the application.

### 🚫 Non-Goals

- **Making the starter mandatory.** Hand-written builds stay supported, with every gate they bind.
- **Serving tooling's own build from these modules.** The reactor keeps `exeris-tooling-bom` and
  `exeris-tooling-parent` for its internal pins.

### ⚠️ Risks and Assumptions

- **Assumes:** the kernel → SDK → tooling release order holds, so the BOM can name final versions of
  both.
- **Assumes:** the set of third-party packages emitted code imports stays small enough to carry in a
  starter (today: kernel SPI/Core, Jackson 3, the composition runtime).
- **Reversed by:** an emitter that needs a dependency the starter cannot reasonably carry for every
  application, or a consumer population that predominantly cannot take a parent, which would move
  the weight to the BOM and the archetype.
- **Risk:** the BOM-import route copies a plugin block that the README owns; the invoker fixture
  tests the parent route only, so a drifted README block is noticed by a consumer first.
- **Open:** whether the conditional dependencies (Jackson 3, the composition runtime) stay
  unconditional or become optional, and a BOM-route invoker fixture; revisit at 0.10.0.

## Cross-references

- **ADR-078** — the runtime-driver gate; its premise is narrowed here, its decision is unchanged.
- **ADR-058** — the generated-test channel; JUnit 5 + AssertJ in the consumer's `test` scope, and the
  surefire configuration the parent provides.
- **ADR-060** — generated code logs through `System.Logger`; why the starter carries no logging
  backend.
- **ADR-055** — the cap-tier Wall scan run by `exeris:verify-capabilities`, one of the three goals the
  parent binds.
- **ADR-070** — the generated composition root; unchanged by this ADR.
- **ADR-042** — the processor/reader metadata pair; the BOM pins the SDK version whose `-io` reader
  pairs with this processor.
- `ROADMAP.md`, "0.9.0 sequencing" → Scope group 3 (Application starter) and group 4 (Maven Central).
- `ROADMAP.md`, D2 (two-pass first build) and D3 (committed L1 for hand-written glue).

## Engineering Protocol

1. **`exeris-app-bom`, `exeris-app-parent` and `exeris-app-starter`** land as reactor modules in
   0.9.0, parented as obligation 4 states.
2. **The `maven-invoker-plugin` fixture** (obligation 7) runs in the reactor build and gates merges;
   it is the enforcement for obligations 2, 3 and 6.
3. **The release sets and checks the literal versions.** The release sets the tooling-version
   property in `exeris-app-bom` and checks that it equals the reactor version.
4. **`tools/release-readiness` is extended** (none of these checks exists today):
   - it fails when `exeris-app-bom` names a `-SNAPSHOT` kernel, SDK or tooling version;
   - it fails when the kernel or SDK versions in `exeris-tooling-bom` and `exeris-app-bom` differ;
   - it checks the `excludeArtifacts` of both `central-publishing-maven-plugin` declarations (root
     `release` and `exeris-app-bom`'s `exeris-tooling-release`) against `maven.deploy.skip`.
   It already walks every reactor module and requires a signed `.pom` for each `pom`-packaged one
   (`tools/release-readiness/release-readiness.sh:96-100`), so the three modules are covered by
   that check once they are in `<modules>`.
5. **The README quick start** documents both consumption routes, the plugin block for the BOM route,
   and the two-pass first build (D2).
6. Migration owner: `exeris-tooling`, target 0.9.0.

## Amendment 1 — Backend, frontend, or both (2026-10-01)

- **Status:** ACCEPTED (2026-10-01). Decided by the founder.
- **Amends:** the *What is NOT in scope* entry "The TypeScript / npm side". The npm packaging stays a
  separate deliverable. What this amendment adds is how a consumer chooses between the three shapes
  an Exeris application takes. Obligations 1–7 and the Engineering Protocol are unchanged by this amendment (Amendment 2 amends obligations 1–3).

A generated application is a backend, a frontend, or both. The Maven starter decided above covers
the first. The other two need the TypeScript emitter, which reads `DomainMetadata` JSON and never
Java sources (`exeris-gen generate --input`, default `target/classes/exeris-metadata`). A frontend
with no Java entities of its own therefore still needs metadata from somewhere.

1. **Backend.** The three Maven modules of this ADR, unchanged.
2. **Frontend only.** An npm starter on the `@exeris/codegen-ts` side. Its metadata source is the
   backend's **published contract artifact** as ADR-048 defines it: the peer's `cap-manifest.json`
   plus its full `DomainMetadata`, with the `cap-manifest.json` `schemaVersion` floor 2
   (ADR-048 §1), resolved by coordinate. A hand-maintained
   local directory of metadata JSON is not a supported source, because nothing would keep it in step
   with the backend it describes. The starter's name and shape belong to the codegen-ts plan.
3. **Backend + frontend.** An opt-in addition to `exeris-app-parent` that runs the TypeScript
   emitter on the build's own `target/classes/exeris-metadata` after the processor has written it.
   This is ADR-048's degenerate same-build case: the same JSON on the same path, never a second input
   model. It is off unless the application asks for it, so a backend-only build is byte-for-byte the
   build obligations 1–7 describe. The mechanism (activation, and which Maven plugin runs Node) is an
   implementation choice recorded with its pull request.

**Gate.** Shapes 2 and 3 depend on `@exeris/codegen-ts` being published to npmjs (codegen-ts track
plan, Stage 4). Shape 1 does not, and ships first. Each later shape brings its own fixture, as
obligation 7 does for the backend.

## Amendment 2 — what the invoker fixture forced (2026-10-01)

- **Status:** ACCEPTED (2026-10-01).
- **Amends:** obligation 1 (what `exeris-app-bom` manages), obligation 2 (the metadata bullet) and
  obligation 3 (the scope of `exeris-sdk-annotations`). Everything else is unchanged.
- **Trigger:** the obligation-7 fixture, built on the modules exactly as obligations 1–3 state them.

1. **`exeris-sdk-annotations` is `compile` in `exeris-app-starter`, not `provided`.** Maven does not
   pass a dependency's `provided` dependencies on to the consumer. With `provided`, an application on
   parent + starter has no annotations on its compile classpath, and the fixture's first pass fails
   with `package eu.exeris.sdk.annotation does not exist`. The annotations are `@Retention(SOURCE)`,
   so the jar on the runtime classpath is inert. A library that wants them `provided`, as the
   `exeris-caps-*` modules do, declares them itself and does not use the starter.
2. **`exeris-app-parent` carries full Exeris publication metadata.** It does not blank `url`,
   `licenses`, `developers` or `scm`. It is itself a published coordinate, and Maven Central requires
   those elements in what it publishes. The blanking moves to the consumer's own POM, which declares
   empty `<url/>`, `<licenses><license/></licenses>`, `<developers><developer/></developers>`,
   `<scm>` children and its own `<description>`. The README template and the fixture show this; it
   is the shape Spring Initializr generates beside `spring-boot-starter-parent`. Until an
   application does this, its effective POM inherits Exeris metadata, which is a cosmetic leak and
   not a build or publication fault.
3. **`exeris-app-bom` also manages `exeris-app-starter`** (type `pom`), so an application on the
   parent route states the tooling version once, in `<parent>`.

## Amendment 3 — the release profile list (2026-10-02)

- **Status:** ACCEPTED (2026-10-02).
- **Amends:** the obligation-4 sentence that quotes the profiles `release.yml` passes
  (`-P 'release,!github-packages'`). Nothing else changes.

The kernel 0.12.0 release is on Maven Central, so the build no longer reads a GitHub Packages
registry, and `.github/maven-settings.xml` no longer declares the `github-packages` profile.
`release.yml` passes `-P 'release,exeris-tooling-release'`. What obligation 4 requires is unchanged:
`exeris-tooling-release` is activated beside `release`, and a consumer's `-P release` activates
nothing from the starter chain.

## Amendment 4 — Maven coordinates move to the eu.exeris group (2026-10-06)

- **Status:** ACCEPTED (2026-10-06).
- **Amends:** the groupId of every coordinate this ADR names for a tooling artefact — the
  `exeris-processor` and `exeris-codegen-maven-plugin` rows of the Context table, and the
  `exeris-app-bom`, `exeris-app-parent` and `exeris-app-starter` modules of the Decision. Nothing
  else changes.
- **Deciders:** the founder.

From 0.10.0 every `exeris-tooling` module is published under the groupId `eu.exeris`, the group of
the kernel (`eu.exeris:exeris-kernel-*`) and SDK (`eu.exeris:exeris-sdk-*`) artefacts. The
artifactIds are unchanged and none collides with a kernel or SDK artifactId. Where this ADR writes
`eu.exeris.tooling:exeris-processor` or `eu.exeris.tooling:exeris-codegen-maven-plugin`, a consumer
on 0.10.0 or later names `eu.exeris:exeris-processor` and `eu.exeris:exeris-codegen-maven-plugin`,
and the three starter modules are `eu.exeris:exeris-app-bom`, `eu.exeris:exeris-app-parent` and
`eu.exeris:exeris-app-starter`.

Releases up to and including 0.9.0 stay published under `eu.exeris.tooling`, and no relocation POM
is published under that group: a consumer changes the groupId when it moves to 0.10.0
(`docs/MIGRATION-0.x-to-1.0.md`, "Maven coordinates move to the `eu.exeris` group"). Java package
names stay `eu.exeris.tooling.*`. Obligations 1–7, the parenting of obligation 4 and the invoker
fixture of obligation 7 are unchanged; the fixture resolves the parent, starter, processor and plugin
under `eu.exeris`.

## Amendment 5 — a new project, written by exeris-initializr (2026-10-13)

- **Status:** ACCEPTED (2026-10-13).
- **Deciders:** the founder (scope); `exeris-tooling` (module layout, command line).
- **Amends:** the *What is NOT in scope* entry "A Maven archetype. Later; it would generate a consumer
  POM from these modules, not replace them." Writing a new project moves into scope, in the form
  below, which is a launchable jar and not a Maven archetype. Obligations 1–7 and Amendments 1–4 are
  unchanged.

`exeris-tooling` publishes **`eu.exeris:exeris-initializr`**, a launchable jar that writes a new
consumer project as a directory or a ZIP archive.

1. **On the starter, adding nothing to it.** A backend it writes is a Maven project whose parent is
   `exeris-app-parent` and which depends on `exeris-app-starter`. It declares only what obligation 3
   leaves to the application: a JDBC driver at runtime scope, and JUnit 5 and AssertJ at test scope
   for the generated tests, which it switches on (`exeris.tests=true`). It also carries the empty
   publication-metadata elements Amendment 2 asks of a consumer. Its source is one `@ExerisDomain`
   entity in `<package>.domain`; its own build generates everything else. It declares no plugin, no
   dependency the starter carries and no configuration file. The generators still emit no build file:
   the initializr writes the POM once, and from then on it is the application's.
2. **Versions.** The parent's version, and the `@exeris/codegen-ts` version of a frontend, is the
   version the initializr was built as. Its build writes that version into a resource the jar reads,
   so a released initializr writes its own release and names obligation 1's tested triple. The H2,
   JUnit and AssertJ versions are the ones `exeris-tooling-bom` builds and tests with, and a test holds
   them equal; the PostgreSQL driver version is a literal in the initializr's POM.
3. **No capabilities.** Neither the initializr nor a project it writes depends on an `exeris-caps-*`
   module or declares a `@CapabilityModule`; an application adds a capability itself.
   `exeris:verify-capabilities`, which the parent binds, has nothing to verify on such a build and
   passes.
4. **The database is a scaffold default, PostgreSQL unless asked otherwise.** `--database` picks the
   JDBC driver the POM declares and the run configuration the README documents: `postgresql`, the
   default, which also writes a `docker-compose.yml`, or `h2`. The non-scope entry "Choosing a JDBC
   driver" still holds for the starter. The initializr picking a driver for a new project sets a
   default that the application owns from its first commit.
   - The community kernel driver reads its configuration from `exeris.*` system properties and
     `EXERIS_*` environment variables and from no file, so the project carries no configuration file.
     Its README names the keys the kernel reads: `exeris.http.port`, `exeris.persistence.jdbcUrl`,
     `exeris.persistence.username`, `exeris.persistence.password` and
     `exeris.persistence.runMigrations`.
   - `exeris.persistence.runMigrations` applies the kernel's own tables, not the application's. The
     generated migrations are PostgreSQL SQL, which the application applies with Flyway or `psql`.
     A PostgreSQL project's README starts the server it adds in `docker-compose.yml`, applies the
     migrations and starts the application. H2 builds the project and runs its generated tests, and
     cannot run the application: it runs none of the generated migrations. Its README says so.
5. **The first build takes two passes** (D2). `first-build.sh` runs `mvn -Dexeris.codegen.skip=true
   compile`, then `mvn verify`, with no `clean` between them: the sequence of obligation 7's fixture.
6. **Two topologies, Amendment 1's shapes 1 and 3.** The initializr writes no Angular source; an
   Angular application is the TypeScript emitter's output, and `@exeris/codegen-ts` is published to
   npmjs in lockstep with the reactor (0.9.0 onward). What each topology writes as of this amendment,
   and what waits:

   | `--topology` | Shape | Writes | Waits for |
   |---|---|---|---|
   | `backend-only`, the default | 1 | `pom.xml`, `first-build.sh`, the entity, `README.md`, `.gitignore`; with PostgreSQL, `docker-compose.yml` | — |
   | `e2e` | 3, the same-build case | The backend under `backend/`. Under `frontend/`, a `package.json` alone: `@exeris/codegen-ts` at the initializr's version, and a `generate` script that runs `exeris-gen generate --input ../backend/target/classes/exeris-metadata --output app`. The emitter writes the Angular application, with its own `package.json`, into `frontend/app/`, and the initializr writes no file under it. | Shape 3's opt-in to `exeris-app-parent`, which would run the emitter in the Maven build. Without it, `npm run generate` runs the emitter after a backend build. |

   **Shape 2, a frontend with no backend of its own, is not written in 0.10.0.** Its source is a
   backend's published contract artifact (ADR-048 §1), whose `cap-manifest.json` `CodegenPipeline`
   writes only for a build that declares a `@CapabilityModule`, which a backend from point 3 does
   not. The topology returns when ADR-048 gives a backend without `@CapabilityModule` a way to publish
   its contract artifact (exeris-tooling#391).
7. **The command line follows ADR-097's.**
   - `exeris-initializr` is a reactor module whose jar is shaded with its one dependency,
     `exeris-diagnostics`, with `Main-Class` `eu.exeris.tooling.initializr.cli.InitializrCliMain`
     and `Implementation-Version` in the manifest. It is not a mode of `exeris-codegen-cli`: the two
     share no code, and that jar bundles the Java pipeline and its libraries, which a project writer
     does not use.
   - Every argument is a `--switch=value` or a flag. An unknown switch, a positional argument, a
     switch given twice or without its value, and a value the request does not accept exit with
     status 2 and `EXT-INIT-5001`.
   - A directory that is not empty, or an archive file that exists, is refused unless `--force` is
     given: exit 1 and `EXT-INIT-5002`, with nothing written. With `--force`, a file at a path the
     project writes is replaced and every other file is kept. A failed write exits 1 with
     `EXT-INIT-5003`. A successful run exits 0.
   - `--version` prints the version of point 2, `--help` the usage, and `--zip=<file>` writes an
     archive instead of a directory.
   - The three identifiers are the first of ADR-095's `INIT` area (ADR-095 Amendment 2), and are
     listed in `docs/diagnostics.md`.
   - It is published to Maven Central with the reactor and managed in `exeris-tooling-bom`, and is
     in none of `exeris-app-bom`, `exeris-app-parent` or `exeris-app-starter`: it is a tool, not a
     dependency of an application.
8. **Verification.** Two fixtures in obligation 7's module, `initializr-backend` and
   `initializr-e2e`, run the jar the reactor built. Each builds the project it wrote with the two
   passes, against the reactor's own artefacts, and checks the generated sources and that the
   generated tests pass. The fixtures pass `--database=h2`: the offline reactor build resolves the
   H2 driver from the reactor's own repository, and building and testing need no database server.
   The e2e fixture also checks that the frontend's `generate` script reads the
   directory the backend build wrote. A failsafe suite in `exeris-initializr` runs the jar as a
   separate process and checks its manifest, `--version` and exit statuses.

Lands in 0.10.0 and does not hold the cut. Migration owner: `exeris-tooling`; no existing consumer
is affected.

## Amendment 6 — a new project pins its generated trees to LF (2026-10-30)

- **Status:** ACCEPTED (2026-10-30). Decided by the founder.
- **Amends:** Amendment 5, point 6: the *Writes* column of both topologies gains a `.gitattributes`.
  Every other point of Amendment 5 is unchanged.

Both generators write every file with LF line endings on every platform, which is what makes the same
metadata yield the same bytes on every machine. A project checked out with CRLF conversion
(`core.autocrlf=true`) shows every regenerated file as changed, by line endings alone. The initializr
writes the project's first `.gitattributes`, which pins the trees the generators write to LF:

| `--topology` | `.gitattributes` pins |
|---|---|
| `backend-only` | `src/main/generated/**`, `src/test/generated/**` |
| `e2e` | `backend/src/main/generated/**`, `backend/src/test/generated/**`, `frontend/app/**` |

Like the POM, the file is written once and is the application's from then on: no generator writes,
rewrites or reads it. The generators keep writing LF; writing the platform separator instead would
make the output differ between machines.

Lands in 0.11.0. Migration owner: `exeris-tooling`; a project the initializr already wrote is
unaffected, and the README says how to add the same lines by hand.

## Amendment 7 — the app BOM manages H2 and the parent runs the generated integration tests (2026-11-07)

- **Status:** ACCEPTED (2026-11-07). Decided by the founder with ADR-058 Amendment 1
  (`exeris-tooling#408`).
- **Amends:** obligation 1, "It manages nothing else", which no longer excludes H2; and
  obligation 2, which gains one profile. The starter (obligation 3) is unchanged.

ADR-058 Amendment 1 adds generated integration tests that boot the application on an in-memory H2
database and that Failsafe runs. Both are needs of the consumer's build, which tooling does not
write, so the two POMs that carry the build carry them:

1. **`exeris-app-bom` manages `com.h2database:h2`** at `h2.version`, the version
   `exeris-tooling-bom` pins and the tooling e2e ran. Like `exeris.kernel.version`, it is a literal
   equal to `exeris-tooling-bom`'s, and `tools/release-readiness` fails a release where the two
   differ. The application still declares the dependency, at `test` scope, when it turns the channel
   on; the starter does not carry it, since no main source needs it.
2. **`exeris-app-parent` carries an `exeris-integration-tests` profile** that binds
   `maven-failsafe-plugin` 3.2.5, with an execution of the same id running `integration-test` and
   `verify`. The profile is activated by the existence of `${basedir}/src/test/generated-it/java`,
   the channel's default root, when the build starts. An application that never turned the channel
   on has no such directory and binds no Failsafe, so an `*IT`, `IT*` or `*ITCase` class of its
   own runs, or does not, exactly as before. Every generated integration test ends in `IT`, which
   Surefire's default includes do not match, so `mvn test` is unchanged either way.
   - Maven decides activation before `exeris:generate` runs, so the build that first writes the
     root compiles the integration tests and the builds after it run them. Generated code is
     committed (L1), so a checkout of an application that turned the channel on runs them from its
     first build.
   - Binding Failsafe in the plugins the build block lists would run an existing application's own
     `*IT` classes with the channel off. A property activation cannot replace the file: Maven 3.9
     activates a profile from system and user properties only, and the flag is a POM property.
   - The README carries a copy of the profile beside the route 2 build block, kept identical to the
     parent's. An application that moves the root with `exeris.integrationTestOutputDir` binds
     Failsafe itself.

The `app-integration-tests` invoker fixture builds an application on the parent with the channel
on, and checks that the build which first writes the root runs no Failsafe and the next one runs
every generated `*IT`. `app-on-starter`, with the channel off, carries an `*IT` class of its own
that fails if run, and checks that no Failsafe report exists and the effective POM binds no
Failsafe. Lands in 0.11.0. Migration owner: `exeris-tooling`.

## Amendment 8 — a workspace of several services, a launchable jar, containers, and the application's migrations before start (2026-12-15)

- **Status:** ACCEPTED (2026-12-15).
- **Deciders:** Arkadiusz Przychocki
- **Plan rows:** W5 and T1 of `docs/0.12.0-release-plan.md`. It feeds M4, M5, M6 and T1.
- **Issues:** exeris-tooling#551, exeris-tooling#423, exeris-tooling#516.
- **Amends:** obligation 2 (`exeris-app-parent` writes a launchable layout at `package`);
  obligation 6 (`exeris:verify-runtime` gains one check, and ADR-078's check is unchanged);
  Amendment 5, points 1, 4, 5, 6, 7 and 8 (what a written backend declares, the compose file and
  the run, the first build of a workspace, a third topology, the command line, the fixtures);
  Amendment 6 (the `.gitattributes` of a workspace and of the integration-test tree). Amendment 7
  and every other point are unchanged.
- **Relates to:** ADR-048 Amendment 3 (peer references), ADR-058 Amendment 1 (generated
  integration tests), ADR-078 (runtime-driver gate), ADR-095 Amendment 2 (the `INIT` groups);
  kernel ADR-073 §2 (a checksum mismatch refuses the boot) and §5 (a database without a ledger)
  and kernel ADR-012 §4c.4 (a role that bypasses row-level security).

### What this amendment rests on

The pins are kernel 0.13.2 and SDK 0.13.3. Kernel sources are read at tag `v0.13.2`, kernel jars
from Maven Central, and this repository at `origin/main` `cb7c7da7`.

| # | Fact | Source |
|---|---|---|
| F1 | The kernel applies only its own migrations. `MIGRATION_RESOURCES` is a fixed list of seven kernel scripts, and it is the only list handed to `CommunityPersistenceMigrationRunner.runIfEnabled`. The SPI carries one boolean, `runMigrations`. No SPI type takes an application's migrations. | `exeris-kernel-community/.../persistence/CommunityPersistenceEngine.java:69-77,128-133`; `exeris-kernel-spi/.../config/ConfigProvider.java:443-451` |
| F2 | The kernel states that it does not manage application schemas, and recommends Flyway or Liquibase executed before the kernel boots (the Kubernetes `initContainer` pattern). | `docs/subsystems/persistence.md:645-646,695` |
| F3 | The kernel's runner takes no lock: two kernels booting against one database can both apply a script. Kernel ADR-073 keeps the single-node assumption. Postgres advisory locks cannot be taken through `PersistenceEngine`'s pooled connections. | kernel `docs/adr/ADR-073-schema-history-ledger.md:131-135`; kernel `docs/ROADMAP.md:1884` on `origin/development/1.0.0` (`dd612e99`) |
| F4 | No class in `eu.exeris:exeris-kernel-spi` (325), `exeris-kernel-core` (388) or `exeris-kernel-community` (405) 0.13.2 is preview-compiled (class-file minor `0xFFFF`), and every one is major 69 (Java 25). The kernel asks for `--enable-native-access=ALL-UNNAMED` for its FFM paths and for no `--enable-preview`. The separate `eu.exeris.preview:*` line targets the newest JDK and requires `--enable-preview`. The initializr's README passes no JVM flag. | the three jars in `~/.m2`; kernel `docs/support-matrix.md:24`; `readme/run.md.tmpl:27-31` |
| F5 | On JDK 25 (Temurin 25.0.3), a jar started with `java -jar` whose manifest has `Enable-Native-Access: ALL-UNNAMED` lets code in the jars of its `Class-Path` call restricted FFM methods without the warning, and `ServiceLoader` finds a provider in a `Class-Path` jar. Without the attribute the JDK prints the restricted-method warning. | a two-jar sample run on Temurin 25.0.3 |
| F6 | `exeris-kernel-community-0.13.2.jar` registers sixteen `META-INF/services/` files, one of them `eu.exeris.kernel.spi.events.EventProvider`. The Kafka binding registers a file of the same name. The PostgreSQL driver registers `java.sql.Driver`. | the community jar; `exeris-kernel-community-kafka/src/main/resources/META-INF/services/eu.exeris.kernel.spi.events.EventProvider`; `postgresql-42.7.14.jar` |
| F7 | The generated application binds `HTTP_SERVER_HANDLER` and wires no `HealthEndpointHandler`. The kernel installs its default `/health*` routes only when no handler is bound. A generated backend therefore serves no probe route. | `KernelApplicationGenerator.java:677`; kernel `docs/subsystems/bootstrap.md:612-615` |
| F8 | Once a row-level-security interceptor is registered, the kernel probes the pool's role for `rolsuper` and `rolbypassrls` and refuses it unless `persistence.rlsAllowBypassRole` is set. The official image's `POSTGRES_USER` is a superuser, and the scaffold's compose file connects the application as that user. | `RlsRoleCheck.java:37`; `CommunityPersistenceConfigResolver.java:104-105`; `CommunityPersistenceEngine.java:360-371`; the `postgres` image documentation; `docker-compose.yml.tmpl:7` |
| F9 | The image runs `/docker-entrypoint-initdb.d` scripts only when its data directory is empty. | the `postgres` image documentation |
| F10 | The community driver reads `exeris.<key>` as a system property, then `EXERIS_<KEY>` as an environment variable, with dots and hyphens turned into underscores and the key upper-cased. | `CommunityConfigProvider.java:222-235` |
| F11 | A generated migration is named `V<tier><nnnnnn>__<name>.sql`, where `<nnnnnn>` is a hash of the entity's qualified name and the tier follows the entity's tenancy. Each entity's `CREATE TABLE` file holds its whole table shape, so a field change rewrites that file. Every foreign key of the build is in one file, `V3000000__foreign_keys.sql`, so a relation added, changed or removed rewrites it. A renamed or removed entity, or a change of tier, leaves the old version with no file. A shared-scope entity also gets a tier-4 file, `V4<nnnnnn>__shared_scope_<table>.sql`, and every tenant-scoped entity a tier-5 file, `V5<nnnnnn>__tenant_policy_<table>.sql`, both with the entity's hash. `CREATE TABLE` and `CREATE INDEX` are guarded with `IF NOT EXISTS`. The tenant policy of a create-table migration and the foreign keys are not guarded. The MIGRATION guide already assumes Flyway's checksum validation. | `KernelFlywayGenerator.java:84-92,106-132,157-161,295-320`; `KernelApplicationGenerator.java:202,364-403`; `KernelSharedScopeMigrationGenerator.java:118-131`; `KernelTenantPolicyMigrationGenerator.java:112-136`; `docs/MIGRATION-0.x-to-1.0.md:315-318` |
| F12 | Flyway 11.19.1 is Apache 2.0. On PostgreSQL it serialises migrations with `pg_try_advisory_lock`. It refuses a non-empty schema that has no history table ("Use baseline() or set baselineOnMigrate"), and, unless `outOfOrder` is set, a resolved migration that sorts below one already applied. It reads `FLYWAY_*` variables and `-key=value` arguments. Its history table is `flyway_schema_history`, and its default `baselineVersion` is 1. | `flyway-parent-11.19.1.pom:29-30`; `PostgreSQLAdvisoryLockTemplate` in `flyway-database-postgresql-11.19.1.jar`; `Flyway.class` and `ConfigUtils.class` in `flyway-core-11.19.1.jar`; `FlywayModel.java:70` and `ClassicConfiguration.java:1024` in its sources jar |
| F13 | `exeris:generate` takes `peers`. A consumer in the same reactor as its producer names it by coordinate and lists the producer under the plugin's `<dependencies>`; a `<path>` inside the reactor, and a name that is not a letter followed by letters, digits and single hyphens, are refused with `EXT-PLUG-2006`. | `GenerateMojo.java:222-223`; `exeris-app-starter-it/src/it/contract-3-reactor/consumer/pom.xml:17-41`; `docs/diagnostics.md:140` |
| F14 | `@exeris/codegen-ts` takes `peers[]` with a `path` or a `coordinate`, from a configuration file it looks for from the working directory upwards. A SNAPSHOT coordinate resolves from the local Maven repository only. A path may be a directory that holds `META-INF/exeris/contract/`. | `exeris-codegen-ts/src/config.ts:117-125,364-383`; ADR-048 Amendment 3, items 7 and 9 |
| F15 | The emitted Angular dev proxy forwards to `http://localhost:8443` and tells a page from an API request by its `Accept` header. The initializr runs an `e2e` backend on 8443 for that reason. | `app-structure-gen.ts:1480-1511`; `ProjectGenerator.java:37-39` |
| F16 | Two artifactIds can give one database name (`order-svc`, `order_svc`) or one package (`a-b`, `a.b`). | `Names.databaseName`; `ProjectScaffoldRequest.derivePackage` |
| F17 | Tooling's CI pins `postgres:16-alpine` by digest. The kernel's reference deployment is PostgreSQL 16. The scaffold's compose file uses `postgres:17-alpine` with no digest. | `.github/workflows/build.yml:186`; kernel `docs/operations/reference-deployment.md:29`; `docker-compose.yml.tmpl:4` |
| F18 | No web form for `exeris-initializr` exists. The module is a command line (Amendment 5, point 7), and exeris-web reads only the initializr's Maven Central metadata. | `exeris-initializr/src/main`; `exeris-web/docs/build-time-data.md:40` |
| F19 | Before it migrates, Flyway 11.19.1 validates by default. It refuses an applied migration whose file now has another checksum (`CHECKSUM_MISMATCH`), and an applied migration with no file (`APPLIED_VERSIONED_MIGRATION_NOT_RESOLVED`). The default `ignoreMigrationPatterns` is `*:future`, so only an applied version above every file's version is let through. | `MigrationInfoImpl.java:245-258,301-302`, `FlywayModel.java:73` and `CoreErrorCode.java:42,47` in `flyway-core-11.19.1-sources.jar` |
| F20 | The kernel's ledger is `exeris_schema_history`, and its seven scripts create and alter only `exeris_outbox`, `exeris_outbox_dlq`, `exeris_saga_state` and `exeris_event_log`, with their indexes and one `BIGSERIAL` sequence. No script creates an extension, a function, a role or a grant, so a role that owns the database applies them. | kernel `SchemaHistoryLedger.java:38`; `exeris-kernel-community/src/main/resources/db/migration/*.sql` at `v0.13.2` |
| F21 | From PostgreSQL 15 the `public` schema of a new database is owned by `pg_database_owner`, so the database's owner may create tables in it. A table's owner bypasses its row-level-security policies unless the table is altered with `FORCE ROW LEVEL SECURITY`. Every tenant-scoped table the generators write is forced. | PostgreSQL 15.0 release notes; PostgreSQL 16 documentation, "Row Security Policies"; `KernelFlywayGenerator.java:84-88`; `KernelSharedScopeMigrationGenerator.java:17` |
| F22 | PostgreSQL refuses the role names `public` and `none` and every role name that starts with `pg_`. A new cluster already holds the databases `postgres`, `template0` and `template1`. | PostgreSQL 16 `gram.y:16737-16786`, `catalog.c:291-297`; `initdb` |
| F23 | `exeris-app-parent` pins `maven-enforcer-plugin`, `maven-compiler-plugin` and `maven-surefire-plugin`, and neither `maven-jar-plugin` nor `maven-dependency-plugin`. `maven-jar-plugin` 3.4.2 builds on `maven-archiver` 3.6.2, which writes no `Main-Class` for a null or empty main class. `maven-dependency-plugin` 3.8.1, which `exeris-codegen-cli` already uses, has `excludeTypes` on `copy-dependencies` and skips on `mdep.skip`. `exeris-app-starter` is a `pom`-type dependency. | `exeris-app-parent/pom.xml:64-85`; `maven-jar-plugin-3.4.2.pom:78`; `MavenArchiver.getManifest` in `maven-archiver-3.6.2.jar`; the plugin descriptor of `maven-dependency-plugin-3.8.1.jar`; `exeris-codegen-cli/pom.xml:205-206`; `exeris-app-starter/pom.xml:14` |
| F24 | A Java peer client takes its peer's authority (`host:port`) as a constructor argument. It reads no configuration key for it. | `KernelPeerClientGenerator.java:27-30,104-122` |
| F25 | In Flyway 11.19.1 a resolved migration whose version is below the applied baseline is `BELOW_BASELINE`. That state is decided before `outOfOrder` is read, such a migration is never applied, and validation reports nothing for it. | `ResolvedMigration.java:71-82` and `MigrationInfoImpl.java:214-321` in `flyway-core-11.19.1-sources.jar` |

### Context

A project written by the initializr is one service. A second service that consumes the first is
assembled by hand: a second Maven project, the peer declaration of ADR-048 Amendment 3, a second
database. Starting a written project takes six steps (#423): the compose file, a `psql` loop over
the generated migrations that fails on a database that already has the tables, a classpath file,
a long `java -cp` line, and a jar that `java -jar` cannot start. Nothing builds a container.

**The question this amendment answers:** what the initializr writes for a workspace of several
services and how it adds one; what `exeris-app-parent` produces so that one command starts a
backend; where the application's migrations run; and what the integration-tests option writes.

### Decision

**The initializr writes a workspace: a root POM that aggregates and parents every service, one
directory per service, one PostgreSQL server with a database and a role per service, and a
command that adds a service and declares the peers it consumes. `exeris-app-parent` packages an
application as a jar whose manifest names its main class, a `Class-Path` of `lib/` and the
native-access grant, so `java -jar` starts it and the Dockerfile copies it. The generated
application does not apply its migrations: a Flyway one-shot service in the compose file applies
them before the application starts, and refuses a migration that changed after it was applied;
in development the loop is `docker compose down -v`. A shared file edited by hand is left alone,
and the lines to add are printed. No generator changes, and generated output is byte-identical.**

Each obligation names its compatibility class and the test that holds it.

#### A. The workspace (M4)

1. **A third topology.** `--topology=workspace --services=<a>[,<b>…]` writes:

   ```
   <output-dir>/
     pom.xml                 the aggregator, and the parent of every service
     exeris-workspace.json   the workspace descriptor (obligation 6)
     first-build.sh          the two passes over the reactor
     README.md  .gitignore  .gitattributes
     docker-compose.yml      PostgreSQL only
     compose/databases.sql   PostgreSQL only
     <service>/pom.xml  <service>/README.md
     <service>/src/main/java/<package>/domain/<Entity>.java
     <service>/Dockerfile  <service>/.dockerignore      PostgreSQL only
     frontend/                                          with --frontend only (obligation 5)
   ```

   `--package` is refused with `--topology=workspace` (`EXT-INIT-5001`): each service derives its
   own. `--entity` applies to every service written in the run.
   *Class:* additive. *Held by:* a `ProjectGeneratorTest` golden tree of a two-service workspace,
   and the `initializr-workspace` invoker fixture (obligation 9).

2. **The root POM aggregates and parents.** It has packaging `pom`, `exeris-app-parent` at the
   initializr's version as its parent, the workspace's groupId and artifactId (`--group-id`,
   `--artifact-id`), version `0.1.0-SNAPSHOT`, the empty publication elements of Amendment 2,
   `exeris.tests=true`, a `<modules>` entry per service in descriptor order, and
   `dependencyManagement` for the JDBC driver, JUnit 5 and AssertJ at the versions of Amendment 5,
   point 2. A service POM has the root as its parent, its artifactId, `exeris.mainClass`
   (obligation 19), `<finalName>` equal to its artifactId, and the dependencies of Amendment 5
   without a version. This is the shape of the `contract-3-reactor` fixture.
   - One reactor is what lets a consumer resolve a producer's coordinate in the same build
     (F13). The parent states the tooling version once for the workspace.
   - The root is not only an aggregator: an aggregator that is not the parent would leave each
     service stating the tooling version on its own, and a workspace could build two services on
     two toolings.

   *Class:* additive. *Held by:* the `initializr-workspace` fixture builds every service from the
   root in one reactor.

3. **Names.** A service's artifactId in a workspace matches `[a-z][a-z0-9]*(-[a-z0-9]+)*`, has at
   most 63 characters (PostgreSQL's identifier limit), is none of `postgres`, `db-init`, `frontend`
   and `kafka`, and does not start with `migrate-`. Everything else is derived from it:

   | Derived | Rule |
   |---|---|
   | directory, compose service, peer name | the artifactId |
   | migration service | `migrate-<artifactId>` |
   | database and role | the artifactId with `-` turned into `_` |
   | package | `derivePackage(groupId, artifactId)`, or `--package` when a service is added |
   | Java peer segment | the artifactId with hyphens removed (ADR-048 Amendment 3, item 14) |

   The pattern makes the database name, the compose name and the peer name injective, closes
   F16 for them, and makes every service a valid peer name (F13). A Java peer segment that is a
   keyword or a literal is refused. Two services with the same artifactId, package or Java peer
   segment are refused. In one request that is `EXT-INIT-5001` (exit 2); against a workspace that
   exists it is `EXT-INIT-5005` (exit 1). Nothing is written in either case. A database or role
   name PostgreSQL reserves is refused as obligation 11 states, in every topology.
   *Class:* additive. *Held by:* `ModelTest` cases for each rule and each collision.

4. **Ports.** Each service has an HTTP port, recorded in the descriptor when the service is
   written and never changed after:
   - 8443 for the service that carries the frontend, which is where the emitted dev proxy forwards
     (F15);
   - otherwise the lowest port from 8080 upwards that no other service of the workspace has,
     skipping 8443.

   The port is `exeris.http.port` in the service's README and `EXERIS_HTTP_PORT` in the compose
   file, and the compose file publishes it on the host under the same number.
   - Ports are unique inside a workspace, not across workspaces. Two workspaces on one machine
     both publish 5432 and the same service ports, so one of them fails to start while the other
     runs. Each service's README says so for its own port and for the server's, and names the lines
     to change. The root README names no service and no port, because `--add-to` never rewrites it
     (obligation 7).
   *Class:* additive. *Held by:* a unit test of the derivation, including a gap left by a port
   given to the frontend's service.

5. **At most one frontend.** `--frontend=<service>` names a service written in the same run. It
   writes `frontend/` as the `e2e` topology writes it, with the `generate` script reading
   `../<service>/target/classes/exeris-metadata`, plus, with PostgreSQL, `frontend/Dockerfile`,
   `frontend/nginx.conf` and `frontend/.dockerignore` (obligation 25). A second frontend is refused
   with `EXT-INIT-5005`: the emitted dev proxy has one target (F15), and the workspace has one
   `frontend/` directory.
   *Class:* additive. *Held by:* a `ProjectGeneratorTest` case for each, and the refusal test.

6. **The descriptor.** `exeris-workspace.json` holds `format: 1`, the groupId, the database
   (`postgresql` or `h2`), and per service its artifactId, package, database name, port, the
   services it consumes and whether it carries the frontend. It also holds `owned`: for each file
   obligation 7 may rewrite, the SHA-256 of the bytes the initializr last wrote there. Keys are
   sorted, lines end in LF, and nothing in it depends on the time or the machine, so the same
   request writes the same bytes. It is the initializr's file, and the README says so.
   - `owned` holds no entry for `exeris-workspace.json`: a file cannot hold the hash of its own
     bytes. `--add-to` always rewrites the descriptor, after reading it.
   - The initializr reads the descriptor with a JSON reader of its own, part of M4: its one
     dependency is `exeris-diagnostics` (Amendment 5, point 7). The reader accepts objects, arrays,
     strings, integers and booleans, which is everything the initializr writes there. Anything
     else is `EXT-INIT-5004`.

   *Class:* additive. *Held by:* a round-trip test, a reader test per refused form, and the byte
   comparison of obligation 7.

7. **Adding a service.** `--add-to=<workspace dir> --artifact-id=<service>` adds one service.
   `--artifact-id` is required with `--add-to`. The options are `--package`, `--name`,
   `--entity`, `--consumes`, `--frontend=<artifactId>` and `--integration-tests`. With `--add-to`,
   `--frontend` names the service being added, and any other name is refused with
   `EXT-INIT-5001`. `--topology`, `--group-id`, `--database`, `--services`, `--output-dir`, `--zip`
   and `--force` are refused with it (`EXT-INIT-5001`): the group and the database are the
   workspace's.
   - **It may create** `<service>/` and every file in it, and with `--frontend` the `frontend/`
     directory. It refuses with `EXT-INIT-5002` when either exists.
   - **It may rewrite** the root `pom.xml`, `docker-compose.yml` and `compose/databases.sql`,
     each only as the next bullet allows, and `exeris-workspace.json`. It rewrites no other
     existing file: no file of another service, and not `README.md`, `.gitattributes`,
     `.gitignore` or `first-build.sh`.
   - **A file edited by hand is left as it is, and the change is printed.** A file is rewritten
     only when its bytes hash to the value `owned` records. Otherwise the initializr leaves it,
     prints `EXT-INIT-5101` naming the file, and prints the lines to add under it: the `<module>`
     line, the compose services, the statements of `compose/databases.sql`. The descriptor keeps
     the recorded hash of a file it left.
   - The run writes the new files first and the descriptor last. It exits 0 when everything is
     written, including when it printed `EXT-INIT-5101`. A write that fails exits 1 with
     `EXT-INIT-5003`, and the descriptor still describes the workspace as it was.
   - Not refusing: the new service's own files are correct whatever the state of the shared ones,
     and a refusal would leave them to be written by hand. Not merging: the initializr's one
     dependency is `exeris-diagnostics` (Amendment 5, point 7), so it has no XML or YAML parser
     that keeps a hand edit where it was, and a merge that moves or drops one is worse than a
     printed line.

   *Class:* additive. *Held by:* a test that adds `b` to a workspace written with `a` and compares
   the bytes with a workspace written with `--services=a,b`; a test that edits the root `pom.xml`,
   adds a service, and checks that the file is unchanged, that `EXT-INIT-5101` and the `<module>`
   line are printed, and that the exit status is 0.

8. **Peers.** `--consumes=<p>[,<q>…]` names services the workspace already has. A name it does not
   have, or the service being added, is refused with `EXT-INIT-5006`. For each peer, sorted by
   name, the added service's POM declares:
   - in `exeris-codegen-maven-plugin`'s configuration, `<peer><name>p</name>
     <coordinate>${project.groupId}:p:${project.version}</coordinate></peer>`;
   - under the plugin's `<dependencies>`, the producer `${project.groupId}:p:${project.version}`
     with every transitive dependency excluded (`*:*`), which orders the reactor and puts nothing
     of the producer on the consumer's classpath (F13).

   A coordinate, not a `<path>`: a path inside the reactor is refused (F13). When the added
   service carries the frontend, `frontend/exeris-codegen.json` holds `peers[]` with
   `{ "name": "p", "path": "../p/target/classes" }` per peer, a directory that holds
   `META-INF/exeris/contract/` once the producer has run `process-classes`. A path, not a
   coordinate: a SNAPSHOT coordinate resolves from the local repository only (F14), and the
   workspace build is `mvn verify`, which installs nothing.
   - Only a service being added consumes, and no existing service's POM is edited. A service
     therefore consumes only services written before it, so the peer graph has no cycle and the
     reactor order the plugin dependencies create always exists.
   - Making an existing service consume another is a hand edit. The service README shows the two
     blocks. It also says that a hand edit making a service consume one written after it closes a
     cycle when the later service already consumes it, directly or through others, and that Maven
     refuses a reactor with a cycle.
   - The service README gives each peer's authority, which the code constructing the peer client
     passes (F24): `<p>:<port>` inside the compose network, where `<p>` is the compose service,
     and `localhost:<port>` on the host. The compose file sets no variable for it, because the
     generated application reads none.

   *Class:* additive. *Held by:* the `initializr-workspace` fixture adds a consumer with
   `--consumes` and compiles its peer types and peer client; a unit test checks the written
   `exeris-codegen.json`.

9. **The first build.** `first-build.sh` at the root runs Amendment 5's two passes over the
   reactor. In the second pass the reactor builds each producer before its consumers, so the
   producer's contract exists when the consumer generates. The `initializr-workspace` invoker
   fixture writes a workspace of two services with `--database=h2`, adds a third with
   `--consumes`, runs the two passes from the root, and checks the generated sources, the peer
   types, each jar's `META-INF/exeris/contract/`, and that the generated tests pass.
   - After the first build, the workspace README builds with `mvn package` or `mvn verify` from
     the root, and one service with `mvn -pl <s> -am verify`. It says why the other two forms fail
     for a consumer. `mvn compile` with code generation on stops before the producer's
     `process-classes`, so the consumer finds no contract (ADR-048 Amendment 3, Risks).
     `-pl <s>` without `-am` leaves the producer out of the reactor, and its SNAPSHOT coordinate
     is in no repository, since the workspace build installs nothing.

   *Class:* additive. *Held by:* that fixture, and a README template test.

#### B. The compose file (M4, M5)

These obligations apply to every topology written with `--database=postgresql`. With `h2` the
initializr writes no compose file, no Dockerfile and no migration service, as before.

10. **One server.** The `postgres` service runs the pinned image (obligation 14), with the
    superuser `postgres` and the password `exeris`, a named volume `pgdata`, host port 5432, and
    the healthcheck `pg_isready -U postgres -h 127.0.0.1`. The host is named because the image runs
    a temporary server on the socket only while it initialises a new volume, and that server must
    not count as ready. One server, not one per service: one container and one host port to start, the kernel's reference deployment is one server (F17), and a database
    and a role per service give each service its own schema and credentials.
    *Class:* additive for a new project. *Held by:* `docker compose config` on each written
    compose file in the initializr's tests, and the compose CI job (Verification).

11. **A database and a role per service, made on every start.** `compose/databases.sql` holds, per
    service in artifactId order: the role created if absent, with `LOGIN`, `NOSUPERUSER`,
    `NOBYPASSRLS` and the role's name as its password; the database created if absent, owned by
    that role (through `psql`'s `\gexec`); and `REVOKE CONNECT` on the database from `PUBLIC`.
    A name is written as a quoted identifier, through `format('%I', …)` in a `\gexec` query and
    in double quotes elsewhere, and the password through `format('%L', …)`. A name that is an SQL
    keyword, such as `order` or `user`, therefore works. A one-shot service `db-init`, on the same
    image, runs the file with `psql -v ON_ERROR_STOP=1` after `postgres` is healthy, on every
    `docker compose up`.
    - Not `/docker-entrypoint-initdb.d`: the image runs it only on an empty data directory (F9),
      so a service added to a workspace whose volume exists would get no database.
    - Not the superuser: the kernel refuses a role that bypasses row-level security once a tenant
      policy is registered (F8), and a service's credentials reach only its own database.
    - **The owner's rights are enough.** The role owns its database, so it may create tables in
      `public` on PostgreSQL 15 and later (F21). The kernel's scripts need nothing more (F20), and
      neither do the generated ones. Both ledgers live in that database without meeting: the
      kernel's `exeris_schema_history` and Flyway's `flyway_schema_history` (F12, F20). The kernel's
      tables are all named `exeris_*`.
    - **Owning a table does not bypass its policy.** The role owns every table it creates, and an
      owner bypasses row-level security unless the table is forced. Every tenant-scoped table the
      generators write is forced (F21), so the tenant policy holds for the service's own role.
    - **Reserved names are refused, in every topology.** A database and role name that is
      `public`, `none`, `postgres`, `template0` or `template1`, or that starts with `pg_`, is
      refused with `EXT-INIT-5001` before anything is written (F22). `CREATE ROLE` fails on the
      first two and on `pg_*`, and the last three already exist, so the database would not be the
      service's own.
    - **A PostgreSQL artifactId follows the pattern of obligation 3, in every topology.** The image
      compose builds is `<project>-<service>`, and a name such as `Shop`, `shop-` or `a..b` gives
      one Docker refuses. Such a name is refused with `EXT-INIT-5001`. An `h2` project has no
      compose file and keeps its rule.
    - The passwords are literals for local development, and the README says so. The initializr's
      output is a function of the request (`ProjectGenerator` Javadoc), which rules out generated
      secrets. A deployment sets `EXERIS_PERSISTENCE_*` itself.
    - `backend-only` and `e2e` write the same file with one database and role, named
      `Names.databaseName(artifactId)`. `POSTGRES_DB` and the `exeris` user leave the template.

    *Class:* additive for a new project. *Held by:* a template test of the statements, with a
    service named `order`; the compose CI job starts the stack twice on one volume, the second
    time with a service added.

12. **The order of start.** Each service `<s>` has `migrate-<s>` (obligation 21), which waits for
    `db-init` to complete successfully, and the application `<s>`, which waits for `migrate-<s>`
    to complete successfully. The application has no healthcheck: a generated backend serves no
    probe route (F7). The top-level `name:` is the root artifactId, normalised to the characters
    compose accepts in a project name, so two workspaces on one machine do not share containers;
    they do share host ports (obligation 4). Services are
    written in a fixed order: `postgres`, `db-init`, then `migrate-<s>` and `<s>` per service in
    artifactId order, then `frontend`.
    *Class:* additive. *Held by:* a golden compose file per topology.

13. **The application service.** `<s>` builds `./<s>` (`./backend` for `e2e`, `.` for
    `backend-only`) and sets `EXERIS_HTTP_PORT`, `EXERIS_PERSISTENCE_JDBCURL`
    (`jdbc:postgresql://postgres:5432/<database>`), `EXERIS_PERSISTENCE_USERNAME`,
    `EXERIS_PERSISTENCE_PASSWORD` and `EXERIS_PERSISTENCE_RUNMIGRATIONS=true` (F10). `frontend`
    builds `./frontend`, waits for its service to start, and publishes container port 80 on host
    port 8000. In `backend-only` and `e2e`, `<s>` is the project's artifactId.
    *Class:* additive. *Held by:* the golden compose files and the compose CI job.

14. **Images pinned by digest.** Every `image:` and every `FROM` the initializr writes is
    `<name>:<tag>@sha256:<64 hex>`. The five references (PostgreSQL, Flyway, the Java runtime,
    Node, nginx) are literals in one resource of the initializr jar,
    `META-INF/exeris/initializr/images.properties`.
    - A unit test refuses an entry without a digest.
    - The Flyway entry's tag is on the 11.19 line, the version F12 and F19 were read on. The same
      unit test holds it.
    - The same test holds the PostgreSQL entry equal to the image `build.yml` pins (F17), so a new
      project runs the server tooling's CI runs. A new project moves from `postgres:17-alpine` to
      that PostgreSQL 16 image.
    - The digests are refreshed by hand as a step of each release's cut.

    *Class:* additive for a new project. *Held by:* that unit test.

#### C. Running a backend (M5)

15. **`exeris-app-parent` writes a launchable layout at `package`.** For a project with `jar`
    packaging:
    - `maven-dependency-plugin` `copy-dependencies`, runtime scope, `excludeTypes` `pom`, into
      `${project.build.directory}/lib`; `mdep.skip=true` turns it off. `exeris-app-starter` is a
      `pom`-type dependency (F23), and the `Class-Path` the archiver writes lists only the runtime
      classpath, which holds no `pom` artefact. Without the exclusion, `lib/` would hold a `.pom`
      file that no entry names;
    - `maven-jar-plugin`'s manifest: `addClasspath`, `classpathPrefix` `lib/`, `useUniqueVersions`
      false (so a SNAPSHOT entry names the file `copy-dependencies` wrote), `mainClass`
      `${exeris.mainClass}`, and the entry `Enable-Native-Access: ALL-UNNAMED`;
    - the parent declares `exeris.mainClass` empty. An empty main class writes no `Main-Class`
      (F23), so an application that does not set it gets the jar it gets today, plus `Class-Path`
      and the grant;
    - the parent's `pluginManagement` pins `maven-jar-plugin` 3.4.2 and `maven-dependency-plugin`
      3.8.1. It pins neither today (F23), and the empty-main-class behaviour belongs to the
      archiver of the pinned `maven-jar-plugin`. A later bump verifies that behaviour in the new
      archiver before it lands.

    The two plugin entries sit inside the parent's `BEGIN exeris build block`, so the copy in the
    repository README (route 2) carries them and changes in the same pull request. The entries
    spell both versions, as the codegen plugin's entry already does, because a build without the
    parent gets no `pluginManagement` from the BOM. The version a build uses is the entry's. The
    `app-on-starter` assertion reads that version from the effective POM and checks that the
    parent's `pluginManagement` names the same one, so the two places cannot drift. The README's
    quick start also keeps the manual launch for a build that takes neither: the `-cp` command
    with `--enable-native-access=ALL-UNNAMED`, and Flyway run before the application.

    A `pom`-packaged project on the parent, such as a workspace root, binds no `jar` goal. The
    `copy-dependencies` execution still runs at its `package` and copies nothing, because the root
    declares no dependency.

    `java -jar target/<finalName>.jar` then starts the application from any working directory,
    configured by `-Dexeris.<key>` or `EXERIS_<KEY>` (F10). On the `eu.exeris` kernel line it needs
    no other JVM flag: those kernel jars are not preview-compiled, and the manifest carries the
    native-access grant (F4, F5). An application on the `eu.exeris.preview` line adds
    `--enable-preview` itself (F4).
    *Class:* additive for every `exeris-app-parent` user (a `target/lib` directory and three
    manifest attributes), with a migration fragment (obligation 31). *Held by:* `app-on-starter`
    asserts the manifest, the two pinned plugin versions in the effective POM, and that every
    `Class-Path` entry exists in `target/lib` and nothing else does; a new `app-launch` fixture
    starts `java -jar` on H2 with `runMigrations=true` and the URL
    `jdbc:h2:mem:…;MODE=PostgreSQL;DB_CLOSE_DELAY=-1`, the form `DatabaseType` and the generated
    integration-test support use. It waits for an answer other than 503 from a path no route
    serves, as the generated integration-test support does, and stops the process.

16. **Not a shaded jar, not a `-cp` launch.** A shaded jar must merge `META-INF/services/`, and
    with the Kafka binding of M6 two files of one name meet (F6); it also stops each dependency
    being the jar that was published. A `-cp` launch of an exploded layout gets no manifest, so
    the native-access flag returns to every command line and every Dockerfile (F5). The layout of
    obligation 15 keeps every jar whole, so every service file survives (F5, F6).

17. **No `run` goal in 0.12.0.** The jar is the one artefact a developer, the Dockerfile and CI
    all start. A goal would assemble a second classpath inside the plugin and fork a JVM from the
    build, and every goal of `exeris-codegen-maven-plugin` today is a build step (`generate`,
    `detach`, `verify-capabilities`, `verify-runtime`, `contract`). A goal added later takes
    the next diagnostics group, `25xx`.

18. **`exeris:verify-runtime` checks the main class.** When `exeris.mainClass` is set and the
    class file is not in `${project.build.outputDirectory}`, the goal fails with
    `EXT-PLUG-2303`, naming the class. With `exeris.verifyRuntime.skip` it is reported as a warning
    and not enforced, as the driver check of ADR-078 is, which is unchanged.
    *Class:* additive: it reads a property no build sets today. *Held by:* `VerifyRuntimeMojoTest`
    cases for a present class, an absent class, an unset property and the skip property.

19. **What a written backend declares, and its README.** Every backend the initializr writes sets
    `exeris.mainClass` to `<package>.Application` and `<finalName>` to its artifactId. Its README
    runs it in two ways:
    - the whole system: `sh first-build.sh`, then `docker compose up --build`;
    - the backend on the host: `docker compose run --rm migrate-<s>`, which starts `postgres` and
      `db-init` first, then one `java -D… -jar target/<s>.jar` line with the five keys of
      obligation 13.

    The `psql` loop, `dependency:build-classpath` and the `java -cp` line leave the README.
    *Class:* additive for a new project. *Held by:* README template tests, and the compose CI job
    that runs the README's commands.

#### D. The application's migrations (M5)

20. **The generated application does not apply its migrations.** No generator changes. The kernel
    has no seam that takes an application's migrations (F1), and it states that an application's
    schema is applied before the kernel boots (F2). Inside the generated application a runner
    would either put Flyway on every application's runtime classpath through the starter, or be a
    second hand-written runner beside the kernel's, without a lock it can take through the
    kernel (F3).
    *Class:* none. *Held by:* `KernelCodegenE2ETest` and the byte comparison of the generated tree
    in the invoker fixtures, both unchanged.

21. **A Flyway one-shot service per service.** `migrate-<s>` runs the pinned `flyway/flyway` image
    with the service's `src/main/generated/java/db/migration` mounted read-only at `/flyway/sql`,
    and the arguments `-url=jdbc:postgresql://postgres:5432/<database> -user=<role>
    -password=<role> -locations=filesystem:/flyway/sql -outOfOrder=true migrate`.
    - **Who brings Flyway:** the image. No Flyway artefact is on the application's classpath or on
      the plugin's.
    - **`outOfOrder=true`:** a version is a hash inside a tier (F11), so an entity added later can
      sort below one already applied, which Flyway refuses by default (F12).
    - **Several at once:** Flyway serialises on a PostgreSQL advisory lock (F12), so two runs
      against one database apply each script once. The kernel's own scripts run in each
      application instance at boot with no lock (F3). The compose file starts one instance per
      service; a deployment that scales a service starts one instance first.
    - **A schema that predates it is refused.** Flyway refuses a non-empty schema with no history
      table (F12); `baselineOnMigrate` is not set. There are two such databases, and the README
      gives the way out of each:
      - one the application booted before `migrate-<s>` ran. It holds only the kernel's
        `exeris_*` tables (F20), so `flyway -baselineVersion=0 baseline`, then `migrate`, applies
        every generated migration;
      - one the 0.10 and 0.11 README's `psql` loop filled: `docker compose down -v`, which drops
        the data. A baseline is not a way out here. It would sit at the highest version the
        database holds, which is at least the highest tier-1 or tier-2 hash. Flyway never applies
        a migration below the baseline and reports nothing for it (F25), so an entity added later
        whose hash sorts lower would get no table, and its service would start without it. A
        project that keeps such a database writes the migrations of every later entity by hand.
    - **A baseline is not automatic.** Kernel ADR-073 §5 brings a database without a ledger under
      the ledger by replaying its scripts, which is safe there only because every kernel statement
      is guarded. Two kinds of generated statement are not (F11), so a replay would stop partway
      on a tenant-scoped or related entity.
    - **An ordinary edit changes an applied migration, and the migration is refused.** A field
      change rewrites the entity's tier-1 or tier-2 file, and a relation change rewrites
      `V3000000__foreign_keys.sql`; Flyway refuses the checksum mismatch. A renamed or removed
      entity, or a change of tenancy, leaves an applied version with no file; Flyway refuses it
      unless it sorts above every file (F11, F19). Either way `migrate-<s>` exits non-zero and
      `<s>` does not start. This is the rule kernel ADR-073 §2 applies to its own ledger: a
      database that no longer matches its code does not start.
      - **In development the loop is `docker compose down -v`, then `docker compose up --build`.**
        It drops the data and applies the current migrations to an empty database. The README
        states the refusal, its two Flyway messages, and this loop.
      - **A deployed schema is migrated by its owner.** The generated migrations describe an empty
        database. A change to a deployed one is a migration its owner writes, as the MIGRATION
        guide describes; tooling writes none.
      - No generator changes for this. Generated migrations that never rewrite an applied file
        would be a generator change, decided in its own ADR.

    *Class:* additive for a new project. *Held by:* the compose CI job: a first start applies the
    migrations and `GET /<path>` answers 200; a second start applies nothing; a start after an
    entity with no relation is added applies only that entity's migrations; a start after a field
    of an applied entity changes ends with `migrate-<s>` failing on a checksum mismatch and `<s>`
    not started.

22. **Opt-in and opt-out.** The `migrate-<s>` service is the opt-in: a project without a compose
    file has none. Deleting the service is the opt-out. No property is added.

23. **What replaces it later.** The step stays outside the application while the kernel applies
    only its own scripts and places application schemas before boot (F1, F2). If a later kernel
    takes an application's migrations through its persistence SPI, the `migrate-<s>` services
    leave the scaffold, the change to the generated application is decided in its own ADR, and a
    migration fragment tells a written workspace to remove the services. The service maps one to
    one onto an `initContainer`, the pattern F2 names for a deployment.

#### E. Dockerfiles (M5)

24. **The backend image copies the host build's layout.** `<s>/Dockerfile` (`backend/Dockerfile`
    for `e2e`, `Dockerfile` for `backend-only`) has one stage:
    - `FROM` the pinned Java 25 runtime image, which ships OpenSSL 3: the kernel loads
      `libssl.so.4` or `libssl.so.3` for TLS, and looks its socket calls up in the C library
      through FFM (kernel `CoreOpenSslLoader.java:129-142`, `CoreSyscallLoader.java:97` at
      `v0.13.2`);
    - `COPY target/lib/ lib/`, then `COPY target/<s>.jar`, so a change to the application's code
      leaves the dependency layer cached;
    - a numeric non-root `USER`, `EXPOSE <port>`, and `ENTRYPOINT ["java", "-jar", "<s>.jar"]`,
      with no JVM flag (obligation 15).

    `<s>/.dockerignore` admits only `target/lib/` and the jar. The image does not run Maven: the
    build takes two passes and, with peers, the whole reactor.
    *Class:* additive for a new project. *Held by:* a template test, and the compose CI job.

25. **The frontend image builds the Angular application and serves it.** `frontend/Dockerfile`
    has two stages. The first, on the pinned Node image, runs `npm install` and `npm run build` in
    `app/`, and reads the output directory from `angular.json`'s `outputPath` as
    `exeris-postbuild.mjs` does (`app-structure-gen.ts:897-919`). The second, on the pinned nginx
    image, serves it with `frontend/nginx.conf`:
    - a request for a file that exists gets the file;
    - a request whose `Accept` includes `text/html` gets `index.html`;
    - any other request is proxied to `http://<service>:<port>`.

    The rule names no entity path, unlike the emitted dev proxy (F15), so it does not change when
    an entity is added. The Angular application must have been generated (`npm run generate`)
    before the image is built, and the README says so.
    *Class:* additive for a new project. *Held by:* the compose CI job requests a page and an API
    path through the frontend.

#### F. The integration-tests option (T1, #516)

26. **`--integration-tests`,** in every topology, and with `--add-to` for the service added:
    - sets `<exeris.integrationTests>true</exeris.integrationTests>` in the written backend POM;
    - adds `com.h2database:h2` at `test` scope with no version, which `exeris-app-bom` manages
      (Amendment 7). With `--database=h2` the runtime-scope driver is already on the test
      classpath, and no second declaration is written;
    - adds `src/test/generated-it/** text eol=lf` to the written `.gitattributes` (Amendment 6):
      `src/test/generated-it/**` for `backend-only`, `backend/src/test/generated-it/**` for `e2e`,
      and the workspace pattern of obligation 27;
    - extends the `initializr-backend` invoker fixture: it passes `--integration-tests`, runs the
      two passes and a third `mvn verify`, and checks that a Failsafe report exists for every
      generated `*IT` and that none failed. Amendment 7 makes the build that first writes the root
      compile the integration tests and the next build run them.

    **The web checkbox has no form to live in** (F18). `ProjectScaffoldRequest` gains a boolean
    `integrationTests`, which is what a form binds to. T1 closes on the flag and the fixture.
    *Class:* breaking for the Java API of `exeris-initializr` (a record component; obligation 30),
    additive for the command line. *Held by:* the fixture, and `ProjectGeneratorTest` cases for
    the PostgreSQL POM, the H2 POM and the `.gitattributes` of each topology.

27. **A workspace's `.gitattributes`** pins `**/src/main/generated/**`, `**/src/test/generated/**`,
    `**/src/test/generated-it/**` and `frontend/app/**` to LF. It covers every service, so adding
    one never edits it.
    *Class:* additive. *Held by:* the workspace golden tree.

#### G. Diagnostic identifiers (ADR-095)

28. At `origin/main` `cb7c7da7`, `EXT-INIT` ends at `5003` and the `exeris:verify-runtime` group at
    `EXT-PLUG-2302`.
    If a number below is taken when its pull request lands, the row takes the next free number in
    its group.

    | Identifier | Severity | Meaning |
    |---|---|---|
    | `EXT-INIT-5004` | error, exit 1 | `--add-to` names a directory with no `exeris-workspace.json`, one that is not JSON, or one of a format other than 1. Nothing is written. A `backend-only` or `e2e` project is not a workspace. |
    | `EXT-INIT-5005` | error, exit 1 | The service to add has the artifactId, package or Java peer segment of a service of the workspace, or is a second frontend. Nothing is written. |
    | `EXT-INIT-5006` | error, exit 1 | `--consumes` names a service the workspace does not have, or the service being added. Nothing is written. |
    | `EXT-INIT-5101` | warning, exit 0 | A file `--add-to` would rewrite has changed since the initializr wrote it. It is left as it is, and the lines to add follow. The first identifier in the `51xx` group, which ADR-095 Amendment 2, point 3, defines for warnings. |
    | `EXT-PLUG-2303` | error | `exeris.mainClass` names a class that is not in the build's output directory. |

    Each enters `DiagnosticId` and `docs/diagnostics.md` with the pull request that prints it. The
    initializr section of `docs/diagnostics.md` states that a `51xx` warning is printed on exit 0.
    *Class:* additive. *Held by:* the `DiagnosticId` registry test and a test per identifier.

#### H. Records

29. **Generated output does not change.** No generator, no `DomainMetadata` field and no TS emitter
    changes. There is no TS parity work.

30. **Java API ledger.** `ProjectScaffoldRequest` gains four components after its seven:
    `List<String> services` (the services of a workspace request, in request order),
    `List<String> consumes` (the peers of a service being added), `String frontendService` (the
    service that carries the frontend, or `null`) and `boolean integrationTests`.
    `ProjectTopology` gains `WORKSPACE`. The directory `--add-to` names is an input of the
    command line and of the engine's add operation, not a component. The root
    `accepted-api-changes.json` gains one `"since": "0.12"`, `"adr": "ADR-091"` entry naming the
    four components and the constant. The seven-argument constructor is kept, defaulting the two
    lists to empty, `frontendService` to `null` and `integrationTests` to `false`. The pull
    request is `Compatibility impact: breaking (ADR-091)`.

31. **Migration fragments** under `docs/migration/0.12.0/` (`java` area, next free numbers):
    - "`exeris-app-parent` writes a launchable jar": `target/lib`, the three manifest attributes,
      `exeris.mainClass`, `mdep.skip`, the two plugin versions the parent pins, and what an
      application with its own `maven-jar-plugin` archive configuration sees after the merge;
    - "A project written by exeris-initializr runs with one command": for a project written by
      0.10 or 0.11, the two POM properties, the Dockerfile, `compose/databases.sql`, the
      `db-init` and `migrate-<s>` services, and why a database the `psql` loop filled is dropped
      rather than baselined (obligation 21).
      It also states what the old compose file left in its volume. That data directory was
      initialised by `postgres:17-alpine`, which the PostgreSQL 16 image does not open. Its
      superuser is `exeris`, so it has no `postgres` role for `db-init` and the healthcheck. Its
      tables are owned by `exeris`, so a service role cannot alter them. The fragment therefore
      says to run `docker compose down -v` with the old compose file before taking the new one,
      which drops the data. A project that keeps its data keeps its old compose file and its
      `psql` loop: Flyway would need the baseline obligation 21 rules out. The fragment also
      names a narrowing. A PostgreSQL `backend-only` or `e2e` artifactId that obligation 11 refuses,
      such as `Shop`, `shop_`, `postgres` or `pg-tools`, was accepted in 0.11 and is refused in 0.12.

### Consequences

#### Positive Outcomes

- **[+] A system of services from one command line.** A workspace builds in one reactor, and a
  consumer's peer types come from its producer's jar in the same build.
- **[+] One artefact to start.** `java -jar`, the Dockerfile and CI start the same jar, with the
  native-access grant inside it.
- **[+] The schema is applied before the kernel starts**, by a tool that locks, records and
  checks checksums, and the generated application keeps depending on the kernel only.
- **[+] The written database setup passes the kernel's row-level-security check** for a
  tenant-scoped entity, which the superuser of today's compose file would fail.

#### Trade-offs

- **[-] Every `exeris-app-parent` build copies its runtime dependencies at `package`.** It costs
  time and disk for an application that never starts from `target/`; `mdep.skip` opts out.
- **[-] Every jar on the parent carries `Enable-Native-Access: ALL-UNNAMED`.** It applies only to
  `java -jar`, and it grants native access to all classpath code, not to the kernel alone.
- **[-] A database that predates the migration service is refused.** One that holds only the
  kernel's tables is baselined at version 0; one the `psql` loop filled is dropped.
- **[-] An ordinary entity edit stops the stack on a database that applied the old migrations.**
  A field, relation, rename or removal changes or drops an applied migration, Flyway refuses it,
  and the service does not start. In development the loop is `docker compose down -v`, which
  drops the data; a deployed schema needs a migration its owner writes.
- **[-] Digests go stale between releases.** A new project starts on the images of the
  initializr's release, security fixes included or not.
- **[-] A hand-edited shared file is left alone.** The new service is written, and its
  `<module>` line, compose services and SQL statements are printed for the user to add.
- **[-] Two workspaces cannot run at once on one machine** without editing ports: both publish
  5432 and the same service ports on the host.
- **[-] No healthcheck on a backend.** The frontend waits for its backend to start, not to be
  ready.

#### What is NOT in scope

- Turning a `backend-only` or `e2e` project into a workspace, and removing or renaming a service.
- Making an existing service consume another by command (obligation 8).
- More than one frontend per workspace, and a frontend-only service (Amendment 5, point 6).
- A probe route in the generated application; it is a generator change with its own row.
- A broker in the compose file (M6, after W6). The names `kafka` and the unique artifactId it
  derives a group id from are reserved here.
- An application with a `@CapabilityModule`: its `cap-manifest.json` is read from the working
  directory (`KernelApplicationGenerator.java:862-863`), because reading it from the jar is out of
  scope of ADR-048 Amendment 3. The Dockerfile of such an application copies the file itself.
- Kubernetes manifests, secrets management, and a Gradle build.

#### Risks and Assumptions

- **Assumes:** the kernel keeps reading `EXERIS_*` variables and keeps placing application schemas
  before boot (F2, F10).
- **Assumes:** the Java runtime image ships `libssl.so.3` or `libssl.so.4`; the compose CI job
  fails when it does not.
- **Risk:** `exeris:detach` moves the generated tree into `src/main/java` (`DetachMojo.java:43-45`),
  so a detached service (L2) edits its `migrate-<s>` mount by hand.
- **Risk:** Docker Hub rate limits or an image withdrawn under its digest fail the compose CI job,
  not a user's build.
- **Risk:** a scaled service's first boot runs the kernel's own scripts in two instances at once
  (F3).
- **Reversed by:** a kernel that takes application migrations (obligation 23), or a generated
  probe route, which would give the backend a healthcheck and the frontend a readiness wait.

### Verification

- `ProjectGeneratorTest`, `ModelTest` and an add-service test hold obligations 1 to 8, 11 to 14,
  19 and 24 to 27 as unit tests.
- The `initializr-workspace` fixture (obligation 9) and the extended `initializr-backend` fixture
  (obligation 26) run in the reactor build, offline, on H2.
- `app-on-starter` and the new `app-launch` fixture hold obligations 15 and 18.
- **The compose CI job.** It writes an `e2e` project and a workspace of two services with a
  consumer, on PostgreSQL, with the reactor's initializr jar, builds them against the reactor's
  artefacts, runs `docker compose up --build`, and checks that `GET /<path>` answers 200 on each
  backend, and that the frontend answers a page and proxies an API request. A second start on the
  same volume, with a service added (obligation 11) and an entity with no relation added to an
  existing service (obligation 21), applies only the migrations of the new service and of the new
  entity. A third start, after a field of an applied entity is changed and the service rebuilt, ends with `migrate-<s>` exiting non-zero on a checksum mismatch and `<s>` not started;
  after `docker compose down -v` the next start applies every migration. It is not a required
  check. It must pass on the commit that is tagged, as R3 must.
- Row 091 of `exeris-docs/adr-index.md` gains its `upd.` entry.

Lands in 0.12.0. Migration owner: `exeris-tooling`.

## Amendment 9 — the app BOM manages the PostgreSQL module of Testcontainers (2026-12-15)

- **Status:** ACCEPTED (2026-12-15), with ADR-058 Amendment 2, whose obligation 14 asks for it.
- **Deciders:** Arkadiusz Przychocki
- **Amends:** obligation 1, "It manages nothing else", which Amendment 7 already narrowed for H2.
  Obligation 2 (the parent) and obligation 3 (the starter) are unchanged.

The generated integration tests of a build with a tenant-partitioned entity boot the application on
PostgreSQL. Their `ApplicationUnderTest` imports Testcontainers, so the consumer's build needs the
artefact on its test classpath.

1. **`exeris-app-bom` manages `org.testcontainers:testcontainers-postgresql`** at
   `testcontainers.version`, a literal equal to the same property of `exeris-tooling-bom`.
   `tools/release-readiness` fails a release where the two differ. The application declares the
   dependency at `test` scope when it turns the channel on for such a build.
2. **It manages no other Testcontainers module.** It does not import `testcontainers-bom`, which
   would set the version of every module in a consumer's build.
3. **It does not manage the PostgreSQL driver.** The driver is the application's, as it is for the
   running service, so the application writes its version.

An application that declares neither dependency sees no change. Migration owner: `exeris-tooling`.

## Amendment 10 — an example saga that survives the death of its process (2026-12-17)

- **Status:** ACCEPTED (2026-12-17)
- **Deciders:** Arkadiusz Przychocki
- **Amends:** Amendment 5, points 4, 5 and 7 (what a written backend declares and its README, the
  first build, the command line) and Amendment 8, obligations 13 and 19 (the environment of a service in the compose
  file, and what a written backend declares and its README says). Every other point is unchanged.
- **Relates to:** ADR-113 (the API trigger starts the saga and fixes its instance id); kernel
  ADR-013 and its Amendment A1 (when a snapshot is written), ADR-062 and ADR-064 (what a resume
  checks).

### What this amendment rests on

Kernel sources are read at tag `v0.13.2`. The rows marked *run* were observed on a project written by
`exeris-initializr` at `24fd888d`, with an H2 file database, killed with `kill -9` and started again.

| # | Fact | Source |
|---|---|---|
| G1 | The Community flow subsystem binds `JdbcFlowSnapshotStore` when `flow.persistenceEnabled` is true and a persistence engine runs. The key defaults to false, and then no store is bound. The store's table comes from the kernel's own migrations. | `CommunityFlowSubsystem.java` `initialize()`, `resolveSnapshotStore`, `buildFlowConfig`; `V0.7.0__create_saga_state.sql` |
| G2 | With the default, a parked saga is gone after a restart, and waking it fails. | *run* |
| G3 | A snapshot is written when a saga parks, starts to compensate, fails or completes, and not when a step completes. | `CoreFlowRuntime.persistSnapshot` and its callers; kernel ADR-013 A1 |
| G4 | A woken saga continues at the step after the one that parked. The snapshot keeps reading `PARKED` while the next step runs, so a process killed in that step leaves a saga that can be woken again, and the step runs again. | `RuntimeFlowInstance.beginScheduleAfterWake`; *run* |
| G5 | The kernel wakes no parked saga by itself, at boot or when its deadline passes: the deadline is checked when a step is about to run. | `CoreFlowRuntime.prepareStep`; no caller of `listParked` in kernel main sources |
| G6 | `schedule` for an id whose snapshot is `PARKED` registers it and runs nothing. For an id with no snapshot it runs from the first step. For a snapshot that was compensating it runs the failed step again, which fails again and compensates. | `CoreFlowRuntime.schedule`; *run* |
| G7 | The generated action route loads the row, calls the entity's method and stores the row through `<Entity>Service.update`. The generated detail view has a button for each action and one that starts the saga. | `KernelHandlerGenerator`; `detail-gen.ts`; `ng build` of the example's entity |
| G8 | `RuntimeComponents.configureRoutes` runs after every saga plan is registered and before the application answers a request. | `RuntimeLifecycle.run()` as generated |
| G9 | Two engines that own one saga instance are not fenced against each other. | kernel `docs/subsystems/flow.md`, "Idempotency" and "Events Integration" (exeris-kernel#671) |

### Decision

**`--durable-saga` writes an example saga in place of the example entity: it reserves, waits for a
decision and ships, and a process killed at any point of it is replaced by one that finishes it. The
application records the saga's progress in the entity's row and reads it at boot to resume what was
interrupted. Every PostgreSQL project turns the kernel's saga persistence on, with or without the
option. No generator changes.**

1. **The option.** `--durable-saga` on the command line, and a `durableSaga` component on
   `ProjectScaffoldRequest`. It applies to every service the run writes, in each topology and with
   `--add-to`. Without `--entity`, the entity is `Order` in place of `Item`. It needs
   `--database=postgresql`: an H2 project cannot run the application, so the two together are
   refused with `EXT-INIT-5001`. It combines with `--broker`, `--frontend` and
   `--integration-tests`.
2. **The entity.** `<Entity>` carries `title` and a read-only `status`: `NEW`, `STARTED`,
   `AWAITING_DECISION`, `APPROVED`, `REJECTED`, `SHIPPED`, `RELEASED`. Two `@Action` methods,
   `approve` and `reject`, record a decision while the status is `AWAITING_DECISION` and change
   nothing otherwise. `@Saga(name = "<Entity>Fulfilment")` has an `API` trigger and three steps:
   `reserve`, compensated by `release`; `awaitDecision`; and `ship`. The entity is
   `versioned = true`: a request and a step that store the row at the same time do not overwrite
   each other, the request is answered `409`, and the step tries again.
3. **The hand-written side** is two classes in the application's own source tree, which the build
   never rewrites:
   - `<Entity>Fulfilment` extends the generated flow and holds the step bodies. `awaitDecision`
     returns `PARK`. `ship` returns `FAIL` for a rejected row, which makes the kernel run `release`.
     `start` stores `STARTED` before it schedules, so the route answers `202` only once the start is
     in the database.
   - `<ArtifactId>Application` extends `Application`, has the `main` method `exeris.mainClass`
     names, installs the flow through `create<Entity>FulfilmentFlow()`, stores a new row as `NEW`
     whatever the request names, and wakes the saga when the service stores a decision.
4. **Resuming at boot.** Before it answers a request, the application reads the rows whose
   status is `STARTED`, `AWAITING_DECISION`, `APPROVED` or `REJECTED`. For each it starts the saga
   again, which is a no-op or a re-run as G6 states, and wakes it when the row holds a decision. The
   row decides, and not `listParked`: a snapshot exists only from the first park on (G3).
5. **Steps run at least once.** A step that was running when the process died runs again. Each
   step body of the example is written so that a second run leaves the same row, and the comment on
   the class says what a call to another system needs: an idempotency key, for which the saga's
   instance id serves.
6. **Persistence is on in every PostgreSQL project.** Each service in the compose file sets
   `EXERIS_FLOW_PERSISTENCEENABLED: "true"`, and the README's command for the host passes
   `exeris.flow.persistenceEnabled`. A project with no saga does not boot the flow subsystem, and the
   key is not read. A saga added later is then durable without a setting its author has to know of
   (G2).
7. **The demonstration.** `durable-demo.sh`, beside the compose file, creates a row and starts its
   saga, kills the service's container with `docker compose kill`, starts it again, approves, and
   waits until the row reads `SHIPPED`. It does the same with a rejection and waits for `RELEASED`.
   It prints the service's log lines of each process, and exits non-zero when a row does not arrive.
   It needs a running `docker compose up` and `curl`. A workspace has one script per service that
   was written with the option, in the service's directory.
8. **What the README says.** One section names the guarantee and its limits: progress is kept at a
   park and not after each step, so a step can run twice; one instance of a service owns its sagas
   (G9); an undecided saga waits, and nothing acts on its deadline until it is woken (G5); a renamed
   or reordered step is a breaking change for a parked saga (kernel ADR-062).
9. **Byte identity.** Without the option a project is byte-identical to the one written before this
   amendment, except for the lines obligation 6 adds. No generator and no generated file changes.
10. **The first build.** The two classes of obligation 3 extend generated types, and pass 1 of
   `first-build.sh` compiles the project before anything is generated. The POM of a project written
   with the option therefore has a profile, active when `exeris.codegen.skip` is `true`, that leaves
   the two classes out of that compile. It also sets `maven.compiler.failOnError` to `false`, for a
   class the application adds that uses a generated type: the annotation processor has written the
   metadata by the time the compiler reports the error. Pass 2 compiles every class and fails on
   any error.

*Class:* additive for a written project. `ProjectScaffoldRequest` gains the component `durableSaga`
and keeps its earlier constructors; its entry in `accepted-api-changes.json` names the component, as
Amendment 8, obligation 30 requires for the components it adds. *Held by:* `ProjectScaffoldRequest` and golden-tree tests for obligations 1, 2, 6, 9 and 10; an
`initializr-durable-saga` invoker fixture that builds the project, its generated tests and its
generated integration tests; and a `durable` run of the compose CI job on PostgreSQL. The run
executes `durable-demo.sh`, and then stores an approval while the service is down, which is the state
a process leaves that died between the decision and the wake, and expects the next start alone to
bring the row to `SHIPPED`.

### Consequences

- **[+]** A new project shows, with one option and one script, what a CRUD generator does not write:
  work that outlives its process, and compensation of a step a dead process ran.
- **[+]** The recovery is a few lines the application owns and can read, on top of documented kernel
  calls.
- **[-]** The example is application code that is written once and not updated by a later version of
  the initializr.
- **[-]** The boot reads every unfinished row. An application with many of them pages the query.
- **[-]** An application that recovers this way keeps the saga's progress in two places, the row and
  the snapshot. The row is the one that decides.

#### What is NOT in scope

- A generated recovery. A generator does not know which field holds the decision a saga waits for.
  It returns as its own decision if `@SagaStep.kind` gives a step that meaning.
- A journal of completed steps, retries and deadlines of a step, and several instances of one
  service. They are the kernel's, in its 1.0 flow contract.

#### Risks and Assumptions

- **Assumes:** the kernel writes a snapshot at a park and not after a step (G3), and wakes no parked
  saga by itself (G5). The boot resume exists because of both.
- **Assumes:** one instance of a service owns its sagas (G9). A second instance on the same database
  resumes the same rows.
- **Risk:** a kernel that reads `flow.persistenceEnabled` under another name leaves the sagas of a
  written project unstored. The compose CI job fails when a saga does not outlive its process.
- **Reversed by:** a kernel that journals completed steps or wakes parked sagas at boot, which makes
  the resume from the row redundant, or a `@SagaStep.kind` that names the decision a step waits for,
  which lets a generator write it.

Lands in 0.12.0. Migration owner: `exeris-tooling`.

## Amendment 11 — the plugin versions an application gets are the parent's pins (2026-12-22)

- **Status:** ACCEPTED (2026-12-22)
- **Deciders:** Arkadiusz Przychocki
- **Amends:** the plugin versions this ADR names in obligation 2 of Amendment 7 (`maven-failsafe-plugin`
  3.2.5) and in Amendment 8 (`maven-jar-plugin` 3.4.2, `maven-dependency-plugin` 3.8.1). Their
  execution ids and behaviour are unchanged.

The versions the sections above name are the ones measured when each section was written. The
versions an application gets are the pins of `exeris-app-parent/pom.xml`, which move with a release
and are listed in the migration guide for that release. What this ADR fixes is behaviour: the
execution ids, no `Main-Class` for an empty `exeris.mainClass`, and the runtime jars in
`target/lib/`. The invoker fixtures of `exeris-app-starter-it` verify that behaviour at whatever
version the parent pins.

1. **0.12.0 pins** `maven-enforcer-plugin` 3.7.0, `maven-compiler-plugin` 3.16.0,
   `maven-surefire-plugin` 3.7.0, `maven-failsafe-plugin` 3.7.0, `maven-jar-plugin` 3.5.1 and
   `maven-dependency-plugin` 3.11.0.
2. **`exeris-app-bom` manages H2 2.5.252**, the version `exeris-kernel-community` 0.13.2 runs its own
   tests on.

Migration owner: `exeris-tooling`.
