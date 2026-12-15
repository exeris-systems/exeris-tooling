---
title: "0.12.0 migration step: A project written by exeris-initializr runs with one command"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

### A project written by `exeris-initializr` runs with one command

A project written for PostgreSQL by this `exeris-initializr` starts with `docker compose up --build`
after `sh first-build.sh`. What changes against a project written by 0.10 or 0.11, and what a project
that was written then can take from it:

- **`pom.xml`** sets `exeris.mainClass` to `<package>.Application` and `<finalName>` to the
  artifactId, so `target/<artifactId>.jar` is the jar `java -jar` and the Dockerfile start (see the
  step on `exeris-app-parent`).
- **`Dockerfile` and `.dockerignore`** (under `backend/` for `e2e`) copy `target/lib/` and the jar
  onto a Java 25 runtime image. They run no Maven.
- **`compose/databases.sql`** makes a role and a database named after the artifactId, if they are
  absent, on every start. The role cannot bypass row-level security, which the kernel requires of an
  application that registers a tenant policy and which the superuser of the old compose file would
  fail.
- **`docker-compose.yml`** has `postgres`, a one-shot `db-init` that runs the script, and for the
  service a one-shot `migrate-<artifactId>`, which applies `src/main/generated/java/db/migration`
  with Flyway, and the service itself, which starts after it. For `e2e` it adds `frontend`, built
  from `frontend/Dockerfile` and `frontend/nginx.conf`, on host port 8000. Every image is pinned by
  digest, and the server is PostgreSQL 16 where it was `postgres:17-alpine`.
- **The README** names these commands, and has neither the `psql` loop over the migrations nor the
  `java -cp` line.

The application does not apply its own migrations, and no generator changed. Flyway refuses a
migration that changed after it was applied, and a field or relation change rewrites one, so after
an entity edit `migrate-<artifactId>` exits non-zero and the service does not start. In development,
run `docker compose down -v` and start again; the README states this. A deployed schema is migrated
by a migration its owner writes.

**A project written by 0.10 or 0.11 does not take the new compose file over its data.** The old
volume was initialised by `postgres:17-alpine`, which the PostgreSQL 16 image does not open. Its
superuser is `exeris`, so it has no `postgres` role for `db-init` and the healthcheck, and its tables
are owned by `exeris`, so a service role cannot alter them. A database the `psql` loop filled cannot
be baselined either: Flyway never applies a migration below the baseline, so an entity added later
whose version sorts lower would get no table. To take the new files, run `docker compose down -v`
with the old compose file first, which drops the data, then copy the new files. A project that keeps
its data keeps its old compose file and its `psql` loop.

**`--integration-tests`** is a new command-line flag. It sets `exeris.integrationTests`, adds
`com.h2database:h2` at test scope when the database is PostgreSQL (with H2 the runtime driver is
already on the test classpath), and adds the integration-test tree to `.gitattributes`.
`ProjectScaffoldRequest` gains a boolean component `integrationTests` after `entityName`; the
seven-argument constructor is kept and leaves it `false`.

**A narrowing.** For PostgreSQL, a `backend-only` or `e2e` artifactId whose database name is
`public`, `none`, `postgres`, `template0` or `template1`, or starts with `pg_` (so `postgres` and
`pg-tools`), was accepted in 0.11 and is refused in 0.12 with `EXT-INIT-5001`, because PostgreSQL
refuses such a role or already holds such a database. So is an artifactId `db-init` or `frontend`,
which would share a name with a service of the compose file. So is an artifactId that does not match
`[a-z][a-z0-9]*(-[a-z0-9]+)*`: one with an upper-case letter, such as `Shop`, a `.` or `_`, such as
`a.b` or `shop_api`, a hyphen at either end or twice in a row, such as `shop-` or `a--b`, or a
first character that is a digit. The compose file names the image `<project>-<service>` after it,
and Docker accepts only a lower-case image name of that shape. With `--database=h2` nothing is written
from the name, and the artifactId is accepted.
