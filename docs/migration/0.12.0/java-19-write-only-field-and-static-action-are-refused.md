---
title: "0.12.0 migration step: a writeOnly field of an entity with routes, and a static @Action, are refused"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-22
---

### A `writeOnly` field of an entity with routes, and a `static` `@Action`, are refused

Two declarations the generated application cannot honour were accepted and ignored. A build that
declares either now fails on the declaration, and the refusal names the fix
([diagnostics](../../diagnostics.md)).

**`EXT-PROC-1039`.** `@Field(writeOnly = true)`, written explicitly, on an `@ExerisDomain` entity whose
`restApi` is true. The SDK documents that such a field is never included in a response; no generator
keeps it out, so the generated `GET` routes returned the value. Remove `writeOnly` and keep the value
out of the entity, in a type without REST routes, or declare `restApi = false` on the entity, which has
no response. A `@DomainEvent` payload carries the field as well unless the event lists it in
`excludeFields` or `sensitiveFields`.

**`EXT-PROC-1040`.** `@Action` on a `static` method. The generated handler loads one row, calls the
method on it and writes the row back, which a static method has no row for. Make the method an instance
method. An operation over several rows is a method of the application's own service. A `static`
`@Action(bulk = true)` is refused as well: move the operation over several rows into a method of the
application's own service and remove the `@Action`.

A compilation passed `-Aexeris.metadataOnly=true`, as a conformance kit or an editor does, is not
refused for either declaration.
