---
title: "0.12.0 migration step: `exeris-codegen-ts`: a saga and a saga step carry their description in the state machine"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: a saga and a saga step carry their description in the state machine

`@Saga.description` and `@SagaStep.description` reach `sagas/<entity>.saga.ts`. The state machine
class and each described step entry in `SAGA_STEPS` take a TSDoc line. `SagaStepMetadataSchema`
declares the optional `description`. For a saga described `Fulfils an order` with a `reserve` step
described `Holds stock`:

```ts
const SAGA_STEPS: SagaStep[] = [
  /** Holds stock */
  {
    name: 'reserve',
    ...
  }
];

/** Fulfils an order */
@Injectable({ providedIn: 'root' })
export class OrderFulfilmentStateMachine {
```

The text is one line. A backslash, `@`, `{`, `}`, `<` and `>` take TSDoc's backslash escape, and a
`*/` is written `* /`: `Holds stock */ {@link X}` becomes `Holds stock * / \{\@link X\}`.

This does not apply to a saga or step without a description, whose output is unchanged byte for
byte. The `SagaStep` interface and the machine's members do not change.
