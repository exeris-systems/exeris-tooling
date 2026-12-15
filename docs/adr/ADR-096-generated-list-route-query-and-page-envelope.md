---
title: "ADR-096 — The generated list route pages, sorts and filters on the server, and answers a page envelope"
type: adr
visibility: public
owning-repo: exeris-tooling
status: active
slug: adr/ADR-096
---

# ADR-096 — The generated list route pages, sorts and filters on the server, and answers a page envelope

- **Status:** ACCEPTED (2026-10-04) · accepted-on-merge per the per-repo pattern (ADR-047 / ADR-058)
  · amended 2026-10-06 (Amendment 1 — `OffsetDateTime` and `ZonedDateTime` are sort keys; `BigInteger`,
  `Map` and `Set` fields are refused by generation)
  · amended 2026-10-06 (Amendment 2 — `Short`, `Byte` and `Float` are sort keys and filters; a
  `BigDecimal` or `LocalDate` filter binds through a cast placeholder)
  · amended 2026-11-07 (Amendment 3 — a system role's field is excluded only while the entity's flag
  switches the role on)
  · amended 2026-11-07 (Amendment 4 — the list route reads `search`)
  · amended 2026-12-15 (Amendment 5 — the regeneration notes are steps of the MIGRATION guide's
  0.11.0 train)
- **Deciders:** the founder (server-side paging in 0.9.0; parameter strictness; system fields;
  size bounds)
- **Repo:** `exeris-tooling`
- **Scope:** tooling / codegen (emitted artefact contract, Java and TypeScript emitters)
- **Visibility:** public
- **Milestone:** 0.9.0, before the first Maven Central release (`ROADMAP.md`, 0.9.0 scope item 4b)
- **Relates to:** ADR-015, ADR-036, ADR-058, ADR-076, ADR-079, ADR-090, ADR-092
- **Supersedes / superseded by:** —

## Context and Problem Statement

The generated list route `GET {base}` read no query parameter and answered every row of the entity
as a JSON array: `KernelHandlerGenerator.handleGetAll` called `service.findAll()`, and
`KernelRepositoryGenerator.buildFindAll` was a `SELECT` with the soft-delete predicate and nothing
else. The OpenAPI list operation declared no parameter.

The emitted front was written against a paged contract. `service-gen.ts` `findAll(pageRequest,
filter)` sends `page`, `size`, `sort=<field>,<asc|desc>` and one parameter per filter key, and types
the response `Page<T>` with the members `content`, `totalElements`, `totalPages`, `size`, `number`,
`first`, `last`. `store-gen.ts` reads `response.content`. The generated Java client sent `page` and
`size` and decoded an array.

The response shape is part of what a consumer builds against. Changing it from an array to an
envelope is a breaking change for every caller of the route, and it is cheaper before the first
published release than after it.

**The question this ADR answers:** what the generated list route reads from a request, what it
refuses, which properties it sorts and filters on, how it reaches the database, and what it answers.

## 🏁 The Decision

**`GET {base}` reads `page`, `size`, `sort` and one equality filter per filter property, refuses
everything else with `400`, runs one bound, whitelisted page query and one count, and answers
`{content, totalElements, totalPages, size, number, first, last}`.**

**Concrete obligations:**

1. **Server-side paging, and the envelope.** The handler answers `200` with a per-entity
   `<Entity>Page` record whose components are, in order, `content` (the rows of the page),
   `totalElements` (`long`, the rows the query matched), `totalPages` (`int`, the pages of `size`
   those rows fill, `0` when none matched), `size`, `number` (zero-based), `first` and `last`. With
   no row matched, the page is both `first` and `last`.
2. **The query grammar.** `page` is a zero-based integer, default `0`. `size` is an integer, default
   `20`. `sort` is `<property>,asc` or `<property>,desc`; a bare `<property>` sorts ascending and the
   direction is case-insensitive; one property per request. A filter is `<property>=<value>`,
   matched by equality: a boolean is exactly `true` or `false`, an enum is a constant's name, a
   `LocalDate` is ISO `yyyy-MM-dd`, a UUID is its canonical text. Every `MANY_TO_ONE` relationship
   adds `<base>Id=<uuid>`, where `<base>` is the relationship name with a trailing `Id` removed.
   Names and values are percent-decoded as `application/x-www-form-urlencoded`.
3. **Strictness.** The route answers `400` with no body, before the service is reached, for: an
   unknown parameter name; a parameter given twice; a sort property outside the whitelist, or a
   direction other than `asc` or `desc`; a filter value that does not parse as its property's type;
   a negative page; a size below `1` or above `100`; malformed percent-encoding. An out-of-range
   size is refused, not clamped. `search` is not a parameter of this route.
4. **Size bounds.** Default `20`, maximum `100`. The emitted `<Entity>ListQuery` publishes them as
   `DEFAULT_SIZE` and `MAX_SIZE`.
5. **Which properties.**
   - Sortable: a field with `@Field(sortable = true)`, and a field without `@Field`, which the
     processor records as sortable, whose type is a filterable scalar type, `Instant` or
     `LocalDateTime` (either spelling), or an enum. A `List` field is not sortable. *(Amendment 1,
     2026-10-06: `OffsetDateTime` and `ZonedDateTime` are sort keys too.)* *(Amendment 2,
     2026-10-06: `Short`, `Byte` and `Float`, in every spelling, are sort keys too.)*
   - Filterable: a field with `@Field(filterable = true)`, and a field without `@Field`, whose type
     is a UUID, `String`, `long`, `int`, `boolean`, `double`, `BigDecimal`, `LocalDate` (either
     spelling, boxed or not) or an enum; and the `MANY_TO_ONE` foreign keys of obligation 2. A field
     named `page`, `size` or `sort` is not a filter. *(Amendment 2, 2026-10-06: `Short`, `Byte`
     and `Float`, in every spelling, are filters too; a `BigDecimal` or `LocalDate` filter binds
     through `CAST(? AS <column type>)`.)*
   - An enum is a field whose `enumType`, else whose `type`, names an enum the processor emitted
     beside the entities (`enum_*.json`) — by qualified name, else by simple name: the rule the
     TypeScript emitter applies to the same two inputs. The pipeline records the resolution in the
     field's `enumType` when it loads the metadata; the processor's output is unchanged.
   - Any other type — a `Map`, a `Set`, a record, `OffsetDateTime`, `ZonedDateTime`, `BigInteger`,
     `Float`, `Short` — is neither a sort key nor a filter. Its column may hold JSON or an
     engine-specific rendering, so neither equality on its text nor its text order is the value's.
     *(Amendment 1, 2026-10-06: `OffsetDateTime` and `ZonedDateTime` are sort keys; a `Map`, a
     `Set` or a `BigInteger` field is refused by generation and never reaches the list route.)*
     *(Amendment 2, 2026-10-06: `Float` and `Short` are sort keys and filters, superseding
     Amendment 1 on those two; `LocalTime`, `Duration`, `char`, an array, a `List` whose element
     is not a plain type, among others, are refused by generation and never reach the list route.)*
   - Never a sort key or a filter, with or without `@Field`: the primary key, the owning tenant,
     the shared-scope field, the audit fields (created and updated at and by), the version and the
     soft-delete fields — under their declared `SystemFieldsMetadata` names or the canonical
     defaults, for each role the entity's `dataScope`, `audited`, `versioned` and `softDelete`
     switch on, plus every name `SystemFieldsMetadata` declares for a role. The owner and the
     shared-scope field are resolved by `DataScopeSupport`, the resolution ADR-090's read-only set
     uses.
   - One table decides this for every Java artefact: `ListQuerySupport.sortable` and
     `ListQuerySupport.filters`.
6. **The SQL.** `<Entity>Repository.findPage(<Entity>ListQuery)` runs, in one `executor.query`, a
   `SELECT COUNT(*)` and a `SELECT … ORDER BY <column> <ASC|DESC>, id LIMIT ? OFFSET ?` over the same
   `WHERE`. The `WHERE` is the soft-delete predicate `findAll` applies, then one fixed
   `<column> = ?` per non-null filter, in a fixed order. The sort column comes from a `switch` over
   the whitelisted property names; no request text is placed in the statement. Every filter value,
   the limit and the offset are bound, each filter value through the bind its column's writes use.
   Without `sort`, rows come in `id` order. The primary key is the last `ORDER BY` key in every case.
7. **Tenant and shared-scope visibility.** `findPage` binds no tenant and no shared scope. What the
   list returns is what the session's row-level-security policy shows, exactly as for `findAll` and
   `findById`. The handler's tenant guard runs before the query is parsed, as on every route of a
   tenant-partitioned entity.
8. **Placement of the types.** `<Entity>ListQuery` (the parsed query, with `parse(String)`,
   `of(int, int)`, `toQueryString()` and a nested `Filter` record of one nullable component per
   filter) and `<Entity>Page` are emitted per entity into the generated repository package, by
   `KernelListQueryGenerator` (`ArtifactType.LIST_QUERY`). They use JDK types only. The generated
   client sends `<Entity>ListQuery.toQueryString()` and decodes `<Entity>Page`; its unpaged
   `findAll()` is removed.
9. **The cross-build pin.** `exeris-e2e-tests/src/test/resources/contract/list-query.json` states the
   parameter names, defaults and bounds, the reserved names, the filterable and sortable scalar
   types, the property rules and the envelope. The Java build tests against it
   (`ListQueryContractE2ETest`). The TypeScript emitter's tests must read the same file; that spec is
   owed by the TypeScript half (exeris-tooling#298), and the 0.9.0 cut waits for it. Changing the
   contract means changing that file and both emitters together.
10. **The OpenAPI list operation** declares `page`, `size` (with its default and maximum), `sort` (an
    enum of `<property>,asc` and `<property>,desc` for the sortable properties, absent when there is
    none) and one typed query parameter per filter; it answers `200` with the `<Entity>Page` schema
    and declares `400` and `500` (ADR-079, Amendment 1).

## Consequences

### ✅ Positive Outcomes

- **[+] A list scales with the page, not the table.** One request reads at most `100` rows and one
  count.
- **[+] The front and the server state one contract,** pinned in one file both builds read.
- **[+] A mistyped parameter is an error.** An unknown name answers `400` instead of an unfiltered
  result that looks correct.
- **[+] Paging is stable.** The `id` tiebreak keeps rows that tie on the sort column in one order
  across pages.
- **[+] No request text reaches SQL.** Sort goes through a fixed column table; every value is bound.

### ⚠️ Trade-offs

- **[-] Breaking for every caller of the list route.** The array becomes an envelope, a request
  without `size` gets twenty rows, and the generated client's `findAll()` is gone.
  `docs/MIGRATION-0.x-to-1.0.md` carries the consumer steps.
- **[-] A field without `@Field` widens the query surface.** The processor records it sortable and
  filterable, so an ordinary field becomes a parameter without an annotation saying so. System
  fields and the primary key are excluded by obligation 5; nothing else is.
- **[-] Reads rely on row-level security alone.** ADR-090 refuses a foreign tenant on write because
  RLS is not always in force (a `SUPERUSER` or `BYPASSRLS` role, an engine without RLS). The list
  route keeps the read posture of `findAll` and `findById`: with no policy in force it returns other
  tenants' rows. This is unchanged by this ADR and applies to every generated read.
- **[-] `NULL` ordering is the engine's.** PostgreSQL sorts `NULL` last ascending and first
  descending; another engine may differ. The route does not normalise it.
- **[-] Two statements per request.** The count and the page are separate queries on one connection;
  under read-committed isolation a concurrent write can make them disagree by the rows it touched.

### 📋 What is NOT in scope

- **Search.** `search` is refused as an unknown parameter until a server-side search exists.
- **Multi-property sort.** One `sort` per request.
- **Range filters** for dates, instants and numbers. `Instant` and `LocalDateTime` are sortable but
  not filterable until then.
- **The TypeScript half** — the list sending its page, sort and filters to the route, and
  related-record panels fetching `?<base>Id=<id>` — is an `exeris-codegen-ts` change classified under
  ADR-092.

### 🚫 Non-Goals

- **Spring Data compatibility.** The envelope's member names match what the emitted front reads; no
  Spring Data type or behaviour is emitted or implied.
- **A configurable page-size bound.** `100` is emitted; changing it is a change to this ADR.

### ⚠️ Risks and Assumptions

- **Assumes:** the front sends only the parameters of obligation 2, and a filter only for a property
  of a filterable type.
- **Assumes:** `<Entity>Page`'s members decode with the kernel's JSON codec (records, component
  names) on the client as they encode on the server.
- **Risk:** a consumer's hand-written client of `GET {base}` sends a parameter the route does not
  read and starts receiving `400`.
- **Reversed by:** a consumer whose list cannot be served by single-property equality filters and
  offset paging — a reported filter it needs that equality cannot express, or a measured page query
  whose `OFFSET` cost on its data volume breaks its latency budget. Either supersedes obligations 2, 3
  and 6.

## Cross-references

- **ADR-015** — the Java emission strategy; the generated Java half of this change is classified
  breaking against it.
- **ADR-036** — the status mapping for request decoding; a malformed query is the caller's fault, the
  same class ADR-036 §2 answers with `4xx`, and is answered `400` here without a decoder involved.
- **ADR-058** — the generated-test channel; `<Entity>HandlerTest` asserts the page, sort, filter and
  refusals, and the service and repository tests cover `findPage`.
- **ADR-076** — typed write rejections; the list route adds a caller-fault `400` and no row-level
  `404`.
- **ADR-079** — per-operation response sets; Amendment 1 records the list operation's `400`.
- **ADR-090** — the server-owned owner and shared-scope fields; obligation 5 excludes the same fields,
  and the read posture of obligation 7 is its counterpart on reads.
- **ADR-092** — the TypeScript output contract; the front's half is classified under it.

## Engineering Protocol

1. **`ListQuerySupport`** (`exeris-codegen-java`, `support`) holds the parameter names, the bounds,
   the envelope and the sortable, filterable and system-field rules; `ListQuerySupportTest` pins
   obligation 5.
2. **`KernelListQueryGeneratorTest`, `KernelRepositoryGeneratorTest`, `KernelHandlerGeneratorTest`,
   `KernelClientGeneratorTest`, `KernelServiceGeneratorTest`, `OpenApiPathsBuilderTest` and
   `OpenApiComponentsBuilderTest`** pin the emitted shape of obligations 1–4, 6, 8 and 10.
3. **`ListQueryContractE2ETest`** builds an application through the processor and the pipeline,
   runs the emitted `<Entity>ListQuery`, and holds it, `<Entity>Page`, the OpenAPI document and
   `ListQuerySupport` to `contract/list-query.json` (obligation 9).
4. **`ListRouteBootE2ETest`** boots an emitted application on the kernel with H2 in PostgreSQL mode
   and drives paging, sorting, filtering, percent-decoding, a quoted value and the refusals over a
   socket; the body decodes into `<Entity>Page`.
5. **`KernelCodegenCompileTest`** compiles every filter bind kind and the sort-column table against
   the kernel SPI; **`GeneratedTestsE2ETest`** runs the emitted list-route tests.
6. **`docs/MIGRATION-0.x-to-1.0.md`** carries the consumer-facing change for 0.9.0.
7. Migration owner: `exeris-tooling`, target 0.9.0.

## Amendment 1 — `OffsetDateTime` and `ZonedDateTime` are sort keys (2026-10-06)

**Status:** Accepted *(changes the sortable set of obligation 5 and its list in the contract file of
obligation 9; the filterable set, the grammar and every other obligation are unchanged)*

The generated repository stores an `OffsetDateTime` or `ZonedDateTime` field as its instant in a
`TIMESTAMPTZ` column (`bindInstant(value.toInstant())`) and reads it back at `ZoneOffset.UTC`. Its
column therefore orders by instant, as an `Instant` or `LocalDateTime` column does. Before, the
repository had no encoding for either type, so obligation 5 counted them among the types whose stored
text need not order as their values do.

Obligation 5 reads, from this amendment:

- **Sortable** adds `OffsetDateTime` and `ZonedDateTime` (either spelling) to `Instant` and
  `LocalDateTime`: a field of one of the four timestamp types is a sort key, ordered by instant.
- **Filterable** is unchanged. Equality on an instant matches nothing a person types, so none of the
  four timestamp types is a filter until range filters exist.
- **Any other type** no longer lists `OffsetDateTime` and `ZonedDateTime`. A `Map`, a `Set` or a
  `BigInteger` field is not reached by the list route at all: generation refuses the entity
  (`EXT-GEN-3003`), because the repository has no column encoding for it. A record, `Float` or
  `Short` remains neither a sort key nor a filter.

`contract/list-query.json` (obligation 9) lists the four new spellings in `sortableScalarTypes` and
keeps in its `unrecognised` examples only types the list route can see (a record, `Float`,
`Short`); `Map`, `Set` and `BigInteger` are refused by generation and never reach it. The
TypeScript emitter's `list-query.ts` does not read `sortableScalarTypes`: it applies its own rules,
and offers a sort on every field that is neither a `List` nor a system field. It therefore offers
the sort on the four timestamp types, and also on an unrecognised type, which this route refuses
with `400`; holding its sort offer to `sortableScalarTypes` is owed by the TypeScript emitter.

Verification: `ListQuerySupportTest` and `DomainTypeKindTest` pin the kinds and the sets;
`ListQueryContractE2ETest` holds `ListQuerySupport.sortableScalarTypes()` to the contract file and
parses `sort=<offsetDateTimeField>,asc` through a generated `<Entity>ListQuery`;
`ZonedTemporalFieldE2ETest` round-trips both types through the emitted repository on H2.

## Amendment 2 — `Short`, `Byte` and `Float` are sort keys and filters (2026-10-06)

**Status:** Accepted *(widens the sortable and filterable sets of obligation 5 and their lists in the
contract file of obligation 9; fixes how a `BigDecimal` or `LocalDate` filter value reaches its
predicate; the grammar and every other obligation are unchanged)*

The generated repository binds a `Short` or `Byte` field through `bindShort` into a `SMALLINT`
column and a `Float` field through `bindFloat` into a `REAL` column, and reads each back through its
typed accessor. Before, it had no encoding for them: they were written as text, which PostgreSQL
refuses against a numeric column, and obligation 5 counted them among the types whose stored text
need not order as their values do. Their columns now hold numbers, which order and compare as
`Integer` and `Double` columns do.

Obligation 5 reads, from this amendment:

- **Sortable** and **filterable** add `Short`, `Byte` and `Float` in every spelling (`short`,
  `Short`, `java.lang.Short`, and so for the other two). A filter value is parsed with
  `Short.parseShort`, `Byte.parseByte` or `Float.parseFloat`; a value that does not parse is refused
  with `400`, as for every other filter. Equality on a `Float` filter is exact, as it is on a
  `Double` one.
- **A `BigDecimal` or `LocalDate` filter** is still bound as text (the kernel SPI has no decimal or
  date bind), and its predicate is now `<column> = CAST(? AS <type>)`, where `<type>` is the column
  type the generated migration declares (`DECIMAL(19,4)`, `DATE`). Without the cast PostgreSQL
  refuses the comparison (`42883`). The cast type is read from the same mapping the migration is
  emitted from, so the two cannot disagree.
- **Any other type** no longer lists `Float` or `Short`. This supersedes Amendment 1 where it says
  a record, `Float` or `Short` remains neither a sort key nor a filter: it holds for a record, not
  for `Float` or `Short`. A record or another type of the application's own remains neither a sort
  key nor a filter. A type the repository cannot store — `LocalTime`, `Duration`, `char`, an
  array, a `List` whose element is not a plain type (`List<Map<String, String>>`,
  `List<List<X>>`), among others — is not reached by the list route at all: generation refuses the
  entity (`EXT-GEN-3003`).

**`EXT-GEN-3003` is a refusal of the Java pipeline only.** The limit it enforces is the Java
repository's column encoding over the kernel SPI, which has no decimal, date or time-of-day bind
and no read-back for a type without a static `valueOf(String)`. The TypeScript emitter only types
the field and can type every one of these. A generated application with such a field fails at
`exeris:generate` for its Java tree, so no application ships with one emitter's output generated
and the other's refused.

`contract/list-query.json` (obligation 9) lists the nine new spellings in both
`filterableScalarTypes` and `sortableScalarTypes`, and its `unrecognised` examples drop `Float` and
`Short`. `list-query-contract.spec.ts` (exeris-codegen-ts) holds the TypeScript emitter's sort and
filter lists to the same file.

Verification: `ListQuerySupportTest` and `DomainTypeKindTest` pin the kinds and the sets;
`KernelListQueryGeneratorTest` pins the parse of each new type; `ListQueryContractE2ETest` holds
both Java lists to the contract file and `list-query-contract.spec.ts` the TypeScript ones; `FieldTypeStorageE2ETest` filters on a `Short`, `Byte`, `Float`,
`BigDecimal` and `LocalDate` column on H2, and `PostgresTypeMatrixE2ETest` (opt-in) sorts and
filters on every offered type on PostgreSQL 16.

## Amendment 3 — a system role's field is excluded only while the entity's flag switches the role on (2026-11-07)

**Status:** Accepted *(narrows the "never a sort key or a filter" set of obligation 5; the sortable
and filterable types, the grammar and every other obligation are unchanged; Amendments 1 and 2 are
unchanged)*

**Deciders:** the founder.

Obligation 5 excludes the system fields "for each role the entity's `dataScope`, `audited`,
`versioned` and `softDelete` switch on, plus every name `SystemFieldsMetadata` declares for a role".
The second half is withdrawn. A field in a system role whose flag is off is an ordinary domain field
everywhere: the generated migration creates its column from the field's declared type, the
repository reads and writes it like any other column, with no locking and no stamping, and the
request bodies carry it. A list route that refused to sort or filter on it was the one place that
still treated it as the server's.

Obligation 5's excluded set reads, from this amendment:

- **Never a sort key or a filter, with or without `@Field`:** the primary key, whatever the flags;
  a UNIVERSE entity's shared-scope field; and the field of each system role the entity's flags
  switch on, under its declared `SystemFieldsMetadata` name or the canonical default. A role is on
  as follows: the owning tenant when the entity is tenant-partitioned (`TENANT` or `UNIVERSE` data
  scope), the audit times and actors when `audited`, the soft-delete flag, time and actor when
  `softDelete`, the version when `versioned`.
- **A field named for a role whose flag is off**, by a `systemFields` entry, a system marker or the
  role's canonical name, is sortable and filterable exactly as its type and `@Field` make it.

`SystemColumns` (exeris-codegen-java) decides which roles are on, and the migration, the repository,
`ListQuerySupport.systemFieldNames` and `ServerOwnedFields` all read it, so the list route, the table
and the request bodies cannot disagree. `src/core/system-columns.ts` is its TypeScript twin, under
`systemRoleFieldNames` and `listQuerySystemFieldNames`, which `<Entity>SortField`, `<Entity>Filter`
and the list view's sort and filter controls follow.

### Consequences of the amendment

- **An entity with such a field gains sort keys and filters.** `<Entity>ListQuery` parses them,
  `<Entity>Repository.findPage` orders and filters on their columns, and the OpenAPI list operation
  lists them; the TypeScript `<Entity>SortField` and `<Entity>Filter` gain them. An entity whose
  flags are all on, or that has no field named for a role, generates as before. The regeneration
  notes are `docs/migration/0.11.0/java-26-system-marker-without-flag-is-client-writable.md` and
  `docs/migration/0.11.0/ts-15-system-marker-without-flag-in-request-types.md`.

### Verification of the amendment

- `ListQuerySupportTest` — with the flags off, the fields a `systemFields` block names for the
  roles are sort keys and filters and `systemFieldNames` is the key alone; with the flags on they
  are excluded.
- `SystemFieldSqlE2ETest` — the generated repository of an entity without the flags sorts on its
  version and creation-time columns and filters on its version.
- `system-columns.spec.ts` and `list-query-contract.spec.ts` (exeris-codegen-ts) — the TypeScript
  roles, sort keys and filters follow the same flags.

## Amendment 4 — The list route reads `search` (2026-11-07)

**Status:** Accepted *(adds one parameter to the grammar of obligation 2; supersedes the sentence
"`search` is not a parameter of this route" in obligation 3 and the "Search" item of What is NOT in
scope; adds `search` to the reserved names and the searchable set to obligation 5; extends the
`WHERE` of obligation 6, the types of obligation 8, the contract file of obligation 9 and the
operation of obligation 10. Paging, sort, the envelope, tenant visibility and every other
obligation are unchanged.)*

A relationship picker in the generated form requests one page of the target's list route at the
maximum size, so a target with more than `MAX_SIZE` rows offers only its first page. Equality
filters cannot reach a row by part of its name. The route therefore reads one free-text term.

From this amendment:

- **The parameter.**
  - `search=<term>`, at most once per request. The value is percent-decoded like every other
    parameter and stripped of leading and trailing whitespace (`String.strip`).
  - A value that is empty after stripping means no search, the same as an absent parameter.
  - The route answers `400` before the service is reached when the stripped term is longer than
    `100` characters (`<Entity>ListQuery.MAX_SEARCH_LENGTH`), or when a non-blank term is sent to
    an entity with no searchable property.
  - `search` joins `page`, `size` and `sort` among the reserved names. A field named `search` is
    not a filter.
- **Which properties.** A property is searchable when the metadata marks the field searchable
  (`@Field(searchable = true)`, and every field without `@Field`, which the processor and the SDK
  reader both record as searchable) and its type is `String` in either spelling. The system fields
  of obligation 5 and fields that are no column are never searchable. No other type is searchable:
  an enum is filtered by its constant, and a UUID, a number or a date is not text a person types a
  part of. `ListQuerySupport.searchable` is the one table for every Java artefact, sorted by name,
  and `list-query.ts` `searchableProperties` applies the same rule.
- **The match.** A row matches when any searchable column contains the term, compared
  case-insensitively. The repository appends one fixed predicate to the `WHERE` of obligation 6,
  after the filter predicates and joined to them with `AND`:
  `(LOWER(<col1>) LIKE LOWER(?) ESCAPE '\' OR LOWER(<col2>) LIKE LOWER(?) ESCAPE '\' …)`.
  The columns are in property-name order. The term is bound once per column as `%<term>%`, after
  `\`, `%` and `_` in it are escaped with `\`. A `%` or `_` in the term therefore matches only
  itself, and no request text is placed in the statement. A `NULL` column does not match. The term
  is a single phrase and is not split on spaces.
- **Case folding** is the engine's `LOWER` on both sides, under the database's character type. It
  is exact for ASCII; for other characters the database decides. The generated code performs no
  case conversion of its own.
- **Count, paging and sort.** The count and the page read the same `WHERE`, so `totalElements` and
  `totalPages` count the rows the search and the filters matched. The order is obligation 6's
  `sort` with the primary key as the tiebreak. There is no relevance order.
- **Visibility.** The search binds no tenant and no shared scope. It reads what the session's
  row-level-security policy shows, under the soft-delete predicate, exactly as obligation 7 states
  for the list.
- **Indexes.** The generated migration emits no index for the match. A substring match cannot use
  the btree index the migration already writes on a searchable column. The index that can serve
  it, a trigram index on `lower(<column>)`, needs a database extension a generated migration cannot
  portably create. The predicate's shape above is part of this contract so that an application's
  own `CREATE INDEX … USING gin (lower(<column>) gin_trgm_ops)` serves it.
- **Types (obligation 8).**
  - `<Entity>ListQuery` gains a last component `String search` (`null` meaning no search) and the
    constants `SEARCHABLE` and `MAX_SEARCH_LENGTH`.
  - A constructor without `search` remains and passes `null`.
  - `toQueryString()` writes `search` when it is set, and the generated client sends it.
- **OpenAPI (obligation 10).** The list operation declares `search` (`string`, `maxLength: 100`,
  naming the searched properties) between `page` and `size` when the entity has a searchable
  property, and omits it otherwise.
- **The front.** The TypeScript service offers `search` on `findAll` only for an entity with a
  searchable property, and sends it trimmed and only when it is not blank. The relationship picker
  of a searchable target puts a search box in front of its select and sends the typed term through
  `search` at the maximum page size, 250 ms after typing pauses, so it reaches any row a term
  matches. A target with no searchable property keeps the first-page picker. No list page offers a
  search box. These are `exeris-codegen-ts` changes classified under ADR-092.

`contract/list-query.json` (obligation 9) gains `search` in `reserved`, a `parameters.search` entry
(meaning, `maxLength`, the match and the escaped characters), the `properties.searchable` rule,
`searchableScalarTypes` (`String`, `java.lang.String`) and the three new `400` cases.
`ListQueryContractE2ETest` and `list-query-contract.spec.ts` hold both emitters to it.

**Reversed by:** a consumer whose search a single case-insensitive substring cannot serve (word or
relevance matching, a non-`String` property), or a measured search whose scan cost on its data
volume breaks its latency budget with an index on `lower(<column>)` in place. Either supersedes this
amendment's match and index clauses.

Verification:

- `ListQuerySupportTest` pins the searchable set and the reserved names.
- `KernelListQueryGeneratorTest` pins the parse, the strip, the bound and the refusals.
- `KernelRepositoryGeneratorTest` pins the predicate, its place after the filters and the bind order.
- `OpenApiPathsBuilderTest` pins the parameter.
- The emitted handler and repository tests (ADR-058) carry a search case and a refusal per entity,
  run by `GeneratedTestsE2ETest` and `SdkExamplesE2ETest`.
- `ListRouteBootE2ETest` matches case-insensitively and matches `%`, `_` and `\` literally on H2. It
  combines search with a filter, sort and paging, counts the matched rows, excludes a soft-deleted
  row and a column that is not searchable, and drives the refusals.
- `PostgresTypeMatrixE2ETest` and `TenantIsolationPostgresBootE2ETest` (opt-in) repeat the match on
  PostgreSQL 16 and show that a search does not return a row the tenant policy hides.
- `list-query-contract.spec.ts`, `service-gen.spec.ts` and `form-gen.spec.ts` hold the service and
  the picker to the contract file.

## Amendment 5 — the regeneration notes are steps of the MIGRATION guide's 0.11.0 train (2026-12-15)

**Status:** ACCEPTED (2026-12-15). *(replaces the two fragment paths that the Consequences of Amendment 3 name as their regeneration notes; no decision changes; the earlier sections and amendments are otherwise unchanged)*

The 0.11.0 release inlined every fragment under `docs/migration/0.11.0/` into the 0.11.0 train of
`docs/MIGRATION-0.x-to-1.0.md` and deleted the files, as the release does with every train
([migration fragments](../migration/README.md)). Each regeneration note those Consequences name is
the step below; the text of the step is the text of the fragment.

| Named in | Fragment, no longer in the repository | Step in the MIGRATION guide |
| --- | --- | --- |
| Amendment 3, *Consequences* | `docs/migration/0.11.0/java-26-system-marker-without-flag-is-client-writable.md` | [A system-field marker without its flag is a client-writable field](../MIGRATION-0.x-to-1.0.md#a-system-field-marker-without-its-flag-is-a-client-writable-field) |
| Amendment 3, *Consequences* | `docs/migration/0.11.0/ts-15-system-marker-without-flag-in-request-types.md` | [`exeris-codegen-ts`: a system-field marker without its flag is an ordinary field of the request types and the views](../MIGRATION-0.x-to-1.0.md#exeris-codegen-ts-a-system-field-marker-without-its-flag-is-an-ordinary-field-of-the-request-types-and-the-views) |
