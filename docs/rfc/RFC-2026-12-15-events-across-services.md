---
title: "RFC-2026-12-15: How a generated service receives a peer's events"
type: rfc
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

# RFC-2026-12-15: How a generated service receives a peer's events

| Field             | Value |
|:------------------|:------|
| **Status**        | **ACCEPTED** |
| **Author(s)**     | Arkadiusz Przychocki |
| **Deciders**      | Arkadiusz Przychocki |
| **Date Opened**   | 2026-12-15 |
| **Date Closed**   | 2026-12-15 |
| **Target ADR(s)** | [ADR-115](../adr/ADR-115-a-generated-service-receives-a-declared-peers-events.md), which amends ADR-048 Amendment 3 through its Amendment 4 |
| **Affected Repos**| exeris-tooling |
| **Reviewers**     | — |

## Question

What does exeris-tooling 0.12.0 emit so that one generated service receives the domain events of
another? Six parts, each decided below:

1. What the published contract carries per event, where, and under which version rule.
2. How an incoming event resolves to a registered type, and what the build does about two events
   that share an ordinal.
3. The generated subscriber of a peer's events: class, package, overridable method, opt-in,
   composition-root wiring, TypeScript side.
4. Delivery semantics, and what the generated code does and documents on a handler failure.
5. Tenant isolation across two services.
6. What is deferred.

Row W6 of [`docs/0.12.0-release-plan.md`](../0.12.0-release-plan.md) (#553). It feeds R1 to R3
(#554) and M6 (#552).

## Context

A generated service publishes its entities' events through `<Entity>EventPublisher` and subscribes
to its own events through `<Entity>EventSubscriber` (ADR-075 Amendment 2). Since ADR-048 Amendment
3, a backend publishes a contract in its jar and a consumer generates peer types and a peer client
from it. Nothing lets a service receive a peer's events. The contract does not carry the event
ordinal a consumer must register, and nothing generates a subscriber for a peer.

The kernel pins are 0.13.2 and SDK 0.13.3. Every statement about the kernel below is read at tag
`v0.13.2` unless it names another ref. On `origin/development/1.0.0` (`dd612e99`) the events SPI
(`spi/events`), `InMemoryEventBus` and `IsolationStamp` are unchanged from `v0.13.2`. That branch
does not yet carry the 0.13.2 additions to the Kafka binding (manual-commit mode, client
configuration files, the raw record channel): `git diff v0.13.2 origin/development/1.0.0 --
exeris-kernel-community-kafka/src/main` removes them, because `v0.13.2` is a patch-line tag that is
not an ancestor of that branch.

Leaving the question open holds R1 to R3 and M6 out of 0.12.0. Picking a wrong answer has two costs
that are hard to reverse: an ordinal rule that misroutes events between services, and a tenant rule
that delivers one tenant's event under another tenant's storage context.

## Investigation

### Prior decisions this RFC rests on

| Decision | What it settles | How this RFC uses it |
|---|---|---|
| ADR-048 Amendment 3 (tooling), item 15 | `events.json` at the contract root is reserved for the per-event specification. It carries its own integer `schemaVersion`, starting at 1, and is written by `exeris:contract`. Readers that predate it skip it by name. | Part 1 fills the reserved name. |
| ADR-048 Amendment 3, items 12 and 14 | The bump rule: a member a reader can ignore does not raise `schemaVersion`. Peer types live in `<basePackage>.peers.<segment>`. | Part 1 applies item 12 to `events.json`. Part 3 places the subscriber beside the peer types. |
| ADR-075 and its Amendment 2 (tooling) | The generated handler publishes after the write commits. `RuntimeComponents` builds publishers and subscribers, and `RuntimeLifecycle` subscribes at boot. | Part 3 reuses the composition root. Part 4 states the crash window. |
| ADR-090 (tooling) | With a tenant bound, the generated repository refuses a row that names another tenant. With none bound, a row that carries its owner reaches the database and RLS decides (ADR-090 table). The generated repository refuses only a tenant-partitioned row that arrives with no owner set (`TENANT_SCOPE_REQUIRED`). | Part 5 binds the subscription's tenant around the application method. |
| ADR-113 (tooling), obligation 8 and "What is NOT in scope" | A peer's events are not saga triggers in 0.12.0. | Part 6 keeps that. |
| Kernel ADR-050 | `EventTypeSpec.topic` is the binding-agnostic routing target. The Kafka binding honours it. | Part 1 publishes the effective topic. |
| Kernel ADR-101, Ruling 1 (rules 3 to 5) | A scoped subscription delivers only events carrying the subscriber's isolation ordinal. "A tenant-serving subscriber must use `subscribeScoped`." An event published with no bound context reaches only unscoped subscribers. (`docs/adr/ADR-101-events-spi-contract-anchor.md:169-179`) | Part 5. |
| Kernel ADR-101, Ruling 2 | On a brokered bus, `publish` means accepted, not acknowledged. | Part 4. |
| Kernel ADR-101, Ruling 3 | The transactional outbox and Kafka fan-out are not composable at 1.0. Selecting the broker port is post-1.0. (`ADR-101…md:225-232`; kernel `docs/ROADMAP.md` on `origin/development/1.0.0`, "Events: Durable Emission And Cross-Node Delivery Cannot Be Had Together", "1.0 disposition: post-1.0") | Part 4. |
| Coverage plan, W0-11 | `@EventHandler` and the in-service `@Projection` wait on the behavioural corpus. | Part 6. |

No earlier tooling issue or ADR decides events across services. The closed issues of this repository
and the kernel's issues on Kafka (#516, #544, #600) decide the binding, not its use by a generator.

### Constraints

- **Generated code depends on the kernel only.** It names `eu.exeris.kernel.spi.*` types and
  `java.*`. It names no broker, no Spring, no DI container and no Jackson type. A broker appears
  only in what `exeris-initializr` writes (M6).
- **The generator stays on the `EventEngine` SPI.** A peer subscriber uses `EventEngine.registry()`,
  `EventEngine.bus()`, `EventBus.subscribe` or `subscribeScoped`, and the ADR-046 codec SPI.
- **No transactional outbox on the Kafka binding** (kernel ADR-101 Ruling 3). The Kafka engine's
  class Javadoc lists "the `KafkaEventBrokerPort`-driven outbox-orchestrator delivery path (the
  adapter exists but is not yet wired into a runtime path)" as deferred
  (`KafkaEventEngine.java:136-138`; the path is in Data gathered, item 9).
- **A consumer subscribes only to the event types in its own registry**, so a consuming service
  registers the publisher's `EventTypeSpec` (measured in Data gathered, items 3 and 4).
- **What the pin lacks is a fact about the pin.** It is not a reason to withdraw an SDK attribute.
  This RFC decides what this repository emits, refuses and reports.
- **ADR-015 determinism** holds for every new file: sorted input, no timestamp.

### Data gathered

Kernel paths are relative to `exeris-kernel` at `v0.13.2`, SDK paths to `exeris-sdk` at `v0.13.3`.
Paths are shortened by these prefixes:

- `K` is `exeris-kernel-community-kafka/src/main/java/eu/exeris/kernel/community/kafka`;
- `C` is `exeris-kernel-community/src/main/java/eu/exeris/kernel/community`;
- `B` is `exeris-kernel-core/src/main/java/eu/exeris/kernel/core/events`;
- `S` is `exeris-kernel-spi/src/main/java/eu/exeris/kernel/spi/events`;
- `J` is `exeris-codegen-java/src/main/java/eu/exeris/tooling/codegen/java`;
- `G` is `exeris-codegen-core/src/main/java/eu/exeris/tooling/codegen/core`;
- `M` is `exeris-sdk-source-model/src/main/java/eu/exeris/sdk/sourcemodel`;
- `A` is `exeris-sdk-annotations/src/main/java/eu/exeris/sdk/annotation`.

1. **The wire carries an ordinal, not a name.** The Kafka value frame is 48 header bytes and the
   payload. The header holds event id, stream id, `eventTypeOrdinal` (int, offset 32), flags and
   time (`K/KafkaEventCodec.java:20-31`). `decodeDescriptor` (`:147`) reads no type name. The only
   Exeris record header is `exeris-isolation-ordinal` (`K/KafkaIsolationHeader.java:33`).
2. **The topic is chosen by name or override, plus a prefix.** `effectiveTopic` is
   `topicFor(spec.hasTopic() ? spec.topic() : spec.name())` (`K/KafkaEventEngine.java:419-421`), and
   `topicFor` returns `topicPrefix + eventType` (`K/KafkaEventConfig.java:298`). The prefix is the
   deployment key `events.kafka.topic-prefix` (`K/KafkaEventProvider.java:59`).
3. **The consumer subscribes to the topics of registered types only.** `refreshSubscriptions` builds
   the topic set from `registry.registeredTypes()` (`K/KafkaEventEngine.java:997-1007`).
4. **Delivery resolves by ordinal.** Each record is decoded and republished on an in-process
   `InMemoryEventBus` (`K/KafkaEventEngine.java:1072-1107`). That bus keeps subscribers in a map
   from ordinal to slots (`B/InMemoryEventBus.java:97-98`). `subscribe` turns the name into an
   ordinal through the local registry once (`:296`) and refuses an unregistered name. `publish`
   looks up slots by `descriptor.eventTypeOrdinal()` (`:156`) and closes the payload when no slot
   matches (`:161-163`). The SPI states the same: "Routing uses
   `EventDescriptor#eventTypeOrdinal()`" (`S/EventBus.java:13`). The Community in-process engine
   composes the same `InMemoryEventBus` and a registry with the same conflict rules
   (`C/events/CommunityEventEngine.java:34-38`, `CommunityEventRegistry.java:50-63`). The type name
   is used only on the subscriber's own side, to find the ordinal and to derive a topic.
5. **Ordinals are caller-assigned and unique per registry.** "Ordinals are caller-defined"
   (`EventRegistry.java:20`). Registering a second name under a claimed ordinal, or a name with
   different settings, throws `EX-EVENT-6003` (`K/KafkaEventRegistry.java:47-60`).
6. **This repository assigns the ordinal by hash.** The publisher's ordinal is `(entity + "." +
   eventName).hashCode() & 0x7FFFFFFF` (`J/kernel/KernelEventGenerator.java:269`). Two services that
   both declare an entity `Order` with an event `OrderCreated` produce the same name and the same
   ordinal.
7. **What two equal ordinals do, case by case**, from items 3 to 5:
   - *Both types registered in one consumer, different names:* the second `register` throws
     `EX-EVENT-6003` at boot.
   - *Same name and ordinal, different topic:* the same, because the specs differ.
   - *Same name, ordinal and topic:* the second registration is idempotent. The two types are one
     type on the wire, and each service's subscriber receives the other's events.
   - *A type the consumer did not register arrives on a topic it consumes,* because the producer put
     several event types on one topic: with an unknown ordinal the payload is closed and the event
     is gone. With an ordinal the consumer registered for another type, the event is handed to that
     type's handlers with a payload of the wrong shape.
8. **Consumption is at-most-once by default.** The binding sets `enable.auto.commit=true`
   (`K/KafkaEventEngine.java:398`). Its Javadoc: auto mode "is at-most-once on the consume side: a
   handler that fails after the record was handed over loses it" (`:96-99`). Manual mode is chosen
   when the consumer properties set `enable.auto.commit=false`, through
   `events.kafka.consumer-properties-file` (`K/KafkaEventProvider.java:66`). In manual mode each
   record goes through `publishAndAwait` on the poll thread (`K/KafkaEventEngine.java:1096`). A
   handler failure ends the loop without committing the batch (`:101-103`). The loop records the
   failure (`loopFailure()`, `onLoopFailure`, `:318-333`) and nothing in the binding restarts it.
   The uncommitted batch is redelivered after a restart: "any failure ends the loop without
   committing that batch … so the batch is redelivered" (`:101-102`). A new consumer group starts at
   the beginning of each topic: the binding sets `auto.offset.reset=earliest` (`:399`).
9. **No dead-letter topic.** "DLQ rebalance handling … remain deferred to a follow-up"
   (`K/KafkaEventEngine.java:136-138`).
10. **Handlers run without the publisher's bindings.** "A brokered bus's handlers observe none of
    the publisher's bindings" (`EventBus.java:50`). In auto mode each handler runs on a new virtual
    thread (`InMemoryEventBus.java:185`), which inherits no `ScopedValue`. In manual mode it runs on
    the consumer loop thread.
11. **A scoped subscription captures the caller's bound context.** `subscribeScoped` reads
    `STORAGE_CONTEXT` at the call and refuses with `EX-EVENT-6011` when none is bound or the key is
    not registered (`EventBus.java:123-144`; `InMemoryEventBus.java:315-362`). A slot matches when
    its ordinal is `0` (unscoped) or equals the event's isolation ordinal
    (`InMemoryEventBus.java:488`). Only the isolation ordinal is compared: a UNIVERSE shared scope
    does not widen delivery.
12. **Isolation ordinals are application-assigned per engine.** `IsolationKeySpec`'s ordinal is "the
    positive ordinal the application assigns to this key" (`IsolationKeySpec.java:20`). The
    publisher's ordinal is stamped from its own bound context and its own registry
    (`B/isolation/IsolationStamp.java:56`). The consumer compares it with its own registry's ordinal
    for its own bound key. Nothing carries the key string across the broker. This repository's
    MIGRATION guide already asks every application with a `TENANT` entity that publishes to register
    its tenant keys at boot, in an override of `RuntimeComponents.decorate(HttpRouter)`, which runs
    inside the boot scope (exeris-tooling `docs/MIGRATION-0.x-to-1.0.md:3954-3967`).
13. **Under the Kafka binding no payload codec registry is bound.** The events subsystem binds
    `EVENT_PAYLOAD_CODEC_REGISTRY` only from the selected provider's `eventPayloadCodecRegistry()`
    (`C/bootstrap/CommunityEventsSubsystem.java:209-210`). The Community provider returns one
    (`CommunityEventProvider.java:110`). `KafkaEventProvider` does not override the SPI default,
    which is empty (`EventProvider.java:121`), and it wins selection at priority 50
    (`K/KafkaEventProvider.java:51`). The same holds on `origin/development/1.0.0`. The generated
    `RuntimeComponents` passes `KernelProviders.eventPayloadCodecRegistry().orElse(null)` to a
    payload-bearing publisher (`J/kernel/KernelApplicationGenerator.java:1036`), which then
    publishes `EventPayload.empty()` with a DEBUG line. So today a generated application on the
    Kafka binding publishes every payload empty.
14. **The JSON codec ignores unknown members.** `CommunityJsonEventPayloadCodec.decode` calls
    `mapper.readValue` (`CommunityJsonEventPayloadCodec.java:125`) and returns `null` for an empty
    payload (`:119-121`). The events mapper is the bare Jackson default when no
    `JsonMapperCustomizer` is registered (`CommunityEventProvider.java:28-44`). In
    `jackson-databind` 3.3.0, the version the kernel BOM manages, `FAIL_ON_UNKNOWN_PROPERTIES` is
    constructed with default `false` (`DeserializationFeature.class`, read with `javap`). A consumer
    record that lacks a field the producer added therefore decodes.
15. **The emitted publisher's Javadoc is wrong on both bindings.** It says descriptors "carry
    `FLAG_PERSISTENT` so the SPI persists them via the transactional outbox transparently"
    (`KernelEventGenerator.java:156-157`). The publish runs after the commit (ADR-075), and on the
    Kafka binding no outbox runs at all (Constraints).
16. **Today's subscriber resolves by name and does not decode.** `<Entity>EventSubscriber` calls
    `bus().subscribe(name, this::handle<Event>)` (`KernelEventHandlerGenerator.java:166`) and hands
    the raw `EventPayload` to the override.
17. **The contract reader already skips `events.json`.** `ContractLayout.EVENTS`
    (`G/contract/ContractLayout.java:26`) is excluded from the entity family, and so is the name in
    `exeris-codegen-ts/src/peers/peer-contract.ts:177`.
18. **The SDK carries what a contract needs.** `DomainEventMetadata` at SDK `v0.13.3` carries
    `name`, `topic`, `payloadFields` and `sensitiveFields` (`M/ast/DomainEventMetadata.java:65-77`).
    It carries no ordinal. `@DomainEvent.topic()` has no default.
19. **Five `@DomainEvent` attributes reach no metadata.** At SDK `v0.13.3`, `@DomainEvent` declares
    `version() default 1`, `consumers()`, `requiresIdempotency() default true`,
    `processingGuarantee() default AT_LEAST_ONCE` and `useOutbox() default true`
    (`A/DomainEvent.java:109,581,597,612,624`). None of them is a component of `DomainEventMetadata`
    (`:65-77`), so no generator can read them. The coverage plan lists the delivery and outbox
    attributes among the elements filed for withdrawal (exeris-sdk#278,
    `docs/1.0.0-annotation-coverage-plan.md:254-263`).
20. **Where the event ordinal is stored.** The Kafka frame carries it (`K/KafkaEventCodec.java:28`),
    and so does every record of the Kafka event log. The JDBC event log stores it in
    `exeris_event_log.event_type_ordinal` (`exeris-kernel-community/src/main/resources/db/migration/
    V0.10.0__create_event_log.sql:22`). The JDBC outbox stores the type name
    (`V0.5.0__create_outbox.sql:6`; `CommunityJdbcEventStore.java:85` binds `event.eventType()` as a
    string). Kernel ADR-101 adds only an `isolation_ordinal` column to it (`ADR-101…md:189-190`).

### Spike outcomes

None. Every fact above is read from source at the pins.

## Options Considered

### Part 1 — what the contract carries

**Option 1A: `events.json` at the contract root.** One entry per event of every entity in the
contract, with the values the producer's publisher actually registers. Its own integer
`schemaVersion`, starting at 1 (ADR-048 Amendment 3 item 15).

- Pros: the consumer registers the producer's ordinal and topic as written, not as recomputed. A
  rule change in a later tooling version cannot split the two sides. One file, read only by a
  consumer that subscribes. Readers of today skip it (item 17).
- Cons: a derived file, not a byte copy, so it is serialized by the pipeline and needs its own
  determinism test.

**Option 1B: an `events` member in `cap-manifest.json`.** Allowed by the bump rule (item 12).

- Pros: no new file.
- Cons: the manifest describes the capability graph, and the SDK composition runtime reads it at
  boot. Event data there grows a file every booting application parses. Amendment 3 already reserved
  another place.

**Option 1C: nothing new; the consumer derives everything from the entity files.** `payloadFields`
and `topic` are there already (item 18). The consumer recomputes the name and the ordinal.

- Pros: no new artifact.
- Cons: the ordinal formula becomes a cross-version contract between two tooling releases that
  nothing records. A consumer built with a later formula misroutes silently (item 7).

### Part 2 — resolution and equal ordinals

Resolution is a fact, not a choice: by ordinal (items 1 to 4). The choice is what the build does
about item 7.

**Option 2A: keep the ordinal formula, and refuse a collision at build time.** The consumer's build
knows its own events and every event in each subscribed peer's `events.json`. It refuses two
distinct events that share an ordinal, or one name with two specs.

- Pros: no change to any producer's wire identity. The common collision (same entity and event name
  in two services) becomes a build error naming both sides, not a boot failure or a misroute.
- Cons: the remedy is a rename on one side.

**Option 2B: put the build's base package into the hash.** Ordinals of two services stop colliding
in practice.

- Pros: renames are not needed.
- Cons: it changes the ordinal of every existing event. Records already on a topic, the Kafka event
  log among them, and rows of the JDBC event log store the ordinal (item 20). They stop routing
  after an upgrade. It is a breaking wire change and still needs 2A's check, since a hash can
  collide. The JDBC outbox is not affected: it stores the type name, and its relay maps the name to
  an ordinal through the local registry (`C/events/
  CommunityJdbcOutboxEventStoreAdapter.java:212,225-231`).

### Part 3 — the generated subscriber

**Option 3A: one `<Entity>EventSubscriber` per peer entity, in the peer's package, opted in per
event by the consumer's peer declaration.** It decodes into payload records beside the peer types
and calls an overridable method per event.

- Pros: the peer's vocabulary stays in the peer's namespace (ADR-048 §3). The consumer names exactly
  the events it wants, so no unrequested topic is consumed (item 3). Override follows ADR-070.
- Cons: one more configuration element.

**Option 3B: subscribe every event of every declared peer.**

- Pros: no configuration.
- Cons: declaring a peer for its client then consumes all its topics. Every unwanted event is
  decoded, dropped and committed. The ordinal check covers events the consumer never wanted.

**Option 3C: no subscriber; generate only the `EventTypeSpec` constants.**

- Pros: smallest change.
- Cons: every consumer hand-writes decode, payload release, tenant binding and failure handling.
  That is the code R2 exists to generate.

### Part 4 — a handler failure

**Option 4A: a decode failure is logged and dropped; an application failure propagates.**

- Pros: a payload that cannot be decoded will never decode, so retrying it would stop the consumer
  for good. An application failure under manual commit keeps the binding's at-least-once: the batch
  is redelivered after a restart.
- Cons: under manual commit one failing event stops consumption for every type of the engine until
  restart (item 8). Under auto commit the failure is lost anyway (item 10).

**Option 4B: catch everything, log, return.**

- Pros: consumption never stops.
- Cons: manual commit becomes at-most-once too, so the deployment cannot choose at-least-once for
  generated subscribers at all.

**Option 4C: retry in-process N times, then drop.**

- Pros: rides over a transient failure.
- Cons: blocks the poll thread under manual commit, which risks a consumer-group rebalance. No SDK
  attribute declares a retry count. `@DomainEvent.processingGuarantee` declares a guarantee, but it
  reaches no metadata (item 19) and nothing in the kernel enforces it.

### Part 5 — tenant isolation

**Option 5A: a scoped subscription per tenant.** For a TENANT or UNIVERSE entity, `subscribe()`
calls `subscribeScoped` and must run inside a tenant's bound storage context. The application calls
it once per tenant. The generated wrapper rebinds the captured context around the application
method.

- Pros: the kernel's rule, "a tenant-serving subscriber must use `subscribeScoped`" (ADR-101). The
  generated repository then stamps and checks the tenant as on a request (ADR-090).
- Cons: one slot per tenant per event type. Each publication scans those slots
  (`InMemoryEventBus.java:368-376`). An event consumed before its tenant is subscribed reaches no
  slot and is dropped (item 4).

**Option 5B: one unscoped subscription, routed by the generated code.** The wrapper maps the event's
isolation ordinal back to a key through `isolationRegistry().registeredKeys()` and builds a storage
context for it.

- Pros: one slot. No window per tenant.
- Cons: against ADR-101's consumer rule. Generated code builds a tenant context from a number read
  off the broker. That is the forgery the kernel's stamp exists to prevent on the publish side.

**Option 5C: unscoped, and bind nothing.**

- Pros: simplest.
- Cons: every tenant's event reaches one handler with no tenant bound. A tenant-partitioned row that
  arrives with no owner set is refused by the generated repository (`TENANT_SCOPE_REQUIRED`,
  `J/kernel/KernelRepositoryGenerator.java:563-569`). A row that carries its owner reaches the
  database's row-level security unchanged (ADR-090). Either way, tenant isolation rests on the
  application, which rebuilds the context by hand.

### Part 6 — what is deferred

**Option 6A: defer a replicated table, `@Projection`, `@EventHandler` and non-additive evolution.**

- Pros: each needs a decision this RFC cannot take: a declaration the SDK does not carry, the W0-11
  corpus, or the envelope version of W7.
- Cons: a consumer that wants a local copy hand-writes it on the generated subscriber.

**Option 6B: emit a replicated table now.**

- Cons: the SDK has no declaration for it. Without an outbox (Ruling 3) and with at-most-once
  consumption by default (item 8), a generated replica diverges silently from its source.

### Option 0 (do nothing)

R1 to R3 and M6 leave 0.12.0. Consumers keep hand-writing ordinals they have no published source
for, and every generated application on the Kafka binding keeps publishing empty payloads with only
a DEBUG line (item 13).

## Recommendation

**Publish `events.json` (1A), keep the ordinal rule and refuse collisions at build time (2A), emit
an opt-in peer subscriber in the peer's package (3A), drop what cannot decode and propagate what the
application throws (4A), subscribe tenant-partitioned events scoped per tenant (5A), and defer the
rest (6A).**

1A records what the producer actually registered, so no formula becomes a silent cross-version
contract. 2A costs a rename in the rare case and changes no wire identity. 3A keeps the peer's types
namespaced and consumes only what was asked for. 4A keeps the binding's own at-least-once mode
usable and documents its cost. 5A follows the kernel's consumer rule instead of rebuilding tenant
contexts from wire data.

The residual risks are listed below. Two of them sit in the deployment, not in generated code: equal
isolation ordinals and an equal topic prefix in both services.

### Obligations

Each obligation names its compatibility class and the test that holds it. "Additive" means output
changes only for a build that opts in or that has events, and no consumer has to act.

**Contract (R1)**

1. **`events.json` content.** An object `{ "schemaVersion": 1, "events": [ … ] }`. One entry per
   `@DomainEvent` of every entity in the contract, sorted by entity qualified name
   (`packageName.entityName`), then by event name, in code-unit order. Members of an entry:
   - `entity`: the qualified name;
   - `name`: the normalised name `KernelEventSupport.eventName` returns;
   - `ordinal`, `persistent`, `ordered`: the values of the publisher's `EventTypeSpec`;
   - `topic`: the declared topic, or `name` when none is declared, which is what `effectiveTopic`
     resolves before the prefix;
   - `contentType`: `application/json`, the content type the publisher encodes with;
   - `payloadFields`: the names the publisher's payload record carries, in its order
     (`KernelEventGenerator.payloadFields`: `payloadFields` minus `sensitiveFields`), empty for an
     event without a payload. Types are read by name from the entity file in the same contract;
   - `dataScope`: the entity's effective data scope (`GLOBAL`, `TENANT`, `UNIVERSE`);
   - `ownerField`: `DataScopeSupport.ownerFieldName`, omitted for `GLOBAL`.

   A redacted field never appears. The fields W7 adds to every payload enter as a member of each
   entry once that ADR is accepted. R1 waits on W7 for that reason. *Compatibility:* additive.
   *Test:* a `CodegenPipeline` unit test over a two-entity fixture asserts each member, the order,
   and the absence of a sensitive field.
2. **Writer and place.** `CodegenPipeline.writeContract` writes `events.json` beside
   `cap-manifest.json` when the build declares at least one event, with the manifest's printer. A
   build without events writes no `events.json`, so its contract is byte-identical to today's.
   *Compatibility:* additive; a fragment under `docs/migration/0.12.0/` states that the jar gains
   the file. *Test:* writing the contract twice gives identical bytes; a build without events has no
   `events.json`; the ADR-091 invoker fixture asserts the jar entry.
3. **Version rule.** Amendment 3 item 12 applies to `events.json`: an added member does not raise
   its `schemaVersion`; removing, renaming or retyping one does. The Java reader accepts
   `schemaVersion` 1 and ignores unknown members. Any other value is refused with `EXT-PLUG-2006`,
   naming the peer. *Compatibility:* additive. *Test:* reader unit tests for 1, for 2, and for an
   unknown member.
4. **Readers.** The Java reader reads `events.json` only for a peer whose declaration lists events.
   A listed event with no `events.json` in the contract is refused with `EXT-PLUG-2006`. The TS
   reader keeps skipping the file (item 17). *Compatibility:* additive. *Test:* reader unit tests;
   the existing TS reader test that skips the name stays green.

**Resolution**

5. **The consumer registers the publisher's spec.** The subscriber registers, for each opted event,
   `new EventTypeSpec(name, ordinal, persistent, ordered, topic)` from `events.json`. `topic` is
   always explicit, so the consumer's topic never depends on its own derivation. *Compatibility:*
   additive. *Test:* a generator unit test asserts the emitted constant; R3 asserts delivery.
6. **Equal ordinals are refused at build time.** The set checked is: the build's own events, every
   opted peer event, and every other event of an opted peer that shares a topic with an opted event
   of that peer. The pipeline refuses, before writing, two members with different (origin, name) and
   one ordinal, and two members with one name and different specs. The message names both events,
   both origins and the ordinal, and says that renaming an entity or event on one side changes the
   ordinal. Identifier: `EXT-PLUG-2009` (next free in the group; if taken when the pull request
   lands, the next free one). *Compatibility:* a new refusal, reachable only by a build that opts
   in. *Test:* pipeline unit tests for each case of item 7; a `docs/diagnostics.md` row.

**Subscriber (R2)**

7. **Class and package.** One `<Entity>EventSubscriber` per peer entity with at least one opted
   event, in `<basePackage>.peers.<segment>` (`PeerPackages.packageName`). For each opted event with
   a payload, a nested `public record <EventName>Payload` whose components are the entry's
   `payloadFields`, typed as `KernelPeerTypeGenerator` types the same fields. A peer subscriber
   counts as a reference under ADR-048 Amendment 3 item 14: an entity with `restApi = false` that a
   payload field names gets its peer type, as it does when a peer client references it.
   `PeerModel`'s simple-name check covers the new class name. *Compatibility:* additive. *Test:*
   `KernelCodegenE2ETest` shape assertions; `KernelCodegenCompileTest` compiles a consumer with two
   peers that both declare `Order`, and one whose payload field names a `restApi = false` entity.
8. **Construction.** The constructor takes `(EventEngine, EventPayloadCodecRegistry)` and registers
   each opted event's spec, as the publisher does. *Compatibility:* additive. *Test:* generator unit
   test.
9. **The method the application overrides.** Per opted event, `protected void on<EventName>(
   EventDescriptor descriptor, <EventName>Payload payload)`, or `on<EventName>(EventDescriptor
   descriptor)` for an event without a payload. The default body logs at DEBUG. The descriptor gives
   the event id (`toEventUuid()`) and the aggregate id (`toStreamUuid()`). *Compatibility:*
   additive. *Test:* `KernelCodegenCompileTest` compiles an override.
10. **Dispatch.** A private handler per event closes the payload on every path. It resolves the
    codec for the payload record and decodes it. An empty payload, a codec that does not resolve, or
    a decode failure is logged at ERROR with the event name and event id, never the bytes (ADR-060),
    and the event is dropped. For an entry whose `payloadFields` name its `ownerField`, a payload
    whose owner differs from the subscription's isolation key is logged at ERROR and dropped.
    Otherwise the application method is called. *Compatibility:* additive. *Test:* a generated-test
    or unit test for each branch, with a recording codec.
11. **`subscribe()` and `unsubscribe()`.** For a `GLOBAL` entry, `subscribe()` calls
    `bus().subscribe` for each opted event. For `TENANT` and `UNIVERSE`, it calls `subscribeScoped`,
    must run inside a bound storage context, keeps one subscription set per isolation key, and
    refuses a second call under the same key. The wrapper calls the application method inside
    `ScopedValue.where(KernelProviders.STORAGE_CONTEXT, captured)`. `subscribe()` refuses with an
    `IllegalStateException` that names the events when an opted event has a payload and no codec
    registry was passed. `unsubscribe()` releases every set. *Compatibility:* additive. *Test:*
    generated tests against the in-memory engine for one tenant, two tenants, no bound context, and
    a missing codec registry. The tenant cases subscribe from an override of
    `RuntimeComponents.decorate(HttpRouter)`, the seam obligation 13 names.
12. **Opt-in.** `PeerDeclaration` gains `events`, a list of normalised event names. Absent or empty
    means no subscriber, and the consumer's output is byte-identical to a build without it. A name
    that the peer's `events.json` does not carry is a refused peer contract: `EXT-PLUG-2006`, naming
    the peer and the event (see "What the target ADR amends"). *Compatibility:* additive plugin
    parameter, no ledger entry. *Test:* `GenerateMojo` unit test; an invoker fixture with one opted
    event.
13. **Composition root.** `RuntimeComponents` gains, per peer subscriber, a factory
    `create<Segment>Peer<Entity>EventSubscriber()` with the accessor's name lowercased at the first
    letter. The pipeline refuses two accessors with the same name. `RuntimeLifecycle` subscribes a
    `GLOBAL` peer subscriber at boot, after the publishers and the own subscribers. It does not
    subscribe a scoped one. The application does, once per tenant, in an override of
    `RuntimeComponents.decorate(HttpRouter)`. That method runs inside the boot scope, after
    `subscribe()` of the own subscribers and before the router is served, and it is where this
    repository's MIGRATION guide already registers tenant keys (item 12). The generated
    `RuntimeLifecycle.run()` gives application code no other slot. Shutdown does not call the
    memoised accessor of a scoped peer subscriber: the accessor constructs on first call, and
    construction registers the event types, which would subscribe their topics on the way out.
    Instead `RuntimeComponents` gains `releasePeerSubscribers()`, which unsubscribes each peer
    subscriber whose field is set, in reverse declaration order, and `RuntimeLifecycle` calls it
    after the latch. `RuntimeComponents` also gains one overridable `eventPayloadCodecRegistry()`
    that returns `KernelProviders.eventPayloadCodecRegistry().orElse(null)`, and every publisher and
    peer subscriber factory reads it. *Compatibility:* the publisher factories of every application
    with payload events change text, not behaviour; a fragment under `docs/migration/0.12.0/` says
    so and shows the override. *Test:* `KernelCodegenE2ETest`; `KernelCodegenCompileTest`; the boot
    e2e test of ADR-070; a generated test that shuts down an application whose scoped peer
    subscriber was never built and asserts that no event type was registered.
14. **Kernel only.** Every emitted peer-event file names only `java.*`, `eu.exeris.kernel.spi.*` and
    the build's own packages. *Compatibility:* none. *Test:* a `KernelCodegenCompileTest` case
    compiled against `exeris-kernel-spi` alone, and an import assertion over the emitted files.
15. **TypeScript emits nothing for peer events.** A browser does not consume the broker. The ADR
    states this as the parity statement (ADR-048 §7 is the precedent). *Compatibility:* none.
    *Test:* the TS reader test of obligation 4.

**What the generated code documents**

16. **The subscriber's Javadoc** states: under auto commit, consumption is at-most-once; under
    manual commit, an exception from `on<Event>` ends the consumer loop without committing, every
    event type of the engine stops with it, and a restart redelivers the batch; there is no
    dead-letter topic; deduplication on `descriptor.toEventUuid()` is the application's; no order is
    promised. A new consumer group reads each topic from its start (`auto.offset.reset=earliest`,
    item 8). The declared `@DomainEvent` attributes `processingGuarantee`, `requiresIdempotency` and
    `useOutbox` do not reach the generated code, so the delivery stated here holds whatever they
    declare (item 19). For a scoped subscriber: an event consumed before its tenant is subscribed is
    not delivered, and under manual commit it is committed; delivery compares isolation ordinals
    only, so a `UNIVERSE` entity's events reach only the subscription whose key carries the event's
    own ordinal, never a wider shared scope (item 11); both services register every tenant key with
    the same ordinal. *Compatibility:* additive. *Test:* `KernelCodegenE2ETest` substring
    assertions.
17. **The publisher's Javadoc is corrected** (item 15): the event is published after the write
    commits, not in its transaction; a crash between the two loses it; on a brokered bus a return
    means accepted, not acknowledged; the Kafka binding runs no outbox. It does not restate the
    declared `processingGuarantee` or `useOutbox`, which reach no metadata (item 19). The
    generator's own Javadoc changes the same way. *Compatibility:* changes the text of every emitted
    publisher; a fragment under `docs/migration/0.12.0/`. *Test:* `KernelCodegenE2ETest` substring
    assertions.

**Scaffold (M6)**

18. **The initializr's broker option** writes, per service: `events.kafka.group-id` set to the
    service's own name; a consumer properties file with `enable.auto.commit=false` named by
    `events.kafka.consumer-properties-file`; the same `events.kafka.topic-prefix` for every service
    of a workspace; and a broker in the compose file. Generated code is byte-identical with and
    without the option. *Compatibility:* additive. *Test:* the M6 invoker fixture compares generated
    trees with and without the option.

## Testing

- Unit and generator tests per obligation, as listed.
- `KernelCodegenE2ETest` and `KernelCodegenCompileTest` for every emitted shape.
- Determinism: `writeContract` twice gives identical bytes, and a regeneration twice gives an empty
  diff.
- **R3:** an e2e test generates two services, starts a broker in a container, publishes an event in
  one, and asserts the other's subscriber receives the decoded payload. It runs as a CI job that is
  not a required check. Because the Kafka provider binds no codec registry at the pin (item 13), the
  fixture overrides `eventPayloadCodecRegistry()` with the Community JSON codec in hand-written
  application code. A second case asserts that a tenant's event reaches only that tenant's scoped
  subscription when both services register the same key with the same ordinal.
- What cannot be tested here: a mismatch of isolation ordinals or topic prefixes between two
  deployments. Both are runtime configuration that the build does not see.

### Why not the alternatives?

- **1B** puts event data into the file every booting application parses, against Amendment 3's
  reservation.
- **1C** turns the ordinal formula into an unrecorded contract between two tooling versions.
- **2B** changes every existing ordinal, which breaks records in the Kafka event log and rows in the
  JDBC event log.
- **3B** consumes topics nobody asked for. **3C** leaves the code R2 exists to generate to each
  consumer.
- **4B** removes the binding's only at-least-once mode. **4C** blocks the poll thread on a retry
  policy nothing declares.
- **5B** builds tenant contexts from wire data against ADR-101's consumer rule. **5C** leaves tenant
  isolation of every write to the application.
- **6B** needs a declaration the SDK lacks, and a replica without an outbox diverges silently.

### Risks of the recommendation

- **Equal isolation ordinals are a deployment duty.** If service A maps tenant X to ordinal 2 and
  service B maps tenant Y to 2, B's scoped subscription for Y receives X's events and runs them
  under Y's context (items 11 and 12). Obligation 10's owner check catches it only when the payload
  carries the owner. The subscriber's Javadoc and the MIGRATION fragment state the rule: both
  services register every tenant key with the same ordinal.
- **The topic prefix must match** (item 2). M6 writes one prefix per workspace. A hand-configured
  deployment can differ, and then nothing is consumed and nothing reports it.
- **A shared topic with a third producer** can carry an ordinal the build never saw. Obligation 6
  checks only what the contracts declare.
- **Manual commit turns one failing event into a stopped consumer** for every event type of the
  engine (item 8). Obligation 16 documents it. The binding's failure listener is a
  `KafkaEventEngine` method, not SPI, so generated code cannot observe it.
- **No codec registry under Kafka at the pin** (item 13). Until the application overrides
  `eventPayloadCodecRegistry()`, a payload-bearing peer subscriber refuses to subscribe, and the
  producer still publishes empty payloads.
- **The window before scoped subscriptions.** Events consumed between topic subscription and a
  tenant's `subscribe()` are dropped and, under manual commit, committed (item 4). A new consumer
  group, which M6 writes once per service, starts at the beginning of each topic
  (`auto.offset.reset=earliest`, item 8). Under 5A, every record of that replay consumed before its
  tenant subscribes is dropped and committed, so the replay does not reach a late tenant.
- **Declared attributes the build does not read** (item 19). `@DomainEvent` declares
  `processingGuarantee() default AT_LEAST_ONCE`, while the generated Javadoc states at-most-once
  under auto commit. This is a known gap. Obligation 16 names it in the Javadoc, and the coverage
  plan's withdrawal list (exeris-sdk#278) tracks the attributes.

## Consequences

- **[+]** A consumer registers the producer's real ordinal and topic, read from the producer's jar.
- **[+]** The most likely collision becomes a build error that names both sides.
- **[+]** A peer event reaches application code decoded, typed, released, and under its tenant's
  context.
- **[+]** The emitted publisher stops claiming a transactional outbox that does not run.
- **[-]** A contract gains a derived file with its own version.
- **[-]** Tenant subscriptions are the application's to make, per tenant, at boot.
- **[-]** At the pin, an application on the Kafka binding needs a hand-written codec override to
  send or receive any payload.

### What the target ADR amends in ADR-048

The target ADR amends ADR-048 Amendment 3 in three places, as a dated amendment:

- **Item 10 (Readers).** The list of files read by name grows from "`cap-manifest.json`,
  `enum_*.json` and entity files only" to include `events.json`, read only for a peer whose
  declaration lists events (obligation 4).
- **Item 14 (What M2 generates).** A peer event subscriber counts as a reference for an entity with
  `restApi = false` (obligation 7).
- **Item 16 (Diagnostic identifiers).** `EXT-PLUG-2006` also covers an `events.json` whose
  `schemaVersion` the reader does not accept, a listed event with no `events.json` in the contract,
  and a listed event the peer's `events.json` does not carry (obligations 3, 4 and 12).

Item 15 reserved the name `events.json`. The target ADR fills it. The new identifier for equal
ordinals (obligation 6) is a separate meaning, so it gets its own row (ADR-095).

### What is NOT in scope

- **A replicated table of a peer's entity.** It needs an SDK declaration, filed once this RFC is
  accepted (plan, "Upstream asks").
- **`@Projection` and `@EventHandler`:** coverage decision W0-11.
- **Schema evolution beyond additive fields.** The payload version belongs to W7 (JA12), and the
  `compatibility` check to the AsyncAPI row J6 of the coverage plan (0.13.0).
- **A peer's events as saga triggers, and saga remote dispatch:** ADR-113 obligation 8, ADR-048 §6.
- **A dead-letter topic, an outbox on the Kafka binding, and a deduplication store.**
- **The subscriber of a build's own events** (`KernelEventHandlerGenerator`) is unchanged.
- **Peer references in `exeris-codegen-cli`** (ADR-048 Amendment 3, not in scope there either).

## Decision Record

| Field                | Value |
|:---------------------|:------|
| **Outcome**          | ACCEPTED: the recommendations 1A, 2A, 3A, 4A, 5A and 6A, with the overridable `eventPayloadCodecRegistry()` in the generated `RuntimeComponents` |
| **Date**             | 2026-12-15 |
| **Resulting ADR(s)** | [ADR-115](../adr/ADR-115-a-generated-service-receives-a-declared-peers-events.md); [ADR-048 Amendment 4](../adr/ADR-048-cross-app-contract-mesh.md#amendment-4--a-peers-eventsjson-is-read-and-a-peer-event-subscriber-is-a-reference-2026-12-15) |
| **Notes**            | The ADR states the payload of an `events.json` entry as the components of the `<Event>Payload` record (ADR-114 obligation 3): an array of `{ name, type, format }` elements in component order, under `schemaVersion` 1. R1 does not wait on W7: it lands in 0.12.0 with the declared fields, and the envelope elements join the same array in 0.13.0 (ADR-114 rows JA12 and SA6). It adds the R3 delivery test as obligation 19. |

## Open questions / follow-ups

Tracked items in other repositories. None of them gates the obligations above.

- **exeris-kernel:** `KafkaEventProvider` returns no `EventPayloadCodecRegistry` at `v0.13.2` and at
  `origin/development/1.0.0` `dd612e99` (item 13). Until a release binds one, obligation 13's
  override is how an application gets a codec under Kafka.
- **exeris-kernel:** the 0.13.2 additions to the Kafka binding are not on `origin/development/1.0.0`
  at `dd612e99`. The manual-commit mode that obligation 18 configures depends on them reaching the
  1.0 line.
- **exeris-kernel:** an outbox on the Kafka binding (ADR-101 Ruling 3, post-1.0) and a dead-letter
  topic (`KafkaEventEngine` Javadoc, deferred).
- **exeris-sdk:** a declaration for a replicated copy of a peer's entity, filed after acceptance.
- **exeris-tooling:** W7 (#555, ADR-114) fixes the envelope members. R1 lists the declared fields in
  0.12.0; the envelope elements join each `payload` array in 0.13.0.
- **exeris-tooling:** `docs/0.12.0-release-plan.md:199` lists "how a Kafka consumer resolves an
  incoming event to a registered type (W6)" under the kernel's upstream asks. Items 1 to 4 settle it
  from `v0.13.2`, and the line is dropped with ADR-115.
