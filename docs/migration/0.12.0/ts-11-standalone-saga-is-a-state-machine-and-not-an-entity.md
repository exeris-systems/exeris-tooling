---
title: "0.12.0 migration step: `exeris-codegen-ts`: a standalone saga is a state machine and not an entity"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: a standalone saga is a state machine and not an entity

`DomainMetadataSchema` declares `standaloneSaga`, a boolean that defaults to `false`. The processor
writes `true` for a `@Saga` type declared without `@ExerisDomain`, and the generator emits for it its
saga state machine and nothing else: no types, schema, service, store, form, list, detail page,
stream client, route or navigation entry. For `@Saga(name = "Settlement")` on `Settlement`:

```text
src/app/sagas/settlement.saga.ts
```

and, in `src/app/index.ts`, the line

```ts
export { SettlementStateMachine } from './sagas/settlement.saga';
```

An application with a standalone saga and no entity or enum has a barrel with that section only, and
no `types/enums.ts`. Recompile the application with the 0.12.0 processor to write the key: a metadata
file written by an earlier processor has no key and reads as an entity, so its output is unchanged.

An application that imported a type, schema, service or store of a standalone saga declares an
`@ExerisDomain` entity for the data it keeps; the generator emits those for the entity. A peer's
standalone saga produces no type under `peers/<name>/`.

This does not apply to an entity, with or without `@Saga`, whose output is unchanged byte for byte.
