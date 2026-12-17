---
title: "0.12.0 migration step: a service receives the events of a declared peer"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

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
([diagnostics](../../diagnostics.md)): the same ordinal for two different events, or the same name with
different specs. A peer that lists no event changes no generated file.

The step ends at the Java subscriber. TypeScript gets nothing for a peer's events, a peer's event does not
start a saga, and whether an event crosses from one service to another depends on the event binding both
run on: the in-memory one delivers within a process. The cost falls on an event whose payload leaves out
the owner field: it gets no owner check, and only the bus keeps one tenant's events from another's
subscription.
