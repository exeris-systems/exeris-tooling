package eu.exeris.tooling.diagnostics;

/**
 * Registry of every stable diagnostic identifier exeris-tooling prints: the annotation processor's
 * {@code javac} diagnostics, the warnings the code-generation pipeline logs, and the
 * {@code exeris-codegen-maven-plugin} failures and warnings. ADR-095 is the contract this type
 * implements.
 *
 * <h2>Format</h2>
 * <pre>
 * EXT     – exeris-tooling prefix, distinct from the kernel's EX- namespace
 * [AREA]  – PROC (annotation processor, inside javac), PLUG (Maven plugin goals),
 *           GEN (code-generation pipeline), INIT (the exeris-initializr command line);
 *           TS is reserved for the TypeScript emitter
 * [ID]    – 4-digit identifier: 1xxx in PROC, 2xxx in PLUG, 3xxx in GEN, 4xxx reserved for TS,
 *           5xxx in INIT
 * </pre>
 *
 * <p>Within an area the hundreds digit groups identifiers by what they were allocated for. In
 * {@code PROC}, {@code GEN} and {@code INIT} it is the kind: {@code x0xx} errors and refusals,
 * {@code x1xx} warnings on an ordinary build, {@code x2xx} the {@code -Aexeris.strict} audit, {@code x9xx}
 * {@code -Aexeris.verbose} notes. In {@code PLUG} it is the goal: {@code 20xx}
 * {@code exeris:generate}, {@code 21xx} {@code exeris:detach}, {@code 22xx}
 * {@code exeris:verify-capabilities}, {@code 23xx} {@code exeris:verify-runtime}, {@code 24xx}
 * {@code exeris:contract}. The group is where an identifier was allocated, not a property it keeps:
 * a diagnostic whose severity changes keeps its identifier. So is the area: an event that two
 * layers report carries the one identifier allocated for it, whichever layer prints it.
 *
 * <h2>Stability</h2>
 * <p>An identifier names one meaning for as long as it exists. The message text after it may be
 * reworded freely; the identifier is what a tool matches on. An identifier is never renumbered
 * and never reused for a different meaning; one that stops being emitted is retired, and its
 * number stays unallocated.
 *
 * <h2>Printed shape</h2>
 * <p>Every message carries its identifier in one fixed position, through {@link #format(String)}:
 * <pre>[Exeris] EXT-PROC-1001: &lt;message&gt;</pre>
 * The {@code [Exeris] } prefix is not always first on the line: {@code javac} puts its own
 * {@code warning: } ahead of it, and Maven prints a goal failure as
 * {@code [ERROR] Failed to execute goal …: [Exeris] EXT-PLUG-2001: …}. A consumer finds an
 * identifier anywhere in a line with the regular expression
 * {@code \[Exeris\] (EXT-[A-Z]+-\d{4}): }.
 *
 * <h2>Placement</h2>
 * <p>This type is the whole of the {@code exeris-diagnostics} artefact, which depends on nothing
 * and uses nothing beyond {@code java.lang}, so every tooling module can depend on it, the
 * build-time-only annotation processor included.
 *
 * <p>{@code docs/diagnostics.md} lists every identifier with what to do about it; a test keeps
 * that table and this registry in step.
 *
 * @since 0.9
 */
public enum DiagnosticId {

    // -----------------------------------------------------------------------
    // EXT-PROC-10xx — declaration refusals (javac ERROR)
    // -----------------------------------------------------------------------

    /**
     * {@code @ExerisDomain}, {@code @Saga}, {@code @CapabilityModule} or {@code @View} is on an
     * element that is not a class or type.
     */
    ANNOTATION_ON_WRONG_ELEMENT("EXT-PROC-1001",
            "A type-level Exeris annotation is on an element that is not a class or type."),

    /** Extracting an enum, entity, saga, capability module or view threw; nothing was written for it. */
    PROCESSING_FAILURE("EXT-PROC-1002",
            "Extracting metadata for an element threw an exception; no metadata was written for it."),

    /** {@code dataScope} and the deprecated {@code tenantScoped} name different tiers. */
    DATA_SCOPE_CONTRADICTS_TENANT_SCOPED("EXT-PROC-1003",
            "@ExerisDomain declares dataScope and tenantScoped with values that contradict each other."),

    /** {@code @RouteAccess(PUBLIC)} on a type or action method that also declares permissions. */
    PUBLIC_ROUTE_WITH_PERMISSIONS("EXT-PROC-1004",
            "@RouteAccess(PUBLIC) is on a type or action method that also declares permissions."),

    /** An action method declares permissions and inherits {@code @RouteAccess(PUBLIC)} from its type. */
    ACTION_PERMISSIONS_ON_INHERITED_PUBLIC_ROUTE("EXT-PROC-1005",
            "An action method declares permissions but inherits @RouteAccess(PUBLIC) from its type."),

    /** A {@code DataScope.UNIVERSE} entity has no owning tenant field. */
    UNIVERSE_WITHOUT_OWNER_FIELD("EXT-PROC-1006",
            "A DataScope.UNIVERSE entity declares no owning tenant field."),

    /** A {@code DataScope.UNIVERSE} entity has no {@code @SharedScope} field. */
    UNIVERSE_WITHOUT_SHARED_SCOPE("EXT-PROC-1007",
            "A DataScope.UNIVERSE entity declares no @SharedScope field."),

    /** The {@code @SharedScope} field is neither {@code UUID} nor {@code String}. */
    SHARED_SCOPE_WRONG_TYPE("EXT-PROC-1008",
            "The @SharedScope field is neither java.util.UUID nor java.lang.String."),

    /** The {@code @SharedScope} field is also the owning tenant field. */
    SHARED_SCOPE_ON_OWNER_FIELD("EXT-PROC-1009",
            "The @SharedScope field is also the entity's owning tenant field."),

    /** The {@code @SharedScope} field is declared required. */
    SHARED_SCOPE_REQUIRED("EXT-PROC-1010",
            "The @SharedScope field is declared required."),

    /** One system-field role marker ({@code @TenantId}, {@code @Version}, …) is on more than one field. */
    SYSTEM_FIELD_ROLE_REPEATED("EXT-PROC-1011",
            "A system-field role marker is declared on more than one field."),

    /** A system-field role marker and the matching {@code @ExerisDomain} override name different fields. */
    SYSTEM_FIELD_ROLE_CONFLICTS_WITH_OVERRIDE("EXT-PROC-1012",
            "A system-field role marker and the matching @ExerisDomain override name different fields."),

    // EXT-PROC-1013 is retired (docs/diagnostics.md, "Retired identifiers") and is never allocated again.

    /**
     * {@code @ExerisDomain(realTimeApi = true)} on a {@code TENANT} or {@code UNIVERSE} entity: kernel
     * events carry no isolation key, so the generated live view would send every tenant's events to
     * every subscriber.
     */
    REAL_TIME_API_ON_TENANT_PARTITIONED("EXT-PROC-1014",
            "@ExerisDomain(realTimeApi = true) is on a TENANT or UNIVERSE entity; "
                    + "its live view cannot be isolated per tenant."),

    /**
     * An {@code @ExerisDomain} type declares no field named by its primary key: the field
     * {@code primaryKeyField} names, else {@code id}. Every generated artefact identifies a row by it.
     */
    ENTITY_WITHOUT_ID_FIELD("EXT-PROC-1015",
            "An @ExerisDomain type declares no field with its primary key's name."),

    /**
     * The primary key field of an {@code @ExerisDomain} type is not a {@code java.util.UUID}: the
     * kernel identifies an entity's event stream and graph node by a UUID (ADR-104).
     */
    PRIMARY_KEY_NOT_UUID("EXT-PROC-1018",
            "The primary key field of an @ExerisDomain type is not a java.util.UUID."),

    /**
     * An {@code @ExerisDomain} type renames its primary key with {@code primaryKeyField} and also
     * declares a field {@code id}: the rename would move the key off an existing {@code id} column.
     */
    PRIMARY_KEY_RENAMED_BESIDE_ID("EXT-PROC-1019",
            "An @ExerisDomain type renames its primary key and also declares a field 'id'."),

    /**
     * A {@code @DomainEvent}'s name is a frame name the generated streams reserve
     * ({@code stream-error}, {@code keep-alive}, and the {@code EventSource} event types
     * {@code message}, {@code open}, {@code error}): a frame carrying the event would be read as the
     * reserved one.
     */
    DOMAIN_EVENT_NAME_RESERVED("EXT-PROC-1016",
            "A @DomainEvent's name is a frame name the generated streams reserve."),

    /**
     * A streaming action's result-frame name — {@code @Action.streamEventType}, or the action name
     * when it is blank — is a reserved frame name or the name of an event the action triggers, so
     * the client could not tell the result frame from the other.
     */
    STREAM_EVENT_TYPE_COLLIDES("EXT-PROC-1017",
            "A streaming action's result-frame name is reserved or names an event the action triggers."),

    /**
     * A parameter of an {@code @Action} method carries neither {@code @ActionParam} nor {@code @QueryParam}.
     * The generated handler cannot bind an unannotated parameter from the action request body or query string.
     */
    ACTION_PARAMETER_WITHOUT_ACTION_PARAM("EXT-PROC-1020",
            "A parameter of an @Action method carries neither @ActionParam nor @QueryParam annotation."),

    /**
     * An {@code @ExerisDomain} type carries {@code @PrimaryKey} with a {@code strategy} other than
     * {@code UUID} or {@code UUID_DATABASE}: the kernel identifies an entity's event stream and graph
     * node by a UUID (ADR-104).
     */
    PRIMARY_KEY_STRATEGY_REFUSED("EXT-PROC-1021",
            "@PrimaryKey declares a generation strategy other than UUID or UUID_DATABASE."),

    /**
     * An {@code @Action} parameter carrying {@code @QueryParam} has a type the generated handler
     * cannot convert from a query-string value.
     */
    QUERY_PARAMETER_TYPE_UNSUPPORTED("EXT-PROC-1022",
            "An @Action parameter bound from the query string has a type with no conversion from text."),

    /**
     * A streaming {@code @Action} declares a {@code @QueryParam} parameter; a streaming action reads
     * its parameters from the request body only.
     */
    QUERY_PARAMETER_ON_STREAMING_ACTION("EXT-PROC-1023",
            "A streaming @Action declares a @QueryParam parameter; it takes body parameters only."),

    /**
     * {@code @ActionParam(name)} declares a name that is not a Java name; the generated handler and
     * client use the parameter name as a record component, a local and a method parameter.
     */
    ACTION_PARAM_NAME_NOT_A_NAME("EXT-PROC-1024",
            "@ActionParam(name) is not a Java name."),

    /**
     * {@code @SagaStep(compensation)} names no method with a compatible signature on the {@code @Saga}
     * host type.
     */
    SAGA_STEP_COMPENSATION_METHOD_NOT_FOUND("EXT-PROC-1025",
            "@SagaStep(compensation) names no method with a compatible signature on the @Saga host type."),

    /**
     * {@code @SagaStep(order)} is duplicated among steps that are not all parallel.
     */
    SAGA_STEP_ORDER_DUPLICATE("EXT-PROC-1026",
            "@SagaStep(order) is duplicated among steps that are not all parallel."),

    /**
     * The sequence of {@code @SagaStep(order)} values has a gap.
     */
    SAGA_STEP_ORDER_GAP("EXT-PROC-1027",
            "@SagaStep(order) sequence has a gap."),

    /**
     * The sequence of {@code @SagaStep(order)} values does not start at 1.
     */
    SAGA_STEP_ORDER_NOT_STARTING_AT_ONE("EXT-PROC-1028",
            "@SagaStep(order) sequence does not start at 1."),

    /**
     * {@code @SagaStep(compensation)} names a saga step: the generated flow emits one method per
     * step and one per compensation, and a step cannot also be a compensation.
     */
    SAGA_STEP_COMPENSATION_NAMES_A_STEP("EXT-PROC-1029",
            "@SagaStep(compensation) names a saga step, not a separate compensation method."),

    /**
     * {@code @Schedule} is declared on an element; the kernel issues no service principal at 1.0, so
     * a declared job is refused whatever its action requires (kernel ADR-057 Amendment A1).
     */
    SCHEDULE_REFUSED("EXT-PROC-1030",
            "@Schedule is refused at build time."),

    /**
     * {@code @Blob} is declared on a field of an entity whose {@code dataScope} is {@code GLOBAL}.
     * Global scope leaves the storage isolation key empty, so blob operations are unstorable by
     * construction (SDK ADR-072 obligation 30, kernel ADR-056).
     */
    BLOB_ON_GLOBAL_ENTITY("EXT-PROC-1031",
            "@Blob is declared on a field of an entity whose dataScope is GLOBAL."),

    /**
     * {@code @Blob} is declared on a field whose type is not {@code BlobRef}. The generated routes,
     * repository and client handle the attachment through the kernel blob reference type.
     */
    BLOB_FIELD_NOT_BLOB_REF("EXT-PROC-1032",
            "@Blob is declared on a field whose type is not eu.exeris.kernel.spi.storage.blob.BlobRef."),

    /**
     * An entity's package does not end in {@code .domain}. The generated application derives the
     * packages of the entity's repository, service, handler and event types by replacing that
     * suffix. Printed by the processor on the entity, and by the code-generation pipeline for
     * metadata it is handed directly, before anything is written.
     */
    ENTITY_PACKAGE_NOT_DOMAIN("EXT-PROC-1033",
            "An entity's package does not end in .domain."),

    /**
     * An {@code @ExerisDomain} entity lacks a public getter or setter that the generated
     * application calls on it, such as the repository binding and reading a column or a handler
     * resetting a server-owned property.
     */
    ENTITY_ACCESSOR_MISSING("EXT-PROC-1034",
            "An @ExerisDomain entity lacks a public accessor the generated application calls."),

    /**
     * A declaration that only the generated HTTP surface honours (an {@code @Action}, a live view,
     * a {@code @Blob} field, an internal client, or a handler-published {@code @DomainEvent}) sits
     * on an entity that declares {@code restApi = false}.
     */
    REST_SURFACE_WITHOUT_REST_API("EXT-PROC-1035",
            "A declaration only the HTTP surface honours is on an entity with restApi = false."),

    /**
     * A {@code @Saga} trigger of type {@code SCHEDULED} is declared, directly or through the
     * deprecated {@code SCHEDULE}. A scheduled start runs with no principal bound, and the kernel
     * issues no service principal at 1.0.
     */
    SAGA_TRIGGER_SCHEDULED_REFUSED("EXT-PROC-1036",
            "A @Saga trigger of type SCHEDULED is refused: a scheduled start runs with no principal."),

    /**
     * A {@code @Saga} trigger of type {@code API} is declared on a {@code @Saga} type without
     * {@code @ExerisDomain}, which has no entity to host the start route.
     */
    SAGA_TRIGGER_API_ON_STANDALONE_SAGA("EXT-PROC-1037",
            "A @Saga trigger of type API is declared on a type without @ExerisDomain."),

    /**
     * A {@code @Saga} trigger of type {@code EVENT} names no event, or names one that does not
     * resolve to exactly one {@code @DomainEvent} of the build.
     */
    SAGA_TRIGGER_EVENT_SOURCE_UNRESOLVED("EXT-PROC-1038",
            "A @Saga trigger of type EVENT does not name exactly one @DomainEvent of this build."),

    /**
     * {@code @Field(writeOnly = true)} is written on a field of an {@code @ExerisDomain} entity
     * whose {@code restApi} is true. No generator keeps the field out of a response, so the
     * generated routes would return it.
     */
    WRITE_ONLY_FIELD_ON_REST_ENTITY("EXT-PROC-1039",
            "@Field(writeOnly = true) is declared on a field of an entity with generated routes."),

    /**
     * A {@code static} method carries {@code @Action}. The generated handler loads one row, calls
     * the method on it and writes the row back, which a static method has no row for.
     */
    STATIC_ACTION("EXT-PROC-1040",
            "@Action is declared on a static method."),

    // -----------------------------------------------------------------------
    // EXT-PROC-11xx — warnings on an ordinary build (javac WARNING)
    // -----------------------------------------------------------------------

    /** {@code @ExerisDomain.tenantScoped} is deprecated; it is read as a fallback for this build. */
    TENANT_SCOPED_DEPRECATED("EXT-PROC-1101",
            "@ExerisDomain.tenantScoped is deprecated for removal; it is read as a fallback."),

    /** A deprecated {@code @Validation} attribute is set; it is read as a fallback for this build. */
    VALIDATION_ATTRIBUTE_DEPRECATED("EXT-PROC-1102",
            "A deprecated @Validation attribute is set; it is read as a fallback."),

    /** {@code @Validation.validateOn} holds a value other than CREATE or UPDATE; it is dropped. */
    VALIDATE_ON_UNRECOGNISED("EXT-PROC-1103",
            "@Validation.validateOn holds an unrecognised value, which is dropped."),

    // EXT-PROC-1104 is retired (docs/diagnostics.md, "Retired identifiers") and is never allocated again.

    /** {@code @SharedScope} on an entity that is not {@code DataScope.UNIVERSE}; it is not recorded. */
    SHARED_SCOPE_OUTSIDE_UNIVERSE("EXT-PROC-1105",
            "@SharedScope is on an entity that is not DataScope.UNIVERSE, so it has no effect."),

    /** {@code @Bind(source = STATIC | NONE)} carries attributes that are ignored. */
    BIND_WITHOUT_SOURCE_IGNORED("EXT-PROC-1106",
            "@Bind with source STATIC or NONE carries attributes that are ignored."),

    // EXT-PROC-1107 is retired (docs/diagnostics.md, "Retired identifiers") and is never allocated again.

    /** {@code @Field} is on a static or transient field, which is not persisted. */
    FIELD_ON_STATIC_OR_TRANSIENT("EXT-PROC-1108",
            "@Field is on a static or transient field, which is not persisted."),

    /**
     * A deprecated {@code @Saga.SagaTrigger.TriggerType} constant is set; it is read as its replacement.
     */
    SAGA_TRIGGER_CONSTANT_DEPRECATED("EXT-PROC-1109",
            "A deprecated @Saga.SagaTrigger.TriggerType constant is set; it is read as its replacement."),

    /**
     * {@code @RouteAccess}, a non-empty {@code @ExerisDomain.permissions} or {@code @NavMenu} is on
     * an entity that declares {@code restApi = false}, so it has no route or page to shape.
     */
    ROUTE_DECLARATION_WITHOUT_REST_API("EXT-PROC-1110",
            "A route or navigation declaration is on an entity with restApi = false and has no effect."),

    /**
     * An {@code API} trigger sets {@code httpPath}, or an {@code httpMethod} other than
     * {@code POST}. Neither is carried to the generated application, whose start route is fixed.
     */
    SAGA_TRIGGER_ROUTE_NOT_DECLARABLE("EXT-PROC-1111",
            "An API trigger sets httpPath or httpMethod, which the generated start route ignores."),

    // -----------------------------------------------------------------------
    // EXT-PROC-12xx — the -Aexeris.strict audit (javac WARNING, opt-in)
    // -----------------------------------------------------------------------

    /** An annotation attribute is set that no code generator consumes. */
    STRICT_INERT_ATTRIBUTE("EXT-PROC-1201",
            "An annotation attribute is set that no code generator consumes."),

    /** An annotation the processor reads is set, but no code generator consumes it. */
    STRICT_INERT_ANNOTATION("EXT-PROC-1202",
            "An annotation is set that the processor reads but no code generator consumes."),

    /** An SDK annotation is set that the processor never reads. */
    STRICT_UNREAD_ANNOTATION("EXT-PROC-1203",
            "An SDK annotation is set that the processor never reads."),

    // -----------------------------------------------------------------------
    // EXT-PROC-19xx — the -Aexeris.verbose trail (javac NOTE, opt-in)
    // -----------------------------------------------------------------------

    /** Per-element progress: what is being processed and what metadata was written. */
    VERBOSE_PROGRESS("EXT-PROC-1901",
            "Progress trace: an element is being processed, or its metadata was written."),

    /** The source of an element could not be read for the ADR-042 digest; the digest is omitted. */
    VERBOSE_SOURCE_UNREADABLE("EXT-PROC-1902",
            "An element's source could not be read for the ADR-042 digest, which is omitted."),

    // -----------------------------------------------------------------------
    // EXT-PLUG-20xx — exeris:generate
    // -----------------------------------------------------------------------

    /** Generation found no entities but would delete a committed generated tree; it refused. */
    EMPTY_METADATA_REFUSED("EXT-PLUG-2001",
            "No @ExerisDomain metadata was found, and generation refused to delete the committed generated tree."),

    /** Main-source generation failed on I/O. */
    GENERATION_FAILED("EXT-PLUG-2002",
            "Source generation failed reading metadata or writing the generated tree."),

    /** Generated-test emission failed on I/O. */
    TEST_GENERATION_FAILED("EXT-PLUG-2003",
            "Test generation failed reading metadata or writing the generated test tree."),

    /** The generated code imports an artefact the classpath that compiles it does not carry. */
    GENERATED_IMPORT_NOT_ON_CLASSPATH("EXT-PLUG-2004",
            "The generated code imports an artefact that is not on the classpath it is compiled against."),

    /** Generated-integration-test emission failed on I/O. */
    INTEGRATION_TEST_GENERATION_FAILED("EXT-PLUG-2005",
            "Integration-test generation failed reading metadata or writing the generated integration-test tree."),

    /** A declared peer's contract artifact could not be read or does not hold up. */
    PEER_CONTRACT_REFUSED("EXT-PLUG-2006",
            "A declared peer's contract artifact was refused."),

    /** A peer entity was written against a different metadata schema version than this build's. */
    PEER_ENTITY_SCHEMA_SKEW("EXT-PLUG-2007",
            "A peer entity's schemaVersion differs from this build's."),

    /** The metadata generation would read was written before an entity source last changed. */
    METADATA_OLDER_THAN_SOURCES("EXT-PLUG-2008",
            "The metadata generation reads is older than the entity sources, and nothing was generated."),

    /** Two events of the build and its opted peers share an ordinal, or one name with two specs. */
    PEER_EVENT_COLLISION("EXT-PLUG-2009",
            "Two events of this build and its listed peer events cannot be registered together."),

    // -----------------------------------------------------------------------
    // EXT-PLUG-21xx — exeris:detach
    // -----------------------------------------------------------------------

    /** Detach failed on I/O while moving files or editing the ignore file. */
    DETACH_FAILED("EXT-PLUG-2101",
            "Detach failed moving the generated sources or updating the ignore file."),

    /** Generated files already existed at the detach target and were left in place. */
    DETACH_CONFLICTS("EXT-PLUG-2102",
            "Generated files already existed at the detach target and were left in place."),

    // -----------------------------------------------------------------------
    // EXT-PLUG-22xx — exeris:verify-capabilities (and generate's capability pass)
    // -----------------------------------------------------------------------

    /** The capability graph has an unsatisfied {@code @Requires}, a version mismatch or a cycle. */
    CAPABILITY_GRAPH_UNRESOLVED("EXT-PLUG-2201",
            "The capability graph has an unsatisfied @Requires, a version mismatch or a dependency cycle."),

    /** Capability metadata could not be read. */
    CAPABILITY_VERIFICATION_FAILED("EXT-PLUG-2202",
            "Capability metadata could not be read."),

    /** A capability module's compiled classes reference a type the cap-tier Wall forbids. */
    CAP_TIER_WALL_VIOLATED("EXT-PLUG-2203",
            "A capability module's compiled classes reference a type the cap-tier Wall forbids."),

    /** The cap-tier Wall scan could not read a compiled class. */
    CAP_TIER_WALL_SCAN_FAILED("EXT-PLUG-2204",
            "The cap-tier Wall scan could not read a compiled class."),

    /** The cap-tier Wall guard is switched off with {@code exeris.wall.skip=true}. */
    CAP_TIER_WALL_DISABLED("EXT-PLUG-2205",
            "The cap-tier Wall guard is switched off."),

    /** The build declares capability modules but the Wall found no compiled classes to scan. */
    CAP_TIER_WALL_SCANNED_NOTHING("EXT-PLUG-2206",
            "The build declares capability modules but the cap-tier Wall found no compiled classes to scan."),

    /**
     * A {@code @Requires} on a type of the kernel SPI namespace that the kernel the build pins does
     * not have, or that carries a version range.
     */
    CAP_KERNEL_REQUIRES_REFUSED("EXT-PLUG-2207",
            "A @Requires on a kernel SPI type names a type the pinned kernel lacks or carries a range."),

    /** A {@code @Requires} on a kernel SPI type could not be checked: no classpath to read. */
    CAP_KERNEL_REQUIRES_UNVERIFIED("EXT-PLUG-2208",
            "A @Requires on a kernel SPI type could not be checked against the pinned kernel."),

    // -----------------------------------------------------------------------
    // EXT-PLUG-23xx — exeris:verify-runtime
    // -----------------------------------------------------------------------

    /** Domain metadata could not be read while checking runtime drivers. */
    RUNTIME_METADATA_UNREADABLE("EXT-PLUG-2301",
            "Domain metadata could not be read while checking for runtime drivers."),

    /** The generated application has no kernel driver on its runtime classpath. */
    RUNTIME_DRIVER_MISSING("EXT-PLUG-2302",
            "The generated application has no kernel driver on its runtime classpath."),

    /** {@code exeris.mainClass} names a class that is not in the build's output directory. */
    RUNTIME_MAIN_CLASS_MISSING("EXT-PLUG-2303",
            "exeris.mainClass names a class that is not in the build's output directory."),

    // -----------------------------------------------------------------------
    // EXT-PLUG-24xx — exeris:contract
    // -----------------------------------------------------------------------

    /** The contract artifact could not be built or written. */
    CONTRACT_NOT_BUILT("EXT-PLUG-2401",
            "The contract artifact could not be built."),

    // -----------------------------------------------------------------------
    // EXT-GEN-30xx — code-generation pipeline errors
    // -----------------------------------------------------------------------

    /** The {@code CodegenMain} command line failed to generate; the cause follows. */
    CLI_GENERATION_FAILED("EXT-GEN-3001",
            "The codegen command line failed to generate code."),

    /**
     * The {@code CodegenMain} command line was given missing or malformed arguments, or a switch it
     * does not know; it exits with status 2.
     */
    CLI_ARGUMENTS_INVALID("EXT-GEN-3002",
            "The codegen command line was given missing or malformed arguments."),

    /**
     * An entity field's type is one the generated repository cannot store and read back — a
     * parameterised type other than {@code List<…>}, an array, {@code char} or {@code Character},
     * {@code BigInteger}, or a JDK value type with no static {@code valueOf(String)} such as
     * {@code LocalTime} or {@code Duration} — or a type naming another entity of the build, whose
     * reference is held as that entity's {@code UUID} key instead. Nothing is generated.
     */
    FIELD_TYPE_NOT_PERSISTABLE("EXT-GEN-3003",
            "An entity field has a type the generated repository cannot store and read back."),

    /**
     * {@code CodegenMain --print-catalogue} could not read the generator catalogue
     * ({@code META-INF/exeris/generator-catalogue.json}) from its own classpath (ADR-097).
     */
    CLI_CATALOGUE_UNREADABLE("EXT-GEN-3004",
            "The codegen command line could not read the generator catalogue it carries."),

    // -----------------------------------------------------------------------
    // EXT-GEN-31xx — code-generation pipeline warnings
    // -----------------------------------------------------------------------

    /** Generation found neither domain nor capability metadata in the metadata directory. */
    NO_METADATA_FOUND("EXT-GEN-3101",
            "Generation found no domain or capability metadata to generate from."),

    /** An optional {@code @Requires} has no matching provider; the requirement is skipped. */
    OPTIONAL_REQUIREMENT_UNSATISFIED("EXT-GEN-3102",
            "An optional @Requires has no matching provider, so the requirement is skipped."),

    /**
     * The capability graph did not resolve on metadata that may be stale; the verdict is left to
     * the post-compile {@code exeris:verify-capabilities} gate.
     */
    CAPABILITY_GRAPH_DEFERRED("EXT-GEN-3103",
            "The capability graph did not resolve on possibly stale metadata; the post-compile gate decides."),

    /**
     * No base package was given and the entities span more than one package; the bootstrap
     * classes go to the package of the entity whose fully-qualified name sorts first.
     */
    BASE_PACKAGE_INFERRED("EXT-GEN-3104",
            "No base package was given and the entities span several packages; the first entity's package is used."),

    /**
     * The generated integration tests were asked for, and the build is outside what they boot:
     * a tenant-partitioned entity whose routes declare no access or are public, the graph or
     * storage subsystem, or a capability composition. Nothing is written and nothing is pruned.
     */
    INTEGRATION_TESTS_WITHHELD("EXT-GEN-3105",
            "The generated integration tests are withheld: the build is outside what they boot."),

    // -----------------------------------------------------------------------
    // EXT-INIT-50xx — the exeris-initializr command line, errors
    // -----------------------------------------------------------------------

    /**
     * The {@code exeris-initializr} command line was given an argument it does not know, a switch
     * without its value, a positional argument, or a value it cannot use; it exits with status 2.
     */
    INITIALIZR_ARGUMENTS_INVALID("EXT-INIT-5001",
            "The initializr command line was given missing, unknown or malformed arguments."),

    /**
     * The {@code exeris-initializr} command line refuses to write a project into a directory that
     * is not empty, or over an archive that exists, without {@code --force}; nothing is written.
     */
    INITIALIZR_TARGET_NOT_EMPTY("EXT-INIT-5002",
            "The initializr refused to write into a non-empty directory or over an existing archive."),

    /** The {@code exeris-initializr} command line failed writing the project; the cause follows. */
    INITIALIZR_WRITE_FAILED("EXT-INIT-5003",
            "The initializr failed to write the project."),

    /**
     * {@code --add-to} names a directory with no {@code exeris-workspace.json}, one that is not
     * JSON of the subset the initializr reads, or one of a format other than 1; nothing is
     * written and the command line exits with status 1.
     */
    INITIALIZR_WORKSPACE_UNREADABLE("EXT-INIT-5004",
            "The directory is not a workspace the initializr wrote: its descriptor is missing or unreadable."),

    /**
     * The service to add has the artifactId, package or Java peer segment of a service of the
     * workspace, or is a second frontend; nothing is written and the command line exits with
     * status 1.
     */
    INITIALIZR_SERVICE_CONFLICT("EXT-INIT-5005",
            "The service collides with a service of the workspace, or is a second frontend."),

    /**
     * {@code --consumes} names a service the workspace does not have, or the service being added;
     * nothing is written and the command line exits with status 1.
     */
    INITIALIZR_PEER_UNKNOWN("EXT-INIT-5006",
            "A peer the service consumes is not a service of the workspace."),

    // -----------------------------------------------------------------------
    // EXT-INIT-51xx — the exeris-initializr command line, warnings
    // -----------------------------------------------------------------------

    /**
     * A shared file of a workspace that {@code --add-to} would rewrite has changed since the
     * initializr wrote it. The file is left as it is, the lines to add follow, and the command line
     * exits with status 0.
     */
    INITIALIZR_SHARED_FILE_EDITED("EXT-INIT-5101",
            "A shared file of the workspace was edited by hand, so it is left as it is; the lines to add follow.");


    /** Prepended to every message, ahead of the identifier. */
    public static final String PREFIX = "[Exeris] ";

    private final String code;
    private final String meaning;

    DiagnosticId(String code, String meaning) {
        this.code = code;
        this.meaning = meaning;
    }

    /**
     * Returns the stable identifier as it is printed in a message, e.g. {@code EXT-PROC-1001}.
     *
     * @return the identifier, in the form {@code EXT-<STAGE>-<nnnn>}
     */
    public String code() {
        return code;
    }

    /**
     * Returns one line saying what the diagnostic means, independent of the element it is reported on.
     *
     * @return the one-line meaning of this identifier
     */
    public String meaning() {
        return meaning;
    }

    /**
     * The message as printed: {@code [Exeris] <code>: <message>}.
     *
     * @param message the human-readable text; it follows the identifier unchanged
     * @return {@link #PREFIX}, the identifier, a colon and a space, then {@code message}
     */
    public String format(String message) {
        return PREFIX + code + ": " + message;
    }
}
