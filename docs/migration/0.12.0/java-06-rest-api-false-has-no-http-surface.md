---
title: "0.12.0 migration step: `restApi = false` removes the entity's handler, routes, OpenAPI document and generated handler tests"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `restApi = false` removes the entity's handler, routes, OpenAPI document and generated handler tests

`@ExerisDomain(restApi = false)` was read by no generator, so an entity that wrote it still got
the whole HTTP surface. It now gets none. For an `Audit` entity that declares
`@ExerisDomain(module = "sales", path = "/audits", restApi = false)` next to an `Order` that
declares nothing, the router the application builds registers `Order` only:

```java
OrderHandler orderHandler = components.orderHandler();
HttpRouter.Builder routerBuilder = HttpRouter.builder();
routerBuilder.route(HttpMethod.GET, "/orders", orderHandler::handleGetAll);
routerBuilder.route(HttpMethod.GET, "/orders/{id}", orderHandler::handleGetById);
routerBuilder.route(HttpMethod.POST, "/orders", orderHandler::handleCreate);
routerBuilder.route(HttpMethod.PUT, "/orders/{id}", orderHandler::handleUpdate);
routerBuilder.route(HttpMethod.DELETE, "/orders/{id}", orderHandler::handleDelete);
```

For `Audit`, none of these is written: `AuditHandler`, its component in `RuntimeComponents` and its
local in `RuntimeLifecycle`, every route and stream route, its rows in `GeneratedRoutePolicy`,
its demand for the `security` subsystem, `openapi/audit-api.yaml`, `AuditHandlerTest`,
`AuditCrudIT`, its cases in `ApplicationRoutePolicyTest` and `GeneratedRoutePolicyIT`, and
`AuditClient`.

The entity is kept as persistence and service: the entity, `AuditRepository`, `AuditService`,
`AuditListQuery` and `AuditPage`, every migration, the event publisher and subscriber, the graph
sync, the saga flow and its test, `AuditServiceTest` and `AuditRepositoryTest`. Hand-written code
reaches it in process through `RuntimeComponents.auditService()` and `auditRepository()`. The
`http` subsystem stays in the application, so an application in which every entity has
`restApi = false` still starts its HTTP server. The contract artifact still lists the entity.

**A missing `restApi` key reads as `true`.** Metadata JSON that did not write the key (a
hand-written file, or one read by `exeris-codegen-cli`) was read as `false` by the Java side and
as `true` by the TypeScript side. Both now read `true`, the annotation's default, so such a file
gets the handler and the routes it always had on the TypeScript side.

**What is now refused.** Six declarations are honoured only by the generated handler and its
routes. On an entity with `restApi = false` each one fails the build, once per declaration, at its
own source line with [`EXT-PROC-1035`](../../diagnostics.md):

```text
[Exeris] EXT-PROC-1035: @Action 'closeBooks' on Ledger, which declares @ExerisDomain(restApi = false): an action runs only in the generated handler, at POST /ledgers/{id}/actions/close-books, and Ledger has no handler. Set restApi = true, or remove @Action and call the entity method from your own code.
```

| Declaration | What to do |
|---|---|
| any `@Action` | Set `restApi = true`, or call the entity method from your own code. |
| `realTimeApi = true` | Drop one of the two. |
| a `@Blob` field | Set `restApi = true`, or remove `@Blob`. |
| `internalClient = true` | Drop one of the two. |
| a `@Saga` trigger of type `API` | Set `restApi = true`, or start the saga from an event (`EVENT`) or from your own code (`MANUAL`). |
| a `@DomainEvent` with trigger `CREATE`, `UPDATE`, `DELETE` or `ACTION` | Declare `trigger = MANUAL` and publish through `<Entity>EventPublisher`, or set `restApi = true`. |

A `@RouteAccess`, a non-empty `permissions` or a `@NavMenu` on such an entity is reported as a
warning, [`EXT-PROC-1110`](../../diagnostics.md), because it has no route to guard and no page to
list; a build that treats warnings as errors fails until the annotation is removed.

**Where it does not apply.** An entity that declares no `restApi` or `restApi = true` regenerates
as before, apart from the client step above. An application that detached its generated sources
(L2) keeps the handler, the routes and the documents it committed for such an entity until it
removes them.
