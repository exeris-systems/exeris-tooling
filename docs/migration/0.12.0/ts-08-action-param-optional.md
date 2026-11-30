---
title: "0.12.0 migration step: `exeris-codegen-ts`: an optional action parameter is optional in the service method"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: an optional action parameter is optional in the service method

The service method of an action takes an `@ActionParam(required = false)` parameter as optional, and
documents a parameter that declares a `description`. For an `escalate` action with the parameters
`reason` (required), `level` (optional), `approver` (required) and `note` (optional, described):

```ts
/**
 * Execute escalate action
 *
 * @param reason - Why the ticket is escalated
 * @param note - Free text
 */
escalate(id: string, reason: string, level: string | undefined, approver: string, note?: string): Observable<Ticket> {
```

An optional parameter that no required parameter follows is written `note?: string`. TypeScript
refuses a required parameter after an optional one, so an optional parameter that a required one
follows keeps its position and is typed `string | undefined`: pass `undefined` for it. A required
parameter is typed as before. Every call that compiled keeps compiling.

This does not apply to the detail view and the list rows, which still offer a button only for an
action without parameters, and to a parameter of a streaming action, whose client is the action
stream client.
