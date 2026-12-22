---
title: "0.12.0 migration step: a POST ignores read-only and inCreate = false fields"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-22
---

### A POST ignores the read-only and `inCreate = false` fields it names, and the entity schema marks a read-only field `readOnly`

The create handler gives every domain column that the create schema leaves out for
`@Field(readOnly = true)` or `@Field(inCreate = false)` the value a new instance of the entity holds
(its field initialiser, else `null` or the primitive default) before it calls the service's `save`.
In earlier versions a `POST` body that named such a field stored the value it carried. A field in a
system role (key, owner, audit, version, soft delete) keeps its own rule, as before.

A client that follows the published create schema sends none of these fields and sees no change, and
an initialiser such as `status = DRAFT` survives. A client that set one of them through `POST`
gets the initial value back. To keep a way to set it, drop `readOnly` or `inCreate = false` from
the field, or set it in the service's `save`, which runs after the reset. The entity schema of the
OpenAPI document marks a `readOnly = true` field `readOnly: true`; a field that is only
`inCreate = false` is not marked.
