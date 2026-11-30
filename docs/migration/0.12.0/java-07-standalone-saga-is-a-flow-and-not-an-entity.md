---
title: "0.12.0 migration step: a standalone saga is a flow and not an entity"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### A standalone saga is a flow and not an entity

A `@Saga` declared on a type with no `@ExerisDomain` is a standalone saga. The processor marks its
metadata file with `"standaloneSaga": true`, and the code generator emits for it the saga flow and
that flow's generated test, and nothing that belongs to an entity. Recompile the application with the
0.12.0 processor to write the key: a metadata file written by an earlier processor has no key, reads
as an entity, and is generated as it was.

For `@Saga(name = "Settlement")` on `com.shop.billing.domain.Settlement`, a build with that type
and the entity `com.shop.domain.Order` writes, for `Settlement`:

```text
src/main/generated/java/com/shop/billing/saga/SettlementFlow.java
src/test/generated/java/com/shop/billing/saga/SettlementFlowTest.java
```

and none of the following, which 0.11.0 wrote for it:

```text
repository/SettlementRepository.java    service/SettlementService.java
handler/SettlementHandler.java          openapi/settlement-api.yaml
db/migration/V1<nnnnnn>__create_<table>.sql
client/SettlementClient.java
```

nor its handler, repository, service and route-policy tests, its routes in `RuntimeLifecycle` and
its rows in `GeneratedRoutePolicy`. `RuntimeComponents` builds `settlementFlow()`, and
`RuntimeLifecycle` calls `settlementFlow().initialize()` at boot, as for the saga of an entity. The
`flow` subsystem and the `FlowProvider` driver check follow a standalone saga as they follow an
entity's.

0.11.0 refused a standalone saga in a package that does not end in `.domain` with `EXT-PROC-1033`
and wrote nothing for that build; such a build generates from 0.12.0 on.

A standalone saga needs no `getId` and `setId` and no package ending in `.domain`; the processor asks
for neither. Its flow is written in `saga` under the package with a trailing `.domain` removed, if it
has one, and under the package itself otherwise. A build with standalone sagas and no entity takes
that package as its base package unless `exeris.basePackage` names one.

An application that used the generated repository, service or handler of a standalone saga declares
an `@ExerisDomain` entity for the data it keeps, and the code generator emits those for the entity.
The table the old migration created stays in a deployed database: the generator no longer writes the
migration file, so Flyway reports the applied version as missing until the file is kept in your own
`db/migration` or the pattern `*:missing` is added to `ignoreMigrationPatterns`.

This does not apply to an `@ExerisDomain` entity, with or without `@Saga`, whose output is unchanged
byte for byte, or to a standalone saga with an `API` trigger, which is refused as before
(`EXT-PROC-1037`). The metadata file of a standalone saga is still published in
`META-INF/exeris/contract`.
