---
title: "0.12.0 migration step: types and a client for each peer a build declares"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris:generate` writes the types and a client of each declared peer

A build that declares `peers` (the step on every backend publishing its contract) now generates, from each peer's contract, into the generated tree under `<basePackage>.peers.<segment>`. The segment is the peer's name lower-cased with its hyphens removed, so the peer `billing-core` is `peers.billingcore`. The consumer compiles against these files and not against the producer's jar, which never reaches its classpath. The files for a peer `billing` of a build with base package `eu.acme.shop`:

```
eu/acme/shop/peers/billing/Invoice.java         a record per peer entity that serves an HTTP API
eu/acme/shop/peers/billing/InvoiceStatus.java   an enum per enum of the contract
eu/acme/shop/peers/billing/InvoiceClient.java   a client per peer entity with restApi = true
```

A record has the stored members of the entity, typed from the contract alone:

```java
public record Invoice(UUID id, String number, BigDecimal total, InvoiceStatus status,
        List<String> tags, Customer customer, Object address) {
}
```

A field whose type the contract names and does not publish, such as a class the producer's entity embeds, is `Object`, and the Javadoc of the component names the producer's type. A `@Blob` field and an inverse collection are held outside the row and are not members.

The client takes the shared `KernelWebClient` and the peer's authority, and sends every request through `withAuthority(authority)` (kernel ADR-074). It defines no resolver and does no service discovery: the caller passes the `host:port` it already holds.

```java
var invoices = new InvoiceClient(webClient, "billing.internal:8080");
Optional<Invoice> invoice = invoices.findById(id);
InvoiceClient.Page page = invoices.findAll(0, 20);
```

It sends the verbs and paths of the generated `<Entity>Client` of the same entity: `GET {base}/{id}`, `GET {base}?page=&size=`, `POST {base}`, `PUT {base}/{id}` and `DELETE {base}/{id}`, where `{base}` is the entity's path in the peer's contract. `findAll` takes a page and a size, 1 to 100, and returns the nested `Page` record; the peer's list-query type belongs to the producer and is not part of its contract.

The client is gated on the producer's `restApi` alone. The producer's `internalClient` decides whether the producer has its own client and does not matter here. A peer entity with `restApi = false` gets no client, and gets a record only when a record that has one refers to it from a field. An entity file with no `restApi` key reads as `restApi = true`.

`exeris:generate` refuses, with `EXT-PLUG-2006` naming the peer and before anything is written: a peer whose segment is a Java keyword, `true`, `false`, `null` or not an identifier; two peers whose segments are equal; two types of one peer, entities or enums, with the same simple name, because they share one package; and a type named `<Entity>Client` beside a served entity `<Entity>`, because the client of `<Entity>` is written under that name in the same package.

This does not apply to a build that declares no `peers`, which writes the same files as before. Nothing is written for a peer when the build has no `@ExerisDomain` entity, since the base package places the files. A hand-written class named like a generated peer type in `peers.<segment>` clashes with it; the package is owned by the generator.
