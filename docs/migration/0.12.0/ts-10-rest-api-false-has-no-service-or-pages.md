---
title: "0.12.0 migration step: `exeris-codegen-ts`: no service, store, pages, routes or navigation for an entity with `restApi = false`"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: no service, store, pages, routes or navigation for an entity with `restApi = false`

An entity whose metadata says `restApi: false` has no route on the kernel application, so the
front writes nothing that calls one. For a `Ledger` with `restApi: false` and an `Account` that
references it, the entity files are:

```text
src/app/types/account.types.ts
src/app/services/account.service.ts
src/app/components/account-form.component.ts
src/app/components/account-list.component.ts
src/app/components/account-detail.component.ts
src/app/stores/account.store.ts
src/app/types/ledger.types.ts
src/app/sagas/ledger.saga.ts
src/app/schemas/account.schema.ts
src/app/schemas/ledger.schema.ts
```

`Ledger` has its types, its Zod schema, its enum module share, its event handler and its saga state
machine, as before. It has no `services/ledger.service.ts`, `stores/ledger.store.ts`, list, form or
detail component, stream client or action stream client, no service, store or form spec, no
`app.routes.generated.ts` route, no sidebar link, no proxy rule, no barrel export of a service or
store, and no row in the route requirements, so it adds none to the bearer interceptor or the
guards. `app.routes.generated.ts` routes `accounts` only:

```ts
      {
        path: 'accounts',
        loadComponent: () => import('./components/account-list.component')
          .then(m => m.AccountListComponent),
        title: 'Accounts - Exeris Foundation'
      },
```

**A reference to it is plain text.** `Account`'s list and detail show the `ledgerId` value as text,
its form renders the field with the control its type gets without a picker, and its detail view
has no "Related records" entry for a `ONE_TO_MANY` into `Ledger`. The foreign key, the routes of
`Account` and the Java side are unchanged.

**A view that binds it fails generation.** A `@View` node whose data source is `ENTITY` with a
`ref` naming such an entity throws a `ViewGenerationError`, because the page reads the entity's
store:

```text
ViewGenerationError: view 'LedgerPage': the LIST block at regions[0].components[0] binds ENTITY 'Ledger', which declares @ExerisDomain(restApi = false) and has no generated store. Remove the binding, or set restApi = true on Ledger.
```

**What to do.** Remove the binding or set `restApi = true` on the entity. Hand-written code that
imports `LedgerService` or `LedgerStore` stops compiling; reach the entity through the Java side
instead, or set `restApi = true`.

**Where it does not apply.** An entity that writes no `restApi` or `restApi: true` is unchanged. An
application that committed the files of such an entity keeps them until it removes them. An app
whose entities all have `restApi: false` also loses the HTTP wiring of the scaffold
(`provideHttpClient()`, the proxy and the `apiUrl` environment entries), unless an emitted file
still imports `@angular/common/http`.
