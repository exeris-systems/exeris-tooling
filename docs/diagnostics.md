---
title: "Diagnostic identifiers — what each EXT- code means and what to do"
type: reference
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

# Diagnostic identifiers

Every diagnostic exeris-tooling prints carries a stable identifier, written as
`[Exeris] <identifier>: <message>`:

```
[Exeris] EXT-PROC-1001: @ExerisDomain can only be applied to classes
[ERROR] Failed to execute goal …: [Exeris] EXT-PLUG-2001: Refusing to wipe the committed generated tree: …
```

That covers the annotation processor's `javac` notes, warnings and errors, the warnings the
code-generation pipeline logs, every failure and warning the `exeris-codegen-maven-plugin` goals
raise, and the failures of the `exeris-initializr` command line. `[Exeris]` is not always first on
the line: `javac`, Maven and the JDK logger each put their own header ahead of it. Match on the identifier, not on the text after it: the text is written for a
person and may be reworded in any release, the identifier may not. A regular expression that finds
every one of them, anywhere in a line, is `\[Exeris\] (EXT-[A-Z]+-\d{4}): `.

[ADR-095](adr/ADR-095-stable-diagnostic-identifiers.md) is the contract. The registry is
`eu.exeris.tooling.diagnostics.DiagnosticId` in the `eu.exeris:exeris-diagnostics` artefact.
`DiagnosticIdTest` fails the build when this table and the registry disagree.

## Format

| Part | Meaning |
|---|---|
| `EXT` | exeris-tooling. Distinct from the kernel's `EX-<DOMAIN>-<NNNN>` codes (`KernelErrorCodes`), so a tool can route a code to its owner by prefix alone. |
| `PROC` / `PLUG` / `GEN` / `INIT` | The annotation processor (inside `javac`), the Maven plugin, the code-generation pipeline, or the `exeris-initializr` command line. `TS` is reserved for the TypeScript emitter and has no identifiers yet. |
| `NNNN` | `PROC` uses 1xxx, `PLUG` 2xxx, `GEN` 3xxx, `INIT` 5xxx; 4xxx is reserved for `TS`. The hundreds digit groups codes by what they were allocated for (below). |

**Stability.** An identifier names one meaning for as long as it exists. It is never renumbered and
never reused; one that stops being emitted is retired and its number stays unallocated. A diagnostic
whose severity changes keeps its identifier, so the group it was allocated in says where it came
from, not what severity it has now. An event that two layers report carries one identifier:
`EXT-PLUG-2206` is printed both by `exeris:verify-capabilities` and by the pipeline it calls.

## Annotation processor — `EXT-PROC`

Printed by `javac` while it compiles your sources. `-Aexeris.strict=true` enables the 12xx audit and
`-Aexeris.verbose=true` the 19xx trail; both are off by default. `-Aexeris.metadataOnly=true` declares
that the metadata feeds no generated kernel application, such as a conformance kit's, and skips
`EXT-PROC-1033`, `EXT-PROC-1034`, `EXT-PROC-1039` and `EXT-PROC-1040`, which only the generated
application needs; the metadata written is the same either way.

### 10xx — declaration refusals (error)

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PROC-1001` | A type-level annotation (`@ExerisDomain`, `@Saga`, `@CapabilityModule`, `@View`) is on an element that is not a class or type. | Move the annotation to a class (`@ExerisDomain`, `@Saga`) or a type (`@CapabilityModule`, `@View`). |
| `EXT-PROC-1002` | Extracting metadata for an element threw; no metadata was written for it. | Read the exception after the colon; rerun with `-Aexeris.verbose=true` for its stack trace. If your source is valid, report it as a processor defect. |
| `EXT-PROC-1003` | `@ExerisDomain` declares `dataScope` and the deprecated `tenantScoped` with values that contradict each other. | Declare the tier once with `dataScope` and drop `tenantScoped`. |
| `EXT-PROC-1004` | `@RouteAccess(PUBLIC)` is on a type or action method that also declares permissions. | Drop the permissions, or declare `@RouteAccess(AUTHENTICATED)`. |
| `EXT-PROC-1005` | An action method declares permissions but inherits `@RouteAccess(PUBLIC)` from its type. | Drop the method's permissions, or declare `@RouteAccess(AUTHENTICATED)` on the method. |
| `EXT-PROC-1006` | A `DataScope.UNIVERSE` entity declares no owning tenant field. | Add `private UUID tenantId;`, or mark the field that plays the role with `@TenantId`. |
| `EXT-PROC-1007` | A `DataScope.UNIVERSE` entity declares no `@SharedScope` field. | Mark the `UUID` or `String` field holding the shared-scope key with `@SharedScope`, or declare `dataScope = TENANT`. |
| `EXT-PROC-1008` | The `@SharedScope` field is neither `java.util.UUID` nor `java.lang.String`. | Change the field's type to `UUID` or `String`. |
| `EXT-PROC-1009` | The `@SharedScope` field is also the owning tenant field. | Put `@SharedScope` on a separate field. |
| `EXT-PROC-1010` | The `@SharedScope` field is declared required. | Drop `required = true`; a row with no shared scope is owner-private. |
| `EXT-PROC-1011` | A system-field role marker (`@TenantId`, `@Version`, `@SoftDelete…`, `@Audit…`) is on more than one field. | Keep the marker on exactly one field. |
| `EXT-PROC-1012` | A system-field role marker and the matching `@ExerisDomain` override name different fields. | Remove whichever of the two is wrong. |
| `EXT-PROC-1014` | `@ExerisDomain(realTimeApi = true)` is on a `TENANT` or `UNIVERSE` entity. Kernel events carry no tenant, so the generated live view would send every tenant's events to every subscriber. | Declare `dataScope = DataScope.GLOBAL` if the rows are not tenant-owned; otherwise drop `realTimeApi` until stream events carry an isolation key. |
| `EXT-PROC-1015` | An `@ExerisDomain` type declares no field named by its primary key, inherited or its own. The key is the field `primaryKeyField` names, else `id`, and the generated schema, repository and Angular model identify a row by it. | Declare the key, `private UUID id;` or the field `primaryKeyField` names, with its getter and setter. |
| `EXT-PROC-1016` | A `@DomainEvent`'s name is a frame name the generated streams reserve: `stream-error` (a failure after the response head), `keep-alive` (the heartbeat), or an event type a browser `EventSource` dispatches itself — `message` (an unnamed frame), `open` or `error` (the connection). A stream frame carrying the event would be read as the reserved one. | Rename the event. |
| `EXT-PROC-1017` | A streaming action's result-frame name — `@Action.streamEventType`, or the action name when it is blank — is a reserved frame name (`stream-error`, `keep-alive`, `message`, `open`, `error`) or the name of a `@DomainEvent` the action triggers, so the client could not tell the result frame from the other. | Set `streamEventType` to a name no reserved frame and no event of the action uses. |
| `EXT-PROC-1018` | The primary key field of an `@ExerisDomain` type is not a `java.util.UUID`. The kernel identifies an entity's event stream and graph node by a UUID, and the generated repository fills a new row's key with `UUID.randomUUID()` ([ADR-104](adr/ADR-104-declared-primary-key-uuid-only.md)). | Declare the key as `UUID`; keep any other identifier, such as an order number, as an ordinary unique field. |
| `EXT-PROC-1019` | An `@ExerisDomain` type names its primary key with `primaryKeyField` or `@PrimaryKey` and also declares a field `id`, inherited or its own. The rename would move the key off the `id` column and change the entity's `CREATE TABLE` migration, which fails Flyway's checksum on every database that applied it. | Drop `primaryKeyField`, or move `@PrimaryKey` to `id`, to keep `id` as the key. If no database has applied the entity's migration, rename or remove the field `id` instead. |
| `EXT-PROC-1020` | A parameter of an `@Action` method carries neither `@ActionParam` nor `@QueryParam`, so the generated handler, which binds only `@ActionParam` parameters from the request body and `@QueryParam` parameters from the query string, could not pass it. | Annotate every parameter of the method with `@ActionParam(label = "...")` or `@QueryParam("key")`; the request body or query string member takes the parameter's name. |
| `EXT-PROC-1021` | A field of an `@ExerisDomain` type carries `@PrimaryKey` with a `strategy` of `SEQUENCE`, `IDENTITY` or `NONE`. The kernel identifies an entity's event stream and graph node by a UUID, so only `UUID` and `UUID_DATABASE` are accepted ([ADR-104](adr/ADR-104-declared-primary-key-uuid-only.md)). | Use strategy `UUID` (the default) or `UUID_DATABASE`, or remove the strategy attribute. |
| `EXT-PROC-1022` | An `@Action` parameter carrying `@QueryParam` has a type the generated handler cannot read from a query-string value. | Use a primitive or its box, `String`, `BigDecimal`, `UUID`, `LocalDate`, `LocalDateTime`, `Instant`, `OffsetDateTime` or an enum, or bind the parameter from the body with `@ActionParam` alone. |
| `EXT-PROC-1023` | A streaming `@Action` declares a `@QueryParam` parameter. The generated stream handler reads an action's parameters from the request body only. | Bind the parameter with `@ActionParam` alone, or make the action respond once. |
| `EXT-PROC-1024` | `@ActionParam(name)` declares a name that is not a Java name, such as `start-date`. The generated request record, handler and TypeScript client use the parameter's name as an identifier. | Use a Java identifier, or leave `name` unset to take the parameter's own name. |
| `EXT-PROC-1025` | `@SagaStep(compensation)` names no method with a compatible signature on the `@Saga` host type. A compensation action must take either no arguments or one `FlowContext` parameter. | Declare the named compensation method on the `@Saga` host class (`public void <name>(FlowContext context)` or `public void <name>()`), or correct the attribute value. |
| `EXT-PROC-1026` | `@SagaStep(order)` is duplicated among steps that are not all declared `parallel = true`. Steps with the same order must all be parallel. | Give each sequential step a distinct `order`, or set `parallel = true` on every step sharing the order. |
| `EXT-PROC-1027` | The sequence of `@SagaStep(order)` values contains a gap. Orders must run sequentially 1..N without gaps. | Renumber `@SagaStep(order)` so that orders run sequentially without gaps (e.g. 1, 2, 3). |
| `EXT-PROC-1028` | The sequence of `@SagaStep(order)` values does not start at 1. Orders must be numbered 1..N. | Renumber `@SagaStep(order)` starting at 1. |
| `EXT-PROC-1029` | `@SagaStep(compensation)` names a saga step: a `@SagaStep` method, or the method the generated flow emits for a step. | Name a method that is not a step. Two steps may share one compensation method. |
| `EXT-PROC-1030` | `@Schedule` is declared on an element. At 1.0 the kernel issues no service principal, so a declared background job is refused whatever its action requires (kernel ADR-057 Amendment A1). | Remove `@Schedule`; schedule the work outside the generated application until the kernel issues a service principal. |
| `EXT-PROC-1031` | `@Blob` is on a field of an `@ExerisDomain` entity whose `dataScope` is `GLOBAL`. Global scope leaves `StorageContext.isolationKey` empty, and the kernel blob store terminally denies blob operations without an isolation key ([SDK ADR-072](https://github.com/exeris-systems/exeris-sdk/blob/main/docs/adr/ADR-072-kernel-preview-spi-reserved-surface.md) obligation 30, kernel ADR-056). | Declare `dataScope = TENANT` or `UNIVERSE` on the entity, or remove `@Blob` if the field should not be stored in the blob store. |
| `EXT-PROC-1032` | `@Blob` is on a field whose type is not `eu.exeris.kernel.spi.storage.blob.BlobRef`. The generated application serves `@Blob` fields on dedicated upload and download routes backed by the kernel blob store ([ADR-108](adr/ADR-108-blob-field-routes.md)). | Declare the field as `BlobRef` (`private BlobRef <name>;`), or remove `@Blob` if the field is an ordinary inline column value. |
| `EXT-PROC-1033` | An `@ExerisDomain` entity's package does not end in `.domain`. The generated application derives the packages of the entity's repository, service, handler and event types by replacing that suffix (`com.shop.order.domain.Order` gives `com.shop.order.repository.OrderRepository`). The code-generation pipeline prints the same identifier, before it writes anything, for metadata whose package does not end in `.domain`, such as metadata handed to the `exeris-codegen-cli` jar. | Move the entity into a package ending in `.domain`, such as `com.shop.order.domain`. |
| `EXT-PROC-1034` | An `@ExerisDomain` entity has no public instance getter or setter that the generated application calls on it. The generated repository binds every column through its getter and reads it back through its setter: the primary key, every field that is a column, and the owning tenant, audit times, soft-delete flag and version the entity enables. A primitive `boolean` field and the soft-delete flag read as `is<Name>()`, every other column as `get<Name>()`. The create and update handlers set the audit, version and soft-delete properties, every `@Blob` field and every inverse collection (a `List` field whose `ONE_TO_MANY` `@Relationship` names `mappedBy`) after decoding a body, so a `@Blob` field and an inverse collection need a setter only. The handlers also read the fields they validate, the repository the required read-only fields, and the event publishers and graph projection the fields they carry. A field nothing reads or writes needs nothing, and a static or transient field is not an entity field. Lombok's `@Getter`, `@Setter`, `@Data` and `@Value` on the entity or the field count as the accessors they generate, in either processor order: `@Value` generates getters only, `@Data` setters only for non-final fields, and an access level other than `PUBLIC` (`AccessLevel.NONE` included) none. | Add the methods the message names, as `public` instance methods of the entity or a superclass, or the Lombok annotation that generates them. |
| `EXT-PROC-1035` | A declaration that only the generated HTTP surface honours is on an `@ExerisDomain` entity that declares `restApi = false`, and such an entity has no handler and no routes ([ADR-112](adr/ADR-112-restapi-decides-the-http-surface-and-internalclient-the-java-client.md)). Six cases are reported once per declaration, on the declaration: any `@Action` (an action runs only in the generated handler), `realTimeApi = true` (the live view is a route), a `@Blob` field (a blob is stored and read only through its routes), `internalClient = true` (the client calls the routes), a `@Saga` trigger of type `API` (the start route is a route of the handler), and a `@DomainEvent` whose trigger is `CREATE`, `UPDATE`, `DELETE` or `ACTION` (the generated handler publishes those). The message names which case applies. | Set `restApi = true` on the entity, or remove the declaration the message names. For an event, declare `trigger = MANUAL` and publish through the generated `<Entity>EventPublisher`. |
| `EXT-PROC-1036` | A `@Saga` trigger of type `SCHEDULED` is declared, directly or through the deprecated `SCHEDULE`. A scheduled start runs with no principal bound, and the kernel issues no service principal at 1.0 (kernel ADR-057 Amendment A1). The code-generation pipeline prints the same identifier, before it writes anything, for metadata whose trigger type is `SCHEDULED`, and the TypeScript loader rejects such metadata ([ADR-113](adr/ADR-113-saga-trigger-reaches-the-generated-application.md)). | Start the saga from application code (`MANUAL`), from an event (`EVENT`) or from a request (`API`). |
| `EXT-PROC-1037` | A `@Saga` trigger of type `API` is declared on a `@Saga` type without `@ExerisDomain`. The start route is `POST {base}/{id}/saga` on the entity that hosts the saga, and a standalone saga has no entity ([ADR-113](adr/ADR-113-saga-trigger-reaches-the-generated-application.md)). | Declare the saga on the entity, or start it from an event or from application code. |
| `EXT-PROC-1038` | A `@Saga` trigger of type `EVENT` sets none of `source`, `sourceName` and `topic`, or the code-generation pipeline finds that its source matches no `@DomainEvent` of the build, or more than one, or that its topic (read only when neither `source` nor `sourceName` is set) is carried by no `@DomainEvent` of the build, or by more than one. The simple name of the source is normalised as an event name is (`Event` is appended unless present) and compared with the event type name of every `@DomainEvent` in the build; the topic is compared with the `topic` of every `@DomainEvent` as an exact string. The pipeline prints the identifier before it writes anything ([ADR-113](adr/ADR-113-saga-trigger-reaches-the-generated-application.md)). | Set `source`, `sourceName` or `topic` to the one `@DomainEvent` of this build that starts the saga; name it by `sourceName` when two events share a type name or a topic. An event of another service is not a trigger. |
| `EXT-PROC-1039` | `@Field(writeOnly = true)`, written explicitly, is on a field of an `@ExerisDomain` entity whose `restApi` is true. The SDK documents that such a field is never included in a response, and no generator keeps a field out of one, so the generated routes return its value. The same value also reaches the payload of every `@DomainEvent` of the entity that selects the field, unless the event lists it in `excludeFields` or `sensitiveFields`, and the field is listed in the entity's metadata, which a peer reads from the contract. An entity that declares `restApi = false` has no response and is accepted. Reported on the field. `-Aexeris.metadataOnly=true` skips it. Under `-Aexeris.strict` the field is reported by this refusal and not again as an inert attribute. | Remove `writeOnly` and keep the value out of the entity, in a type without REST routes, or declare `restApi = false` on the entity. |
| `EXT-PROC-1040` | A `static` method is annotated `@Action` on an `@ExerisDomain` entity with generated routes. The generated handler loads one row, calls the action on it and writes the row back, and a static method has no row to run on. Reported on the method. An entity that declares `restApi = false` is refused by `EXT-PROC-1035` instead. `-Aexeris.metadataOnly=true` skips it. A `static` `@Action(bulk = true)` is refused as well, and strict mode does not report its `bulk` again. An `@Action(bulk = true)` on an instance method is not refused here; strict mode reports `bulk` as inert. | Make the method an instance method. An operation over several rows, including one declared as `@Action(bulk = true)` on a `static` method, is a method of the application's own service: move it there and remove the `@Action`. |

### 11xx — warnings on an ordinary build

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PROC-1101` | `@ExerisDomain.tenantScoped` is deprecated for removal; it is read as a fallback. | Replace it with the `dataScope` the message names. |
| `EXT-PROC-1102` | A deprecated `@Validation` attribute is set; it is read as a fallback. | Move to the replacement the message names (see `MIGRATION.md` in exeris-sdk). |
| `EXT-PROC-1103` | `@Validation.validateOn` holds a value other than `CREATE` or `UPDATE`, which is dropped. | Use `@Field.inCreate` / `@Field.inUpdate` instead. |
| `EXT-PROC-1105` | `@SharedScope` is on an entity that is not `DataScope.UNIVERSE`, so it has no effect. | Declare `dataScope = DataScope.UNIVERSE`, or remove the marker. |
| `EXT-PROC-1106` | `@Bind` with `source = STATIC` or `NONE` carries attributes that are ignored. | Put authored content in `@Block(props)`, or bind with `source = ENTITY`, `PROJECTION` or `ACTION`. |
| `EXT-PROC-1108` | `@Field` is on a static or transient field, which is not persisted. | Remove `@Field` if the field is a constant or an in-memory helper, or make it an instance field if it should be persisted. |
| `EXT-PROC-1109` | A deprecated `@Saga.SagaTrigger.TriggerType` constant is set (`SCHEDULE`, `HTTP` or `COMMAND`); it is read as its replacement (`SCHEDULED`, `API` or `MANUAL`). | Replace `SCHEDULE` with `SCHEDULED`, `HTTP` with `API`, or `COMMAND` with `MANUAL`. |
| `EXT-PROC-1110` | `@RouteAccess`, a non-empty `@ExerisDomain.permissions` or `@NavMenu` is on an `@ExerisDomain` entity that declares `restApi = false`. The entity has no route to guard and no page to list in navigation, so the declaration has no effect ([ADR-112](adr/ADR-112-restapi-decides-the-http-surface-and-internalclient-the-java-client.md)). Reported once per annotation, as a warning on an ordinary build. | Remove the annotation, or set `restApi = true` if the entity should have routes. |
| `EXT-PROC-1111` | An `API` trigger sets `httpPath`, or an `httpMethod` other than `POST`. Neither is carried to the generated application; the start route is `POST {base}/{id}/saga` ([ADR-113](adr/ADR-113-saga-trigger-reaches-the-generated-application.md)). | Remove the attribute, or call the route the generated application serves. |

### 12xx — the `-Aexeris.strict` audit (warning)

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PROC-1201` | An annotation attribute is set that no code generator consumes. | Remove the attribute, or keep it knowing it changes no emitted output. The message says why it is inert. |
| `EXT-PROC-1202` | An annotation is set that the processor reads but no code generator consumes. | As 1201, for a whole annotation. |
| `EXT-PROC-1203` | An SDK annotation is set that the processor never reads. | As 1201; the annotation has no effect on emitted output. |

### 19xx — the `-Aexeris.verbose` trail (note)

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PROC-1901` | Progress trace: an element is being processed, or its metadata was written. | Nothing; informational. |
| `EXT-PROC-1902` | An element's source could not be read for the ADR-042 digest, which is omitted. | Nothing for the build. That entity's metadata JSON is written without its `sourceDigest` field. |

## Maven plugin — `EXT-PLUG`

Printed by Maven as the goal's failure or warning. A failure that wraps a user-side exception (an
unresolved capability graph, a Wall violation, the empty-metadata refusal) keeps that exception's
text after the identifier; an I/O failure (2002, 2003, 2005, 2101, 2202, 2204, 2301, 2401) ends with the
cause, so it is visible without `mvn -e`.

### 20xx — `exeris:generate`

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PLUG-2001` | No `@ExerisDomain` metadata was found, and generation refused to delete the committed generated tree. | Make the project compile (`mvn compile -Dexeris.codegen.skip=true`), then rerun `exeris:generate`. If you removed every entity on purpose, pass `-Dexeris.codegen.allowEmpty=true` (`--allow-empty` on the `CodegenMain` command line, which also prints this identifier). |
| `EXT-PLUG-2002` | Source generation failed reading metadata or writing the generated tree. | Check the cause for the path; check permissions and disk space on the metadata and output directories. |
| `EXT-PLUG-2003` | Test generation failed reading metadata or writing the generated test tree. | As 2002, for the generated-test output directory. |
| `EXT-PLUG-2004` | An artefact the generated code needs is not on the classpath it is compiled or run against. A warning: for an artefact the code imports, `javac` fails next, on a missing package; for `com.h2database:h2` or `org.postgresql:postgresql`, which the generated integration tests need at test runtime and import nowhere ([ADR-058](adr/ADR-058-generated-test-emission-channel.md) Amendments 1 and 2), the integration tests fail next, on a missing driver. A build with a tenant-partitioned entity also names `org.testcontainers:testcontainers-postgresql`, which the support class imports. This line names the jar. Printed once for the main sources (compile, provided or system scope) and once for the generated tests (any scope). | Add each `groupId:artifactId` the message lists: the main-source ones at compile scope, or depend on `eu.exeris:exeris-app-starter` (type `pom`), which declares all of them; JUnit 5, AssertJ and, under `exeris.integrationTests`, H2 at test scope for an all-`GLOBAL` build, or `org.testcontainers:testcontainers-postgresql` and `org.postgresql:postgresql` at test scope for a build with a tenant-partitioned entity (`exeris-app-bom` manages the H2 and Testcontainers versions; the PostgreSQL driver is the application's own dependency). A dependency at runtime scope does not reach the compile classpath, even through a driver that depends on it. |
| `EXT-PLUG-2005` | Integration-test generation failed reading metadata or writing the generated integration-test tree (`exeris.integrationTests=true`, ADR-058 Amendment 1). | As 2002, for the generated integration-test output directory (`exeris.integrationTestOutputDir`). |
| `EXT-PLUG-2006` | A peer's contract was refused ([ADR-048](adr/ADR-048-cross-app-contract-mesh.md) Amendments 3 and 4), and nothing was generated. The message names the peer, then one of: the path or coordinate cannot be read or resolved; the location holds neither `cap-manifest.json` nor `META-INF/exeris/contract/`; a downloaded jar whose checksum does not match, or whose repository serves no checksum, which is refused whatever the build's own checksum flags (the message starts `checksum not verified:`); the manifest is missing, is not JSON, or has a `schemaVersion` below 2; an entity or enum file is not readable JSON, or an entity file carries no `schemaVersion`; the package segment of the peer's name (lower-cased, hyphens removed) is a Java keyword, `true`, `false`, `null` or not an identifier, or is the segment of another peer; two types of one peer, entities or enums, share a simple name; an `events.json` is not JSON or not a JSON object, carries no `events` array, or declares a `schemaVersion` other than 1, but only for a peer whose declaration lists events; a listed event has no `events.json` in the contract, or is not carried by it, or the entry that carries it lacks a member the subscriber needs (`entity`, `ordinal`, `persistent`, `ordered`, `topic`, `dataScope`, a `payload` of elements with a `name` and a `type`), has a name that is not a Java identifier or a `dataScope` other than `GLOBAL`, `TENANT` and `UNIVERSE`, or names an entity the contract does not publish, or the entries of one entity disagree on `dataScope` or `ownerField`; two listed peer events or subscribers whose generated accessors share a name; a `<path>` lies inside a module of the current build; a peer is declared twice, without a name, with a name that is not a letter followed by letters, digits and single hyphens, with both or neither of `<path>` and `<coordinate>`, with a coordinate not of the form `groupId:artifactId:version`, or with a blank event name. | Fix what the message names. A contract that is missing was never written: build the backend through `process-classes` (`mvn package`, not `mvn compile`). Declare a peer built in the same reactor by `<coordinate>` and list the producer under the plugin's `<dependencies>`; keep `<path>` for a contract built outside this build. Rebuild a v1 peer with a current tooling. |
| `EXT-PLUG-2007` | A peer entity's `schemaVersion` differs from the one this build reads. A warning that names the peer, the entity and both versions. | Rebuild the peer, or this consumer, with the same SDK line; types generated from a peer on another schema may not match its wire shape. |
| `EXT-PLUG-2008` | The metadata `exeris:generate` would read was written before an entity source last changed: an entity's `sourceDigest`, recomputed from its source file, differs from the one the metadata carries. Nothing was generated, because the tree would have been written in the entity's old shape and `javac` would then fail inside it. The message names each entity. Entities whose source cannot be found in exactly one source root, metadata without a digest, and a first build with no metadata are not refused. | Run the two passes: `mvn compile -Dexeris.codegen.skip=true`, which refreshes the metadata (it may fail in the old generated code; the processor has written the metadata by then), then the build again. Do not `mvn clean` between them. A change to an entity source that leaves its shape alone, a comment for example, is refused the same way, because the digest covers the file's text. |
| `EXT-PLUG-2009` | Events that one build registers cannot be registered together, and nothing was generated ([ADR-115](adr/ADR-115-a-generated-service-receives-a-declared-peers-events.md) obligation 6). The build declares peers that list events, and among its own events, the events it lists and every other event of a listed peer that shares a topic with a listed one, two have a different origin or name and one ordinal, or one name and different specs (ordinal, persistent, ordered or topic). The message names both events, both origins and the ordinal. The ordinal is a hash of the entity's simple name and the event name, so two services that both have an entity `Order` with an event `OrderCreated` produce the same one. A build that lists no peer event is not checked. | Rename the entity or the event on one side, which changes its ordinal, or leave the event out of the peer's `<events>` list. One name from two origins is always refused, whatever the topic: with one ordinal the origins differ, and with two the specs differ. |

### 21xx — `exeris:detach`

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PLUG-2101` | Detach failed moving the generated sources or updating the ignore file. | Check the cause; the source tree may be partly moved, so check `git status` before rerunning. |
| `EXT-PLUG-2102` | Generated files already existed at the detach target and were left in place. A warning, followed by one `conflict:` line per file; with `-Dexeris.failOnConflict=true` the goal also fails. | Reconcile each listed file by hand. Set `-Dexeris.failOnConflict=true` to make a conflict fail the build. |

### 22xx — `exeris:verify-capabilities`

`EXT-PLUG-2201` is also raised by `exeris:generate` when no later `verify-capabilities` execution
is bound to take the verdict, and by the `CodegenMain` command line, which has no later gate.

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PLUG-2201` | The capability graph has an unsatisfied `@Requires`, a version mismatch, a dependency cycle or a refused kernel requirement (`EXT-PLUG-2207`). | Each problem is listed after the identifier: add the missing `@Provides`, widen the version range, or break the cycle. |
| `EXT-PLUG-2202` | Capability metadata could not be read. | Check the cause; rebuild so the processor rewrites `target/classes/exeris-metadata/`. |
| `EXT-PLUG-2203` | A capability module's compiled classes reference a type the cap-tier Wall forbids. | Remove the listed references from the capability module (ADR-024 predicate 4, ADR-055). |
| `EXT-PLUG-2204` | The cap-tier Wall scan could not read a compiled class. | Check the cause; a clean rebuild usually replaces a corrupt class file. |
| `EXT-PLUG-2205` | The cap-tier Wall guard is switched off. | Remove `exeris.wall.skip=true` unless the exemption is intended. |
| `EXT-PLUG-2206` | The build declares capability modules but the Wall found no compiled classes to scan. | Point `exeris.classesDir` at the compiled classes; until then the Wall is unverified, not satisfied. |
| `EXT-PLUG-2207` | A `@Requires` on a type of `eu.exeris.kernel.spi` or a subpackage names a type that a complete compile classpath of the module does not hold, or carries a version range. Printed as a problem under `EXT-PLUG-2201`. | Correct the type name, or depend on a kernel that has it; remove the range, because the kernel version is the build's pin. An `optional = true` requirement on an absent type is a warning, not a refusal; a range is refused either way. |
| `EXT-PLUG-2208` | A `@Requires` on a kernel SPI type could not be checked because the caller has no compile classpath (the `CodegenMain` command line), or the classpath is incomplete: a main-scope dependency could not be resolved, or a classpath entry is missing or unreadable, and the type is not on the entries that were read. Each such entry is named in a warning. Printed as a warning. | Run `exeris:verify-capabilities`, which reads the module's compile classpath; until then the requirement is unverified, not satisfied, and unless it is optional the `cap-manifest.json` that run wrote is stamped `validated: false`, which the composition runtime refuses to start on. Run `exeris:generate` with the dependency resolved to write a validated one. |

### 23xx — `exeris:verify-runtime`

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PLUG-2301` | Domain metadata could not be read while checking for runtime drivers. | Check the cause; rebuild so the processor rewrites the metadata. |
| `EXT-PLUG-2302` | The generated application has no kernel driver on its runtime classpath. | Add the driver artefact the message names to the module's dependencies, or set `-Dexeris.verifyRuntime.skip=true` if another module runs the generated code. |
| `EXT-PLUG-2303` | `exeris.mainClass` names a class that is not in the build's output directory, so the jar's `Main-Class` would name a class the jar does not hold. | Correct `exeris.mainClass` to a class the build compiles (a project the initializr wrote names `<package>.Application`, which `exeris:generate` writes), or leave it empty; `-Dexeris.verifyRuntime.skip=true` reports it as a warning and does not fail the build. |

### 24xx — `exeris:contract`

| ID | Meaning | What to do |
|---|---|---|
| `EXT-PLUG-2401` | The contract artifact was not written: the capability graph does not resolve (the problems follow the identifier, as in 2201), or the metadata could not be read or `META-INF/exeris/contract/` could not be written. The previous contract is left in place when the graph is the cause. | Fix the listed capability problems, or check the cause for the path, permissions and disk space of `target/classes`. `-Dexeris.contract.skip=true` stops the goal and publishes no contract. |

## Code-generation pipeline — `EXT-GEN`

Logged by the pipeline in `exeris-codegen-java` through `System.Logger`, so they appear inside a
Maven build as well as from the `CodegenMain` command line. A refusal (`EXT-GEN-3003`, and
`EXT-PROC-1033` for an entity outside a `.domain` package) fails the run instead: `exeris:generate`
prints it as its goal failure, and `CodegenMain` prints it and exits
with status 1.

`CodegenMain` (the `exeris-codegen-cli` jar, ADR-097) exits with `0` on success, `1` when generation
was refused or failed, and `2` when its arguments were invalid, and prints a line carrying an
identifier on every non-zero exit. The events it shares with `exeris:generate` carry the plugin's
identifiers: `EXT-PLUG-2001` for the empty-metadata refusal (pass `--allow-empty` for the teardown)
and `EXT-PLUG-2201` for an unresolved capability graph, which the command line always validates
fail-fast.

### 30xx — errors

| ID | Meaning | What to do |
|---|---|---|
| `EXT-GEN-3001` | The codegen command line failed to generate code. | Read the cause printed with it: for an I/O failure, check the path, permissions and disk space of the metadata and output directories. |
| `EXT-GEN-3002` | The codegen command line was given missing or malformed arguments, or a switch it does not know. Exit status 2. | Pass `--metadata-dir` and `--output-dir`, and only the switches the usage text printed under it lists. A switch a newer release added fails on an older jar. |
| `EXT-GEN-3003` | An entity field has a type the generated repository cannot store and read back: a parameterised type other than `List<…>` (`Map`, `Set`, `Optional`, …), a `List` whose element is not a plain type (`List<Map<String, String>>`, `List<List<X>>`, `List<X[]>`), an array (`byte[]`, …), `char` / `Character`, `BigInteger`, or a JDK value type with no static `valueOf(String)` (`LocalTime`, `OffsetTime`, `Duration`, `Period`, `Year`, `YearMonth`, `MonthDay`, `ZoneId`, `ZoneOffset`, `java.util.Date`, `Currency`, `Locale`, `URI`, `URL`, `Object`), or another entity of the build, which no column stores. A `@GraphEdge` field that is neither a `UUID` nor a `List<UUID>` (a `List` of entities included) is refused the same way. So is a `List` of entities of the build that is no inverse collection (no `@Relationship`, a `ONE_TO_MANY` without `mappedBy`, a `MANY_TO_MANY`), and an inverse collection (`ONE_TO_MANY` with `mappedBy`) whose `mappedBy` names no `MANY_TO_ONE` of the target back to the entity, whose target is no entity of the build, or whose element is not its `targetEntity`: no table holds rows for it to read. An enum is never refused. Nothing is generated. Raised by the Java pipeline only: the limit is the Java repository's column encoding. | Declare the field as a `List<…>` of a plain element type (stored as a JSON column) or as a supported scalar (`String`, `UUID`, `Long`, `Integer`, `Short`, `Byte`, `Boolean`, `Float`, `Double`, `BigDecimal`, `Instant`, `LocalDateTime`, `OffsetDateTime`, `ZonedDateTime`, `LocalDate`, an enum) — `BigDecimal` in place of `BigInteger`, a `String` for a time of day or a duration, and the referenced entity's `UUID` key (`UUID customerId`, with `@Relationship(targetEntity = Customer.class)` for a foreign key) in place of a field typed as that entity, and a `List<UUID>` of keys for a collection edge (`List<UUID> relatedIds` for `List<Product> related`). For a `List` of entities, declare the target's key to this entity (`@Relationship(targetEntity = Invoice.class) UUID invoiceId` on `InvoiceLine`) and make the field its inverse (`@Relationship(targetEntity = InvoiceLine.class, relationshipType = ONE_TO_MANY, mappedBy = "invoiceId")`), which holds no column and reads as `null`, or hold the targets' keys as `List<UUID>`. The message names every such field. |
| `EXT-GEN-3004` | The codegen command line could not read the generator catalogue it carries. | `--print-catalogue` found no `META-INF/exeris/generator-catalogue.json` on its classpath: run it from the `exeris-codegen-cli` jar, or with `exeris-codegen-java` on the classpath, of one release. |

### 31xx — warnings

| ID | Meaning | What to do |
|---|---|---|
| `EXT-GEN-3101` | Generation found no domain or capability metadata to generate from. | Usually a compile that failed before the processor ran: fix the compile, then rerun. Nothing is generated and nothing committed is deleted (see `EXT-PLUG-2001`). |
| `EXT-GEN-3102` | An optional `@Requires` has no matching provider, so the requirement is skipped. | Nothing, if the capability is meant to be optional. Otherwise add the `@Provides` the message names, or widen its version range. |
| `EXT-GEN-3103` | The capability graph did not resolve on possibly stale metadata; the post-compile gate decides. | Nothing yet: `exeris:verify-capabilities` checks the freshly compiled metadata later in the same build and fails it with `EXT-PLUG-2201` if the graph is still unresolved. |
| `EXT-GEN-3104` | No base package was given and the entities span more than one package. `Application`, `RuntimeComponents`, `RuntimeLifecycle`, `GeneratedRoutePolicy`, `ApplicationRoutePolicyTest`, `GeneratedRoutePolicyIT` and the generated `testsupport` package go to the package of the entity whose fully-qualified name sorts first, with its trailing `.domain` removed (`com.shop.billing.domain.Invoice` and `com.shop.order.domain.Order` give `com.shop.billing`), and the peer packages go under it as `<basePackage>.peers.<segment>`. | Nothing, if that package suits you. Otherwise set `exeris.basePackage` (`--base-package` on the command line) to the package you want; the warning is not printed when it is set. |
| `EXT-GEN-3105` | The generated integration tests were asked for (`exeris.integrationTests=true`, `--integration-tests`), and the build is outside what they boot: a tenant-partitioned (`TENANT` or `UNIVERSE`) entity with REST routes that declare no access or are public, so the booted application answers `500` to every request ([ADR-105](adr/ADR-105-generated-route-policy-emission.md) obligation 9), an entity with graph metadata or a `@Blob` field, or a `@CapabilityModule`. The message names the first reason found. Nothing is written to the integration-test tree and nothing in it is pruned (ADR-058 Amendment 1). | Declare `@RouteAccess(AUTHENTICATED)` (or permissions) on the tenant-partitioned entity. For a graph, `@Blob` or capability build, nothing, if it should keep that shape: the unit-level generated tests (`exeris.tests`) still cover it. Otherwise switch `exeris.integrationTests` off to silence the warning. |

## Initializr — `EXT-INIT`

Printed by `exeris-initializr`, the command line that writes a new project
([ADR-091](adr/ADR-091-opt-in-application-starter.md), Amendment 5). It exits with `0` on success, `1`
when the write was refused or failed, and `2` when its arguments were invalid, and prints a line
carrying an identifier on every non-zero exit. A `51xx` warning is printed on exit `0`.

### 50xx — errors

| ID | Meaning | What to do |
|---|---|---|
| `EXT-INIT-5001` | The initializr command line (`exeris-initializr`) was given a switch it does not know, a switch without its value, a value for a switch that takes none, a switch more than once, a positional argument, both `--output-dir` and `--zip`, or a value it cannot use (an unknown topology, database or broker, a groupId, artifactId, package or entity name that is not valid, or, for PostgreSQL, an artifactId that does not match `[a-z][a-z0-9]*(-[a-z0-9]+)*`, whose database name PostgreSQL reserves, or that names a service of the compose file; for a workspace, a service name that breaks the rules of `--services`, two services with the same artifactId, package or Java peer segment, `--package` with `--topology=workspace`, `--consumes` or `--frontend` where they do not apply, or a switch `--add-to` does not take, which includes `--broker`; a broker with `--database=h2` or with `--integration-tests`, also for a service added to a workspace that has one, or an artifactId `kafka` with `--broker=kafka` outside a workspace; `--durable-saga` with `--database=h2`, also for a service added to a workspace on H2, an entity named like a type the example saga's sources use, or an entity named like the application class written for a service). Exit status 2. | Pass only the switches the usage text printed under it lists, each as `--switch=value`. |
| `EXT-INIT-5002` | The initializr refused to write a project into a directory that is not empty, or over an archive file that exists; with `--add-to`, the service's directory or `frontend/` exists. Nothing is written. Exit status 1. | Choose another `--output-dir` or `--zip`, or pass `--force` to write over it; files of the same path are replaced and every other file is left in place. With `--add-to`, `--output-dir`, `--zip` and `--force` are refused: choose another `--artifact-id` or remove the directory. |
| `EXT-INIT-5003` | The initializr failed writing the project. Exit status 1. | Read the cause printed with it; check the path, permissions and disk space of the output directory or archive. |
| `EXT-INIT-5004` | `--add-to` names a directory with no `exeris-workspace.json`, one whose descriptor is not JSON the initializr reads, one of a format other than 1, or one that lists two services with a port or a name in common, a `consumes` entry naming no service of the descriptor, or a groupId or package that is not valid. A `backend-only` or `e2e` project is not a workspace. Nothing is written. Exit status 1. | Run `--add-to` on the root of a workspace written by `--topology=workspace`. Do not edit `exeris-workspace.json`; restore it from version control if it was changed. |
| `EXT-INIT-5005` | The service to add has the artifactId, package or Java peer segment (the artifactId lower-cased, hyphens removed) of a service of the workspace or of the root, or is a second frontend: the workspace has one `frontend/`, and the emitted dev proxy has one target. Nothing is written. Exit status 1. | Choose another `--artifact-id` or `--package`, or leave `--frontend` out. |
| `EXT-INIT-5006` | `--consumes` names a service the workspace does not have, or the service being added. Nothing is written. Exit status 1. | Name services the workspace already holds; the message lists them. A service consumes only services written before it. |

### 51xx — warnings

A `51xx` identifier is a warning: the run goes on, the command line prints it to `stderr`, and the
exit status stays `0`.

| ID | Meaning | What to do |
|---|---|---|
| `EXT-INIT-5101` | A shared file that `--add-to` would rewrite (the root `pom.xml`, `docker-compose.yml`, `compose/databases.sql`) does not hash to the value `exeris-workspace.json` records for it, so it was edited by hand, or is gone. It is left as it is, and the lines the new service needs in it are printed under the warning. The new service's own files and the descriptor are written. | Add the printed lines to the file: the `<module>` line, the compose services, the SQL statements. |

## Retired identifiers

A retired identifier is not printed, and its number is never allocated again. Retiring one
moves its row here; `DiagnosticIdTest` fails if a registered identifier is listed in this section.

| ID | Meaning | Retired in |
|---|---|---|
| `EXT-PROC-1013` | `@GraphEdge` is declared more than once on one field. | 0.11.0. Each edge on the field gets its own name and shares the field (`GraphEdgeMetadata.field`). |
| `EXT-PROC-1104` | An entity's derived default table name differs from the plain plural of its class name. | 0.10.0. The default table has followed the SDK plural since 0.9.0; set `tableName` to name any other table. |
| `EXT-PROC-1107` | `@Action(streaming = true)`: the generated stream route does not run the action. | 0.10.0. The per-action stream handler runs the action and streams the events it triggers (ADR-044 Amendment 2). |
