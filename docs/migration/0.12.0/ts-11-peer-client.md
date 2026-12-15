---
title: "0.12.0 migration step: `exeris-codegen-ts`: a client beside each peer's types"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: a client beside each peer's types

A peer's tree gains a client for each entity that serves an HTTP API (`restApi`, which an absent key reads as `true`), exported from that peer's barrel only:

```
peers/billing/client/page.ts            PeerPage<T> and PeerPageRequest, shared by the clients of the peer
peers/billing/client/invoice.client.ts  InvoiceClient
```

The client takes the app's `HttpClient` and the peer's origin, the scheme and authority, and requests the path the app's own `InvoiceService` requests for the same entity, with the same verbs:

```ts
import { InvoiceClient } from './peers/billing';

const invoices = new InvoiceClient(inject(HttpClient), 'https://billing.example.com:8443');
invoices.findAll({ page: 0, size: 20 });   // GET  /invoices?page=0&size=20
invoices.findById(id);                     // GET  /invoices/{id}
invoices.create(data);                     // POST /invoices
invoices.update(id, data);                 // PUT  /invoices/{id}
invoices.delete(id);                       // DELETE /invoices/{id}
```

It defines no resolver: the origin is the address the caller already holds. A peer entity with `restApi = false` keeps its types and has no client. The Java peer client of the same contract sends the same verbs to the same paths.

An app that declares peers regenerates with the new files and two new barrel exports, `PeerPage` and `PeerPageRequest`, besides one `<Entity>Client` per entity. A peer entity named `PeerPage`, `PeerPageRequest` or `<Other>Client` for another entity `<Other>` collides with them and the barrel stops compiling; rename it in the peer.

This does not apply to an app that declares no peer. It does not apply either to a run with no local entity, enum or view, which writes the contracts alone for a consumer that need not be an Angular app, or to a run with `--no-services` (`generateServices: false`): neither writes a client, since it binds `HttpClient`.
