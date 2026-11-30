---
title: "0.12.0 migration step: `<Entity>Client` is generated only for `@ExerisDomain(internalClient = true)`"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `<Entity>Client` is generated only for `@ExerisDomain(internalClient = true)`

`internalClient` decides whether the client of an entity is written. It is `false` unless the
entity says otherwise, so an entity that does not write the attribute no longer has
`{base}/client/<Entity>Client.java`. For an `Order` entity that declares
`@ExerisDomain(module = "sales", path = "/orders", internalClient = true)`, the file is the one
the previous release wrote for every entity:

```java
package com.shop.client;

import com.shop.domain.Order;
import com.shop.repository.OrderListQuery;
import com.shop.repository.OrderPage;
import eu.exeris.kernel.core.http.client.KernelWebClient;
import java.util.Optional;
import java.util.UUID;

public class OrderClient {
    private static final String BASE_PATH = "/orders";

    private final KernelWebClient client;
```

No generated file imports a client, so nothing generated changes. Hand-written code that imports
one stops compiling. When no entity of the application declares `internalClient = true`, the
whole `client` package is gone and javac reports:

```text
error: package com.shop.client does not exist
import com.shop.client.OrderClient;
```

When some other entity keeps its client, the same import reports `cannot find symbol` with
`symbol: class OrderClient`.

**What to do.** Declare the attribute on each entity whose client your code uses; the client is
then written exactly as before:

```java
@ExerisDomain(module = "sales", path = "/orders", internalClient = true)
public class Order { /* ... */ }
```

The attribute gates the client and nothing else: the handler, the OpenAPI document and the
TypeScript service are written whatever it says. With `restApi = false` it is refused with
[`EXT-PROC-1035`](../../diagnostics.md), because the client calls routes that entity does not have.

**Where it does not apply.** An application that detached its generated sources (L2) keeps the
clients it committed; they stay until it removes them, and `internalClient` then decides only
what a later regeneration writes. An application whose code never imports a client has nothing to
change, and only loses the files.
