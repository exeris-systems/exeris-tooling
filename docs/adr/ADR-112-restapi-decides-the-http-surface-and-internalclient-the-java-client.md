---
title: "ADR-112 — `@ExerisDomain.restApi` decides whether an entity has an HTTP surface, and `internalClient` whether it has a Java client"
type: adr
visibility: public
owning-repo: exeris-tooling
status: active
slug: adr/ADR-112
---

# ADR-112 — `@ExerisDomain.restApi` decides whether an entity has an HTTP surface, and `internalClient` whether it has a Java client

- **Status:** ACCEPTED (2026-11-30) · accepted-on-merge per the per-repo pattern (ADR-047 / ADR-058) · amended 2026-11-30 (Amendment 1 — an `API` saga trigger on an entity with `restApi = false` is refused)
- **Deciders:** Arkadiusz Przychocki
- **Repo:** `exeris-tooling` (`exeris-processor`, `exeris-codegen-core`, `exeris-codegen-java`, `exeris-codegen-ts`)
- **Scope:** tooling / codegen — per-repo
- **Visibility:** public
- **Milestone:** 0.12.0 (`docs/0.12.0-release-plan.md`, wave W8, rows J14 and S7)
- **Driven by:** `docs/1.0.0-annotation-coverage-plan.md` rows J14 and S7; exeris-tooling#539
- **Relates to:** ADR-042 (the SDK reader half), ADR-048 Amendment 3 (the contract and the peer
  client), ADR-058 (generated tests), ADR-075 (the handler publishes), ADR-092 (TS output
  stability), ADR-095 (diagnostic identifiers), ADR-096 (list query and page), ADR-097 (generator
  catalogue), ADR-105 (route policy), ADR-108 (blob routes), ADR-110 (dispositions), ADR-111 (the
  `@View` emitter)
- **Supersedes / superseded by:** —

## Context and Problem Statement

`@ExerisDomain` declares two switches over an entity's API surface. In SDK 0.13.3:

- `boolean restApi() default true`, documented as "Whether to generate REST API endpoints".
- `boolean internalClient() default false`, documented as "Whether to generate internal HTTP
  client for service-to-service calls".

Neither attribute carries a status label. Both reach the AST through both readers: the processor
and the SDK's `-io` `SourceModelReader` each copy an explicitly written value into
`DomainMetadata.restApi` and `DomainMetadata.internalClient`. The carrier and the reader half
ADR-042 requires are therefore in the pinned SDK, so this decision needs no SDK release.

No generator reads either value:

- Both have `INERT_ATTRIBUTES` entries ("no emitter reads it").
- Both are `OPEN` with plan row `0.12.0/J14` in `annotation-dispositions.json`.
- Both are `RESERVED` in `contract-coverage.ts`.

Every entity gets the whole surface:

- **Java:** a handler; five CRUD routes plus blob, action and stream routes in the generated
  router; route-policy rows; an OpenAPI document; a handler test; a CRUD integration test; and
  `<Entity>Client`. The `client` catalogue row has condition "every entity", and
  `KernelClientGenerator` overrides no `supports`.
- **TS:** a service, a store, list, form and detail pages, routes, a sidebar entry and stream
  clients.

`restApi = false` therefore does nothing today, and an author who writes it is not told.

Measured on `origin/main` at `ce5bebd3`, the decision has to account for the following:

- **The client default is `false`, so the client gate is breaking.** Gating `<Entity>Client` on the
  declared value removes it from every application that does not write `internalClient = true`.
  `DomainMetadata` carries a primitive `boolean`, so a generator cannot tell "not written" from
  "written `false`". The processor knows which values were written explicitly, but the record has
  no place for that. One downstream consumer is affected today: Stellar-Tactics `galaxy-service`
  commits 14 generated clients, its hand-written `HttpUniverseClient` imports 7 of them, and no
  source in that repository writes `internalClient`. No generated code imports a client. Its only
  consumers in this repository are `KernelClientGeneratorTest` and `CrudRouteParityE2ETest`.
- **The handler publishes events.** Under ADR-075 the generated handler publishes every
  `CREATE`-, `UPDATE`-, `DELETE`- and `ACTION`-triggered `@DomainEvent`. It also runs every
  action: it loads the row, invokes the entity method, persists through `service.update`, and
  publishes. An entity without a handler would publish none of those events and run no action,
  even though its service still writes.
- **An absent `restApi` is read differently on the two sides.** The processor always writes the
  key. Jackson, as `CodegenPipeline` and `MetadataLoader` configure it, reads a missing primitive
  creator property as `false`: a probe against `exeris-sdk-source-model` 0.13.3 printed
  `restApi=false` for JSON without the key. The TS schema defaults it to `true`. 35 of the 36
  entity metadata JSON files in this repository's test resources have no `restApi` key. Once a
  generator reads the value, each of them would lose its REST surface on the Java side only.
- **One predicate already gates the TS pages.** `entityViews(domain)` decides "whether a page, a
  route, a link or a control exists" for every Angular emitter. Pickers are the exception: they
  are gated on whether services are generated at all, not on the target entity.
- **The view emitter assumes a store.** A `@View` node bound as ENTITY imports
  `<Ref>Store` unconditionally (ADR-111's base contract: "ENTITY bindings read the generated
  signal store"), and the store imports `<Entity>Service`.
- **The contract keeps the entity, and ADR-048 Amendment 3 defers to this decision.** The
  contract artifact lists every entity of the build. Amendment 3 §14 already gives a
  `restApi = false` entity no Java peer client and keeps its TS peer types, and "the decision on
  `restApi` itself is W8's (#539), which has the final word".
- **`@InternalApi` covers the other case.** It is PARTIAL in SDK 0.13.3, and coverage decision
  W0-3 / row JA13 (0.13.0) gives it the meaning "routes exist, but are internal". So
  `restApi = false` must mean "no routes at all", or the two would overlap.

**The question this ADR answers:** what does each combination of `restApi` and `internalClient`
emit, refuse and leave reachable, on both emitters, for an entity with or without actions,
streams, blobs, events, views, inbound relationships, saga participation and a tenant scope?

## 🏁 The Decision

**`restApi` decides whether an entity has an HTTP surface: with `false` it is emitted as a
persistence-and-service entity reached in process, and any declaration only that surface could
honour is refused. `internalClient` decides whether `<Entity>Client` is emitted, and nothing
else.**

**Concrete obligations — meaning:**

1. **The HTTP surface.** For an entity with `restApi = true`, the default, emitted output is
   byte-identical to 0.11 apart from obligation 4. For `restApi = false`, none of the following is
   emitted.
   - **Java:** `<E>Handler`; its component in `RuntimeComponents` and its local in the generated
     `Application`; every `routerBuilder.route` and stream-route registration of the entity;
     every `GeneratedRoutePolicy` row of the entity; the entity's contribution to
     `RouteRequirements` (and through it to the `security` subsystem); `openapi/{kebab(E)}-api.yaml`;
     `<E>HandlerTest`; `<E>CrudIT`; the entity's cases in `ApplicationRoutePolicyTest` and
     `GeneratedRoutePolicyIT`; `<E>Client`.
   - **TS:** `services/<kebab>.service.ts`; `stores/<kebab>.store.ts`; the list, form and detail
     components and their routes; the sidebar entry; the stream clients; the service, store and
     form specs; the entity's rows in `deriveRouteRequirements`.
2. **What a `restApi = false` entity keeps.**
   - **Java:** the entity; `<E>Repository`; `<E>Service`; the repository exceptions; `<E>ListQuery`
     and `<E>Page` (the service and repository read them, ADR-096); every migration (create-table,
     foreign-key, tenant-policy, shared-scope); the event publisher and subscriber; the graph
     sync; the saga flow and its test; `<E>ServiceTest`; `<E>RepositoryTest`; the repository and
     service accessors of `RuntimeComponents`.
   - **TS:** its types, Zod schemas and enums; its event handler; its saga state machine, which
     has no transport (`saga-gen.ts`).
   - **Contract:** its entity file in `META-INF/exeris/contract/` (ADR-048 Amendment 3 §1,
     unchanged).

   It is reached in process, through `RuntimeComponents.<e>Service()` and `<e>Repository()`, by
   hand-written code, a generated event subscriber, or a saga step. The `http` subsystem stays in
   `Application.subsystems()` unconditionally, so an application in which every entity has
   `restApi = false` still starts its HTTP server.
3. **`internalClient`.** With `internalClient = true` (and `restApi = true`), `<E>Client` is
   emitted exactly as in 0.11: CRUD only, through `KernelWebClient`. With `internalClient = false`,
   the SDK default, it is not emitted. The attribute gates nothing else: not the handler, not the
   OpenAPI document, not the TS service, and not the peer client of obligation 19.
4. **An absent key reads as its SDK default on both sides.**
   - `restApi` absent reads as `true`; `internalClient` absent reads as `false`.
   - On the Java side, `CodegenPipeline`'s metadata read and the Java peer-contract reader put
     `"restApi": true` into the tree before binding it to `DomainMetadata` when the key is
     absent, at the place where `resolveEnumTypes` already rewrites the tree.
   - The TS schema already does this. The processor still writes both keys.

**Concrete obligations — refusals (ADR-095):**

5. **`EXT-PROC-1035`, error: a declaration only the HTTP surface honours, on an entity with
   `restApi = false`.** It is reported once per offending declaration, anchored on that
   declaration's element and annotation mirror. The cases and their messages:

   | Declaration on a `restApi = false` entity | Anchored on | Message (after `[Exeris] EXT-PROC-1035: `) |
   |---|---|---|
   | any `@Action`, streaming or not | the action method | `@Action '<name>' on <E>, which declares @ExerisDomain(restApi = false): an action runs only in the generated handler, at POST <path>/{id}/actions/<kebab>, and <E> has no handler. Set restApi = true, or remove @Action and call the entity method from your own code.` |
   | `realTimeApi = true` | `@ExerisDomain` | `@ExerisDomain(realTimeApi = true) on <E>, which declares restApi = false: the live view is served at GET <path>/stream, and <E> has no routes. Drop one of the two.` |
   | a `@Blob` field | the field | `@Blob field '<f>' on <E>, which declares @ExerisDomain(restApi = false): a blob is stored and read only through PUT/GET/DELETE <path>/{id}/blobs/<f> (ADR-108), and <E> has no routes. Set restApi = true, or remove @Blob.` |
   | `internalClient = true` | `@ExerisDomain` | `@ExerisDomain(internalClient = true) on <E>, which declares restApi = false: <E>Client calls <E>'s routes, and there are none. Drop one of the two.` |
   | a `@DomainEvent` with trigger `CREATE`, `UPDATE`, `DELETE` or `ACTION` | the event declaration | `@DomainEvent '<name>' (trigger = <T>) on <E>, which declares @ExerisDomain(restApi = false): the generated handler publishes <T> events (ADR-075), and <E> has no handler, so the event would never be published. Declare trigger = MANUAL and publish through <E>EventPublisher, or set restApi = true.` |

   Each check is independent of `EXT-PROC-1014` (`realTimeApi` on a tenant-partitioned entity) and
   `EXT-PROC-1031`/`1032` (`@Blob` placement); a declaration that breaks two rules prints both.
   Message wording is not contract (ADR-095 obligation 4); the identifier and its meaning are.
6. **`EXT-PROC-1110`, warning on an ordinary build: a declaration that only shapes routes or
   navigation, on an entity with `restApi = false`.** It is reported for `@RouteAccess`, a non-empty
   `@ExerisDomain.permissions` and `@NavMenu`, once per annotation, anchored on it. Message:
   `@<Annotation> on <E> has no effect: <E> declares @ExerisDomain(restApi = false), so it has no
   route to guard and no page to list in navigation.` It is not a `-Aexeris.strict` diagnostic, so
   it is not in the `12xx` group.
7. **Allocation.** `EXT-PROC-1035` (`REST_SURFACE_WITHOUT_REST_API`) and `EXT-PROC-1110`
   (`ROUTE_DECLARATION_WITHOUT_REST_API`) enter `DiagnosticId` and `docs/diagnostics.md` in the J14
   pull request. Both are the next free numbers of their groups at `ce5bebd3`. If another
   0.12.0 row allocates first, J14 takes the next free number and this ADR is corrected in the
   same pull request.

**Concrete obligations — Java emission (row J14):**

8. **Generator predicates.**
   - `KernelHandlerGenerator.supports` and `KernelOpenApiGenerator.supports` return
     `metadata.restApi()`.
   - `KernelClientGenerator.supports` returns `metadata.restApi() && metadata.internalClient()`.
     Obligation 5 makes the first conjunct redundant for processor output; it is kept for
     hand-written metadata read by `exeris-codegen-cli`.
   - The three stream-handler generators keep their predicates; obligation 5 makes them
     unreachable for a `restApi = false` entity.
9. **`KernelApplicationGenerator`.**
   - It builds the handler component, the handler local, the CRUD, blob and action routes and
     the stream routes only for `restApi` entities.
   - It still builds repository, service, graph-sync, publisher and saga-flow components for every
     entity.
   - `KernelRoutePolicyTable` and `RouteRequirements` (`exeris-codegen-core`) skip `restApi = false`
     entities. `GeneratedRoutePolicy` still mirrors the router (ADR-105 obligation 1), because
     both drop the same rows.
10. **Generated tests (ADR-058).**
    - `CodegenPipeline` writes `<E>HandlerTest` and `<E>CrudIT` only for `restApi` entities.
    - `KernelApplicationTestGenerator` and `KernelRoutePolicyIntegrationTestGenerator` take no
      case from a `restApi = false` entity.
    - `<E>ServiceTest`, `<E>RepositoryTest` and the saga-flow test are unchanged.
11. **Generator catalogue (ADR-097).** Rows `handler`, `openapi`, `handler-test` and
    `crud-integration-test` get cardinality `zero-or-one` and condition "`@ExerisDomain(restApi =
    true)`, the default". Row `client` gets cardinality `zero-or-one` and condition
    "`@ExerisDomain(internalClient = true)`; refused with `restApi = false` (`EXT-PROC-1035`)". No
    path shape changes, so no id retires (ADR-097 obligation 6). `docs/generators.md` follows.

**Concrete obligations — TypeScript emission (row S7):**

12. **One predicate.** `entityViews(domain)` returns every switch `false` when
    `domain.restApi === false`. The orchestrator emits no service, store, stream client, action
    stream client, or service, store or form spec for such an entity. Types, schemas, the enum
    module, the event handler and the saga machine are unchanged.
13. **Inbound relationships.** When entity A has a `MANY_TO_ONE` to a `restApi = false` entity B:
    - A's list and detail render B's id as plain text. `foreignKeyLinks` already requires
      `entityViews(B).detail`.
    - A's form renders the field with the control its type gets without a picker.
      `foreignKeyPickers` adds the condition `target.restApi !== false`.
    - A's detail view renders no "Related records" entry for a `ONE_TO_MANY` from A to B: the
      entry has neither a list route nor a fetch.

    The Java side of A is unchanged. A's routes accept and return B's id, the foreign key and
    `<A>ReferenceNotFoundException` stand, and B's `<B>StillReferencedException` stands.
14. **Views.** A `@View` node whose data source is ENTITY with a `ref` naming a `restApi = false`
    entity fails generation with a `ViewGenerationError`:
    `view '<V>': the <TYPE> block at <path> binds ENTITY '<B>', which declares
    @ExerisDomain(restApi = false) and has no generated store. Remove the binding, or set restApi =
    true on <B>.`
    The TS command line prints no identifier (ADR-095 obligation 2). An ACTION binding to such an
    entity cannot arise, because its actions are refused (obligation 5).
15. **Route rows.** `deriveRouteRequirements` and `contract/route-policy.json` carry no row for a
    `restApi = false` entity. The bearer interceptor, guards and auth service follow the
    remaining rows, as they do today.
16. **Contract coverage.** `contract-coverage.ts` moves `restApi` from `RESERVED` to `READ` and
    `internalClient` from `RESERVED` to `JAVA_ONLY`, with the reason "Gates `<Entity>Client`; the
    front has no service-to-service client". The table keeps 0 GAP.

**Concrete obligations — combinations:**

17. **The matrix.** "Surface" means obligation 1's list.

    | `restApi` | `internalClient` | Java | TS |
    |---|---|---|---|
    | `true` (default) | `false` (default) | surface without `<E>Client` | full |
    | `true` | `true` | surface with `<E>Client` (0.11 output) | full |
    | `false` | `false` | obligation 2 only | obligation 2 only |
    | `false` | `true` | refused, `EXT-PROC-1035` | — |

    | Entity also has… | `restApi = true` | `restApi = false` |
    |---|---|---|
    | `@Action` (any) | as today | refused, `EXT-PROC-1035` on the method |
    | `realTimeApi = true` / streaming action | as today (`EXT-PROC-1014` still applies) | refused, `EXT-PROC-1035` |
    | `@Blob` field | as today (ADR-108) | refused, `EXT-PROC-1035` on the field |
    | `CREATE`/`UPDATE`/`DELETE`/`ACTION` event | as today | refused, `EXT-PROC-1035` on the event |
    | `MANUAL`, `STATE_TRANSITION`, `FIELD_CHANGED`, `SCHEDULED` event | as today | publisher and subscriber emitted; published by the caller |
    | `@View` ENTITY binding to it | as today | TS generation fails (obligation 14) |
    | inbound `MANY_TO_ONE` | as today | Java unchanged; TS per obligation 13 |
    | `@Saga` / saga step | as today | saga flow, its test and the TS saga machine emitted. No route exists either way; `@Saga.trigger` is W9's |
    | `dataScope` `TENANT` / `UNIVERSE` | as today | repository, RLS migration, `<E>TenantMismatchException` emitted; no route-policy rows. The caller binds a tenant-scoped `StorageContext`, or the repository refuses the write |
    | `@RouteAccess`, `permissions`, `@NavMenu` | as today | warning `EXT-PROC-1110`, no effect |
    | `@InternalApi` | JA13 (W0-3) | JA13 (W0-3) decides; this ADR fixes only that the entity has no routes for it to govern |

**Concrete obligations — contract and peers:**

18. **The contract lists the entity.** A `restApi = false` entity is in the contract artifact like
    any other (ADR-048 Amendment 3 §1), with `"restApi": false` and its `internalClient` value in
    its file. The contract is not pruned.
19. **The peer client is gated on `restApi`.** ADR-048 Amendment 3 §14 stands as written:
    - a peer client is emitted per peer entity that serves an HTTP API, which means
      `restApi = true`, whatever the producer's `internalClient` is;
    - a `restApi = false` peer entity gets no Java peer client, and a Java peer type only when
      referenced;
    - its TS peer types are kept.

    M2 derives the peer client's verbs and paths from the same code as `KernelClientGenerator`.
    This ADR is the "final word" Amendment 3 defers to, and that amendment needs no change.

**Concrete obligations — registries, migration and ledgers:**

20. **ADR-110.** In the J14 pull request:
    - The `INERT_ATTRIBUTES` entries for `ExerisDomain.restApi` and `ExerisDomain.internalClient`
      are deleted.
    - Their rows in `annotation-dispositions.json` become `EMITTED`. `internalClient` gets
      `emittedBy` `["java:client"]`. `restApi` gets `java:client`, `java:crud-integration-test`,
      `java:handler`, `java:handler-test` and `java:openapi`, plus the TS generators S7 changes
      (at least `ts:angular/app-structure-gen.ts`, `ts:angular/detail-gen.ts`,
      `ts:angular/form-gen.ts`, `ts:angular/list-gen.ts`, `ts:angular/service-gen.ts`,
      `ts:angular/store-gen.ts` and `ts:angular/view-gen.ts`), sorted.
    - If S7 lands after J14, the `restApi` row names only its Java emitters until then.
21. **Classification.** J14 and S7 are `Compatibility impact: breaking (ADR-112)`:
    - every application loses `<E>Client` unless it writes `internalClient = true`;
    - an application that already writes `restApi = false` loses that entity's surface.

    For the same metadata, an application that writes neither attribute changes only by the
    client.
22. **Migration fragments** (`docs/migration/0.12.0/`, `docs/migration/README.md` naming):
    - a `java` step: "`<Entity>Client` is generated only for `@ExerisDomain(internalClient =
      true)`". It names the javac error a hand-written import gets and the one-attribute fix.
      It states that a detached application (L2) keeps its committed clients until it removes
      them.
    - a `java` step: "`restApi = false` removes the entity's handler, routes, OpenAPI document
      and generated handler tests". It covers the `EXT-PROC-1035` refusals an application that
      wrote `restApi = false` beside actions, blobs, `realTimeApi` or CRUD events now gets.
    - a `ts` step for S7: no service, store, pages, routes or navigation for a `restApi = false`
      entity, and the view failure of obligation 14.
23. **Ledgers.**
    - The root `accepted-api-changes.json` gains `"since": "0.12"` entries with `"adr": "ADR-112"`
      for the client gate, the `restApi = false` surface, and the two new diagnostics.
    - `exeris-codegen-ts/api/accepted-api-changes.json` gains one for S7 (ADR-092 obligation 7).

**Concrete obligations — verification:**

24. **Fixtures.**
    - `exeris-e2e-tests` gains a processor-compiled fixture (release plan, Java track) with one
      entity `restApi = false` that is the target of another entity's `MANY_TO_ONE`, carries a
      `MANUAL` event, and is a saga participant, beside one entity with `internalClient = true`.
    - The compile gate (`KernelCodegenCompileTest`) compiles it, and the generated sample app
      builds with `ng build`.
    - The fixtures `CrudRouteParityE2ETest` generates set `internalClient = true`.
    - Processor tests cover each `EXT-PROC-1035` case and `EXT-PROC-1110`.
    - A pipeline test reads metadata JSON without `restApi` and emits the handler.
    - Generating twice gives byte-identical output.

## Consequences

### ✅ Positive Outcomes

- **[+] Two attributes stop being no-ops** before the 1.0.0 freeze (coverage W0-1, ADR-110), and
  their disposition rows close.
- **[+] An entity can be internal state** without a public CRUD API, a page, or an OpenAPI
  document. It keeps its persistence, events and graph projection.
- **[+] Every declaration the missing surface would have honoured fails at the source line**
  instead of vanishing: actions, blobs, live views, handler-published events.
- **[+] Applications stop carrying unused clients by default.** Each one imports the kernel's
  `KernelWebClient` and had no generated caller.
- **[+] Java and TS agree on an absent key.** Today they disagree on 35 of 36 fixture files.

### ⚠️ Trade-offs

- **[-] Breaking for every application that uses a generated client** and does not write
  `internalClient = true`. Stellar-Tactics is one, with 7 clients. The fix is mechanical, but
  every such build fails once after the upgrade.
- **[-] A `restApi = false` entity cannot have actions or CRUD-triggered events.** Its behaviour
  is hand-written against its service, and its events are `MANUAL`.
- **[-] Two new diagnostics** and five refusal cases under one identifier. The message, not the
  identifier, says which case applies.
- **[-] `@ExerisDomain.path` stays required** on an entity that serves nothing. The SDK, not
  tooling, can relax it.

### 📋 What is NOT in scope

- `@InternalApi` (W0-3, row JA13): internal routes, the internal OpenAPI document, the internal
  scope.
- `@Saga.trigger` (W9): whether `API` is refused on a `restApi = false` entity is decided there.
- The M2 peer client's body, and M7.
- `@Action.path` and `httpMethod` (W0-4).
- Event publication from the service instead of the handler (an ADR-075 amendment).
- A GraphQL surface (`graphqlApi` stays `RESERVED`).

### 🚫 Non-Goals

- **Pruning the contract per surface.** A peer needs the types of an entity it cannot call.
- **A tri-state "unset" for `internalClient`.** Defaults are resolved by the readers, not by
  generators.
- **Generating an in-process facade** for a `restApi = false` entity beyond the existing service.

### ⚠️ Risks and Assumptions

- **Assumes:** the SDK keeps `restApi` defaulting to `true` and `internalClient` defaulting to
  `false` through 1.0.0. A default flip by the SDK would turn obligation 3 into the opposite
  break.
- **Assumes:** ADR-075 holds, so the handler remains the publisher of `CREATE`/`UPDATE`/
  `DELETE`/`ACTION` events.
- **Risk:** a consumer that hand-wrote metadata without `restApi` relied on the Java side reading
  it as `false`. No such case is known, and the Java side emits the whole surface for it today
  regardless.
- **Reversed by:**
  - an SDK ruling that withdraws either attribute or flips the client default (obligation 3 is
    then revisited before 1.0.0);
  - an ADR-075 amendment that moves publication into the service (the event case of obligation 5
    then lifts);
  - the JA13 ADR, if it chooses to read `restApi = false` with `@InternalApi` differently.

## Cross-references

- **Touched, no amendment needed:**
  - **ADR-048 Amendment 3 §1 and §14:** the contract lists the entity, and the peer client is
    gated on `restApi`. This ADR is the decision §14 defers to.
  - **ADR-058:** per-entity handler tests follow the handler.
  - **ADR-095:** allocates `1035` and `1110` within the existing groups (obligation 3).
  - **ADR-097:** row conditions and cardinalities are reworded, and no id retires.
  - **ADR-105:** fewer routes, fewer rows, and the policy still mirrors the router.
  - **ADR-108:** `@Blob` gains a refusal next to `1031`/`1032`.
  - **ADR-110:** rows move `OPEN` to `EMITTED` as designed.
  - **ADR-111:** adds a generation failure that its base contract implies, because ENTITY reads
    a store.
- **Not touched:**
  - **ADR-015:** emission strategy unchanged.
  - **ADR-036:** handler decode unchanged where a handler exists.
  - **ADR-092:** classification of S7.
  - **ADR-096:** `ListQuery` and `Page` remain, read by service and repository.
- **ADR-042:** satisfied. The carrier and the `-io` reader half of both attributes are in
  SDK 0.13.3.
- **ADR-075:** the reason `CREATE`/`UPDATE`/`DELETE`/`ACTION` events are refused.
- **Follow-up asks:**
  - **SDK (non-blocking):** label `restApi` and `internalClient` LIVE in their Javadoc, and
    state the `restApi = false` refusals. Filed as an exeris-sdk issue with J14.

## Engineering Protocol

1. Processor tests for obligations 5–7. `DiagnosticIdTest` holds the new rows, and
   `registryHoldsTheCatalogue` holds obligation 20.
2. Codegen-java unit tests for obligations 4 and 8–11. The catalogue completeness test holds the
   reworded rows.
3. `exeris-codegen-ts` specs for obligations 12–16. `contract-coverage.spec.ts` holds the moved
   states.
4. The e2e fixture and builds of obligation 24.
5. Migration owner: `exeris-tooling`, 0.12.0, rows J14 and S7, which land in one release. If S7
   lands later, J14's TS behaviour is unchanged until it does, and the contract-coverage states
   move with S7.

## Amendment 1 — an `API` saga trigger on an entity with `restApi = false` is refused (2026-11-30)

- **Status:** ACCEPTED (2026-11-30).
- **Amends:** obligation 5, the table of `EXT-PROC-1035` cases. Everything else stands.

### Context

ADR-113 serves an `API` saga trigger at `POST {base}/{id}/saga`, a route of the entity's generated
handler. An entity with `restApi = false` has no handler, so the trigger would be declared and
served by nothing. Obligation 5 lists the declarations only the HTTP surface honours, and this one
is not among them.

### Decision

Obligation 5's table gains one row:

| Declaration on a `restApi = false` entity | Anchored on | Message (after `[Exeris] EXT-PROC-1035: `) |
|---|---|---|
| a `@Saga` whose trigger is of type `API` | the type and its `@Saga` annotation | `@Saga.SagaTrigger(type = API) on <E>, which declares @ExerisDomain(restApi = false): the saga is started at POST <path>/{id}/saga, a route of the generated handler, and <E> has no handler. Set restApi = true, or start the saga from an event (EVENT) or from application code (MANUAL).` |

An `EVENT` or `MANUAL` trigger on such an entity is accepted: neither needs a route. The pipeline
emits a start route only for an entity that has a handler, so metadata that reaches it without the
processor writes no route to a missing handler.

### Consequences

- **[+]** A declared `API` trigger is either served or refused.
- **[-]** A build that declared both fails until one of the two is changed.

---

## Evidence

Tooling paths are at `origin/main` `ce5bebd3`. SDK paths are at tag `v0.13.3`
(`git -C exeris-sdk show v0.13.3:<path>`).

**Pins**
- `exeris-tooling-bom/pom.xml:36`: `exeris.sdk.version` 0.13.3.
- `exeris-tooling-bom/pom.xml:66`: `exeris.kernel.version` 0.13.2.
- `exeris-tooling-bom/pom.xml:73`: `jackson.version` 2.18.11.

**SDK 0.13.3**
- `exeris-sdk-annotations/.../annotation/ExerisDomain.java:158-163`: `restApi`, "Whether to
  generate REST API endpoints", `default true`, no status label.
- `ExerisDomain.java:198-203`: `internalClient`, "Whether to generate internal HTTP client for
  service-to-service calls", `default false`, no status label.
- `ExerisDomain.java:15-23`: the type Javadoc lists REST handler and OpenAPI as always emitted.
- `exeris-sdk-annotations/.../annotation/package-info.java:27-48`: the status vocabulary (LIVE,
  PARTIAL, RESERVED, DEPRECATED). Both attributes are unlabelled.
- `exeris-sdk-source-model/.../ast/DomainMetadata.java:45,48`: component documentation.
- `DomainMetadata.java:135,138`: the `@JsonProperty("restApi") boolean` and
  `@JsonProperty("internalClient") boolean` components (record at 119).
- `DomainMetadata.java:692,695`: the builder defaults, `true` and `false`.
- `exeris-sdk-source-model-io/.../io/SourceModelReader.java:470,473`: the `-io` reader copies both.
- `exeris-sdk-annotations/.../annotation/InternalApi.java`: PARTIAL, "internal API
  (service-to-service only)".
- No SDK example imports a generated client. The only `restApi = false` in the SDK tree is
  `SourceModelIoTest.java:118`.

**Processor and registries**
- `exeris-processor/.../ExerisDomainProcessor.java:171,174`: attribute constants.
- `ExerisDomainProcessor.java:2810-2821`: both are extracted when written explicitly.
- `ExerisDomainProcessor.java:905-906`: `INERT_ATTRIBUTES` entries, `NOT_EMITTED` (288).
- `ExerisDomainProcessor.java:5047-5075`: the strict audit reads only explicitly written values.
- `ExerisDomainProcessor.java:2451-2465`: the refusal-shape precedent, `EXT-PROC-1014`.
- `exeris-processor/src/test/resources/.../annotation-dispositions.json:259,265`: both `OPEN`,
  plan row `0.12.0/J14`.
- `exeris-diagnostics/.../DiagnosticId.java`:
  - `64-264`: `10xx` allocated through 1034 (1013 retired at 111);
  - `272-302`: `11xx` through 1109 (1104 retired at 283, 1107 retired at 293).
- `docs/diagnostics.md:220-229`: retired identifiers.
- `docs/adr/ADR-095-stable-diagnostic-identifiers.md:58-90`: area, group and allocation rules,
  and "one event, one identifier".

**Java emitters**
- `exeris-codegen-java/.../kernel/KernelGeneratorStrategy.java:93-109`: registered generators,
  `KernelClientGenerator` at 109.
- `exeris-codegen-core/.../generator/KernelArtifactGenerator.java:95-97`: default `supports`
  returns `true`.
- `KernelClientGenerator.java:63`: no `supports` override.
- `KernelClientGenerator.java:85`: `<Entity>Client`.
- `KernelClientGenerator.java:107-113`: CRUD methods only.
- `KernelStreamHandlerGenerator.java:112`, `KernelSpectateStreamHandlerGenerator.java:118`,
  `KernelActionStreamHandlerGenerator.java:163`: stream predicates.
- `KernelApplicationGenerator.java:974-1066`: per-entity repository, service and handler
  components.
- `KernelApplicationGenerator.java:1671-1676`: handler locals.
- `KernelApplicationGenerator.java:1727-1760`: CRUD, blob and action routes for every entity.
- `KernelApplicationGenerator.java:1448-1470`: stream routes.
- `KernelApplicationGenerator.java:1686-1694`: publishers are built for every entity with events.
- `KernelHandlerGenerator.java:366,388,435,573-576`: the handler publishes `CREATE`, `UPDATE`,
  `DELETE` and `ACTION` events.
- `KernelHandlerGenerator.java:737,746`: an action is an entity-method call persisted through
  `service.update`.
- `KernelServiceGenerator.java:21-28`: "the generated handler publishes, because it alone knows
  which action a write came from (ADR-075)".
- `KernelRepositoryGenerator.java:171-178,562-569`: the repository reads the ambient
  `StorageContext` and refuses a tenant-partitioned write without one.
- `KernelOpenApiGenerator.java:41,52`: one `{kebab}-api.yaml` per entity.
- `exeris-codegen-core/.../driver/RequiredSubsystems.java:89-110`: `http` is unconditional.
- `RequiredSubsystems.java:164-166`: `security` comes from `RouteRequirements.demandIdentity`.
- `exeris-codegen-java/.../CodegenPipeline.java:627-636,703-713`: per-entity handler, service,
  repository and saga tests, CRUD ITs and the route-policy IT.
- `CodegenPipeline.java:446-449`: metadata is read through a tree and `treeToValue`.
- `exeris-codegen-core/.../MetadataLoader.java:156-160`: plain `ObjectMapper`, unknown properties
  ignored, no primitive-null failure.
- `exeris-codegen-java/src/main/resources/META-INF/exeris/generator-catalogue.json`: rows at 59
  (`handler`), 319 (`openapi`), 333 (`client`), 459 (`handler-test`) and 557
  (`crud-integration-test`), each condition "every entity". Row 221 (`event-publisher`) has
  condition "at least one `@DomainEvent`".
- `docs/adr/ADR-097-generator-catalogue-and-launchable-generator.md:104-110`: rewording a
  condition retires nothing; a path-shape change does.
- `exeris-e2e-tests/src/test/java/eu/exeris/e2e/codegen/CrudRouteParityE2ETest.java` and
  `exeris-codegen-java/src/test/java/.../KernelClientGeneratorTest.java`: the only in-repo
  consumers of the client.

**Absent-key probe**
- `java -cp jackson-databind 2.22.3 + jackson-core 2.22.3 + jackson-annotations 2.22 +
  exeris-sdk-source-model-0.13.3.jar` on `{"entityName":"X","packageName":"p.domain","module":"m","path":"/x"}`
  printed `restApi=false internalClient=false`. The same probe on the BOM's versions
  (`jackson-databind`, `jackson-core` and `jackson-annotations` 2.18.11) printed the same line.
- 35 of the 36 entity metadata JSON files in the repository's test resources have no `"restApi"`
  key, for example `exeris-e2e-tests/src/test/resources/contract/update-parity/exeris-metadata/*.json`
  and `contract/peer-contract/source/META-INF/exeris/contract/Order.json`.
- `exeris-codegen-ts/src/models/domain-model.ts:471,474`: `restApi` default `true`,
  `internalClient` default `false`.

**TS emitters**
- `exeris-codegen-ts/src/models/contract-coverage.ts:53,56`: both `RESERVED`.
- `exeris-codegen-ts/src/orchestrator.ts:142-201`: per-entity service, stream clients, form, list,
  detail, store, saga, event handler and specs. Nothing is gated per entity except by the
  generators themselves.
- `generators/angular/entity-views.ts:36-44`: the single page, route, link and control switch.
- `generators/angular/app-structure-gen.ts:517-540,706,768`: sidebar, routes and the first listed
  page go through `entityViews`.
- `generators/angular/relationship-links.ts:63-76`: links require `entityViews(target).detail`.
- `relationship-links.ts:99-126`: pickers require only generated services and a loaded target.
- `generators/angular/detail-gen.ts:144-146,798-824,899-909`: related-record panels read the
  target's service.
- `generators/angular/store-gen.ts:74`: the store imports `<Entity>Service`.
- `generators/angular/view-gen.ts:719-724`: an ENTITY binding imports `<Ref>Store`
  unconditionally.
- `generators/angular/saga-gen.ts:7-14`: the saga machine carries no transport.
- `exeris-codegen-ts/src/core/route-requirements.ts:106`: route rows are derived per entity.

**ADRs and plans**
- `docs/adr/ADR-048-cross-app-contract-mesh.md:259-270`: the contract holds every entity.
- `ADR-048-cross-app-contract-mesh.md:359-368`: the peer client is per entity that serves an HTTP
  API, and `restApi = false` is deferred to W8.
- `docs/adr/ADR-105-generated-route-policy-emission.md:79-88,103-105`: the policy mirrors the
  router and abstains on undeclared routes.
- `docs/adr/ADR-092-emitted-typescript-output-stability.md:54-108`: the surface, breaking,
  MIGRATION and classification rules.
- `docs/adr/ADR-110-...md:75-105,270-280`: `EMITTED`/`OPEN` states, agreement with
  `INERT_ATTRIBUTES`, and the `emittedBy` format.
- `docs/adr/ADR-111-...md:65-73`: ENTITY bindings read the generated store.
- `docs/adr/ADR-075-generated-event-publisher-caller.md`: title and status at lines 1-12.
- `docs/1.0.0-annotation-coverage-plan.md:147`: W0-3 `@InternalApi`.
- `docs/1.0.0-annotation-coverage-plan.md:180,191`: J14 and S7.
- `docs/0.12.0-release-plan.md:76-77,104,106-108,116`: W8, J14, the fixture rule, and S7.
- `docs/migration/README.md:10-22`: fragment naming.
- `accepted-api-changes.json` (root) and `exeris-codegen-ts/api/accepted-api-changes.json`: the
  ledger shapes.

**Downstream**
- `Stellar-Tactics/galaxy-service/src/main/generated/java/dev/arkstack/universe/client/`: 14
  generated clients.
- `Stellar-Tactics/galaxy-service/src/main/java/dev/arkstack/universe/mesh/HttpUniverseClient.java:22-28`:
  7 imports of them.
- `grep internalClient` over Stellar-Tactics sources outside generated trees finds nothing.
