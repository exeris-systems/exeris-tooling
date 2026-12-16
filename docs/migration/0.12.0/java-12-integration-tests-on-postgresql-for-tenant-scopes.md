---
title: "0.12.0 migration step: Generated integration tests of a tenant-scoped build run on PostgreSQL"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

### Generated integration tests of a tenant-scoped build run on PostgreSQL

A build with a `TENANT` or `UNIVERSE` entity that sets `exeris.integrationTests=true` (`-Dexeris.integrationTests=true`,
`--integration-tests`) gets an integration-test tree. The database follows the build: PostgreSQL for a build with a tenant-partitioned entity, in-memory H2 for a build whose
entities are all `GLOBAL`. The tree of a `GLOBAL` build is byte-identical to the previous release's.

The new tree adds, to the support classes and the `<Entity>CrudIT` of each entity:

- `<Entity>TenantIsolationIT` per tenant-partitioned entity with REST routes and a create body the
  generator can fill: a row tenant A created is `404`, unlisted and
  untouched for tenant B;
- `RowLevelSecurityIT`: the application's role is neither a superuser nor `BYPASSRLS`, every tenant table enables and forces
  row-level security, and a row is visible with its tenant set, hidden with another and an error with none;
- an `ApplicationUnderTest` that starts PostgreSQL through Testcontainers, or uses the server a property names, creates a
  role and a database for the run, applies every generated migration as that role and boots the kernel as the same role
  with row-level security on;
- `IntegrationTokens.OTHER_SUBJECT` and `IntegrationTokens.bearerAs(subject, scopes...)`.

**This breaks a build that has the property on and a tenant-partitioned entity whose routes declare access.**
Such a build got a warning and no tree; it now gets the tree, which needs two more dependencies and a server.
To keep it without generated integration tests, set `exeris.integrationTests` to `false`.

What to do, for such a build:

- Add two test-scope dependencies: `org.testcontainers:testcontainers-postgresql` (`exeris-app-bom` manages its version,
  `2.0.5`) and `org.postgresql:postgresql` (`42.7.14`, the version the kernel BOM manages). Without the first, the generated
  tree does not compile and the plugin names the missing artefact (`EXT-PLUG-2004`). Such a build does not need
  `com.h2database:h2`. A missing `testcontainers-postgresql` fails `testCompile`, so a plain `mvn test` fails too;
  `-DskipITs` does not help.
- Provide a PostgreSQL server for the run: a reachable Docker, or `-Dexeris.it.postgres.url=jdbc:postgresql://host:port/db`
  with `-Dexeris.it.postgres.username` and `-Dexeris.it.postgres.password` naming a login that may create roles and
  databases. `-Dexeris.it.postgres.image` names another image for the container. With neither, the first integration test
  fails with an `AssertionError` that names the three ways out; the third is `-DskipITs`.
- Declare access on the routes of every tenant-partitioned entity: `@RouteAccess(AUTHENTICATED)` or permissions. An entity
  whose routes declare none, or are public, still withholds the tree under `EXT-GEN-3105`, because the generated
  application answers `500` to every request of such a route.

The graph, `@Blob` and `@CapabilityModule` reasons for withholding are unchanged. The tree of a `UNIVERSE` entity never names
its `@SharedScope` field in a request body: the kernel binds no shared scope to a request.
