---
title: "0.12.0 migration step: `exeris-codegen-ts`: a required action parameter has no null in its type"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

### `exeris-codegen-ts`: a required action parameter has no null in its type

The service method of an action types a parameter declared `required` without `null`, whether it
is bound from the body or from the query. A required parameter of a boxed Java type such as
`Integer` was typed `number | null`, although the generated handler answers `400` to a `null`:

```ts
// before
approve(id: string, times: number | null): Observable<Order>
// after
approve(id: string, times: number): Observable<Order>
```

An optional parameter keeps the type it had. A call that passed a number compiles as before; a
call that passed `null` for a required parameter no longer compiles, and was refused by the
service at run time.
