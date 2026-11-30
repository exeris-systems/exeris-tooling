---
title: "0.12.0 migration step: a required body parameter an action request omits is answered 400"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### A required body parameter an action request omits is answered 400

`@ActionParam(required)` and `@ActionParam(description)` reach the output. `required` defaults to
`true`, so an action parameter you did not mark `required = false` is required.

The handler of an action with body parameters, and the handler of a streaming action, refuse a
request whose decoded body lacks a required parameter. The refusal is the 400 a malformed body
already gets. For `@ActionParam(label = "Reason") String reason` on an `escalate` action:

```java
request = parseBody(exchange, EscalateRequest.class);
if (request.reason() == null) {
    throw new IllegalArgumentException("missing required body parameter: reason");
}
```

The OpenAPI request schema of the action (`<Entity><Action>Request`) lists those parameters under
`required`, and a member carries the `description` of its parameter:

```yaml
TicketEscalateRequest:
  type: object
  properties:
    reason:
      type: string
      description: Why the ticket is escalated
    level:
      type: string
  required:
  - reason
```

A request that used to reach the entity method with `null` for a required parameter now stops at the
handler. Send the value, or declare the parameter `@ActionParam(required = false)`.

This does not apply to a parameter of a primitive type, whose omitted value reads as its zero value
and cannot be told from one the caller sent; to a parameter with a `defaultValue`, which takes the
default when the body omits it; or to a query parameter, which was already refused when missing. The
Java signatures of the generated types do not change.
