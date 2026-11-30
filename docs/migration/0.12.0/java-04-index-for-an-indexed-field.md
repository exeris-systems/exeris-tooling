---
title: "0.12.0 migration step: the create-table migration indexes an indexed field and no List column"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### The create-table migration indexes an indexed field and no List column

`@Field(indexed = true)` reaches the output. The create-table migration indexes the column, named
and ordered like the other indexes (source order, `idx_<table>_<column>`), once per column: a field
that is also searchable, unique or filterable keeps its single index. For
`@Field(label = "Sku", indexed = true) String sku` on a `Catalog` entity:

```sql
CREATE INDEX IF NOT EXISTS idx_catalogs_sku ON catalogs(sku);
```

A `List<X>` column is indexed no more. It is one JSON text value, the generated repository runs no
finder, filter, sort or search on it, and PostgreSQL refuses a B-tree entry over 2,704 bytes, so the
index only limited a `List<UUID>` to 69 keys. The line it had is gone, for a List field without
`@Field` (which was searchable and filterable by default) and for a List field that set
`searchable`, `filterable`, `unique` or `indexed`:

```sql
CREATE INDEX IF NOT EXISTS idx_products_related_ids ON products(related_ids);
```

A `unique` List field keeps `UNIQUE` on its column, and with it the index that constraint creates
and the 69-key limit.

**What breaks.** `V{tier}{nnnnnn}__create_{table}.sql` of an affected entity changes: a line is
added for an indexed field, or removed for a List column. A database that has applied the earlier
file fails Flyway's checksum validation. Nothing else in the file changes, and every other
generated file is byte-identical to the previous release.

On a database that applied the earlier migration:

- to keep the applied file, keep it unchanged (for example with `exeris:detach`); the schema
  then differs only in an index;
- to take the new file, run the index change yourself with a forward migration, such as
  `CREATE INDEX IF NOT EXISTS idx_catalogs_sku ON catalogs(sku);` for an indexed field, or
  `DROP INDEX IF EXISTS idx_products_related_ids;` for a List column, and run `flyway repair` to
  accept the changed checksum. Dropping the List index also lifts the 69-key limit, except on a
  `unique` List column, whose `UNIQUE` constraint keeps its own index and the limit.

A database that has not applied the file needs neither.

**Where it applies.** Only to an entity with a `@Field(indexed = true)` field that no other flag
indexes, or with a `List<X>` field. An entity with neither regenerates byte-identically.
