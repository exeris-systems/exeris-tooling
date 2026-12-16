---
title: "ADR-113 — @Saga.trigger reaches the generated application"
type: adr
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
slug: adr/ADR-113
---

# ADR-113 — `@Saga.trigger` reaches the generated application

- **Status:** ACCEPTED (2026-11-30) · accepted-on-merge per the per-repo pattern (ADR-047 / ADR-058) · amended 2026-11-30 (Amendment 1 — an `EVENT` trigger without a source resolves by its topic) · amended 2026-11-30 (Amendment 2 — a standalone saga is marked in its metadata and emitted as a flow only) · amended 2026-12-15 (Amendment 3 — the refusal of an event outside the build names no release-plan row)
- **Deciders:** Arkadiusz Przychocki
- **Repo:** `exeris-tooling` (`exeris-processor`, `exeris-codegen-java`, `exeris-codegen-ts`)
- **Scope:** tooling / codegen — per-repo
- **Visibility:** public
- **Milestone:** 0.12.0 (`docs/0.12.0-release-plan.md`, wave W9, row J6)
- **Driven by:** `docs/1.0.0-annotation-coverage-plan.md` decision W0-6; exeris-tooling#538
- **Relates to:** ADR-075 and its Amendment 2 (the event→saga edge this ADR closes), ADR-105 (route
  policy, applied unchanged), ADR-108 (a new entity route states its own policy row), ADR-110 with
  Amendments 1–2 (dispositions), ADR-095 (diagnostic identifiers), ADR-070 (composition root),
  ADR-058 (generated tests), ADR-092 (emitted TS surface), ADR-079 (OpenAPI security), ADR-048 (saga
  remote dispatch), ADR-015 (determinism and output stability); kernel ADR-013, ADR-057 Amendment
  A1, ADR-062, ADR-064, ADR-082, ADR-101
- **Supersedes / superseded by:** —

## Prior decisions this ADR rests on

| Decision | What it already settles | How this ADR relies on it |
|---|---|---|
| ADR-075 Amendment 2 (tooling) | The flow is composed in `RuntimeComponents` and its plan is registered at boot by `initialize()`. The event→saga edge is emitted from a declared `@Saga(trigger = EVENT)` once two gates close: the trigger enums agree, and a duplicate `Start` is pinned. | Obligations 9–10 add the edge at the boot point that amendment fixed. Both gates are closed at the pins (next two rows). |
| exeris-sdk#162, #209 (closed 2026-10-28 and 2026-10-29) | `Saga.TriggerType` and `SagaMetadata.TriggerType` correspond by name, with the deprecated constants mapped. The `-io` reader carries `type`, `schedule` → `cronExpression`, `source`/`sourceName` → `source` and `topic` in lockstep with the processor (ADR-042). | The trigger metadata needs no SDK work; this ADR only reads it. |
| Kernel 0.13 duplicate-`Start` rule (`ChoreographyDecision.Start` Javadoc at v0.13.2; `docs/subsystems/flow.md`, "A repeated Start is a no-op (since 0.13)") | A `Start` for an instance id the engine holds is a no-op, whichever definition it names. | The correlation rule (obligation 6) is idempotent because of it. |
| exeris-sdk#164 (closed 2026-10-07) | `SagaMetadata` has carriers for the `@Saga` compensation attributes, added at tooling's request. | The compensation attributes are extracted on both paths. This ADR emits nothing from them. |
| exeris-sdk#198, #211 (closed 2026-10-29) | `@SagaStep.compensation` names a method on the host type, and the compensation-command attributes were reviewed under that contract. | `SagaStep.compensation` stays as emitted today. A compensation that must retry or report does so in that method. |
| Kernel ROADMAP on `origin/development/1.0.0`, "Flow: Parallel Steps Cannot Be Expressed, and Four SDK Attributes Are Waiting On It" (exeris-kernel#584, open) | A flow is a linear chain because the checkpoint and the compensation stack are linear. `compensationStrategy` and `compensationOrder` belong to tooling, because the kernel already has compensation semantics. Concurrent steps are post-1.0, and the constraint is stated in 1.0. | This ADR does not compile `parallel`, `waitForAll` or `failFast`. `compensationStrategy` and `compensationOrder` are removed with the SDK's deprecation instead (obligation 23). |
| Kernel ADR-013, ADR-062, ADR-064 | Saga state lives in a shared durable store and is woken by choreography events. Resume is checked against the identity of the parked step. A definition is identified by name and version, and the compensation stack is guarded on resume. | The definition mask leaves the version out, so an instance keeps its id across a migration (obligation 5). No obligation touches the checkpoint or the stack. |
| Kernel ADR-057 Amendment A1 | A declared job runs with no principal at 1.0, so `@Schedule` is refused at build time. | `SCHEDULED` is refused on the same ground (obligation 2). Whether the SDK lists it Preview is the SDK's call. |
| ADR-048 (tooling) | `@SagaStep(service, command)` dispatch to a peer and park on a peer's events form a gated slice. | A peer's events are not triggers in 0.12.0 (obligation 8). |
| Coverage plan W0-6 | Frames this ADR: `EVENT` through a `FlowChoreographyMapper`, `API` as a start route, `MANUAL` as today, `SCHEDULED` refused as `@Schedule` is. It also asks, per compensation attribute, for its kernel destination. | Both halves are decided here. The seven compensation attributes not deprecated go to the kernel's 1.0 flow contract, and the two deprecated ones are removed (obligation 23). |

## Context and Problem Statement

`@Saga.trigger` is extracted on both build paths and read by no emitter. The processor writes
`SagaMetadata.trigger` (`type`, `source`, `topic`, `cronExpression`), the SDK `-io` reader writes the
same components, and `ExerisDomainProcessor` registers the attribute inert: "the emitted saga starts
only when the author calls schedule()". The generated `*SagaFlow` exposes `initialize()` and
`schedule(FlowContext)`. The generated subscriber says which event starts which saga "is not
generated". So `trigger = @SagaTrigger(type = EVENT, source = OrderPlacedEvent.class)` and no
trigger at all produce the same output.

What the kernel offers, read at tag v0.13.2. `git diff v0.13.2 origin/development/1.0.0` is empty for
`exeris-kernel-spi/.../spi/flow`, `exeris-kernel-core/.../core/flow` and `EventDescriptor.java` at
`dd612e99`, so every statement below also holds on that branch.

- `FlowChoreographyMapper` (since 0.5): `ChoreographyDecision map(EventDescriptor)`. It is registered
  with `FlowEngine.registerChoreographyMapper(mapper, Collection<String> eventTypeNames, EventBus)`,
  which subscribes one bridge per type name. The decision is `Ignore`, `Wake(most, least)` or
  `Start(plan, most, least)`. The mapper sees routing metadata only (event id, stream id, type
  ordinal, flags, time, isolation ordinal) and no payload.
- A flow is started by `FlowScheduler.schedule(plan, context)`, with a caller-supplied
  `FlowContext`. The SPI has no context factory. The kernel's own choreography `Start` builds
  `HeapFlowContext(most, least, plan.definitionName(), 0, CREATED, System.nanoTime() +
  plan.timeoutDurationNanos())`. `FlowContext` carries no input.
- A flow runs on a bare virtual thread with no `ScopedValue` binding, so a step has no
  `PrincipalContext` and no `StorageContext` (kernel ADR-082).
- The flow SPI has no scheduling hook.

On the tooling side, the generated publisher registers each event type under
`KernelEventSupport.eventName` and publishes with the aggregate id as the stream id. The generated
handler publishes on the entity's lifecycle and action triggers (ADR-075).

**The question this ADR answers:** what each trigger type emits, refuses or leaves unchanged in
exeris-tooling 0.12.0, and what the build does with the trigger attributes no producer carries.

## 🏁 The Decision

**`EVENT` subscribes the generated flow to one event type of the same build through a
`FlowChoreographyMapper`. `API` serves `POST {base}/{id}/saga` on the entity that hosts the saga.
`MANUAL` and an absent trigger emit what they emit today. `SCHEDULED` is refused at build time. Each
`EVENT` or `API` instance is keyed by the aggregate's id, masked per definition.**

**Concrete obligations — common:**

1. **Byte identity for `MANUAL`.** A saga whose `SagaMetadata.trigger` is absent, or whose
   `trigger.type` is `MANUAL`, produces Java and TypeScript output byte-identical to the 0.11.0
   output for the same metadata. Every member below is emitted only for `EVENT` or `API`.
2. **`SCHEDULED` is refused.** A `@Saga` whose trigger type is `SCHEDULED` is refused by the
   processor with `EXT-PROC-1036` (`SAGA_TRIGGER_SCHEDULED_REFUSED`, javac ERROR). The same holds for
   the deprecated `SCHEDULE`, which is read as `SCHEDULED` after `EXT-PROC-1109`. The diagnostic is
   placed on the `@Saga` element and its `trigger` value. Message: "`@Saga.SagaTrigger(type =
   SCHEDULED)` is refused at build time: a scheduled start runs with no principal bound, and the
   kernel issues no service principal at 1.0 (kernel ADR-057 Amendment A1). Start the saga from
   application code (`MANUAL`), from an event (`EVENT`) or from a request (`API`)."
   - The Java code-generation pipeline prints the same identifier when metadata it is handed carries
     `trigger.type = SCHEDULED`, and refuses before writing anything.
   - The TypeScript loader rejects such metadata with a message naming the identifier (ADR-095
     obligation 5).
3. **Trigger attributes no producer carries.** At SDK v0.13.3, `sourcePattern`, `consumerGroup`,
   `filter`, `startPosition`, `httpPath` and `httpMethod` are carried by neither the processor nor
   the `-io` reader (obligation 22).
   - Nothing is emitted from them, and `-Aexeris.strict` reports a declared value.
   - On an ordinary build, the processor also prints `EXT-PROC-1111`
     (`SAGA_TRIGGER_ROUTE_NOT_DECLARABLE`, javac WARNING) for a non-empty `httpPath` or a `httpMethod`
     other than `POST` on an `API` trigger. Message: "`@Saga.SagaTrigger.<attribute>` is not carried
     to the generated application; the start route is `POST {base}/{id}/saga`." It exists because the
     author would otherwise look for a route that is not there.
   - Carrying any of the six is an SDK ask (obligation 24).
4. **Diagnostics are registered.** `EXT-PROC-1036`, `EXT-PROC-1037`, `EXT-PROC-1038` and
   `EXT-PROC-1111` are added to `DiagnosticId` and to `docs/diagnostics.md`.
   - At `origin/main` `ce5bebd3`, refusals end at `EXT-PROC-1034` and warnings at `EXT-PROC-1109`,
     and `1013`, `1104` and `1107` are retired.
   - `EXT-PROC-1035` and `EXT-PROC-1110` are taken by ADR-112.
   - If any of these numbers is taken when the implementing pull request lands, it takes the next
     free identifier in the same group.
5. **The definition mask.** For a saga with an `EVENT` or `API` trigger, the generator computes the
   mask at generation time from `UUID.nameUUIDFromBytes(("exeris-saga:" +
   definitionName).getBytes(UTF_8))`:
   - It clears bits 12–15 of the most significant half (the version nibble) and bits 62–63 of the
     least significant half (the variant).
   - It emits the two halves as `private static final long CORRELATION_MASK_MOST` and
     `CORRELATION_MASK_LEAST` hexadecimal literals.
   - `definitionName` is the emitted `DEFINITION_NAME`. The version is not part of the mask, so an
     instance keeps its id across a version migration (kernel ADR-064).
   - The computation is pure, so the output is deterministic (ADR-015).
6. **The correlation rule.** The instance id is the correlation id XOR the mask, half by half, and
   the correlation id is the instance id XOR the mask.
   - The flow emits `public static UUID instanceId(UUID correlationId)` and
     `protected static UUID correlationId(FlowContext context)`.
   - The correlation id is the aggregate's id: the route's `{id}` for `API`, the descriptor's stream
     id for `EVENT`.
   - Two definitions over one aggregate get different instance ids. A second start for an aggregate
     whose instance the engine holds is the kernel's no-op.
   - The Javadoc of `correlationId` states both facts, and that with a snapshot store bound, the
     dedup window is the store's retention.

**Concrete obligations — `EVENT`:**

7. **Resolution of the source.** The pipeline holds every domain of the build, so it resolves the
   source there:
   - It takes the simple name of `trigger.source` (after the last `.`).
   - It normalises the name as `KernelEventSupport.eventName` does: `Event` is appended unless
     present.
   - It compares the result with the event type name of every `@DomainEvent` in the build. Exactly
     one match is required.
8. **Refusals of the source.** The processor refuses an `EVENT` trigger that names neither `source`
   nor `sourceName` with `EXT-PROC-1038` (`SAGA_TRIGGER_EVENT_SOURCE_UNRESOLVED`, ERROR). Message:
   "An `EVENT` trigger names no event: set `source` or `sourceName` to a `@DomainEvent` declared in
   this build." The pipeline refuses the following with the same identifier, before writing:
   - a source that matches no declared event: "…names `<source>`, and no `@DomainEvent` in this
     build has that type name; an event of another service is not a trigger before W6";
   - a source that matches more than one: "…matches `<A>` and `<B>`; name it by `sourceName`".
9. **What the flow carries.** The `*SagaFlow` of an `EVENT` saga gains three members, and its
   constructor does not change.
   - `private static final String TRIGGER_EVENT_TYPE` holds the resolved event type name.
   - `protected ChoreographyDecision onTrigger(EventDescriptor descriptor)` returns by default
     `new ChoreographyDecision.Start(initialize(), descriptor.streamIdHigh() ^
     CORRELATION_MASK_MOST, descriptor.streamIdLow() ^ CORRELATION_MASK_LEAST)`. It is the filter
     hook: a subclass returns `Ignore` for an event that should start nothing. The payload is not
     available there.
   - `public void registerTrigger(EventBus bus)` calls
     `flowEngine.registerChoreographyMapper(this::onTrigger, List.of(TRIGGER_EVENT_TYPE), bus)`.
10. **Boot order.** `RuntimeLifecycle` calls `registerTrigger(KernelProviders.eventEngine().bus())`
    immediately after that saga's `initialize()`. That point is after every publisher has
    registered its event types and before any subscriber subscribes (ADR-075 Amendment 2). The bus
    is read in the boot callback (ADR-070 Amendment 2). An engine without choreography throws
    `UnsupportedOperationException` there, and boot fails.
11. **No other subscription.** The generated `*EventSubscriber` is unchanged.

**Concrete obligations — `API`:**

12. **Host.** `API` is served only for a saga on an `@ExerisDomain` entity. On a standalone `@Saga`,
    the processor refuses it with `EXT-PROC-1037` (`SAGA_TRIGGER_API_ON_STANDALONE_SAGA`, ERROR).
    Message: "An `API` trigger on a `@Saga` type without `@ExerisDomain` has no entity to start it
    on; declare the saga on the entity, or start it from an event or from application code." The
    refusal is the processor's alone: the metadata of a standalone saga carries no marker (E27), so
    no emitter can tell it from an entity that declares neither module, path nor fields.
13. **The flow method.** The flow of an `API` saga gains `public UUID start(UUID correlationId)`. It
    schedules `initialize()` with a nested
    `private record StartContext(...) implements FlowContext`, built as `(most, least,
    DEFINITION_NAME, 0, FlowState.CREATED, System.nanoTime() + plan.timeoutDurationNanos())`, which
    is the context the kernel's own choreography `Start` builds. It returns the instance id.
14. **The route.** The route is `POST {base}/{id}/saga`, where `{base}` is the entity's
    `effectivePath()`. It is registered right after the entity's action routes. The policy table,
    the OpenAPI paths and the contract files follow the same order (ADR-105 obligations 1–2). It
    collides with no generated route: the other `/{id}/…` routes are `actions/…`, `blobs/…` and
    `GET stream`.
15. **The handler.** `{E}Handler` gains `handleStartSaga(HttpExchange)` and a constructor parameter
    of the flow type, passed by `RuntimeComponents.create{E}Handler()`. The handler runs, in order:
    - the tenant guard, applied as in an action handler;
    - the path id guard, which answers `400` for a non-UUID id;
    - `service.findById(id)`, which answers `404` when the row is absent;
    - `flow.start(id)`, which answers `202 Accepted` with `{"instanceId": "<uuid>",
      "correlationId": "<uuid>"}`.

    A `FlowEngineException` from `schedule` answers `503`. Any other exception answers `500`. No
    body is read. A repeated start answers `202` with the same ids.
16. **Route policy.** The start route is a route of the entity and takes the entity's row on the
    terms of ADR-105 obligations 11–12. This obligation states that row, as ADR-108 obligation 8
    states the rows of the blob routes, so ADR-105 is not amended. `GeneratedRoutePolicy` gains the
    row. `exeris-e2e-tests/src/test/resources/contract/route-policy.json` and `crud-routes.json` gain
    the route (ADR-105 obligation 20).
17. **OpenAPI.** The entity document gains `POST {base}/{id}/saga`:
    - `operationId` `start{pascal(definitionName)}`, tag `{E}`, path parameter `id` (`uuid`), no
      `requestBody`;
    - responses `202` (component `{E}SagaStart`: required `uuid` properties `instanceId` and
      `correlationId`), `400`, `404`, `500` and `503`;
    - the entity requirement's security (`OpenApiSecurity.apply`, ADR-079).
18. **TypeScript.**
    - `service-gen.ts` emits `startSaga(id: string): Observable<{E}SagaStart>`, which posts to
      `` `${this.baseUrl}/${id}/saga` ``.
    - `detail-gen.ts` emits a `data-testid="saga-start"` button labelled `Start {humanised definition
      name}`, rendered as the entity's action buttons are: with no permission check of its own
      (E28). The page's route guard and the server's route-policy row are the gates. The result goes to
      `data-testid="saga-started"`, and an error to `data-testid="saga-start-error"`.
    - `saga-gen.ts` is unchanged by `trigger`.
    - The change is additive under ADR-092 obligation 4.

**Concrete obligations — tests and registries:**

19. **Generated tests.** `KernelSagaTestGenerator` asserts, for `EVENT`, that `registerTrigger`
    registers exactly `TRIGGER_EVENT_TYPE` and that `onTrigger`'s `Start` ids XOR the mask give the
    stream id. For `API`, it asserts that `start(id)` schedules the `initialize()` plan under
    `instanceId(id)`.
    - The test-support fake `FlowEngine` overrides `registerChoreographyMapper` to record its
      arguments; the SPI default throws.
    - The handler test covers `202`, `400`, `404` and `503` (ADR-058).
20. **Fixtures.** `exeris-e2e-tests` gains processor-compiled `EVENT`, `API` and `MANUAL` sagas. The
    `MANUAL` saga is compared byte for byte with its 0.11.0 output. Negative compilations cover
    `EXT-PROC-1036`, `1037` and `1038`.
21. **Registries.** Under ADR-110 obligation 11, in the J6 pull request:
    - `("Saga", "trigger")` leaves `INERT_ATTRIBUTES`, and `trigger` becomes `EMITTED`.
    - The `SagaTrigger` annotation-level row becomes `EMITTED`. That requires `"SagaTrigger"` in
      `EXTRACTED_ANNOTATIONS`; the registry test keys nested annotations by simple name.
    - Each `SagaTrigger` attribute that stays `OPEN` gets an `INERT_ATTRIBUTES` entry keyed
      `"SagaTrigger"`, with a strict-mode fixture that reaches it (obligation 7, third bullet, as
      Amendments 1–2 word it, and obligation 8). No `SagaTrigger` attribute is required, and none of
      the non-emitting ones is read by a generator, so Amendment 2's exceptions do not apply.
    - `docs/generators.md` and `generator-catalogue.json` reword the `saga-flow`, `handler`,
      `openapi`, `runtime-lifecycle` and `generated-route-policy` artefacts. No row is added.
22. **The trigger attributes.** At SDK v0.13.3, the processor and the reader carry the same set.

    | Attribute | Carried at v0.13.3 | Needed by | 0.12.0 | Row after J6 |
    |---|---|---|---|---|
    | `type` | yes | all | obligations 1–18 | `EMITTED` (`java:saga-flow`, `java:handler`, `java:openapi`, `java:runtime-lifecycle`, `java:generated-route-policy`, `ts:angular/service-gen.ts`, `ts:angular/detail-gen.ts`) |
    | `source`, `sourceName` | yes, as `source` | `EVENT` | `TRIGGER_EVENT_TYPE` | `EMITTED` (`java:saga-flow`) |
    | `topic` | yes | `EVENT` | not read; the subscription is by event type name | `OPEN` (`planRow` W0-6 → W6's row) |
    | `schedule` | yes, as `cronExpression` | `SCHEDULED` | not read; `SCHEDULED` is refused | `OPEN` (`outside-freeze`, the SDK issue in obligation 24) |
    | `sourcePattern`, `consumerGroup`, `filter`, `startPosition` | no | `EVENT` | nothing emitted; strict reports | `OPEN` |
    | `httpPath`, `httpMethod` | no | `API` | nothing emitted; strict reports; `EXT-PROC-1111` | `OPEN` |

**Concrete obligations — the compensation attributes:**

23. **Nothing is emitted from them in 0.12.0.**
    - The seven attributes not deprecated are the kernel's to carry: the 1.0 flow contract gains
      the members for the retry and timeout settings (`compensationTimeout`,
      `compensationMaxRetries`, `compensationRetryDelay`) and for the failure path
      (`continueCompensationOnFailure`, `compensationDlq`, `compensationFailureHandler`,
      `manualInterventionOnCompensationFailure`). Tooling emits no retry loop, handler call or
      dead-letter publication of its own in the generated flow.
    - Tooling compiles them into `FlowDefinition` under coverage row 0.13.0 "J2 + S2", once it pins
      a kernel that carries them. Until then they keep their `OPEN 0.13.0/J2` rows and their
      `INERT_ATTRIBUTES` entries, and strict mode keeps reporting them.
    - `compensationStrategy` and `compensationOrder` are removed with the SDK's deprecation. Their
      `SDK_REMOVED` rows stand, and tooling compiles neither.

**Concrete obligations — SDK follow-up:**

24. **One exeris-sdk issue** tracks what this ADR leaves to the SDK:
    - Whether the trigger attributes no producer carries (`sourcePattern`, `consumerGroup`,
      `filter`, `startPosition`, `httpPath`, `httpMethod`) get a carrier, and for which trigger type.
    - Whether `SagaTrigger.TriggerType.SCHEDULED` and `SagaTrigger.schedule` are listed Preview
      beside `@Schedule`. If they are, `sdk-preview-surfaces.json` is re-stamped and the `schedule`
      row becomes `OUTSIDE_FREEZE`.
    - Updating the status paragraphs of `@Saga.trigger` and `@SagaTrigger` ("no generator reads it")
      once J6 ships.

## Compensation attributes at the pin

Counted at SDK v0.13.3. `Saga.java`'s "COMPENSATION CONFIGURATION" section declares **nine**
attributes:
- two are deprecated for removal since 0.13.0: `compensationOrder` and `compensationStrategy`;
- seven are not: `compensationTimeout`, `compensationMaxRetries`, `compensationRetryDelay`,
  `continueCompensationOnFailure`, `compensationDlq`, `compensationFailureHandler` and
  `manualInterventionOnCompensationFailure`.

All nine have `SagaMetadata` carriers (exeris-sdk#164), and the processor extracts the seven. The
kernel members were read at tag v0.13.2 and are unchanged on `origin/development/1.0.0` `dd612e99`.

**The kernel's compensation semantics at v0.13.2.** A step that returns `FAIL` (or throws) moves the
instance to `COMPENSATING`. `runCompensations` then walks the compensation stack from its top down.
It runs every step's registered compensation (`FlowStepDescriptor.compensation`) in reverse order of
completion, catches an `Exception` from one, emits `FlowStepFailedEvent`, and continues. The instance
ends `FAILED_ROLLEDBACK`. The only switch is engine-wide: `FlowEngineConfig.compensationEnabled`.
No deadline is checked inside the unwind loop.

| Attribute | SDK default | Member at v0.13.2 that could carry it |
|---|---|---|
| `compensationTimeout` | `"PT10M"` | none for the compensation phase. `FlowDefinition.timeoutDurationNanos` is the instance deadline, checked before each forward step and not inside `runCompensations` or `runCompensationStep` (E29). |
| `compensationMaxRetries` | `5` | none. `FlowDefinition.maxRetries` is a step-level count that `CoreFlowRuntime` does not read. |
| `compensationRetryDelay` | `"PT5S"` | none. The flow SPI has no delay or backoff type. |
| `continueCompensationOnFailure` | `true` | none. The runtime always continues, which matches the default. |
| `compensationDlq` | `""` | none. A failure is a `FlowStepFailedEvent` (JFR). |
| `compensationFailureHandler` | `void.class` | none. `FlowStepDescriptor.compensation` is the compensation itself, and no failure callback exists. |
| `manualInterventionOnCompensationFailure` | `true` | none. `FlowState` has no intervention state. |

**`compensationOrder` and `compensationStrategy`.** The SDK deprecated both for removal at 0.13.0:
its Javadoc says the order is fixed and that no strategy setting exists. The kernel ROADMAP on
`origin/development/1.0.0` (`dd612e99`) assigns both to tooling. The removal is the decision
(obligation 23), so that ROADMAP entry no longer holds for these two. The runtime's unwind is
`REVERSE` and `BEST_EFFORT`, which are the only values with a counterpart at v0.13.2.

## Consequences

### ✅ Positive Outcomes

- **[+] A declared trigger does what it says for three of four kinds**, without hand-written wiring.
- **[+] Starts are idempotent per aggregate without new state.** A redelivered event or a retried
  `POST` reaches the same instance id.
- **[+] A step can name its aggregate** through `correlationId(context)`.
- **[+] No `MANUAL` application regenerates differently.**
- **[+] ADR-075 Amendment 2's open edge closes**, at the boot point it fixed.

### ⚠️ Trade-offs

- **[-] One instance per aggregate per retention window.** A process that should run again for the
  same aggregate is a no-op while the previous instance's terminal row exists.
- **[-] Instance ids are a mask over the aggregate id.** They keep its version and variant bits; the
  kernel treats them as two longs.
- **[-] A step runs with no principal and no storage context**, whichever trigger started it
  (kernel ADR-082, read at v0.13.2). The route's requirement gates who starts a saga, not what its
  steps read.
- **[-] The mapper cannot filter on the payload.**
- **[-] `API` on a standalone `@Saga` is refused** until B7.
- **[-] The `{E}Handler` constructor changes for an `API` saga.** A hand-written override of
  `create{E}Handler()` must then pass the flow. It is a compile error, and it arises only when an
  author adds an `API` trigger.

### 📋 What is NOT in scope

- The kernel members for the seven compensation attributes (kernel 1.0 flow contract), and their
  compilation into `FlowDefinition` (row 0.13.0 "J2 + S2").
- `@Saga.description` and `@SagaStep.description` (row J6, no gate).
- A peer's events as triggers, consumer groups and delivery semantics (W6, #553); saga remote
  dispatch (ADR-048).
- The standalone-saga shape (B7, #489).
- `@SagaStep.parallel`, `waitForAll`, `failFast`, `timeout`, `kind`, and `@SagaTransition` (W0-7;
  exeris-kernel#584, K3).

### 🚫 Non-Goals

- A saga status or cancel route. The flow SPI has no completion surface or cancel at v0.13.2, and
  the kernel ROADMAP on `origin/development/1.0.0` gives "No Way to Await a Flow" a post-1.0
  disposition.
- A generated `Wake`. `onTrigger` may return one in a subclass.

### ⚠️ Risks and Assumptions

- **Assumes:** the generated publisher keeps the aggregate id as the stream id;
  `registerChoreographyMapper` keeps subscribing by type name. Both were read at v0.13.2 and are
  unchanged on `development/1.0.0` `dd612e99`. That branch's `docs/subsystems/flow.md:133` documents
  the method as `registerChoreographyMapper(String eventType, FlowChoreographyMapper mapper)`, which
  disagrees with the SPI. The SPI signature is the one used here.
- **Assumes:** an Enterprise `FlowEngine`, when one ships, honours `registerChoreographyMapper` as
  the SPI and `AbstractFlowChoreographyTck` define it. None exists at exeris-kernel-enterprise
  `development/0.7.0` (E30); the generated application runs on the Core engine.
- **Reversed by:** a kernel `Start` that carries a correlation key separate from the instance id.
  Obligation 6 would then be revisited.
- **Risk:** two event types whose 31-bit hash ordinals collide fail registration at boot, before any
  saga subscribes.

## Alternatives considered

- **Instance id = aggregate id.** Loses: the instance id space is shared by every definition (SDK
  `@Saga` Javadoc, "Several processes over one entity").
- **A name-based hash of (definition, aggregate), or the event id.** Loses: neither is invertible,
  so a step cannot learn its aggregate.
- **A separate `<Flow>Trigger` class or a saga-starting subscriber.** Loses: either adds a second
  component for one method, or duplicates the kernel's choreography bridge.
- **`API` as `/{id}/actions/start-<saga>`.** Loses: it would claim an action name an author may
  declare, and an action returns the entity, not an instance id.
- **`POST {base}/sagas/{name}` with the id in a body.** Loses: it needs a body decoder (ADR-036) for
  one UUID.
- **Honouring `httpPath` / `httpMethod`.** Loses for 0.12.0: neither is carried, and under ADR-042
  the processor does not extract into a carrier the SDK has not added.

## Cross-references

- ADR-075 (Amendment 2), ADR-105, ADR-108, ADR-110, ADR-095, ADR-070, ADR-058, ADR-092, ADR-079,
  ADR-048, ADR-042, ADR-015.
- Kernel: ADR-013, ADR-057 A1, ADR-062, ADR-064, ADR-082, ADR-101; exeris-kernel#584.
- SDK: exeris-sdk#162, #164, #198, #209, #211.
- `docs/1.0.0-annotation-coverage-plan.md` W0-6; `docs/0.12.0-release-plan.md` W9, J6; #538, #489,
  #553.

## Engineering Protocol

1. **This ADR.** No code. `ADR-113` is reserved in `exeris-docs/adr-index.md` first.
2. **J6 (0.12.0).** Obligations 1–22 in one pull request, serialised with the other registry-editing
   rows. The Java and TS halves land together.
3. **SDK issue.** Obligation 24 is filed on acceptance. It does not gate J6.

## Amendment 1 — an `EVENT` trigger without a source resolves by its topic (2026-11-30)

- **Status:** ACCEPTED (2026-11-30).
- **Amends:** obligation 7 (resolution of the source), obligation 8 (the first refusal and the two
  pipeline refusals), and the `topic` row of obligation 22. Everything else stands.

### Context

The `ordering` example of SDK v0.13.3 declares
`@Saga.SagaTrigger(type = EVENT, topic = "ordering.order.placed")` on `Order`, with neither
`source` nor `sourceName`, beside `@DomainEvent(name = "OrderPlaced", topic =
"ordering.order.placed")` on the same type. Obligation 8 refuses that trigger, so the corpus of the
pinned SDK did not build.

Both topics are carried at v0.13.3: `DomainEventMetadata.topic` and
`SagaMetadata.SagaTrigger.topic`.

### Decision

1. **Resolution.** A trigger that names `source` or `sourceName` resolves as obligation 7 says, and
   its `topic` is not read. A trigger that names neither and has a non-blank `topic` resolves to the
   `@DomainEvent` of the same build whose `topic` equals it, compared as exact strings. Exactly one
   match is required.
2. **The subscription is unchanged.** `TRIGGER_EVENT_TYPE` is the event type name of the resolved
   event, and `registerTrigger` subscribes by that name. The topic is not passed to the bus.
3. **Refusals, all `EXT-PROC-1038`.**
   - The processor refuses an `EVENT` trigger that names none of `source`, `sourceName` and
     `topic`: "An `EVENT` trigger names no event: set `source`, `sourceName` or `topic` to a
     `@DomainEvent` declared in this build."
   - The pipeline refuses, before writing, a `topic` that no declared event carries: "…names the
     topic `<topic>`, and no `@DomainEvent` in this build has that topic; an event of another
     service is not a trigger before W6".
   - The pipeline refuses a `topic` that more than one declared event carries: "…the topic
     `<topic>` is carried by `<A>` and `<B>`; name the event by `sourceName`".
   - The two refusals of a named source in obligation 8 stand.
4. **Registry.** `SagaTrigger.topic` is read by the saga flow generator: its `INERT_ATTRIBUTES`
   entry is deleted and its disposition row is `EMITTED` (`java:saga-flow`). The row of
   obligation 22 reads: carried, needed by `EVENT`, resolves the event when no source is named.
5. **The SDK examples.** `SdkExamplesE2ETest` compiles and generates the `ordering` example as the
   pinned SDK ships it.

### Consequences

- **[+]** A trigger written with the topic alone, as the SDK's own example writes it, starts its
  saga.
- **[-]** Two events of one build that share a topic cannot be told apart by topic, and the author
  names the event.
- What a topic means for delivery (another service's events, consumer groups, the broker binding)
  stays with W6 (#553). A trigger that names both a source and a topic is not checked for
  agreement between them.

## Amendment 2 — a standalone saga is marked in its metadata and emitted as a flow only (2026-11-30)

- **Status:** ACCEPTED (2026-11-30).
- **Amends:** obligation 12 (its sentence that the metadata of a standalone saga carries no marker)
  and the entry "The standalone-saga shape (B7, #489)" of "What is NOT in scope". Everything else
  stands, the `EXT-PROC-1037` refusal included.

### Context

A `@Saga` on a type without `@ExerisDomain` was loaded as an entity: its metadata file has the key
set of an entity's, with an empty `module`, `path` and `fields`, and an `@ExerisDomain` entity that
declares none of the three writes the same file. Every per-entity generator therefore ran for it, and
the generated repository asked it for `getId`, `setId` and a `.domain` package (#489).

### Decision

1. **The marker.** The processor writes `"standaloneSaga": true` into the metadata file of a type
   that carries `@Saga` and not `@ExerisDomain`, beside `schemaVersion` and `sourceDigest`, and
   writes the key into no other file. The file of an entity is unchanged.
2. **Reading it.** Both loaders read the key, and an absent key reads as `false`: a file written by
   an earlier processor describes an entity.
3. **What a standalone saga is emitted as.** Its saga flow and that flow's generated test on the
   Java side, and its saga state machine on the TypeScript side. Nothing that belongs to an entity
   is emitted for it: no repository, service, handler, route, route-policy row, OpenAPI document,
   migration, client, graph sync, or handler, repository, service or CRUD test, and no TS types,
   service, store, pages, routes or navigation entry. `RuntimeComponents` builds its flow and
   `RuntimeLifecycle` initialises it, as for the saga of an entity.
4. **What the processor asks of it.** Neither accessors nor a package ending in `.domain`. Its flow
   is written in `saga` under the package with a trailing `.domain` removed, and under the package
   itself otherwise.
5. **The contract.** The metadata file of a standalone saga is published in
   `META-INF/exeris/contract` as before; a consumer emits no peer type for it.
6. **Triggers.** An `API` trigger on a standalone saga stays refused with `EXT-PROC-1037`. `EVENT`
   and `MANUAL` are served as for the saga of an entity.

### Consequences

- **[+]** A standalone saga no longer needs the shape of an entity.
- **[-]** Breaking for emitted output: an application whose standalone saga got a repository,
  service, handler and migration loses them. The table an applied migration created stays in a
  deployed database.
- An application with standalone sagas and no entity still gets `Application`, `RuntimeComponents`,
  `RuntimeLifecycle` and `GeneratedRoutePolicy`, with the `http` and `persistence` subsystems.

---

## Amendment 3 — the refusal of an event outside the build names no release-plan row (2026-12-15)

- **Status:** ACCEPTED (2026-12-15).
- **Deciders:** Arkadiusz Przychocki
- **Amends:** the message texts in obligation 8 and in decision 3 of Amendment 1. Which triggers are
  refused, and under which identifier, is unchanged.

Both `EXT-PROC-1038` messages for a trigger that matches no declared event end with "an event of
another service is not a trigger". They end there. ADR-115 gives a service a subscriber for a
declared peer's events and does not make such an event a saga trigger, so the sentence holds with no
condition.

## Evidence

Sources:
- **Pins:** `exeris-app-bom/pom.xml:71-72` and `exeris-tooling-bom/pom.xml:36,66` at exeris-tooling
  `origin/main` `ce5bebd3` (kernel `0.13.2`, SDK `0.13.3`).
- **SDK and kernel SPI:** the pinned sources jars in `~/.m2`.
- **Kernel core, ADRs and docs:** `exeris-kernel` tag `v0.13.2`, and branch
  `origin/development/1.0.0` at `dd612e99`.
- **SDK reader:** `exeris-sdk` tag `v0.13.3`.
- **Issues:** `gh issue view`.

No working tree of the SDK, the kernel or the tooling was read, except the benchmark app in E21.

SDK v0.13.3

- E1 `Saga.java:196` `trigger()`; `:50-61` "Several processes over one entity"; `:72-78` status LIVE.
- E2 `Saga.java:415-559` the nine compensation attributes. `compensationOrder` (`:428`) and
  `compensationStrategy` (`:450`) are `@Deprecated(since = "0.13.0", forRemoval = true)`. The other
  seven are not, at `:467`, `:481`, `:495`, `:511`, `:527`, `:544` and `:559`, each with a kernel
  note (`:462`, `:477`, `:491`, `:506`, `:522`, `:539`, `:554`). `:1284-1330` the two deprecated
  enums.
- E3 `Saga.java:1545-1723` `@SagaTrigger` and `TriggerType`; status at `:1559` lists the six
  uncarried attributes.
- E4 `SagaStep.java:395` `compensation()` (a method name); `:554` `timeout()`.
- E5 `sourcemodel/ast/SagaMetadata.java:84` `trigger`; `:214-220` `SagaTrigger(type, source, topic,
  cronExpression, condition)`; `:262-273` `TriggerType`; `:176-201` AST `CompensationStrategy`
  `{ALL_OR_NOTHING, BEST_EFFORT, CUSTOM}` and `CompensationOrder` `{REVERSE, FORWARD, PARALLEL}`.
- E6 `exeris-sdk@v0.13.3:.../SourceModelReader.java:1698-1709` reads the seven compensation
  attributes and `trigger`; `:1715-1728` `httpPath`/`httpMethod` not carried.
- E7 `exeris-sdk@v0.13.3:docs/stability-matrix.md:50` `@Schedule` Preview; `:62` `@Saga`.
- E8 exeris-sdk#162 (closed 2026-10-28) trigger enums; #209 (closed 2026-10-29) reader reads
  `trigger`; #164 (closed 2026-10-07) compensation carriers; #198, #211 (closed 2026-10-29)
  compensation method contract.

Kernel v0.13.2 (and `origin/development/1.0.0` `dd612e99`)

- E9 `git diff --stat v0.13.2 origin/development/1.0.0 -- exeris-kernel-spi/.../spi/flow
  exeris-kernel-spi/.../events/EventDescriptor.java exeris-kernel-core/.../core/flow` is empty.
- E10 `spi/flow/model/FlowDefinition.java:38-44` (five components);
  `spi/flow/FlowDefinitionBuilder.java:54,88,96,127`; `spi/flow/model/FlowStepDescriptor.java:32-37`;
  `spi/flow/FlowEngineConfig.java:74` `compensationEnabled`.
- E11 `spi/flow/FlowChoreographyMapper.java:26-38`; `spi/flow/ChoreographyDecision.java:36,64`;
  `spi/flow/FlowEngine.java:143-150`; `FlowEngineCapabilities.java:47`.
- E12 `spi/flow/FlowScheduler.java:65`; `spi/flow/model/FlowContext.java:30-105`;
  `spi/events/EventDescriptor.java:64-73`.
- E13 `exeris-kernel-core/.../flow/CoreFlowEngine.java:194-212`;
  `FlowChoreographyBridge.java:94-108`; `CoreFlowRuntime.java:48-51` (bare virtual thread),
  `:1148-1171` (`fail` → `runCompensations`, reverse loop, `compensationEnabled` gate, no deadline
  check), `:1173-1192` (catch and continue); no `maxRetries` reference in the file.
- E14 `spi/exceptions/flow/FlowEngineException.java:213`; `spi/http/HttpStatus.java:47,107`.
- E15 `docs/adr/ADR-057-job-scheduler-spi.md:230-247` (A1); `ADR-013…md:32-34`; `ADR-062…md:48-51`;
  `ADR-064…md:59-62`.
- E16 `origin/development/1.0.0:docs/ROADMAP.md:4097-4151`, "Flow: Parallel Steps Cannot Be
  Expressed, and Four SDK Attributes Are Waiting On It" (#584; "Two of the six attributes in that
  report do belong to tooling (`compensationStrategy`, `compensationOrder` — the kernel already has
  compensation semantics)"; 1.0 disposition post-1.0 as a runtime capability). The same file's next
  entry is "No Way to Await a Flow" (post-1.0). exeris-kernel#584 is OPEN, "feat(flow): a contract
  for concurrent flow steps (fan-out and join)".
- E17 `origin/development/1.0.0:docs/subsystems/flow.md:69-105` (compensation failure handling),
  `:127-143` (choreography; repeated `Start` no-op since 0.13), `:133` (signature drift),
  `:167-193` (linear chain).
- E18 `exeris-benchmarks/.../OrderSagaOrchestrator.java:197-215` (working tree, HEAD `13b2865a`).

exeris-tooling `origin/main` `ce5bebd3`, read with `git archive`, no checkout

- E19 `ExerisDomainProcessor.java:394-396`, `:706-722` (compensation and `trigger` inert entries);
  `:1142-1148` `EXTRACTED_ANNOTATIONS` (no `SagaTrigger`); `:1448-1456` `@Schedule` refusal;
  `:2248-2281` `processSaga`; `:4562-4635` `extractSagaMetadata`; `:4637-4687` `extractSagaTrigger`.
- E20 `exeris-processor/src/test/java/.../AnnotationDispositionRegistryTest.java:95-96`
  (`KNOWN_DISAGREEMENTS` empty), `:757-758` (simple-name keying).
- E21 `DiagnosticId.java:232`, `:264`, `:302`, `:111`; `docs/diagnostics.md:220-229`.
- E22 `KernelSagaGenerator.java:144-228`, `:247-250`, `:270-315`, `:317-327`;
  `KernelApplicationGenerator.java:1026-1035`, `:1697-1716`, `:1751-1760`;
  `KernelEventGenerator.java:267-281`, `:293-316`; `support/KernelEventSupport.java:46-52`;
  `KernelEventHandlerGenerator.java:48-60`; `KernelHandlerGenerator.java:651-726`;
  `openapi/OpenApiPathsBuilder.java:108-123`; `support/BlobFields.java:78-79`.
- E23 `exeris-codegen-ts/src/generators/angular/saga-gen.ts:7-14`;
  `src/models/domain-model.ts:303-353`.
- E24 `annotation-dispositions.json:731-738,758` (seven `OPEN 0.13.0/J2`; `:734`, `:736`
  `compensationOrder`, `compensationStrategy` `SDK_REMOVED`); `:792` `trigger`; `:797-808`
  `SagaTrigger` rows `OPEN W0-6`.
- E25 `docs/adr/ADR-075-…md:233-246` (Amendment 2, slice C2: the two gates); `ADR-048-…md:24,120`;
  `ADR-105-…md:103-108,128-130,172-174`; `ADR-108-…md:73`; `ADR-110-…md:93-118,119-124,208-247,248-`;
  `ADR-095-…md:87`.
- E26 `docs/0.12.0-release-plan.md:78-79,100,103`; `docs/1.0.0-annotation-coverage-plan.md:108-109`,
  `:150` (W0-6), `:228` ("J2 + S2").

Probes

- E27 `javac -proc:full` with the 0.12.0-SNAPSHOT `exeris-processor`, SDK 0.13.3 and Jackson 2.18.11, over a `@Saga` on an
  `@ExerisDomain` entity and a `@Saga` on a plain class. Both files carry `"saga": true` and the
  same key set. The standalone one has `"module": ""`, `"path": ""`, `"fields": []` and the
  builder's `"restApi": true`. `git grep isSaga` over `exeris-codegen-core`, `exeris-codegen-java`
  and `exeris-codegen-ts` finds three reads (`RequiredSubsystems.java:142`,
  `KernelSagaGenerator.java:145,238`), none of which separates the two.
- E28 `exeris-codegen-ts/src/generators/angular/detail-gen.ts:332-333` (action button: `(click)`,
  `[disabled]="actionPending()"`, no `@if` on a permission); `git grep -i permission` over
  `src/generators/angular` finds none in `detail-gen.ts`. The emitted permission checks are the
  route guard (`app-structure-gen.ts:739-741`) and the sidebar entry (`sidebar-link.ts:81`).
- E29 `CoreFlowRuntime.java:1164-1192` at `v0.13.2` `2c7d02a8` and at `development/1.0.0`
  `dd612e99`: no deadline or timeout read between `runCompensations` and
  `finalizeFailedInstance`. The one deadline comparison is in forward step planning, `:973-977`.
- E30 exeris-kernel-enterprise `development/0.7.0` `04ba657f` (`v0.6.0-3`): no file under a `flow/`
  or `saga/` directory; `docs/ROADMAP.md:472` "EPIC-E1 … OPEN (no `EnterpriseFlowEngine` exists
  today)", window "kickoff v0.7, completion v0.8"; `:492-497` prefers a thin wrapper around
  `CoreFlowRuntime`; `:525`, `:846` bind `AbstractFlowEngineTck`. The roadmap has no row for
  `AbstractFlowChoreographyTck`.
- E31 `DiagnosticId.java` on `ce5bebd3` ends at `EXT-PROC-1034` and `EXT-PROC-1109`. ADR-112 takes
  `1035` and `1110`; this ADR takes `1036`, `1037`, `1038` and `1111`.
