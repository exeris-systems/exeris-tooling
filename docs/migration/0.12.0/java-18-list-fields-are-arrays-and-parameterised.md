---
title: "0.12.0 migration step: a list field is an array in events.json and OpenAPI, and a parameterised type in the generated code"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

### A list field is an array in `events.json` and OpenAPI, and a parameterised type in the generated code

A field or an action parameter of type `List`, `Set` or `Collection` is described as an array.

- `events.json` lists such a payload element with `"type": "array"` and no `format`. A service that
  lists the event under `<peers>` gets the field with its type arguments in the generated payload
  record.
- The OpenAPI document gives the schema `type: array` and `items` with the element's type and
  format, for an entity field, an action parameter in the body or the query, and a filter. It was
  a `string` schema.
- The publisher's `<Event>Payload` record and the handler's action request record declare the
  type arguments (`List<String>`, `List<UUID>`, `List<Status>`) where they declared a raw `List`.
  Code that builds such a record with a raw `List` compiles with an unchecked warning; pass a
  `List` of the field's element type.
