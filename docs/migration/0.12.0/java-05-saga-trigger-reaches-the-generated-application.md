---
title: "0.12.0 migration step: a saga's EVENT or API trigger starts it, and a SCHEDULED one, or an EVENT that names no event, is refused"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### A saga's EVENT or API trigger starts it, and a SCHEDULED one, or an EVENT that names no event, is refused

`@Saga(trigger = @Saga.SagaTrigger(...))` reaches the generated application
([ADR-113](../../adr/ADR-113-saga-trigger-reaches-the-generated-application.md)). A saga whose trigger is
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
