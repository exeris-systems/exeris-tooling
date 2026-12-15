---
title: "ADR-115 — A generated service receives a declared peer's events"
type: adr
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
slug: adr/ADR-115
---

# ADR-115 — A generated service receives a declared peer's events

- **Status:** ACCEPTED (2026-12-15) · accepted-on-merge per the per-repo pattern (ADR-047 / ADR-058)
- **Deciders:** Arkadiusz Przychocki
- **Repo:** `exeris-tooling` (`exeris-codegen-core`, `exeris-codegen-java`,
  `exeris-codegen-maven-plugin`, `exeris-codegen-ts`, `exeris-initializr`, `exeris-e2e-tests`)
- **Scope:** tooling / codegen — per-repo
- **Visibility:** public
- **Milestone:** 0.12.0 (`docs/0.12.0-release-plan.md`, wave W6; feeds R1, R2, R3 and M6)
- **Driven by:** [RFC-2026-12-15](../rfc/RFC-2026-12-15-events-across-services.md), ACCEPTED
  2026-12-15 with recommendations 1A, 2A, 3A, 4A, 5A and 6A; exeris-tooling#553
- **Amends:** ADR-048 Amendment 3, items 10, 14 and 16, through
  [ADR-048 Amendment 4](ADR-048-cross-app-contract-mesh.md#amendment-4--a-peers-eventsjson-is-read-and-a-peer-event-subscriber-is-a-reference-2026-12-15)
- **Relates to:** ADR-048 Amendment 3 (the contract, its bump rule, `events.json` reserved),
  ADR-114 (the payload envelope, obligations 1 and 3), ADR-112 (obligation 19: a `restApi = false`
  peer entity gets a Java peer type only when referenced), ADR-075 with Amendment 2 (publisher,
  subscriber, boot order), ADR-070 (composition root), ADR-090 (tenant on a write), ADR-113 (a
  peer's events are not saga triggers), ADR-095 (diagnostic identifiers), ADR-091 (invoker fixture,
  initializr), ADR-060 (logging), ADR-058 (generated tests), ADR-015 (determinism); kernel ADR-046,
  ADR-050, ADR-101
- **Supersedes / superseded by:** —

## Prior decisions this ADR rests on

| Decision | What it already settles | How this ADR relies on it |
|---|---|---|
| ADR-048 Amendment 3, items 12, 14 and 15 | `events.json` at the contract root is reserved for the event specification, with its own integer `schemaVersion` starting at 1, written by `exeris:contract`. A member a reader can ignore does not raise a `schemaVersion`. Peer types live in `<basePackage>.peers.<segment>`. | Obligations 1–4 fill the name. Obligation 7 places the subscriber beside the peer types. |
| ADR-114, obligations 1 and 3 | `events.json` lists, per event, the components of the `<Event>Payload` record in component order. In 0.12.0 they are the published declared fields, and no payload byte changes. From 0.13.0 `actorId`, `eventSource` and `eventVersion` follow them. An envelope member is not an entity field: `TypeMapper` is applied to its Java component type. Its elements are `{"name":"actorId","type":"string","format":"uuid"}`, `{"name":"eventSource","type":"string"}` and `{"name":"eventVersion","type":"integer","format":"int32"}`. No element states nullability. The file's `schemaVersion` follows ADR-048 Amendment 3 item 12 as this ADR applies it. | Obligation 1 states the element shape for both kinds of component. Obligation 3 states the version rule and how a reader treats elements it does not know. |
| ADR-075 Amendment 2 | The handler publishes after the write commits. `RuntimeComponents` builds publishers and subscribers, and `RuntimeLifecycle` subscribes at boot. | Obligation 13 reuses the composition root. Obligation 17 corrects the publisher's Javadoc. |
| ADR-090 | With a tenant bound, the generated repository refuses a row that names another tenant. With none bound, it refuses a tenant-partitioned row with no owner (`TENANT_SCOPE_REQUIRED`). | Obligation 11 binds the subscription's tenant around the application method. |
| ADR-113, obligation 8 | A peer's events are not saga triggers in 0.12.0. | Kept; see "What is NOT in scope". |
| Kernel ADR-101, Rulings 1–3 | A scoped subscription receives only events with its isolation ordinal, and a tenant-serving subscriber must use `subscribeScoped`. On a brokered bus, `publish` means accepted. The outbox and Kafka fan-out are not composable at 1.0. | Obligations 11, 16 and 17. |

## Constraints measured at the pins

Kernel read at tag `v0.13.2`, SDK at tag `v0.13.3`, this repository at `origin/main` `cb7c7da7`. The
pins are `exeris-app-bom/pom.xml:71-72`. The RFC holds the full evidence; these are the facts the
obligations depend on. Paths are shortened by these prefixes:

- `K` is `exeris-kernel-community-kafka/src/main/java/eu/exeris/kernel/community/kafka`;
- `S` is `exeris-kernel-spi/src/main/java/eu/exeris/kernel/spi/events`;
- `C` is `exeris-kernel-community/src/main/java/eu/exeris/kernel/community`;
- `B` is `exeris-kernel-core/src/main/java/eu/exeris/kernel/core/events`;
- `J` is `exeris-codegen-java/src/main/java/eu/exeris/tooling/codegen/java`.

1. **Delivery resolves by ordinal.** The Kafka value frame carries `eventTypeOrdinal` at offset 32
   and no type name (`K/KafkaEventCodec.java:27`). The SPI routes on it (`S/EventBus.java:13`), and
   the bus looks up slots by it (`B/InMemoryEventBus.java:156`).
2. **A consumer consumes the topics of its registered types only** (`K/KafkaEventEngine.java:1001`).
   The topic is the spec's topic, or its name, after the deployment's prefix
   (`K/KafkaEventEngine.java:419`, `K/KafkaEventConfig.java:298`, `K/KafkaEventProvider.java:59`).
3. **Two names under one ordinal, or one name with two specs, fail registration** with
   `EX-EVENT-6003` (`K/KafkaEventRegistry.java:51,60`).
4. **This repository's ordinal is a hash** of `entity + "." + eventName`, with the entity's simple
   name (`J/kernel/KernelEventGenerator.java:269`). Two services with an entity `Order` and an event
   `OrderCreated` produce the same ordinal. The publisher registers a spec without a topic when none
   is declared (`J/kernel/KernelEventGenerator.java:276-281`); the binding then uses its name.
5. **Consumption is at-most-once by default.** The binding sets `enable.auto.commit=true` and
   `auto.offset.reset=earliest` (`K/KafkaEventEngine.java:398-399`). With manual commit, a handler
   failure ends the loop without committing the batch, and the batch is redelivered after a restart
   (`K/KafkaEventEngine.java:94-103`, `:1096`). Consumer overrides come from
   `events.kafka.consumer-properties-file` (`K/KafkaEventProvider.java:66`).
6. **No dead-letter topic and no outbox on the Kafka binding** (`K/KafkaEventEngine.java:136-138`;
   kernel `docs/adr/ADR-101-events-spi-contract-anchor.md`, Ruling 3).
7. **A scoped subscription captures the bound storage context** and refuses with `EX-EVENT-6011`
   without one (`S/EventBus.java:134,142`; `B/InMemoryEventBus.java:315,351`). A slot matches when
   its ordinal is `0` or equals the event's isolation ordinal (`B/InMemoryEventBus.java:488`).
   Isolation ordinals are assigned by each application (`S/IsolationKeySpec.java:20`). A brokered
   handler observes none of the publisher's bindings (`S/EventBus.java:50`).
8. **Under the Kafka binding no payload codec registry is bound.** The subsystem binds the slot only
   from the selected provider (`C/bootstrap/CommunityEventsSubsystem.java:209`).
   `KafkaEventProvider` (priority 50, `K/KafkaEventProvider.java:51`) keeps the empty SPI default
   (`S/EventProvider.java:121`).
9. **The JSON codec returns `null` for an empty payload and ignores unknown members.**
   `CommunityJsonEventPayloadCodec.decode` (`C/events/CommunityJsonEventPayloadCodec.java:119-125`)
   uses a default Jackson 3.3.0 mapper, whose `FAIL_ON_UNKNOWN_PROPERTIES` is `false`.
10. **The SDK carries no ordinal.** `DomainEventMetadata` at `v0.13.3` has `name`, `topic`,
    `description`, `aggregateType`, `payloadFields`, `sensitiveFields`, `trigger`, `actionName` and
    `fieldName` (`exeris-sdk-source-model/src/main/java/eu/exeris/sdk/sourcemodel/ast/
    DomainEventMetadata.java:65-77`). `@DomainEvent.processingGuarantee`, `requiresIdempotency` and
    `useOutbox` reach no metadata (`exeris-sdk-annotations/src/main/java/eu/exeris/sdk/
    annotation/DomainEvent.java:597,612,624`).
11. **The contract readers already skip `events.json`** (`exeris-codegen-core/src/main/java/eu/
    exeris/tooling/codegen/core/contract/ContractLayout.java:26`;
    `exeris-codegen-ts/src/peers/peer-contract.ts:177`).

## Context and Problem Statement

A generated service publishes its entities' events and subscribes to its own. Since ADR-048
Amendment 3, a backend publishes a contract in its jar, and a consumer generates peer types and a
peer client from it. Nothing lets a service receive a peer's events: the contract carries no
ordinal, and nothing generates a subscriber for a peer.

**The question this ADR answers:** what exeris-tooling 0.12.0 writes into a contract about events,
what it emits so that a consumer receives a declared peer's events, and what it refuses and
documents on the way.

## 🏁 The Decision

**A backend's contract gains `events.json`, which records, per event, the name, ordinal and topic it
travels under and the schema of its payload. A consumer opts in to named events of a declared peer,
and gets one generated subscriber per peer entity in that peer's package. The subscriber registers
the name, ordinal and topic that `events.json` records, decodes the payload, and calls a method the
application overrides. The ordinal rule does not change; the build refuses two events that would
share one. A decode failure is logged and dropped; an exception from the application propagates. A
tenant-partitioned event is subscribed once per tenant, by the application, inside that tenant's
context. `RuntimeComponents` gains an overridable `eventPayloadCodecRegistry()`.**

"Additive" below means output changes only for a build that has events or opts in, and no consumer
has to act.

**Concrete obligations — the contract (R1):**

1. **Content of `events.json`.** An object `{ "schemaVersion": 1, "events": [ … ] }`. One entry per
   `@DomainEvent` of every entity in the contract, sorted by the entity's qualified name
   (`packageName.entityName`), then by event name, in code-unit order. Members of an entry:
   - `entity`: the qualified name;
   - `name`: the name `KernelEventSupport.eventName` returns;
   - `ordinal`, `persistent`, `ordered`: the values of the publisher's `EventTypeSpec`;
   - `topic`: the declared topic, or `name` when none is declared (the topic the binding uses for a
     spec without one, constraints 2 and 4);
   - `contentType`: `application/json`;
   - `payload`: an array with one element per component of the publisher's `<Event>Payload` record,
     in component order (ADR-114 obligation 3). An element is `{ "name", "type", "format" }`. `type`
     and `format` are what `TypeMapper.toOpenApiType` and `toOpenApiFormat` return for the
     component's Java type: the field's type for a declared field, and the record component's type
     for an envelope member. `format` is omitted when there is none. No element states nullability.
     In 0.12.0 the components are `KernelEventGenerator.payloadFields`: `payloadFields` minus
     `sensitiveFields`. An event without a payload has an empty array;
   - `dataScope`: the entity's effective data scope (`GLOBAL`, `TENANT`, `UNIVERSE`);
   - `ownerField`: `DataScopeSupport.ownerFieldName`, omitted for `GLOBAL`.

   A sensitive field never appears. A 0.12.0 entry has no element for `actorId`, `eventSource` or
   `eventVersion`, because the 0.12.0 record has no such component (ADR-114 obligation 1). From
   0.13.0 they follow the declared fields as the elements ADR-114 obligation 3 lists:
   `{"name":"actorId","type":"string","format":"uuid"}`, `{"name":"eventSource","type":"string"}`
   and `{"name":"eventVersion","type":"integer","format":"int32"}`, each only when the record has
   that component. *Compatibility:* additive. *Test:* a `CodegenPipeline` unit test over a
   two-entity fixture asserts each member, the order, the element shape, and the absence of a
   sensitive field; R1's contract test asserts that `payload` equals the record's components. The
   0.13.0 envelope elements are held by the `events.json` test of ADR-114 obligation 3.
2. **Writer and place.** `CodegenPipeline.writeContract` writes `events.json` beside
   `cap-manifest.json` when the build declares at least one event, with the manifest's printer. A
   build without events writes no `events.json`, and its contract is byte-identical to the one
   written before this ADR. *Compatibility:* additive; a fragment under `docs/migration/0.12.0/`
   states that the jar gains the file. *Test:* writing the contract twice gives identical bytes; a
   build without events has no `events.json`; the ADR-091 invoker fixture asserts the jar entry.
3. **Version rule.** ADR-048 Amendment 3 item 12 applies to `events.json`: an added member at any
   level does not raise its `schemaVersion`; removing, renaming or retyping one does. The elements
   of an event's `payload` are not members of the file's format. They describe that event's payload,
   and no change to them raises `schemaVersion`: an element added, removed, renamed or retyped is a
   change of the producer's event, classed by the producer's own compatibility rules (ADR-114 for
   the envelope). So the envelope members enter in 0.13.0 under `schemaVersion` 1. A consumer types
   a changed payload when it is regenerated from the new contract.
   - The Java reader accepts `schemaVersion` 1 and ignores members it does not know, at every level.
     An `events.json` that is not JSON, or whose `schemaVersion` is any other value, is refused with
     `EXT-PLUG-2006`, naming the peer.
   - A 0.12.0 consumer types a `payload` element from the field of the same name in the peer's
     entity file. An element that names no field of that entity, or whose `type` or `format` differs
     from the field's, is left out of the generated payload record and listed in the subscriber's
     Javadoc. The codec ignores the member on decode (constraint 9). A 0.13.0 `actorId`,
     `eventSource` or `eventVersion` element is such an element for a consumer generated by 0.12.0.
   - A consumer generated from an older contract than the producer's running code reads the
     producer's payloads the same way: members its record lacks are ignored.

   *Compatibility:* additive. *Test:* reader unit tests for `schemaVersion` 1 and 2, for an
   `events.json` that is not JSON, for an unknown member on the file, an entry and an element, and
   for a `payload` element that names no field; a codec round trip decodes a payload with an extra
   member into a record without it.
4. **Readers.** The Java reader reads `events.json` only for a peer whose declaration lists events.
   A listed event with no `events.json` in the contract is refused with `EXT-PLUG-2006`. The TS
   reader keeps skipping the file. *Compatibility:* additive. *Test:* reader unit tests, one per
   `EXT-PLUG-2006` case of this obligation and of obligations 3 and 12; the TS reader test that
   skips the name stays green.

**Concrete obligations — resolution:**

5. **The consumer registers what `events.json` records.** For each opted event, the subscriber
   registers `new EventTypeSpec(name, ordinal, persistent, ordered, topic)` with the values of
   `events.json`. `topic` is always explicit, so the consumer's topic never depends on its own
   derivation. Where the publisher registers no topic (constraint 4), the explicit topic is the one
   its events travel under (constraint 2).
   *Compatibility:* additive. *Test:* a generator unit test asserts the emitted constant; R3 asserts
   delivery.
6. **Equal ordinals are refused at build time.** The checked set is the build's own events, every
   opted peer event, and every other event of an opted peer that shares a topic with an opted event
   of that peer. Before writing, the pipeline refuses two members with a different (origin, name)
   and one ordinal, and two members with one name and different specs. The message names both
   events, both origins and the ordinal, and says that renaming an entity or an event on one side
   changes the ordinal. Identifier: `EXT-PLUG-2009`, the next free one in the group at `origin/main`
   `cb7c7da7`; if it is taken when the pull request lands, the next free one. *Compatibility:* a new
   refusal, reachable only by a build that opts in. *Test:* pipeline unit tests for a different name
   under one ordinal, one name with a different topic, and one equal spec from two origins; a
   `docs/diagnostics.md` row.

**Concrete obligations — the subscriber (R2):**

7. **Class and package.** One `<Entity>EventSubscriber` per peer entity with at least one opted
   event, in `<basePackage>.peers.<segment>` (`PeerPackages.packageName`). For each opted event with
   at least one typed `payload` element, a nested `public record <EventName>Payload` whose
   components are those elements in order, typed as `KernelPeerTypeGenerator` types the same fields.
   A peer subscriber counts as a reference under ADR-048 Amendment 3 item 14: an entity with
   `restApi = false` that a payload component names gets its peer type. The rest of that rule, which
   ADR-112 obligation 19 keeps, does not change. `PeerModel`'s simple-name check covers the new
   class name. *Compatibility:* additive. *Test:* `KernelCodegenE2ETest` shape
   assertions; `KernelCodegenCompileTest` compiles a consumer with two peers that both declare
   `Order`, and one whose payload component names a `restApi = false` entity.
8. **Construction.** The constructor takes `(EventEngine, EventPayloadCodecRegistry)` and registers
   each opted event's spec. *Compatibility:* additive. *Test:* generator unit test.
9. **The method the application overrides.** Per opted event, `protected void on<EventName>(
   EventDescriptor descriptor, <EventName>Payload payload)`, or `on<EventName>(EventDescriptor
   descriptor)` for an event without a payload record. The default body logs at DEBUG. The
   descriptor gives the event id (`toEventUuid()`) and the aggregate id (`toStreamUuid()`).
   *Compatibility:* additive. *Test:* `KernelCodegenCompileTest` compiles an override.
10. **Dispatch.** A private handler per event closes the payload on every path. For an event with a
    payload record, it resolves the codec for the record and decodes. An empty payload, a codec that
    does not resolve, or a decode failure is logged at ERROR with the event name and event id, never
    the bytes (ADR-060), and the event is dropped. When the record has the entry's `ownerField` as a
    component, a payload whose owner differs from the subscription's isolation key is logged at
    ERROR and dropped. Otherwise the application method is called, and an exception from it
    propagates. An event without a payload record is not decoded. *Compatibility:* additive. *Test:*
    a generated test or a unit test for each branch, with a recording codec.
11. **`subscribe()` and `unsubscribe()`.** For a `GLOBAL` entry, `subscribe()` calls
    `bus().subscribe` for each opted event. For `TENANT` and `UNIVERSE`, it calls `subscribeScoped`,
    must run inside a bound storage context, keeps one subscription set per isolation key, and
    refuses a second call under the same key. The wrapper calls the application method inside
    `ScopedValue.where(KernelProviders.STORAGE_CONTEXT, captured)`. `subscribe()` throws an
    `IllegalStateException` naming the events when an opted event has a payload record and no codec
    registry was passed. `unsubscribe()` releases every set. *Compatibility:* additive. *Test:*
    generated tests against the in-memory engine for one tenant, two tenants, no bound context and a
    missing codec registry. The tenant cases subscribe from an override of
    `RuntimeComponents.decorate(HttpRouter)`.
12. **Opt-in.** `PeerDeclaration` gains `events`, a list of event names as `events.json` writes
    them. Absent or empty means no subscriber, and the consumer's output is byte-identical to a
    build without it. A name the peer's `events.json` does not carry is refused with
    `EXT-PLUG-2006`, naming the peer and the event. The `EXT-PLUG-2006` row of `docs/diagnostics.md`
    gains the cases of obligations 3, 4 and 12: an `events.json` that is not JSON or whose
    `schemaVersion` is not accepted, a listed event with no `events.json`, and a listed event the
    peer's `events.json` does not carry. *Compatibility:* additive plugin parameter, no ledger
    entry. *Test:* `GenerateMojo` unit test; an invoker fixture with one opted event; the reader
    tests of obligation 4.
13. **Composition root.** Per peer subscriber, `RuntimeComponents` gains the accessor
    `<segment>Peer<Entity>EventSubscriber()` and its factory, named by the existing rule (`"create"`
    and the accessor's name with its first letter upper-cased,
    `KernelApplicationGenerator.factoryName`). The pipeline refuses two accessors with one name.
    - `RuntimeLifecycle` subscribes a `GLOBAL` peer subscriber at boot, after the publishers and the
      own subscribers. It does not subscribe a scoped one. The application does, once per tenant, in
      an override of `RuntimeComponents.decorate(HttpRouter)`, which runs inside the boot scope
      after the own subscribers subscribe and before the router is served.
    - `RuntimeComponents` gains `releasePeerSubscribers()`, which unsubscribes each peer subscriber
      whose field is set, in reverse declaration order. `RuntimeLifecycle` calls it after the latch.
      Shutdown does not call the accessor of a scoped peer subscriber, because the accessor
      constructs on first call and construction registers event types.
    - `RuntimeComponents` gains one overridable `eventPayloadCodecRegistry()` that returns
      `KernelProviders.eventPayloadCodecRegistry().orElse(null)`. Every publisher factory and every
      peer subscriber factory reads it.

    *Compatibility:* the publisher factories of every application with payload events change text,
    not behaviour; a fragment under `docs/migration/0.12.0/` says so and shows the override. *Test:*
    `KernelCodegenE2ETest`; `KernelCodegenCompileTest`; the boot e2e test of ADR-070; a generated
    test that shuts down an application whose scoped peer subscriber was never built and asserts
    that no event type was registered.
14. **Kernel only.** Every emitted peer-event file names only `java.*`, `eu.exeris.kernel.spi.*` and
    the build's own packages. *Compatibility:* none. *Test:* a `KernelCodegenCompileTest` case
    compiled against `exeris-kernel-spi` alone, and an import assertion over the emitted files.
15. **TypeScript emits nothing for peer events.** A browser does not consume the broker. This is the
    parity statement, as ADR-048 §7 is for the types slice. *Compatibility:* none. *Test:* the TS
    reader test of obligation 4.

**Concrete obligations — what the generated code documents:**

16. **The subscriber's Javadoc** states:
    - under auto commit, consumption is at-most-once;
    - under manual commit, an exception from `on<Event>` ends the consumer loop without committing,
      every event type of the engine stops with it, and a restart redelivers the batch;
    - there is no dead-letter topic; deduplication on `descriptor.toEventUuid()` is the
      application's; no order is promised; a new consumer group reads each topic from its start;
    - `processingGuarantee`, `requiresIdempotency` and `useOutbox` do not reach the generated code,
      so the delivery stated here holds whatever they declare;
    - for a scoped subscriber: an event consumed before its tenant subscribes is not delivered, and
      under manual commit it is committed; delivery compares isolation ordinals only, so a
      `UNIVERSE` entity's events reach only the subscription whose key carries the event's own
      ordinal; both services register every tenant key with the same ordinal;
    - the `payload` elements left out of the record (obligation 3).

    *Compatibility:* additive. *Test:* `KernelCodegenE2ETest` substring assertions.
17. **The publisher's Javadoc is corrected.** It states that the event is published after the write
    commits, not in its transaction; that a crash between the two loses it; that on a brokered bus a
    return means accepted, not acknowledged; and that the Kafka binding runs no outbox. It no longer
    says that descriptors are persisted through the transactional outbox. It does not restate
    `processingGuarantee` or `useOutbox`. The generator's own Javadoc changes the same way.
    *Compatibility:* changes the text of every emitted publisher; a fragment under
    `docs/migration/0.12.0/`. *Test:* `KernelCodegenE2ETest` substring assertions.

**Concrete obligations — scaffold and delivery test:**

18. **The initializr's broker option (M6)** writes, per service: `events.kafka.group-id` set to the
    service's own name; a consumer properties file with `enable.auto.commit=false`, named by
    `events.kafka.consumer-properties-file`; the same `events.kafka.topic-prefix` for every service
    of a workspace; and a broker in the compose file. Generated code is byte-identical with and
    without the option. *Compatibility:* additive. *Test:* the M6 invoker fixture compares the
    generated trees with and without the option.
19. **Two services and a broker (R3).** An e2e test generates two services, starts a broker in a
    container, publishes an event in one, and asserts that the other's subscriber receives the
    decoded payload. A second case asserts that a tenant's event reaches only that tenant's scoped
    subscription when both services register the key with the same ordinal. The fixture overrides
    `eventPayloadCodecRegistry()` with the Community JSON codec, because the Kafka provider binds
    none (constraint 8). It runs as a CI job that is not a required check. *Compatibility:*
    test-only. *Test:* itself.

### Compatibility of each obligation

| Obligations | Class | Ledger and migration |
|---|---|---|
| 1, 2, 5, 7–11, 16 | additive | `docs/migration/0.12.0/` fragment for obligation 2 |
| 3, 4, 12 | additive | the `EXT-PLUG-2006` row of `docs/diagnostics.md` |
| 6 | a new refusal, reachable only by a build that opts in | `docs/diagnostics.md` row |
| 13 | text change of every publisher factory with a payload event, no behaviour change | `docs/migration/0.12.0/` fragment with the override |
| 14, 15 | none | — |
| 17 | text change of every emitted publisher | `docs/migration/0.12.0/` fragment |
| 18 | additive (initializr option) | — |
| 19 | test-only | — |

No obligation adds an entry to `accepted-api-changes.json`.

### What each row receives

| Row | Obligations |
|---|---|
| **R1** (#554) | 1–4 |
| **R2** (#554) | 5–17 |
| **R3** (#554) | 19 |
| **M6** (#552) | 18 |

## Consequences

### ✅ Positive Outcomes

- **[+] A consumer registers the producer's real ordinal and topic**, read from the producer's jar.
- **[+] The likely collision is a build error that names both sides**, not a boot failure or a
  misrouted event.
- **[+] A peer event reaches application code decoded, typed, released, and under its tenant's
  context.**
- **[+] The 0.13.0 envelope enters the contract without a format change**, and a 0.12.0 consumer
  keeps decoding.
- **[+] The emitted publisher stops claiming a transactional outbox that does not run.**

### ⚠️ Trade-offs

- **[-] A contract gains a derived file with its own version**, serialized by the pipeline rather
  than copied.
- **[-] Tenant subscriptions are the application's to make**, per tenant, at boot.
- **[-] At the pin, an application on the Kafka binding needs a hand-written codec override** to
  send or receive any payload.
- **[-] Under manual commit, one failing event stops consumption** for every event type of the
  engine until restart.
- **[-] The remedy for a refused collision is a rename** on one side.

### 📋 What is NOT in scope

- A replicated table of a peer's entity. SDK `v0.13.3` has no declaration for it.
- `@Projection` and `@EventHandler` (coverage decision W0-11).
- How a consumer that is not regenerated reads a payload element that was removed or retyped. The
  envelope and `eventVersion` are ADR-114's.
- A peer's events as saga triggers, and saga remote dispatch (ADR-048 §6). ADR-113 obligation 8
  keeps refusing a trigger that names another service's event after this ADR. Its message, which
  says such an event "is not a trigger before W6", does not mean W6 makes it one.
- A dead-letter topic, an outbox on the Kafka binding, and a deduplication store.
- The subscriber of a build's own events (`KernelEventHandlerGenerator`), which is unchanged.
- Peer references in `exeris-codegen-cli`.

### 🚫 Non-Goals

- A change to the ordinal formula. Records in the Kafka event log and rows of the JDBC event log
  store the ordinal.
- A subscriber that consumes every event of a declared peer.
- A tenant context built from the isolation ordinal read off the broker.
- An in-process retry of a failed handler.

### ⚠️ Risks and Assumptions

- **Risk:** two services that map different tenant keys to one isolation ordinal deliver one
  tenant's event under the other's context. Obligation 10's owner check catches it only when the
  payload carries the owner. The build cannot see either service's mapping.
- **Risk:** a different `events.kafka.topic-prefix` in the two services means nothing is consumed,
  and nothing reports it.
- **Risk:** a third producer on a shared topic can carry an ordinal the build never saw. Obligation
  6 checks only what the contracts declare.
- **Risk:** events consumed between topic subscription and a tenant's `subscribe()` are dropped, and
  under manual commit committed. A new consumer group's replay does not reach a late tenant.
- **Assumes:** the codec keeps ignoring unknown members (constraint 9). A `JsonMapperCustomizer` for
  the `EVENTS` scope that fails on them breaks obligation 3's reader rule for older consumers.
- **Assumes:** the Kafka binding keeps routing by ordinal and subscribing by registered type, as
  read at `v0.13.2`.

## Alternatives considered

The options and their evidence are in the RFC. Briefly:

- **Event data in `cap-manifest.json`, or no new file.** Lose: the first puts event data in a file
  every booting application parses; the second makes the ordinal formula an unrecorded contract
  between tooling versions.
- **The base package in the ordinal.** Loses: it changes the ordinal of every existing event.
- **Subscribe every event of a peer, or emit only the specs.** Lose: the first consumes topics
  nobody asked for; the second leaves decode, release, tenant binding and failure handling to each
  consumer.
- **Catch every application exception, or retry in-process.** Lose: the first removes the binding's
  only at-least-once mode; the second blocks the poll thread on a policy nothing declares.
- **One unscoped subscription that rebuilds the tenant, or none bound.** Lose: the first builds a
  tenant context from wire data, against kernel ADR-101; the second leaves tenant isolation of every
  write to the application.

## Cross-references

- ADR-048 (Amendments 3 and 4), ADR-114, ADR-075 (Amendment 2), ADR-070, ADR-090, ADR-113, ADR-095,
  ADR-091, ADR-060, ADR-058, ADR-015.
- Kernel: ADR-046, ADR-050, ADR-101.
- RFC-2026-12-15; `docs/0.12.0-release-plan.md` W6, R1–R3, M6; #553, #554, #552.

## Engineering Protocol

1. **This ADR.** No code. `ADR-115` is reserved in `exeris-docs/adr-index.md` first.
2. **R1.** Obligations 1–4 in one pull request.
3. **R2.** Obligations 5–17, after R1 and M2.
4. **R3 and M6.** Obligations 19 and 18, after R2 and W5 respectively.
