---
title: "ADR-114 — Every published event payload carries its actor, source and version"
type: adr
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
slug: adr/ADR-114
---

# ADR-114 — Every published event payload carries its actor, source and version

- **Status:** ACCEPTED (2026-12-15)
- **Deciders:** Arkadiusz Przychocki
- **Repo:** `exeris-tooling` (`exeris-processor`, `exeris-codegen-java`, `exeris-codegen-ts`,
  `exeris-e2e-tests`)
- **Scope:** tooling / codegen — per-repo
- **Visibility:** public
- **Milestone:** decided in 0.12.0 (`docs/0.12.0-release-plan.md`, wave W7; feeds B2 and R1);
  emitted in 0.13.0 (`docs/1.0.0-annotation-coverage-plan.md`, rows JA12 and SA6)
- **Driven by:** exeris-tooling#555, #524
- **Relates to:** ADR-046 (kernel, event-payload codec), ADR-050 (kernel, event topic), ADR-075 with
  Amendment 2 (the publisher, its caller and its encoded payload), ADR-044 Amendment 2 (stream
  frames, the consumer-named event bus endpoint), ADR-048 Amendment 3 (the contract, its bump
  rule), ADR-092 (emitted TS surface), ADR-095 (diagnostic identifiers), ADR-110 (dispositions),
  ADR-042 (processor and `-io` reader in lockstep), ADR-058 (generated tests), ADR-015
  (determinism), ADR-115 (the contract's `events.json`); kernel ADR-101 (isolation stamping)
- **Supersedes / superseded by:** —

## Prior decisions this ADR rests on

| Decision | What it already settles | How this ADR relies on it |
|---|---|---|
| ADR-075 Amendment 2 (tooling) | The handler calls the publisher after the mutation, on the request thread. A payload-bearing event encodes a nested `<Event>Payload` record through the ADR-046 codec registry captured at construction. | The envelope members become components of that record. The actor is read where the publish runs. |
| ADR-044 Amendment 2 (tooling), decision 8 | No generated route serves a feed across entities. The TS event bus opens the endpoint the consumer names in `eventBusEndpoint`. | `DomainEvent` describes the frame of that consumer-run feed (obligation 2). |
| exeris-tooling#570 (merged 2026-11-30) | `<Entity><Event>Payload` and `<Entity><Event>SpectatePayload` declare exactly the components of the Java payload record. `occurredAt`, `userId` and `correlationId` left the TS interfaces. The shared fixture `exeris-e2e-tests/src/test/resources/contract/event-payload.json` holds both sides to it. | The envelope members are added through the same helper and the same fixture (obligations 11 and 14). |
| Coverage plan, *SDK withdrawal list* (exeris-sdk#278, open) | `includeTimestamps`, `includeTenantContext`, `includeTraceContext` and `includeCausation` are on the withdrawal list. The kernel carries `occurredAtEpochMs`, stamps isolation itself, and exeris-kernel#828 (open) tracks trace context carried on every event. | This ADR emits no member for any of the four. Their `withdraw` rows stand. |
| ADR-048 Amendment 3, items 12 and 15 | Item 12 is the bump rule: a member a reader can ignore does not raise `schemaVersion`; removing, renaming or retyping one does. Item 15 reserves `events.json` at the contract root for the per-event specification, with an integer `schemaVersion` of its own starting at 1. | `events.json` (ADR-115) is where a peer reads the payload members, the envelope members included (obligation 3). `eventVersion` is a per-event version inside the payload, not a file version. |
| ADR-042 | The processor extracts into a carrier only when the SDK `-io` reader fills the same carrier. | The 0.13.0 emission waits for the three carriers (obligation 17). |

## What the pins carry

Kernel read at tag `v0.13.2`. `git diff v0.13.2 origin/development/1.0.0` (`dd612e99`) is empty for
`EventDescriptor.java`, `EventTypeSpec.java`, `EventStore.java`, `PrincipalContext.java` and
`KafkaEventCodec.java`, so each row below also holds on that branch. The kernel `docs/ROADMAP.md`
on that branch has no entry for an event actor, an event schema version or a payload envelope.
SDK read at tag `v0.13.3`.

| Candidate | Carried outside the payload at kernel v0.13.2 | In the payload |
|---|---|---|
| `eventId` | `EventDescriptor.eventIdHigh/Low` (`exeris-kernel-spi/.../events/EventDescriptor.java:64-72`); Kafka value frame bytes 0–15 (`KafkaEventCodec.java:23-29`); outbox column `id` (`EventStore.OutboxEvent`, `EventStore.java:110-116`) | no |
| `occurredAt` | `EventDescriptor.occurredAtEpochMs`; Kafka frame bytes 40–47; outbox column `occurred_at` | no |
| aggregate id | `EventDescriptor.streamIdHigh/Low`; Kafka frame bytes 16–31 and the record key; outbox column `aggregate_id` | no |
| tenant | `EventDescriptor.isolationOrdinal`, stamped by `EventEngine#bus()` from the bound storage context and never trusted from the caller (`EventDescriptor.java:50-53`, kernel ADR-101); Kafka header `exeris-isolation-ordinal` (`KafkaIsolationHeader.java:33`); outbox column `isolation_ordinal` (`CommunityJdbcEventStore.java:34-35`) | no |
| `correlationId` | nothing. No component of `EventDescriptor`, `OutboxEvent` or the Kafka frame carries one. exeris-kernel#828 (open) tracks a trace context carried on the outbox event | no |
| actor | nothing. `PrincipalContext.principalId()` (`PrincipalContext.java:96`) is bound in `KernelProviders.PRINCIPAL_CONTEXT` (`KernelProviders.java:626`) on the request thread, and on no event record | **yes: `actorId`** |
| source | nothing. `EventTypeSpec` is `(name, ordinal, persistent, ordered, topic)` (`EventTypeSpec.java:57-62`) | **yes: `eventSource`** |
| schema version | nothing. No version on `EventTypeSpec`, `EventDescriptor` or the Kafka frame | **yes: `eventVersion`** |

More facts the decision uses:

- **A permit-all route binds no principal.** `CommunityHttpRequestDispatcher.authorize` runs a
  `PERMIT_ALL` route without the interceptor, "so the handler sees no PRINCIPAL_CONTEXT even when the
  caller presented a valid token" (`exeris-kernel-community/.../http/CommunityHttpRequestDispatcher.java:188-193`).
- **A stream handler runs inside the interceptor's scope.** `dispatchStream` authorizes the stream
  open through the same `authorize` call and runs the stream's emit loop inline, inside
  `SecurityInterceptor#intercept`'s scope, for the stream's whole life
  (`CommunityHttpRequestDispatcher.java:125-155`).
- **The JSON codec writes nulls and ignores unknown members.** The Community codec is built on
  `CommunityJsonMappers.forScope(EVENTS)` (`CommunityEventProvider.java:42-44`), which returns
  `new ObjectMapper()` when no customizer applies (`CommunityJsonMappers.java:67`). With
  jackson-databind 3.3.0, the version the kernel BOM manages (`exeris-kernel-bom/pom.xml:26`), that
  mapper writes a record as
  `{"zeta":"z","alpha":"a","actorId":null,"eventSource":"mod","eventVersion":1}` (component order,
  null written) and reads that object into a record with only `zeta` and `alpha` without error.
  Measured on 2026-12-15 with a two-record program against the jars in `~/.m2`.
- **The outbox cannot hold an empty payload.** `EventStore.OutboxEvent` refuses a payload that is
  null or empty (`exeris-kernel-spi/.../persistence/EventStore.java:149-150`), and the outbox
  adapter builds an `OutboxEvent` from every row it polls
  (`CommunityJdbcOutboxEventStoreAdapter.java:108`).
- **An `@Version` field is not a payload field by default.** An event with no `includeFields`
  takes the fields that carry `@Field` directly (`ExerisDomainProcessor.java:4058-4071`, matched by
  exact annotation name at `:5472-5479`). The SDK examples at v0.13.3 declare `@Version private
  long version;` with no `@Field` (`exeris-sdk-examples/.../invoicing/domain/Invoice.java:47-48`,
  `Customer.java:43-44`). A plain `@Field` named `version` does occur, for example
  `@Field(label = "Version") private long version;` in `ScopeLedgerE2ETest.java:372` and
  `GeneratorCatalogueConformanceE2ETest.java:440`.
- **A blank module passes today.** The processor copies `@ExerisDomain.module` without a check
  (`ExerisDomainProcessor.java:2918-2919`), and `SourceModelReader` at v0.13.3 copies it the same
  way (`stringAttr(ann, "module")`, `SourceModelReader.java:461`). `@ExerisDomain(module = "")`
  compiles and reaches `DomainMetadata.module` as an empty string.
- **The SDK has no carrier for the three attributes.** `@DomainEvent.version` (`int`, default `1`,
  `DomainEvent.java:109`), `includeUserContext` (`boolean`, default `true`, `:503`) and
  `includeSource` (`boolean`, default `true`, `:527`) exist. `DomainEventMetadata` at v0.13.3 has
  the components `name`, `topic`, `description`, `aggregateType`, `payloadFields`,
  `sensitiveFields`, `trigger`, `actionName` and `fieldName` and no others
  (`DomainEventMetadata.java:65-77`). `@ExerisDomain.module` has no default (`ExerisDomain.java:94`)
  and reaches `DomainMetadata.module` (`DomainMetadata.java:125`).

## Context and Problem Statement

The generated publisher sends one thing per event: the bytes of the encoded `<Event>Payload` record,
whose components are the event's `payloadFields` without its `sensitiveFields`
(`KernelEventGenerator.java:326-355`). An event with no payload fields publishes
`EventPayload.empty()` (`KernelEventGenerator.java:316`). Every generated stream route forwards the
payload bytes unchanged as the SSE `data:` field under the event's name
(`KernelStreamScaffold.java:447`).

So a consumer cannot tell who caused an event, which module published it, or which shape of the
payload it is reading. The kernel carries the event id, the time, the aggregate and the tenant
scope beside the payload, and carries none of these three. `@DomainEvent.version`,
`includeUserContext` and `includeSource` are declared and inert: `ExerisDomainProcessor` lists them
in `INERT_ATTRIBUTES` (`ExerisDomainProcessor.java:810, 836, 839`), and the disposition registry
holds them `OPEN` under `0.13.0/JA12` (`annotation-dispositions.json:107, 111, 143`).

On the TypeScript side, #570 cut the payload interfaces back to the record. #524 stays open on the
members of `DomainEvent` and `<Entity><Event>Event` (`id`, `aggregateId`, `aggregateType`), which no
generated route sends either. R1's `events.json` lists the payload members of each event, so the
payload shape is fixed before it is written.

**The question this ADR answers:** which members every published event payload carries beside the
declared fields, where each value comes from, how a clash with a declared field is refused, what the
TypeScript event types declare in 0.12.0 and in 0.13.0, and what this repository emits in each
release.

## 🏁 The Decision

**From 0.13.0, every event payload the generated publisher sends is a JSON object that carries,
after the declared fields, `eventVersion` always, `actorId` unless `includeUserContext = false`, and
`eventSource` unless `includeSource = false`. The members sit flat beside the declared fields. A
declared field with one of those names is refused at build time. Nothing the kernel already
carries beside the payload is repeated in it. 0.12.0 changes no payload byte.**

### Members

| JSON member | Java component | JSON type | Present when | Value | When there is no value |
|---|---|---|---|---|---|
| `actorId` | `UUID actorId` | string (UUID) or `null` | `includeUserContext` is `true` (the default) | `KernelProviders.PRINCIPAL_CONTEXT.get().principalId()` when the slot is bound where `publish<Event>` runs | `null`: a permit-all route, a publish off the request thread, a saga step (a flow runs on a bare virtual thread that inherits no `ScopedValue` binding, kernel `CoreFlowRuntime.java:48-51, 833`) |
| `eventSource` | `String eventSource` | string | `includeSource` is `true` (the default) | `DomainMetadata.module`, a literal fixed at generation time | never absent: metadata without a module is refused (obligation 9) |
| `eventVersion` | `int eventVersion` | integer | always | `@DomainEvent.version`, default `1` | never absent |

The names carry an `event` prefix where the bare word is a common field name. An event with no
`includeFields` publishes every `@Field` of the entity (`ExerisDomainProcessor.java:4038-4048`). An
`@Version` field without `@Field` is not among them, but an ordinary `@Field` named `version` or
`source` is, and this repository's own fixtures declare one. A bare member would refuse those
entities; a prefixed one refuses an entity only for a field named `actorId`, `eventSource` or
`eventVersion`.

**Concrete obligations — 0.12.0:**

1. **No payload change in 0.12.0.** The generated publisher, the payload record, the stream
   frames and the payload interfaces are byte-identical to their output before this ADR. The
   envelope is emitted in 0.13.0 under rows JA12 and SA6 (issue #555).
2. **B2: what the TS event types declare.**
   - `<Entity><Event>Payload` and `<Entity><Event>SpectatePayload` declare the components of the
     Java payload record and no other member. #570 already does this; B2 adds nothing to them.
   - `DomainEvent` and `<Entity><Event>Event` describe the frame of the feed the consumer runs at
     `eventBusEndpoint` (ADR-044 Amendment 2, decision 8). No generated route sends that frame.
     They keep their members.
   - Their TSDoc names, per member, the value a feed takes it from: `id` from
     `EventDescriptor.toEventUuid()`, `aggregateId` from `toStreamUuid()`, `aggregateType` from the
     entity name, `eventType` and the `type` of the typed event from the `@DomainEvent` name (the
     frame name of a generated stream route), and `payload` from the payload bytes parsed as JSON. It also states that the feed sends
     unnamed frames, because the bus reads `onmessage`.
   - The B2 pull request closes #524. B2's row in `docs/0.12.0-release-plan.md` states the
     criterion: each member of a TS event interface names its source; the frame members belong to
     the feed the application connects, and the payload interface declares the fields the Java
     publisher sends and no other.
3. **The payload members in `events.json`.** The contract's `events.json` (ADR-115) lists, per
   event, the names the `<Event>Payload` record carries, in component order. In 0.12.0 those are
   the published declared fields. From 0.13.0 the envelope members are listed there too, after the
   declared fields, in the order of obligation 4, because they are components of the record.
   - An envelope member is not an entity field, so its type is not read from the entity file.
     `TypeMapper.toOpenApiType` and `toOpenApiFormat` are applied to its Java component type, as
     for a declared field. The elements are `{"name":"actorId","type":"string","format":"uuid"}`,
     `{"name":"eventSource","type":"string"}` and
     `{"name":"eventVersion","type":"integer","format":"int32"}`.
   - The element shape of ADR-115 has no nullability member, for any component. That `actorId` is
     `null` when no principal is bound is stated by the Members table of this ADR, not by
     `events.json`.
   - Listing them changes no other member of the entry. The file's `schemaVersion` follows
     ADR-048 Amendment 3 item 12, as ADR-115 applies it.

**Concrete obligations — 0.13.0, Java:**

4. **Every event has a payload record.** Because `eventVersion` is always present, every
   `@DomainEvent` gets a nested `<Event>Payload` record. Its components are the published declared
   fields in their current order, then `actorId` (when on), `eventSource` (when on) and
   `eventVersion`, in that order.
   - `KernelEventGenerator.hasPayloadEvents` returns `true` for every entity with an event, so every
     publisher takes the codec registry, and `RuntimeComponents` passes it from its
     `eventPayloadCodecRegistry()` accessor (ADR-115 obligation 13). The one-argument
     constructor stays.
   - `publish<Event>(UUID streamId)` keeps its signature for an event with no declared fields. It
     builds the record from the envelope members alone.
   - `EventPayload.empty()` is published only on the existing fallbacks: no registry captured, or
     no codec resolved (`KernelEventGenerator.java:425-446`).
   - The change is local to the publisher. The loop that emits the record, the publish method and
     the encode helper (`KernelEventGenerator.java:178-196`) runs for every event. The handler's
     choice between `publish<Event>(id)` and `publish<Event>(id, aggregate)`
     (`KernelHandlerGenerator.java:660, 677`) and the per-action aggregate load
     (`KernelActionStreamHandlerGenerator.java:540-541`) stay keyed on declared fields.
5. **The actor.** A publisher with at least one `includeUserContext` event emits
   `private static UUID currentActorId()`. It returns
   `KernelProviders.PRINCIPAL_CONTEXT.isBound() ? KernelProviders.PRINCIPAL_CONTEXT.get().principalId() : null`.
   `publish<Event>` calls it once per publish, on the thread the publish runs on. A bound system
   principal is reported as it is bound. The publisher names `KernelProviders` and
   `PrincipalContext` from `exeris-kernel-spi` only.
6. **The source.** A publisher with at least one `includeSource` event emits
   `private static final String EVENT_SOURCE` holding `DomainMetadata.module`, escaped as a Java
   string literal.
7. **The version.** Each event's version is a literal in its publish call. It enters neither the
   event type name nor the ordinal (`KernelEventGenerator.java:267-283`), so two versions of one
   event share a registration and a subscription. A consumer branches on `eventVersion`.
8. **Refusal of a clash.** The processor refuses a `@DomainEvent` whose published declared fields
   (`payloadFields` minus `sensitiveFields`, keeping only names that are fields of the entity, as
   `KernelEventGenerator.payloadFields` does at `KernelEventGenerator.java:326-339`) include a name
   the event's envelope carries, with `EXT-PROC-1039` (`EVENT_ENVELOPE_MEMBER_CLASH`, javac ERROR)
   on the `@DomainEvent` element. A name that is no field of the entity is never published, so it
   does not clash.
   Message: "`@DomainEvent` `<name>` publishes the field `<field>`, and its payload already carries
   `<field>` as an envelope member; leave the field out with `excludeFields`, or rename it."
   For `actorId` and `eventSource` the message adds: "or set `<toggle> = false`".
   - A sensitive field with an envelope name is not published, so it does not clash.
   - The Java pipeline refuses metadata it is handed with the same clash before writing anything,
     printing the same identifier. The TypeScript loader rejects it with a message naming the
     identifier (ADR-095 obligation 5).
9. **Refusal of a missing source.**
   - The processor refuses `@ExerisDomain` with a blank `module` on an entity that has an
     `includeSource` event, with `EXT-PROC-1041` (`EVENT_SOURCE_MODULE_BLANK`, javac ERROR) on the
     `@ExerisDomain` element. Message: "`<Entity>` publishes `<event>` with its source, and
     `@ExerisDomain.module` is blank; set `module`, or set `includeSource = false`." An absent
     `module` is already a compile error, because the attribute has no default.
   - The Java pipeline refuses metadata whose `module` is blank on such an entity with the same
     `EXT-PROC-1041`, as for the metadata forms of `1039` and `1040` (ADR-095 obligation 5). It
     refuses metadata whose `module` is absent on such an entity with `EXT-GEN-3005`
     (`EVENT_SOURCE_MODULE_ABSENT`). Both refusals come before anything is written. An absent
     `module` is a different event: the processor never sees it, because javac refuses the
     annotation first, and it reaches the pipeline only in metadata not written by this
     processor, such as metadata from the `-io` reader. The TypeScript loader rejects each form
     naming its identifier.
10. **Refusal of a version below one.** The processor refuses `@DomainEvent(version < 1)` with
    `EXT-PROC-1040` (`EVENT_VERSION_NOT_POSITIVE`, ERROR). The Java pipeline and the TS loader
    refuse such metadata with the same identifier.
    - The four identifiers are unallocated on `main` at acceptance. `EXT-PROC-1039` to `1041`
      follow `1038`, the last declaration refusal (10xx). `EXT-GEN-3005` follows `3004`, the last
      pipeline error (30xx); a refusal is an error, so it is not allocated among the 31xx
      warnings. The pipeline has an identifier of its own only for an absent `module`, which the
      processor never reports. Each is added to `DiagnosticId` and
      `docs/diagnostics.md` in the JA12 pull request.

**Concrete obligations — 0.13.0, TypeScript (SA6):**

11. **The payload interfaces.** `publishedPayloadFields` in `event-payload.ts` stays the declared
    half. A sibling helper returns the envelope members of an event with the same rules as the Java
    record. `<Entity><Event>Payload` (`event-gen.ts`) and `<Entity><Event>SpectatePayload`
    (`stream-client-gen.ts`) declare the declared members, then `actorId: string | null`,
    `eventSource: string` and `eventVersion: number`, each only when the Java record has it.
    - The `// No additional payload fields` placeholder is no longer emitted, since every
      interface has `eventVersion`.
    - Class: breaking (ADR-092). The change is not additive under obligation 4, which admits only
      a new optional member and requires every existing consumer to keep compiling. The new
      members are required, so a consumer that builds a payload object literal of that type, in a
      test or a fake feed, no longer compiles.
12. **The feed frame does not change.** `DomainEvent` and `<Entity><Event>Event` keep the members
    obligation 2 documents. A feed forwards the payload object unchanged, so the envelope reaches
    the bus inside `payload`.

**Concrete obligations — wire effects:**

13. **SSE.** A domain-event frame of every generated stream route keeps its name and its
    `data:` is the encoded payload, now with the envelope members. No `id:` or `retry:` field is
    added. The keep-alive and `stream-error` frames do not change.
    - **OpenAPI:** no change. A stream route's response is `text/event-stream` with a string schema
      (`OpenApiPathsBuilder.java:453-459`), and no payload component exists.
    - **AsyncAPI:** none. This repository emits no AsyncAPI document.
    - **Broker and outbox:** the envelope reaches them only where a payload codec registry is
      bound. There the payload bytes grow, and the value frame, the headers and the outbox columns
      do not change. Where none is bound, the publisher keeps the `EventPayload.empty()` fallback
      of obligation 4, and the envelope is not sent.
    - At kernel v0.13.2 the Community provider binds its JSON registry
      (`CommunityEventProvider.java:110-112`). The Kafka provider, the only broker binding, binds
      none: it keeps the SPI default `Optional.empty()` (`EventProvider.java:121`). On Kafka the
      envelope reaches the broker only when the application overrides
      `RuntimeComponents.eventPayloadCodecRegistry()` (ADR-115 obligation 13) with a registry, as
      ADR-115 constraint 8 states.

**Concrete obligations — tests:**

14. **The parity fixture.** `contract/event-payload.json` gains, per event, the toggles and an
    `envelope` list of `{name, javaType, tsType}`. `EventPayloadParityE2ETest` proves the record
    components are `components` then `envelope`. `event-payload-parity.spec.ts` proves the same for
    both TS interfaces. One fixture event sets `includeUserContext = false`, one sets
    `includeSource = false`, one sets `version = 3`, and one has no declared field.
15. **The wire test.** A new `EventEnvelopeWireE2ETest` in `exeris-e2e-tests` compiles a
    processor-built fixture, encodes each payload through `CommunityJsonEventPayloadCodec` over a
    bare mapper, and asserts the JSON members and values:
    - `"actorId":null` with no principal bound;
    - the bound principal's id under `ScopedValue.where(PRINCIPAL_CONTEXT, …)`;
    - `eventSource` equal to the fixture's `module`, and `eventVersion` equal to its `version`.
    It also decodes a 0.13.0 payload into a record without the envelope members, which shows a
    0.12.0 consumer still reads it.
16. **Unit and refusal tests.** `KernelEventGeneratorTest` covers the record order, the helper and
    constant emitted only when needed, the two-constructor shape for an entity whose events have no
    declared field, and the version literal. Negative processor compilations cover `EXT-PROC-1039`
    (including the `sensitiveFields` exemption), `EXT-PROC-1040`, and `EXT-PROC-1041` with
    `@ExerisDomain(module = "")` and `module = " "`; a positive one shows a blank module compiles
    when every event sets `includeSource = false`. Pipeline and loader tests cover `EXT-GEN-3005`
    and the metadata forms of `1039`, `1040` and `1041`. `ScopeLedgerE2ETest` holds the wider
    `EVENT_PAYLOAD_CODEC_REGISTRY` read that `RuntimeComponents` records for every publisher
    (`KernelApplicationGenerator.java:1031-1032`). `KernelCodegenE2ETest` and
    `KernelCodegenCompileTest` pass, and two generations are byte-identical (ADR-015).

**Concrete obligations — gates, registries and ledgers:**

17. **The SDK carriers.** Obligations 4–16 are implemented on an SDK pin whose
    `DomainEventMetadata` carries `version`, `includeUserContext` and `includeSource`, filled in
    lockstep by the processor and the `-io` reader (ADR-042). SDK v0.13.3 carries none of the
    three. This is the gate of coverage row JA12. Metadata written before those components existed
    reads as the annotation defaults: `version = 1`, both toggles `true`.
18. **Registries, in the JA12 pull request (ADR-110 obligation 11).**
    - `("DomainEvent", "version")`, `("DomainEvent", "includeUserContext")` and
      `("DomainEvent", "includeSource")` leave `INERT_ATTRIBUTES`
      (`ExerisDomainProcessor.java:810, 836, 839`). The processor reads all three, and the Javadoc
      of `DOMAIN_EVENT_NOT_EXTRACTED`, which lists the attributes it reads, names them.
    - Their rows become `EMITTED`, with `emittedBy` `java:event-publisher`,
      `ts:angular/event-gen.ts` and `ts:angular/stream-client-gen.ts`.
    - The `withdraw` rows of `includeTraceContext`, `includeTenantContext`, `includeTimestamps` and
      `includeCausation` do not change.
    - `docs/generators.md` rewords the `event-publisher` row. No catalogue row is added.
    - Coverage row JA12 is reworded to the member names of this ADR.
19. **Ledgers and migration, in the JA12 and SA6 pull requests.** Both are
    `Compatibility impact: breaking (ADR-114)`.
    - The root `accepted-api-changes.json` gains a `"since": "0.13"` entry: `<Event>Payload` gains
      trailing components, every event has one, and every publisher has the two-constructor shape.
      Step: `docs/migration/0.13.0/java-NN-event-payload-carries-actor-source-and-version.md`.
    - `exeris-codegen-ts/api/accepted-api-changes.json` gains a `"since": "0.13"` entry for the
      interfaces of obligation 11. Step:
      `docs/migration/0.13.0/ts-NN-event-payload-interfaces-carry-actor-source-and-version.md`.
    - Each step tells a consumer how to keep the 0.12.0 shape of an event: set both toggles
      `false`. `eventVersion` stays, and a consumer that rejects unknown members must accept it.

### Compatibility and test of each obligation

| # | Class | Ledger and migration | Test |
|---|---|---|---|
| 1 | none | — | `KernelCodegenE2ETest`, `KernelCodegenCompileTest` and the `event-payload.json` fixture pass unchanged on the 0.12.0 line |
| 2 | none (ADR-092 obligation 5, TSDoc only) | — | `event-payload-parity.spec.ts` asserts that the TSDoc names a source for each member of `DomainEvent` and `<Entity><Event>Event`, and that the payload interfaces declare the record's components and no other member |
| 3 | additive: a name added to an entry's list, which a reader can ignore | the JA12 Java entry and step (obligation 19) | the `CodegenPipeline` unit test of `events.json` (ADR-115) asserts, over the obligation 14 fixture, that each entry lists the declared fields and then the envelope members in record order, with the three envelope elements of obligation 3 |
| 4 | breaking: the payload record's canonical constructor and the JSON payload of every event change | root `accepted-api-changes.json`; `java-NN-…` step | `KernelEventGeneratorTest`, `EventPayloadParityE2ETest`, `EventEnvelopeWireE2ETest`, `KernelCodegenCompileTest`; `ScopeLedgerE2ETest` for the codec registry read |
| 5 | breaking, with 4: a new component and value | the same entry and step | `EventEnvelopeWireE2ETest` (no principal bound, a bound principal); `KernelEventGeneratorTest` (helper emitted only when needed) |
| 6 | breaking, with 4 | the same entry and step | `EventEnvelopeWireE2ETest` (`eventSource` equals `module`); `KernelEventGeneratorTest` (constant emitted only when needed, escaped literal) |
| 7 | breaking, with 4 | the same entry and step | `KernelEventGeneratorTest` (version literal, unchanged type name and ordinal); `EventEnvelopeWireE2ETest` (`eventVersion` equals `version`) |
| 8 | breaking: a build that compiles in 0.12.0 can be refused | the same entry and step | negative processor compilations for `EXT-PROC-1039`, the `sensitiveFields` exemption included; pipeline and loader refusal tests |
| 9 | breaking: a build that compiles in 0.12.0 can be refused | the same entry and step | negative processor compilations for `EXT-PROC-1041` (`module = ""`, `module = " "`) and a positive one with every `includeSource = false`; pipeline and loader tests for `EXT-PROC-1041` on a blank `module` and `EXT-GEN-3005` on an absent one |
| 10 | breaking: a build that compiles in 0.12.0 can be refused | the same entry and step | a negative processor compilation for `EXT-PROC-1040`; pipeline and loader refusal tests |
| 11 | breaking (ADR-092 obligations 3 and 4) | `exeris-codegen-ts/api/accepted-api-changes.json`; `ts-NN-…` step | `event-payload-parity.spec.ts` against the obligation 14 fixture |
| 12 | none | — | `event-gen.spec.ts`: the members of `DomainEvent` and `<Entity><Event>Event` are those of 0.12.0 |
| 13 | none beyond 4 | — | `StreamRouteParityE2ETest` (frame name unchanged); `OpenApiFromProcessorE2ETest` unchanged |
| 14 | test-only | — | `EventPayloadParityE2ETest` and `event-payload-parity.spec.ts` read the fixture; each fails when a side drops an envelope member |
| 15 | test-only | — | `EventEnvelopeWireE2ETest` itself, in the `exeris-e2e-tests` CI run |
| 16 | test-only | — | the named tests, and two generations byte-identical (ADR-015) |
| 17 | none: metadata without the three components reads as the defaults | — | a `MetadataLoader` unit test reads an event without `version`, `includeUserContext` and `includeSource` as `1`, `true`, `true` |
| 18 | none (registries) | — | the ADR-110 registry test |
| 19 | none (ledgers and migration) | — | the ADR-092 guards for a TS pull request (MIGRATION per breaking change, classification rule); for the Java pull request, its `Compatibility impact: breaking (ADR-114)` line with the ledger entry and step in the same change |

## Consequences

### ✅ Positive Outcomes

- **[+] Three declared attributes take effect** with values the kernel does not carry.
- **[+] A consumer can branch on the payload's shape** through `eventVersion`, on the bus and the
  SSE stream, and on a broker where a codec registry is bound (obligation 13).
- **[+] Nothing is carried twice.** Id, time, aggregate and tenant stay where the kernel puts them.
- **[+] A 0.12.0 consumer reads a 0.13.0 payload** with the Community codec's default mapper.
- **[+] #524 closes in 0.12.0** without a payload change.

### ⚠️ Trade-offs

- **[-] Breaking for every event of every application** in 0.13.0, because both toggles default to
  `true` and `eventVersion` is always present. Setting both toggles `false` leaves one member.
- **[-] Events that sent no bytes now send a JSON object**, so every publisher needs a codec.
- **[-] `actorId` is on by default.** A principal id is then written to the outbox and the broker
  for every event. An author who must not publish it sets `includeUserContext = false`.
- **[-] `eventSource` names the module, not the service.** Two services may declare the same
  module, and one service may hold several.
- **[-] A blank module fails the build** when an event publishes its source (`EXT-PROC-1041`).
- **[-] Two names reserved per event.** An entity field named `actorId` or `eventSource` that an
  event publishes is refused until it is excluded or the toggle is off. `eventVersion` is reserved
  on every event.
- **[-] A browser does not see the event id or the time** on a generated stream route.

### 📋 What is NOT in scope

- The event subscriber for a peer's events, delivery and the format of `events.json` (W6, #553,
  ADR-115; R1–R3, #554). This ADR fixes only the payload shape they read.
- The publisher attributes of JA10 (`logLevel`, `emitMetrics`, `alertOnFailure`, `maxPayloadSize`,
  `schemaFormat`) and JA5 (`persistent`, `orderingRequired`).
- Upcasting between versions. `eventVersion` is reported, and nothing converts one version into
  another.
- Trace and correlation context (exeris-kernel#828).

### 🚫 Non-Goals

- An SSE `id:` field carrying the event id. It would let a browser deduplicate, and the generated
  routes do not replay on `Last-Event-ID`.
- A nested `envelope` object. It would move no declared field and reserve one name instead of
  three, at the cost of a second shape every consumer reads.
- An `aggregateId` member. The descriptor carries it, and the spectate route's URL holds it.

### ⚠️ Risks and Assumptions

- **Assumes:** the publish runs on the thread that holds the request's `PRINCIPAL_CONTEXT`. True
  for the handler call (ADR-075). True for the per-action stream driver, whose publish runs on the
  stream's own thread (`KernelActionStreamHandlerGenerator.java:547`): the kernel runs the stream
  handler inline inside `SecurityInterceptor#intercept`'s scope
  (`CommunityHttpRequestDispatcher.java:125-155`, kernel v0.13.2). A publish from application
  code on another thread reports `null`.
- **Assumes:** a payload codec registry is bound wherever a consumer reads the envelope from a
  broker. At kernel v0.13.2 the Kafka provider binds none (`EventProvider.java:121`), so a Kafka
  application sends empty payloads until it overrides
  `RuntimeComponents.eventPayloadCodecRegistry()` (ADR-115 obligation 13).
- **Assumes:** the application keeps the codec's default null and unknown-member handling. A
  `JsonMapperCustomizer` for the `EVENTS` scope that omits nulls drops `actorId` from the JSON,
  while the TS type declares it present.
- **Reversed by:** a kernel `EventTypeSpec` or `EventDescriptor` that carries a schema version, or
  an event record that carries the actor. The member would then leave the payload, as `occurredAt`
  did.
- **Risk:** the SDK carriers of obligation 17 miss the 0.13.0 pairing. JA12 and SA6 then move
  with them, and the three attributes stay inert.

## Alternatives considered

- **Bare `source` and `version` (coverage row JA12's wording).** Loses: an entity with an ordinary
  `@Field` named `source` or `version` is refused until each event excludes the field. Such fields
  occur in this repository's own fixtures. An `@Version` field without `@Field` is not published
  and does not clash, so the cost is a rename or an exclusion on those entities only. A prefixed
  name makes the clash rarer still.
- **A nested envelope object.** Loses as stated under Non-Goals.
- **`version` only when it is not `1`.** Loses: the payload's shape would change when an author
  first bumps it, which is the moment a consumer most needs a stable member.
- **Envelope members on events with declared fields only.** Loses: two payload shapes per
  application, and an event with no fields still has an actor and a version. Such an event would
  publish an empty payload even where a codec registry is bound, and `EventStore.OutboxEvent`
  refuses an empty payload at kernel v0.13.2 (`EventStore.java:149-150`), so it could not pass
  through the outbox adapter (`CommunityJdbcOutboxEventStoreAdapter.java:108`). The chosen design
  still publishes an empty payload where no registry is bound (obligations 4 and 13).
- **Cutting `DomainEvent` to what generated routes send.** Loses for 0.12.0: the bus serves a feed
  the consumer runs, and its frame is that feed's contract, not the publisher's.

## Cross-references

- [ADR-075](ADR-075-generated-event-publisher-caller.md) (Amendment 2),
  [ADR-044](ADR-044-tooling-sse-stream-emitter-shape.md) (Amendment 2),
  [ADR-048](ADR-048-cross-app-contract-mesh.md) (Amendment 3),
  [ADR-092](ADR-092-emitted-typescript-output-stability.md),
  [ADR-095](ADR-095-stable-diagnostic-identifiers.md),
  [ADR-110](ADR-110-every-sdk-annotation-and-attribute-carries-one-disposition-held-to-the-sdk-catalogue.md),
  [ADR-042](ADR-042.link.md), [ADR-058](ADR-058-generated-test-emission-channel.md),
  [ADR-015](ADR-015-codegen-emission-strategy.md), ADR-115.
- Kernel: ADR-046, ADR-050, ADR-082, ADR-101; exeris-kernel#828. Kernel sources are cited at tag
  `v0.13.2`.
- SDK: exeris-sdk#278.
- `docs/0.12.0-release-plan.md` W7, B2, R1; `docs/1.0.0-annotation-coverage-plan.md` JA12, SA6;
  #555, #524, #570, #553, #554.

## Engineering Protocol

1. **This ADR.** No code. The number is reserved in `exeris-docs/adr-index.md` first.
2. **B2 (0.12.0).** Obligation 2 in one pull request, which closes #524.
3. **R1 (0.12.0).** `events.json` lists the published declared fields of each event (obligation 3).
4. **JA12 and SA6 (0.13.0).** Obligations 4–19, and the envelope members in `events.json`
   (obligation 3), in two pull requests, Java first, after the SDK pin of obligation 17. Each is
   serialised with the other rows that edit `ExerisDomainProcessor`'s registries.
