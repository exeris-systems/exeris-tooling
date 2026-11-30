---
title: "0.12.0 migration step: `exeris-codegen-ts`: an entity whose saga an API trigger starts gets `startSaga(id)` and a start control, and a SCHEDULED trigger is refused"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: an entity whose saga an API trigger starts gets `startSaga(id)` and a start control, and a SCHEDULED trigger is refused

A saga with `trigger.type = API` is started by `POST {base}/{id}/saga`
([ADR-113](../../adr/ADR-113-saga-trigger-reaches-the-generated-application.md)), and the emitted frontend
calls it. The entity's service declares the answer and the method:

```ts
/** What a saga start answers: the instance it started and the Product the instance belongs to. */
export interface ProductSagaStart {
  instanceId: string;
  correlationId: string;
}

  /**
   * Starts the ProductRestock saga for a record. A repeated start names the same instance.
   *
   * @param id - the id of the record the saga runs for
   */
  startSaga(id: string): Observable<ProductSagaStart> {
    return this.http.post<ProductSagaStart>(`${this.baseUrl}/${id}/saga`, null);
  }
```

The detail view renders a start button, labelled `Start` and the saga's name, beside the entity's
action buttons. It is rendered as they are, with no permission check of its own: the page's route
guard and the server's route-policy row decide who may start the saga. The answer goes to an element
with `data-testid="saga-started"` and a failure to `data-testid="saga-start-error"`; the button is
`data-testid="saga-start"`:

```html
<button type="button" (click)="startSaga()" [disabled]="sagaPending()" data-testid="saga-start" class="exeris-btn exeris-btn-secondary">Start Product Restock</button>
```

`deriveRouteRequirements` gains the row `POST {base}/{id}/saga` of such an entity, after its action
rows, under the entity's requirement.

`loadMetadataFamilies` and `loadMetadataFamiliesFromContents` reject metadata whose saga has
`trigger.type = SCHEDULED` with an error that starts `EXT-PROC-1036`, as the processor and the Java
pipeline do. A processor-written file cannot carry one.

This does not apply to an entity whose saga trigger is `EVENT`, `MANUAL` or absent, whose service,
detail view and route rows are unchanged byte for byte, nor to `sagas/<entity>.saga.ts`, which a
trigger does not change.
