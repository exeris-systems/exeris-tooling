---
title: "0.12.0 migration step: a backend's contract carries events.json"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

### A backend that declares a `@DomainEvent` publishes `events.json` in its contract

`exeris:contract` writes one more file into `META-INF/exeris/contract/` when the build declares at
least one `@DomainEvent`, so the backend's jar gains the entry:

```
META-INF/exeris/contract/events.json
```

The file lists, per event, the name, ordinal and topic it travels under and the schema of its
payload, sorted by entity and event name:

```json
{
  "schemaVersion" : 1,
  "events" : [
    {
      "entity" : "com.acme.shop.domain.Order",
      "name" : "OrderPlacedEvent",
      "ordinal" : 1234567890,
      "persistent" : true,
      "ordered" : true,
      "topic" : "shop.orders.placed",
      "contentType" : "application/json",
      "payload" : [
        {
          "name" : "total",
          "type" : "number"
        }
      ],
      "dataScope" : "GLOBAL"
    }
  ]
}
```

A field in `sensitiveFields` is not listed. A build with no event writes no `events.json`, and its
contract is the one it wrote before. No generated file changes, and a consumer that does nothing
keeps its output byte for byte.

A consumer may list the events of a declared peer, `<events><event>OrderPlacedEvent</event></events>`
under the `<peer>` entry. The goal then reads the peer's `events.json` and refuses with
`EXT-PLUG-2006` a file that is not a JSON object, one with no `events` array, one whose `schemaVersion` is not 1, a contract with no
such file, and an event the file does not carry ([diagnostics](../../diagnostics.md)). A listed event gives a
subscriber, as the step on a service receiving a peer's events describes.
