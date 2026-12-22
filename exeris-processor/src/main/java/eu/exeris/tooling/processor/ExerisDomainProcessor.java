package eu.exeris.tooling.processor;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.auto.service.AutoService;
import com.sun.source.util.Trees;
import eu.exeris.sdk.sourcemodel.ast.ActionMetadata;
import eu.exeris.sdk.sourcemodel.ast.ActionParamMetadata;
import eu.exeris.sdk.sourcemodel.ast.BindSource;
import eu.exeris.sdk.sourcemodel.ast.BindingMetadata;
import eu.exeris.sdk.sourcemodel.ast.BlobMetadata;
import eu.exeris.sdk.sourcemodel.ast.BlockType;
import eu.exeris.sdk.sourcemodel.ast.CapabilityModuleMetadata;
import eu.exeris.sdk.sourcemodel.ast.ComponentNodeMetadata;
import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.EnumMetadata;
import eu.exeris.sdk.sourcemodel.ast.EventSourcedMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.sdk.sourcemodel.ast.GraphEdgeMetadata;
import eu.exeris.sdk.sourcemodel.ast.GraphMetadata;
import eu.exeris.sdk.sourcemodel.ast.GraphPropertyMetadata;
import eu.exeris.sdk.sourcemodel.ast.InternalApiMetadata;
import eu.exeris.sdk.sourcemodel.ast.NavMenuMetadata;
import eu.exeris.sdk.sourcemodel.ast.ParamSource;
import eu.exeris.sdk.sourcemodel.ast.ProvidesMetadata;
import eu.exeris.sdk.sourcemodel.ast.RegionMetadata;
import eu.exeris.sdk.sourcemodel.ast.RelationshipMetadata;
import eu.exeris.sdk.sourcemodel.ast.RequiresMetadata;
import eu.exeris.sdk.sourcemodel.ast.RouteAccess;
import eu.exeris.sdk.sourcemodel.ast.SagaMetadata;
import eu.exeris.sdk.sourcemodel.ast.SagaStepMetadata;
import eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata;
import eu.exeris.sdk.sourcemodel.ast.UIMetadata;
import eu.exeris.sdk.sourcemodel.ast.ViewKind;
import eu.exeris.sdk.sourcemodel.ast.ViewMetadata;
import eu.exeris.sdk.sourcemodel.mutation.BaselineTrust;
import eu.exeris.sdk.sourcemodel.mutation.SourceDigest;
import eu.exeris.tooling.diagnostics.DiagnosticId;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.Filer;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedOptions;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;
import javax.tools.Diagnostic;
import javax.tools.FileObject;
import javax.tools.StandardLocation;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Compile-time annotation processor for Exeris SDK annotations.
 * <p>
 * Processes {@code @ExerisDomain} and {@code @Saga} annotated classes,
 * extracts domain metadata, validates annotations, and writes JSON
 * metadata files for code generators.
 *
 * <h2>Output</h2>
 * For each processed domain class, generates a JSON file in
 * {@code exeris-metadata/} containing complete domain metadata.
 *
 * @since 0.1
 */
@AutoService(Processor.class)
@SupportedAnnotationTypes({
        "eu.exeris.sdk.annotation.ExerisDomain",
        "eu.exeris.sdk.annotation.Saga",
        "eu.exeris.sdk.annotation.capability.CapabilityModule",
        "eu.exeris.sdk.annotation.View",
        "eu.exeris.sdk.annotation.Schedule"
})
@SupportedOptions({ExerisDomainProcessor.OPTION_VERBOSE, ExerisDomainProcessor.OPTION_STRICT,
        ExerisDomainProcessor.OPTION_METADATA_ONLY})
@SuppressWarnings({
        "PMD.TooManyMethods",
        "PMD.CouplingBetweenObjects"
})
public class ExerisDomainProcessor extends AbstractProcessor {

    /**
     * Metadata output directory name.
     */
    public static final String METADATA_DIR = "exeris-metadata";

    /**
     * Annotation processor option that opts in to per-entity progress notes
     * and full stack traces on processing failures. Pass via
     * {@code -Aexeris.verbose=true} to {@code javac} (or
     * {@code <compilerArg>-Aexeris.verbose=true</compilerArg>} in the
     * Maven compiler plugin).
     */
    public static final String OPTION_VERBOSE = "exeris.verbose";

    /**
     * Annotation processor option that opts in to a build-time completeness
     * audit: a per-attribute WARNING whenever the author sets an annotation
     * attribute that <em>no</em> code generator consumes (see
     * {@link #INERT_ATTRIBUTES}). Off by default so ordinary builds stay quiet;
     * pass {@code -Aexeris.strict=true} to {@code javac} (or
     * {@code <compilerArg>-Aexeris.strict=true</compilerArg>} in the Maven
     * compiler plugin) to enable it.
     */
    public static final String OPTION_STRICT = "exeris.strict";

    /**
     * Annotation processor option that declares the compilation's metadata is read by a consumer
     * that generates no kernel application, such as a conformance kit or an editor. It skips the
     * refusals that only the generated application needs: an entity package that does not end
     * in {@code .domain} ({@code EXT-PROC-1033}), an accessor the generated code calls but the
     * entity lacks ({@code EXT-PROC-1034}), a {@code writeOnly} field of an entity with generated
     * routes ({@code EXT-PROC-1039}) and a {@code static} {@code @Action} method
     * ({@code EXT-PROC-1040}). The metadata written is the same either way. Off by
     * default: the processor's metadata feeds the kernel-target generators. Pass
     * {@code -Aexeris.metadataOnly=true} to {@code javac} to enable it.
     */
    public static final String OPTION_METADATA_ONLY = "exeris.metadataOnly";

    /** Attribute name shared by {@code @Saga} and the capability {@code @Provides}/{@code @Requires}. */
    private static final String VERSION_ATTRIBUTE = "version";
    private static final String PERMISSIONS_ATTRIBUTE = "permissions";
    private static final String BADGE_COLOR_ATTRIBUTE = "badgeColor";
    private static final String NAV_MENU = "NavMenu";
    /** Attribute, annotation and FQN names read from more than two places in this processor. */
    private static final String GRAPH = "Graph";
    private static final String GRAPH_EDGE = "GraphEdge";
    private static final String GRAPH_PROPERTY = "GraphProperty";
    private static final String RELATIONSHIP = "Relationship";
    private static final String VALIDATION = "Validation";
    private static final String AGGREGATE_ATTRIBUTE = "aggregate";
    private static final String ASYNC_ATTRIBUTE = "async";
    private static final String CACHE_REGION_ATTRIBUTE = "cacheRegion";
    private static final String CACHE_TTL_ATTRIBUTE = "cacheTtl";
    private static final String CACHEABLE_ATTRIBUTE = "cacheable";
    private static final String DATA_TYPE_ATTRIBUTE = "dataType";
    private static final String VALIDATION_FQN = "eu.exeris.sdk.annotation.Validation";
    private static final String FULL_TEXT_SEARCH_ATTRIBUTE = "fullTextSearch";
    private static final String GRAPHQL_API_ATTRIBUTE = "graphqlApi";
    private static final String INTERNAL_CLIENT_ATTRIBUTE = "internalClient";
    private static final String MODULE_ATTRIBUTE = "module";
    private static final String PARALLEL_ATTRIBUTE = "parallel";
    private static final String REST_API_ATTRIBUTE = "restApi";
    private static final String WRITE_ONLY_ATTRIBUTE = "writeOnly";
    private static final String FIELD_FQN = "eu.exeris.sdk.annotation.Field";
    private static final String SEARCH_CONFIG_ATTRIBUTE = "searchConfig";
    private static final String SEARCHABLE_ATTRIBUTE = "searchable";
    private static final String STRATEGY_ATTRIBUTE = "strategy";
    private static final String TIMEOUT_ATTRIBUTE = "timeout";
    private static final String UNIQUE_ATTRIBUTE = "unique";
    private static final String VALIDATION_ATTRIBUTE = "validation";
    private static final String WEIGHTED_ATTRIBUTE = "weighted";
    /** The simple name of the SDK annotation that declares a domain event. */
    private static final String DOMAIN_EVENT = "DomainEvent";

    /** The {@code @DomainEvent} attribute naming the event; the nested-class form does not read it. */
    private static final String EVENT_NAME_ATTRIBUTE = "name";

    /**
     * The frame names the generated SSE streams reserve: {@code stream-error} for a failure after
     * the response head, {@code keep-alive} for the heartbeat (ADR-044 obligation 2, Amendment 2
     * decision 2), and the event types a browser {@code EventSource} dispatches itself —
     * {@code message} for an unnamed frame, {@code open} and {@code error} for the connection —
     * which a client built on it could not tell from a frame of the same name. An event or a
     * result frame of one of these names is refused.
     */
    private static final List<String> RESERVED_FRAME_NAMES =
            List.of("stream-error", "keep-alive", "message", "open", "error");
    /** The {@code @DomainEvent} attribute naming the field a {@code FIELD_CHANGED} event watches. */
    private static final String EVENT_FIELD_ATTRIBUTE = "field";

    /** {@code @GraphEdge}, and the container javac synthesises when it is repeated on one field. */
    private static final String GRAPH_EDGE_FQN = "eu.exeris.sdk.annotation.GraphEdge";

    private static final String GRAPH_EDGES_FQN = "eu.exeris.sdk.annotation.GraphEdges";

    /** {@code @GraphProperty}, read on fields under a type-level {@code @Graph}. */
    private static final String GRAPH_PROPERTY_FQN = "eu.exeris.sdk.annotation.GraphProperty";

    /** {@code @SagaStep}, and the container javac synthesises when it is repeated on one method. */
    private static final String SAGA_FQN = "eu.exeris.sdk.annotation.Saga";
    private static final String SAGA_STEP_FQN = "eu.exeris.sdk.annotation.SagaStep";

    private static final String SAGA_STEPS_FQN = "eu.exeris.sdk.annotation.SagaSteps";

    /** {@code @RouteAccess}, and the {@code @Action} it is read beside. */
    private static final String ROUTE_ACCESS_FQN = "eu.exeris.sdk.annotation.RouteAccess";

    /** {@code @Schedule}, refused at build time (kernel ADR-057 Amendment A1). */
    private static final String SCHEDULE_FQN = "eu.exeris.sdk.annotation.Schedule";

    private static final String ACTION_FQN = "eu.exeris.sdk.annotation.Action";

    /** {@code @UI}, which the processor reads on a type and never on a field. */
    private static final String UI_FQN = "eu.exeris.sdk.annotation.UI";

    /** {@code @UIGroup}, which groups fields for presentation. */
    private static final String UI_GROUP_FQN = "eu.exeris.sdk.annotation.UIGroup";

    /** {@code @NavMenu}, which configures navigation menu placement for an entity. */
    private static final String NAV_MENU_FQN = "eu.exeris.sdk.annotation.NavMenu";

    /** {@code @Tab}, which organizes entity fields into tabbed sections. */
    private static final String TAB_FQN = "eu.exeris.sdk.annotation.Tab";

    /** {@code @Blob}, which marks a field as an attachment stored in the kernel blob store. */
    private static final String BLOB_FQN = "eu.exeris.sdk.annotation.Blob";

    /** Fully-qualified name of the kernel blob reference type required on {@code @Blob} fields. */
    private static final String BLOB_REF_FQN = "eu.exeris.kernel.spi.storage.blob.BlobRef";

    /** Package every SDK annotation lives under, including the {@code capability} sub-package. */
    private static final String SDK_ANNOTATION_PACKAGE = "eu.exeris.sdk.annotation.";

    /** The sole element of a {@code @Repeatable} container, and of every single-value annotation. */
    private static final String VALUE_ELEMENT = "value";

    /**
     * Opening clause of every {@code @Field} entry in {@link #INERT_ATTRIBUTES} whose attribute the
     * processor never reads, so {@code FieldMetadata} has nothing to carry it in.
     */
    private static final String FIELD_NOT_EXTRACTED =
            "the processor does not read it, so it never reaches FieldMetadata and no emitter can "
                    + "honour it. ";

    /**
     * Opening clause of every {@code @DomainEvent} entry in {@link #INERT_ATTRIBUTES} whose
     * attribute the processor never reads, so {@code DomainEventMetadata} has nothing to carry it
     * in. The attributes it does read are {@code name}, {@code topic}, {@code trigger},
     * {@code action}, {@code includeFields}, {@code excludeFields} and {@code sensitiveFields}.
     */
    private static final String DOMAIN_EVENT_NOT_EXTRACTED =
            "the processor does not read it, so it never reaches DomainEventMetadata and no emitter "
                    + "can honour it";

    /**
     * Opening clause of every {@code @UI} entry in {@link #INERT_ATTRIBUTES} whose attribute a
     * type-level {@code @UI} carries but the processor does not read there: only the six view
     * switches and {@code exportable} reach {@code UIMetadata}.
     */
    private static final String UI_NOT_EXTRACTED =
            "the processor reads only the view switches off a type-level @UI, so it never reaches "
                    + "UIMetadata and no emitter can honour it. ";

    /** Note for a field-presentation {@code @UI} attribute written on a type. */
    private static final String UI_FIELD_ATTRIBUTE_ON_TYPE = UI_NOT_EXTRACTED
            + "It describes a field, and on a field @UI is not read either: a field's presentation "
            + "facet arrives with @View's field facet";

    /**
     * Opening clause of every {@code @QueryParam} entry in {@link #INERT_ATTRIBUTES} whose
     * attribute the processor never reads, so {@code ActionParamMetadata} has nothing to carry it
     * in.
     */
    private static final String QUERY_PARAM_NOT_EXTRACTED =
            "the processor does not read it, so it never reaches ActionParamMetadata and no generator "
                    + "can honour it";

    /** Note for an attribute that no emitter reads, whatever the processor does with it. */
    private static final String NOT_EMITTED = "no emitter reads it, so setting it changes no emitted output";

    /**
     * Note for every {@code @Validation} entry in {@link #INERT_ATTRIBUTES}: the processor carries
     * only the bounds, the length limits and the pattern into {@code FieldMetadata}, and reads
     * {@code required} and {@code validateOn} as deprecated fallbacks.
     */
    private static final String VALIDATION_NOT_EXTRACTED =
            "the processor does not read it, so it never reaches FieldMetadata and no emitter can "
                    + "honour it; the constraints that reach output are min, max, minLength, maxLength "
                    + "and pattern";

    /**
     * Note for every {@code @Graph} entry in {@link #INERT_ATTRIBUTES}: the processor reads only
     * {@code nodeClass} off the type, and takes the properties and edges from {@code @GraphProperty}
     * and {@code @GraphEdge}.
     */
    private static final String GRAPH_NOT_EMITTED =
            "the processor reads only nodeClass off @Graph, so this attribute never reaches "
                    + "GraphMetadata and no emitter can honour it";

    /** Note for a {@code @View} attribute carried into {@code ViewMetadata} that the view generator ignores. */
    private static final String VIEW_ATTRIBUTE_NOT_EMITTED =
            "it is carried into ViewMetadata and the TypeScript view generator does not read it, "
                    + "so the generated view ignores it";

    /** Closing clause on every strict-mode diagnostic — it is opt-in, so say so at the point of use. */
    private static final String STRICT_SUFFIX = ". (reported because -Aexeris.strict is enabled)";

    /**
     * An annotation attribute the author can set but that <em>no</em> code
     * generator — neither {@code exeris-codegen-java} nor
     * {@code exeris-codegen-ts} — currently reads, so setting it has no effect
     * on emitted output.
     *
     * @param annotation the SDK annotation's simple name (e.g. {@code "Field"})
     * @param attribute  the attribute (annotation element) name
     * @param note       why it is inert today — surfaced verbatim in the warning
     */
    private record InertAttribute(String annotation, String attribute, String note) {}

    /** One {@code @Action} method, with the metadata extracted from it, for a check that needs the events too. */
    private record ActionSite(ActionMetadata action, ExecutableElement method, AnnotationMirror annotation) {}

    /** A {@code @DomainEvent} declaration with the element and annotation it is anchored on. */
    private record EventSite(DomainEventMetadata event, Element anchor, AnnotationMirror annotation) {}

    /** One {@code @SagaStep} site, with its metadata, element and mirror, for contract validation. */
    private record SagaStepSite(SagaStepMetadata metadata, ExecutableElement method, AnnotationMirror mirror) {}

    /**
     * An SDK annotation that <em>no</em> generator consumes — so applying it has no
     * effect on emitted output, whether or not the processor extracts it. Distinct
     * from {@link InertAttribute}: here the <em>whole</em>
     * annotation is inert (a missing-generator gap), so strict mode reports it
     * once per entity rather than per attribute.
     *
     * @param fqn     the annotation's fully-qualified name (for mirror lookup)
     * @param display the simple name shown in the warning
     * @param note    why it is inert today — surfaced verbatim in the warning
     */
    private record InertAnnotation(String fqn, String display, String note) {}

    /**
     * An SDK annotation the processor never reads at all, with the reason. Distinct from
     * {@link InertAnnotation}, and the distinction is the whole point of the C0 audit: an
     * {@code InertAnnotation} is <em>extracted and consumed by nobody</em>, whereas these never
     * enter the pipeline in the first place — no extraction call, therefore no
     * {@link #warnInertAttributes} call site, therefore, before C0, no possible warning.
     *
     * @param display the simple name shown in the warning
     * @param note    why it is unread today — surfaced verbatim in the warning
     */
    private record UnreadAnnotation(String display, String note) {}


    /**
     * JSON wire shape for one {@code @CapabilityModule} class. The SDK's
     * {@link CapabilityModuleMetadata} carries no module identity (it has only
     * provides/requires/lifecycleOwner), so the processor wraps it with the
     * module's own name/package/FQN before write-out. Capabilities are app-wide,
     * not per-entity, so this is a separate JSON family ({@code capability_*.json})
     * parallel to — never nested inside — {@code DomainMetadata}. The
     * codegen-core read model ({@code CapabilityModuleDescriptor}) mirrors these
     * field names structurally (the processor and generators live in different
     * modules and share only the SDK source-model contract).
     */
    private record CapabilityModuleJson(String name,
                                        String packageName,
                                        String qualifiedName,
                                        CapabilityModuleMetadata module) {}

    /**
     * JSON wire shape for one {@code @View} class. The SDK's {@link ViewMetadata}
     * carries the view's own {@code name} but not its package / qualified name, so
     * — exactly like {@link CapabilityModuleJson} — the processor wraps it with the
     * declaring class's identity before write-out. Views are app-wide, not
     * per-entity, so this is a separate JSON family ({@code view_*.json}) parallel
     * to — never nested inside — {@code DomainMetadata} (RFC-2026-06-28 §2). A
     * downstream codegen-ts {@code ViewGenerator} will mirror these field names
     * structurally (processor and generators share only the SDK source-model
     * contract).
     */
    private record ViewJson(String name,
                            String packageName,
                            String qualifiedName,
                            ViewMetadata view) {}

    /** Why each {@code @Saga} compensation attribute is listed in {@link #INERT_ATTRIBUTES}. */
    private static final String SAGA_COMPENSATION_NOT_EMITTED =
            "the value reaches SagaMetadata in the JSON, and no emitter reads it: the emitted flow "
                    + "registers the step compensators and sets only the saga timeout and retry count";

    private static final String SAGA_TRIGGER = "SagaTrigger";
    private static final String TRIGGER_ATTRIBUTE = "trigger";
    private static final String SAGA_TRIGGER_TOPIC = "topic";
    private static final String SAGA_TRIGGER_SCHEDULE = "schedule";
    private static final String SAGA_TRIGGER_HTTP_PATH = "httpPath";
    private static final String SAGA_TRIGGER_HTTP_METHOD = "httpMethod";

    /** Why each {@code @Saga.SagaTrigger} attribute no producer carries is listed in {@link #INERT_ATTRIBUTES}. */
    private static final String SAGA_TRIGGER_NOT_CARRIED =
            "neither the processor nor the SDK reader carries the value into SagaMetadata, so no "
                    + "emitter can read it";

    /** Why each unconsumed {@code @NavMenu} attribute is listed in {@link #INERT_ATTRIBUTES}. */
    private static final String NAV_MENU_NOT_EMITTED =
            "the value reaches NavMenuMetadata in the JSON, and no generator consumes it: the emitted "
                    + "navigation consumes every NavMenu attribute but roles";

    /** Why each unconsumed {@code @Tab} attribute is listed in {@link #INERT_ATTRIBUTES}. */
    private static final String TAB_NOT_EMITTED =
            "the value reaches UITabMetadata in the JSON, and no generator consumes it: the emitted "
                    + "presentation consumes name, label, order, icon, lazy, badgeField, badgeColor, disabled, "
                    + "cssClass and member fields";

    /**
     * Why these registries exist: every SDK annotation is
     * {@code @Retention(SOURCE)}, so it is erased by the compiler and is absent
     * from bytecode — the kernel runtime / SPI / Core <em>cannot</em> read any
     * of them. The build-time pipeline (this processor + the generators) is the
     * <em>only</em> possible consumer. An attribute or annotation that reaches
     * no generator therefore has literally zero effect; there is no runtime
     * escape hatch. That is exactly what strict mode surfaces.
     *
     * <p>Hand-maintained registry of annotation <em>attributes</em> that reach no
     * generator. Deliberately conservative. Every entry satisfies two checks:
     * (1) the attribute is actually declared on the named SDK annotation
     * (otherwise the author cannot write it — it would be a {@code javac} error,
     * not a silent no-op), and (2) no generator reads the corresponding metadata,
     * verified against <em>both</em> emitter code bases. Consumption is the union
     * of the Java and TS emitters — an attribute read by only one side is NOT
     * inert and must not appear here.
     *
     * <p><strong>(3) the annotation's extraction path must call
     * {@link #warnInertAttributes} with the same simple name.</strong> The audit
     * is driven from those call sites, not from this list, so an entry whose
     * annotation has no call site is unreachable — it reads as coverage and
     * produces nothing. Two entries sat here in exactly that state ({@code Action}
     * and {@code ExerisDomain}) until the call sites were added; a registry that
     * silently accepts dead entries is the same defect class the audit exists to
     * report.
     *
     * <p>NB: an AST record component (e.g. {@code RelationshipMetadata.valueField()})
     * is NOT an annotation attribute — several such accessors exist with no
     * matching annotation element, and they are deliberately absent here.
     *
     * <p><strong>An attribute blocked upstream is registered, and its note names the missing
     * contract.</strong> {@code @SagaStep.parallel} and {@code .timeout} are extracted, carried by
     * {@code SagaStepMetadata}, and read by no emitter. The emitted flow is a strict linear chain
     * because the kernel {@code FlowDefinition} cannot express concurrent steps, and the kernel's
     * {@code FlowStepDescriptor} has no per-step deadline: only the flow as a whole carries a
     * timeout, which {@code @Saga.timeout} reaches. Setting either attribute still changes nothing in
     * the output, so the registry records it, and the note says why no generator could honour it.
     * {@code @SagaStep.waitForAll} and {@code .failFast} are not carried by the AST at all.
     *
     * <p>{@code Saga} and {@code SagaStep} do have call sites, on the one extraction path both a
     * standalone {@code @Saga} class and an {@code @ExerisDomain} entity carrying {@code @Saga} go
     * through, so the entries for them below fire. The {@code @Saga.compensation*} family and {@code @Saga.trigger} are
     * extracted into {@code SagaMetadata} and read by no emitter, so they are registered here: the
     * emitted flow registers each step's compensation method and carries only the saga timeout and
     * retry count.
     *
     * <p>When a generator starts consuming one of these, DELETE its entry in the
     * same change — a stale entry produces a false "no effect" warning on an
     * attribute that now matters. Surfaced only under {@code -Aexeris.strict}.
     */
    private static final List<InertAttribute> INERT_ATTRIBUTES = List.of(
            new InertAttribute("Action", "path",
                    "the route is derived as {domainPath}/{id}/actions/{kebab-action-name} and this "
                            + "value is never read — ActionMetadata carries no path component, so it "
                            + "does not even reach the JSON. Deleting the attribute changes nothing: "
                            + "it has had a default since SDK 0.11.0, so it is no longer a value "
                            + "every author is forced to write (T44)"),
            new InertAttribute("Action", "httpMethod",
                    "it is extracted into ActionMetadata.httpMethod and no generator reads it: the "
                            + "router serves every action on POST {domainPath}/{id}/actions/"
                            + "{kebab-action-name} (a streaming action as a POST stream route), the "
                            + "OpenAPI document publishes POST, and the TypeScript service POSTs. "
                            + "Serving another verb changes the route and the published contract on "
                            + "both sides, so it waits on a decision — the per-action GET spectate "
                            + "route, an ADR-044 amendment — rather than being honoured silently"),
            new InertAttribute("Action", "roles",
                    "the processor does not extract it, and unlike permissions it has no route-level "
                            + "destination: the kernel decides a route on scopes and never on roles, "
                            + "and mapping ROLE_x onto a scope would stand up a second authority "
                            + "model at the edge. Roles resolve at the method level through the "
                            + "kernel's own @RequiresRole (kernel ADR-014). The SDK removes this "
                            + "attribute at 1.0, so use permissions, or @RequiresRole on the method"),
            new InertAttribute("QueryParam", "transform", QUERY_PARAM_NOT_EXTRACTED),
            new InertAttribute("QueryParam", VALIDATION_ATTRIBUTE, QUERY_PARAM_NOT_EXTRACTED),
            new InertAttribute("QueryParam", "validationMessage", QUERY_PARAM_NOT_EXTRACTED),
            new InertAttribute("QueryParam", "type", QUERY_PARAM_NOT_EXTRACTED),
            new InertAttribute("QueryParam", "elementType", QUERY_PARAM_NOT_EXTRACTED),
            new InertAttribute("QueryParam", "sanitize", QUERY_PARAM_NOT_EXTRACTED),
            new InertAttribute("PrimaryKey", "generated",
                    "the annotation's role — which field plays it — is extracted and reaches the "
                            + "schema and the repository. This attribute is not: SystemFieldsMetadata "
                            + "carries one field name per role and has no component for it, so setting "
                            + "it changes no emitted output"),
            new InertAttribute("PrimaryKey", "sequenceName",
                    "the annotation's role — which field plays it — is extracted and reaches the "
                            + "schema and the repository. This attribute is not: SystemFieldsMetadata "
                            + "carries one field name per role and has no component for it, so setting "
                            + "it changes no emitted output"),
            new InertAttribute("PrimaryKey", "allowClientId",
                    "the annotation's role — which field plays it — is extracted and reaches the "
                            + "schema and the repository. This attribute is not: SystemFieldsMetadata "
                            + "carries one field name per role and has no component for it, so setting "
                            + "it changes no emitted output"),
            new InertAttribute("TenantId", "autoPopulate",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The generated repository "
                            + "stamps an absent tenant from the bound StorageContext "
                            + "unconditionally, so autoPopulate = false does not turn it off"),
            new InertAttribute("TenantId", "exposeInApi",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. Whatever this attribute "
                            + "says, the emitted OpenAPI marks a tenant-partitioned entity's owner "
                            + "readOnly and leaves it out of the create/update DTOs, and the generated "
                            + "repository stamps the bound tenant, refuses a different one with 400 and "
                            + "never updates it. The TypeScript create/update types "
                            + "leave it out too, except on an entity with no systemFields block. "
                            + "The entity itself, owner included, is still what a read answers with. "
                            + "The coverage plan's disposition is that the default false drops the "
                            + "tenant field from read responses, the OpenAPI response schema and the "
                            + "TypeScript read type"),
            new InertAttribute("TenantId", "scopeUniqueConstraints",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. A DDL concern "
                            + "KernelFlywayGenerator could carry and does not"),
            new InertAttribute("TenantId", "validateOnMutation",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The generated repository "
                            + "refuses a write naming a tenant other than the bound one, and never "
                            + "updates the owner, unconditionally — validateOnMutation = false "
                            + "does not turn that off"),
            new InertAttribute("Version", "initialValue",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The emitted DDL defaults "
                            + "the version column to 0"),
            new InertAttribute("Version", "requiredOnUpdate",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The repository's "
                            + "optimistic-lock UPDATE always carries the version predicate"),
            new InertAttribute("Version", "useForETag",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. No emitted handler sets "
                            + "or reads an ETag header"),
            new InertAttribute("SoftDelete", "allowHardDelete",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The emitted repository "
                            + "picks UPDATE-or-DELETE from the domain's softDelete flag alone"),
            new InertAttribute("SoftDelete", "defaultValue",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The emitted DDL defaults "
                            + "the flag to false"),
            new InertAttribute("SoftDelete", "excludeFromUniqueConstraints",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. A DDL concern "
                            + "KernelFlywayGenerator could carry and does not"),
            new InertAttribute("SoftDelete", "retentionPeriod",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. A purge is a scheduled "
                            + "job, and kernel ADR-057 Amendment A1 issues no principal for one at 1.0, "
                            + "so the coverage plan proposes it outside the 1.0 freeze, on the same gate as @Schedule"),
            new InertAttribute("SoftDeleteTimestamp", "clearOnRestore",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. There is also nothing "
                            + "for it to govern: no restore is emitted anywhere — no route, handler, "
                            + "repository method or client un-sets the soft-delete flag — and "
                            + "the emitted soft delete sets only the flag, never this column"),
            new InertAttribute("SoftDeletedBy", "clearOnRestore",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. There is also nothing "
                            + "for it to govern: no restore is emitted anywhere — no route, handler, "
                            + "repository method or client un-sets the soft-delete flag — and "
                            + "the emitted soft delete sets only the flag, never this column"),
            new InertAttribute("AuditCreatedAt", "immutable",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The emitted UPDATE never "
                            + "lists the created-at column"),
            new InertAttribute("AuditCreatedBy", "expression",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. An actor expression needs "
                            + "a principal to evaluate against, which the emitted repository does not "
                            + "take"),
            new InertAttribute("AuditCreatedBy", "immutable",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The emitted UPDATE never "
                            + "lists the created-by column"),
            new InertAttribute("AuditUpdatedAt", "setOnCreate",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The emitted INSERT stamps "
                            + "both timestamps"),
            new InertAttribute("AuditUpdatedBy", "expression",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The same principal gap as "
                            + "@AuditCreatedBy.expression"),
            new InertAttribute("AuditUpdatedBy", "setOnCreate",
                    "the annotation's role — which field plays it — is extracted (C1) and "
                            + "reaches the schema and the repository. This attribute is not: "
                            + "SystemFieldsMetadata carries one field name per role and has no component "
                            + "for it, so setting it changes no emitted output. The emitted INSERT stamps "
                            + "both actors"),
            new InertAttribute("ExerisDomain", "apiVersion",
                    "it is deprecated for removal, with no replacement, and the processor does not "
                            + "carry it into the metadata. No emitted artifact has a version segment: "
                            + "the router, the OpenAPI document and every generated client serve and "
                            + "request the entity at its path. A versioned route is spelled in path"),
            new InertAttribute("ExerisDomain", "roles",
                    "the processor does not extract it, and unlike permissions it has no route-level "
                            + "destination: the kernel decides a route on scopes and never on roles, "
                            + "and mapping ROLE_x onto a scope would stand up a second authority "
                            + "model at the edge. Roles resolve at the method level through the "
                            + "kernel's own @RequiresRole (kernel ADR-014). Note that the emitted "
                            + "Angular guards do check a role, but against a name this pipeline "
                            + "invents rather than one declared here (T53)"),
            new InertAttribute("Field", "labelKey",
                    FIELD_NOT_EXTRACTED + "Every emitted label is the literal label value; no "
                            + "emitter resolves a message key"),
            new InertAttribute("Field", "descriptionKey",
                    FIELD_NOT_EXTRACTED + "Every emitted description is the literal description "
                            + "value; no emitter resolves a message key"),
            new InertAttribute("Field", "inList",
                    FIELD_NOT_EXTRACTED + "The generated list chooses its columns without "
                            + "consulting it"),
            new InertAttribute("Field", "inDetail",
                    FIELD_NOT_EXTRACTED + "The generated detail view shows the field whatever "
                            + "this says"),
            new InertAttribute("Field", "order",
                    FIELD_NOT_EXTRACTED + "Fields are emitted in declaration order on both sides"),
            new InertAttribute("Field", "ui",
                    FIELD_NOT_EXTRACTED + "The processor reads @UI on a type only, never on a "
                            + "field, so neither this nested @UI nor a standalone one on the field "
                            + "reaches the metadata. A field's presentation facet arrives with "
                            + "@View's field facet"),
            new InertAttribute("Field", VALIDATION_ATTRIBUTE,
                    FIELD_NOT_EXTRACTED + "The nested @Validation is never read. A standalone "
                            + "@Validation on the same field is read and reaches the emitted "
                            + "constraints — move the rules there"),
            new InertAttribute("Field", "defaultValue",
                    FIELD_NOT_EXTRACTED + "No emitted column, DTO or form carries a default "
                            + "taken from it"),
            new InertAttribute("Field", "cssClass",
                    FIELD_NOT_EXTRACTED + "No emitted component applies it"),
            new InertAttribute("Field", "group",
                    FIELD_NOT_EXTRACTED + "Generated forms are not grouped by this attribute; "
                            + "declare @UIGroup on the field instead"),
            new InertAttribute("Field", "sensitive",
                    FIELD_NOT_EXTRACTED + "The field is stored, returned and rendered exactly "
                            + "as an unmarked field; nothing is masked, redacted or kept out of "
                            + "logs on its account"),
            new InertAttribute("Field", "encrypted",
                    FIELD_NOT_EXTRACTED + "it is deprecated for removal at 1.0.0. Kernel ADR-012 "
                            + "§4c.1 rules field-level encryption at rest outside kernel scope in every "
                            + "tier, and no principal session key at 1.0. Use "
                            + "@ExerisDomain(dataScope = TENANT) for tenant isolation; roles / "
                            + "permissions / @RouteAccess for role checks"),
            new InertAttribute("Field", "maskPattern",
                    FIELD_NOT_EXTRACTED + "No emitted response, view or log line applies a mask"),
            new InertAttribute("Field", "writeOnly",
                    FIELD_NOT_EXTRACTED + "The field is emitted like any other, read responses "
                            + "and generated types included"),
            new InertAttribute("Field", "compositeUnique",
                    FIELD_NOT_EXTRACTED + "The emitted schema creates no multi-column unique "
                            + "constraint; a single-column unique = true is honoured"),
            new InertAttribute("Saga", "compensationTimeout",
                    SAGA_COMPENSATION_NOT_EMITTED),
            new InertAttribute("Saga", "compensationMaxRetries",
                    SAGA_COMPENSATION_NOT_EMITTED),
            new InertAttribute("Saga", "compensationRetryDelay",
                    SAGA_COMPENSATION_NOT_EMITTED),
            new InertAttribute("Saga", "continueCompensationOnFailure",
                    SAGA_COMPENSATION_NOT_EMITTED),
            new InertAttribute("Saga", "compensationDlq",
                    SAGA_COMPENSATION_NOT_EMITTED),
            new InertAttribute("Saga", "compensationFailureHandler",
                    SAGA_COMPENSATION_NOT_EMITTED),
            new InertAttribute("Saga", "manualInterventionOnCompensationFailure",
                    SAGA_COMPENSATION_NOT_EMITTED),
            new InertAttribute(SAGA_TRIGGER, SAGA_TRIGGER_SCHEDULE,
                    "the value reaches SagaMetadata.trigger in the JSON, and no emitter reads it: "
                            + "a SCHEDULED trigger is refused at build time"),
            new InertAttribute(SAGA_TRIGGER, "sourcePattern", SAGA_TRIGGER_NOT_CARRIED),
            new InertAttribute(SAGA_TRIGGER, "consumerGroup", SAGA_TRIGGER_NOT_CARRIED),
            new InertAttribute(SAGA_TRIGGER, "filter", SAGA_TRIGGER_NOT_CARRIED),
            new InertAttribute(SAGA_TRIGGER, "startPosition", SAGA_TRIGGER_NOT_CARRIED),
            new InertAttribute(SAGA_TRIGGER, SAGA_TRIGGER_HTTP_PATH, SAGA_TRIGGER_NOT_CARRIED),
            new InertAttribute(SAGA_TRIGGER, SAGA_TRIGGER_HTTP_METHOD, SAGA_TRIGGER_NOT_CARRIED),
            new InertAttribute("SagaStep", "service",
                    "the value reaches SagaStepMetadata.service in the JSON, and no emitter reads "
                            + "it: the emitted step method is a protected skeleton that logs and "
                            + "returns CONTINUE for the author to override, and nothing dispatches to "
                            + "the named service. The SDK gives the attribute no default, so every "
                            + "step reports it"),
            new InertAttribute("SagaStep", "command",
                    "the value reaches SagaStepMetadata.command in the JSON, and no emitter reads "
                            + "it: the emitted step method is a protected skeleton that logs and "
                            + "returns CONTINUE for the author to override, and no command is built "
                            + "or sent. The SDK gives the attribute no default, so every step "
                            + "reports it"),
            // Type-level @UI: the view switches listView, detailView, createForm, editForm,
            // searchable and filterable decide which pages, routes and list controls the TS emitter
            // writes, so they are absent here. On a field, @UI is answered by the unread pass.
            new InertAttribute("UI", "exportable",
                    "it reaches UIMetadata.exportable and no emitter reads it: no export action is "
                            + "emitted on either side"),
            new InertAttribute("UI", "icon",
                    UI_NOT_EXTRACTED + "The sidebar picks an entity's icon from its name"),
            new InertAttribute("UI", "label",
                    UI_NOT_EXTRACTED + "Emitted labels come from the entity name"),
            new InertAttribute("UI", "pluralLabel",
                    UI_NOT_EXTRACTED + "Emitted plural labels come from the entity name"),
            new InertAttribute("UI", "description",
                    UI_NOT_EXTRACTED + "Emitted descriptions come from @ExerisDomain"),
            new InertAttribute("UI", "listTitle",
                    UI_NOT_EXTRACTED + "The list page is titled with the entity's plural name"),
            new InertAttribute("UI", "createTitle",
                    UI_NOT_EXTRACTED + "The create route is titled with the entity name"),
            new InertAttribute("UI", "editTitle",
                    UI_NOT_EXTRACTED + "The edit route is titled with the entity name"),
            new InertAttribute("UI", "detailTitle",
                    UI_NOT_EXTRACTED + "The detail route is titled with the entity name"),
            new InertAttribute("UI", "color",
                    UI_NOT_EXTRACTED + "No emitted component applies it"),
            new InertAttribute("UI", "enumSource", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "displayInList", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "displayInDetail", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "editableInForm", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "displayOrder", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "componentType", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "customComponent", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "width", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "format", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "placeholder", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "placeholderKey", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "helpText", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "helpTextKey", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "cssClass", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "visible", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "component", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "readOnly", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "hidden", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "gridSpan", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "props", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "visibleWhen", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UI", "enabledWhen", UI_FIELD_ATTRIBUTE_ON_TYPE),
            new InertAttribute("UIGroup", "columns",
                    "UIGroupMetadata carries no column count, and form grids use the entity-level columns"),
            new InertAttribute("UIGroup", "cssClass",
                    "UIGroupMetadata carries no CSS class, and no emitted component applies it"),
            new InertAttribute("UIGroup", "visibleWhen",
                    "visibility conditions are not modeled on UIGroupMetadata and no generator reads them"),
            new InertAttribute(NAV_MENU, "roles", NAV_MENU_NOT_EMITTED),
            new InertAttribute("Tab", "disabledWhen", TAB_NOT_EMITTED),
            new InertAttribute("Tab", "visibleWhen", TAB_NOT_EMITTED),
            new InertAttribute(DOMAIN_EVENT, "description",
                    "it is extracted into DomainEventMetadata.description and reaches the JSON, but "
                            + "no emitter renders it"),
            new InertAttribute(DOMAIN_EVENT, EVENT_FIELD_ATTRIBUTE,
                    "it is extracted into DomainEventMetadata.fieldName and reaches the JSON, but no "
                            + "generator reads it: the handler places a publish call only for the CREATE, "
                            + "UPDATE, DELETE and ACTION triggers, so a FIELD_CHANGED event is never "
                            + "published from generated code"),
            new InertAttribute(DOMAIN_EVENT, VERSION_ATTRIBUTE, DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "tags", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "stateTransition", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "condition", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "partitionKey", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "exchange", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "routingKey", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "priority", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "ttlMs", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "mandatory", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "persistent", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includeSnapshot", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includePreviousValues", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includeComputed", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "encryptFields", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "payloadTransformer", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "maxPayloadSize", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "schemaFormat", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "schemaNamespace", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "schemaSubject", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "compatibility", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "registerSchema", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "schemaDoc", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "headers", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includeTraceContext", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includeTenantContext", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includeUserContext", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includeCausation", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includeTimestamps", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "includeSource", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "retentionDays", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "archiveAfterDays", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "compressAfterDays", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "storeInEventStore", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "consumers", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "expectedProcessingTimeMs", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "requiresIdempotency", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "orderingRequired", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "processingGuarantee", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "useOutbox", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "outboxTable", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "outboxAggregation", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "outboxAggregationWindowSeconds", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "emitMetrics", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "logLevel", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "alertOnFailure", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "traceSampleRate", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "disableInTests", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute(DOMAIN_EVENT, "mockConsumer", DOMAIN_EVENT_NOT_EXTRACTED),
            new InertAttribute("Action", ASYNC_ATTRIBUTE,
                    "it is carried in ActionMetadata.async and no emitter reads it, so every action "
                            + "is served the same way whatever it says"),
            new InertAttribute("Action", "bulk", NOT_EMITTED),
            new InertAttribute("Action", "closeAfter", NOT_EMITTED),
            new InertAttribute("Action", "confirm", NOT_EMITTED),
            new InertAttribute("Action", "debounce", NOT_EMITTED),
            new InertAttribute("Action", "errorMessage", NOT_EMITTED),
            new InertAttribute("Action", "location", NOT_EMITTED),
            new InertAttribute("Action", "maxConcurrent", NOT_EMITTED),
            new InertAttribute("Action", "order", NOT_EMITTED),
            new InertAttribute("Action", "realTimeUpdates", NOT_EMITTED),
            new InertAttribute("Action", "redirectTo", NOT_EMITTED),
            new InertAttribute("Action", "refreshAfter", NOT_EMITTED),
            new InertAttribute("Action", "showProgress", NOT_EMITTED),
            new InertAttribute("Action", "showResultMessage", NOT_EMITTED),
            new InertAttribute("Action", "successMessage", NOT_EMITTED),
            new InertAttribute("Action", TIMEOUT_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("Action", "ui", NOT_EMITTED),
            new InertAttribute("Action", "variant", NOT_EMITTED),
            new InertAttribute("Action", "visibleWhen", NOT_EMITTED),
            new InertAttribute("ActionParam", "allowedFileTypes", NOT_EMITTED),
            new InertAttribute("ActionParam", DATA_TYPE_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ActionParam", "defaultValueExpression", NOT_EMITTED),
            new InertAttribute("ActionParam", "enabledWhen", NOT_EMITTED),
            new InertAttribute("ActionParam", "format", NOT_EMITTED),
            new InertAttribute("ActionParam", "gridSpan", NOT_EMITTED),
            new InertAttribute("ActionParam", "group", NOT_EMITTED),
            new InertAttribute("ActionParam", "helpText", NOT_EMITTED),
            new InertAttribute("ActionParam", "icon", NOT_EMITTED),
            new InertAttribute("ActionParam", "masked", NOT_EMITTED),
            new InertAttribute("ActionParam", "maxFileSize", NOT_EMITTED),
            new InertAttribute("ActionParam", "multipleFiles", NOT_EMITTED),
            new InertAttribute("ActionParam", "nullable", NOT_EMITTED),
            new InertAttribute("ActionParam", "optionIcons", NOT_EMITTED),
            new InertAttribute("ActionParam", "optionLabelField", NOT_EMITTED),
            new InertAttribute("ActionParam", "optionLabels", NOT_EMITTED),
            new InertAttribute("ActionParam", "optionValueField", NOT_EMITTED),
            new InertAttribute("ActionParam", "options", NOT_EMITTED),
            new InertAttribute("ActionParam", "optionsExpression", NOT_EMITTED),
            new InertAttribute("ActionParam", "order", NOT_EMITTED),
            new InertAttribute("ActionParam", "placeholder", NOT_EMITTED),
            new InertAttribute("ActionParam", "relationship", NOT_EMITTED),
            new InertAttribute("ActionParam", "requiredWhen", NOT_EMITTED),
            new InertAttribute("ActionParam", "transformExpression", NOT_EMITTED),
            new InertAttribute("ActionParam", "ui", NOT_EMITTED),
            new InertAttribute("ActionParam", VALIDATION_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ActionParam", "visibleWhen", NOT_EMITTED),
            new InertAttribute("ExerisDomain", AGGREGATE_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ExerisDomain", CACHE_REGION_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ExerisDomain", CACHE_TTL_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ExerisDomain", CACHEABLE_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ExerisDomain", FULL_TEXT_SEARCH_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ExerisDomain", GRAPHQL_API_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ExerisDomain", SEARCH_CONFIG_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("ExerisDomain", "sensitive", NOT_EMITTED),
            new InertAttribute("ExerisDomain", "tags", NOT_EMITTED),
            new InertAttribute("ExerisDomain", "ui", NOT_EMITTED),
            new InertAttribute("ExerisDomain", "validationMode", NOT_EMITTED),
            new InertAttribute(GRAPH, "additionalLabels", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "alertOnSyncFailure", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "batchSync", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "cacheQueries", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, CACHE_REGION_ATTRIBUTE, GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, CACHE_TTL_ATTRIBUTE, GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "createIndexes", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "createSimilarityEdges", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "database", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "defaultMaxDepth", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "defaultMaxResults", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "embeddingService", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "emitMetrics", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "enableSimilarity", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "excludeEdgeTypes", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "excludeFromSync", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "excludeNodeLabels", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "fullTextAnalyzer", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "fullTextIndex", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "fullTextProperties", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "graphDataSource", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "graphName", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "graphSchema", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "graphqlExtensions", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "graphqlQueries", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "graphqlTypeName", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "idProperty", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "includeInEntityType", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "indexedProperties", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "invalidateCacheOnUpdate", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "maxSimilarResults", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "nodeType", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "queryAlertThreshold", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "queryLogLevel", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "recalculateSimilarityOnUpdate", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "similarityAlgorithm", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "similarityEdgeType", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "similarityFields", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "similaritySchedule", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "similarityThreshold", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "sourceTable", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncBatchSize", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncCondition", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncDlq", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncOnEvents", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncRetries", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncRetryDelay", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncTimeout", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncToGraph", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "syncType", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "tenantFilterInTraversals", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "traversalEdgeTypes", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "traversalNodeLabels", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "uniqueConstraint", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "useVectorEmbeddings", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH, "vectorDimensions", GRAPH_NOT_EMITTED),
            new InertAttribute(GRAPH_EDGE, "description", NOT_EMITTED),
            new InertAttribute(GRAPH_EDGE, "inverseType", NOT_EMITTED),
            new InertAttribute(GRAPH_EDGE, "properties", NOT_EMITTED),
            new InertAttribute(GRAPH_EDGE, "propertyMappings", NOT_EMITTED),
            new InertAttribute(GRAPH_EDGE, "staticProperties", NOT_EMITTED),
            new InertAttribute(GRAPH_EDGE, "upsert", NOT_EMITTED),
            new InertAttribute(GRAPH_EDGE, WEIGHTED_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "array", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "compositeIndex", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "compositeIndexOrder", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "defaultValue", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "description", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "embeddingService", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "excludeFromInitialSync", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "fullText", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "fullTextAnalyzer", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "fullTextBoost", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "fullTextIndex", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "graphType", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "hashed", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "indexType", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "indexed", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "masked", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "normalize", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "nullable", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "similarity", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "similarityMethod", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "similarityWeight", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "sync", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "syncOnEvents", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "tokenize", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "tokenizer", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "transform", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "transformer", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, UNIQUE_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "vectorDimensions", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "vectorEmbedding", NOT_EMITTED),
            new InertAttribute(GRAPH_PROPERTY, "vectorProperty", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "allowCreate", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "allowInlineCreate", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "allowInlineEdit", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "autocompleteThreshold", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "cascadeUpdate",
                    "it reaches RelationshipMetadata.cascade, but no generator emits ON UPDATE "
                            + "CASCADE: a foreign key's delete rule follows cascadeDelete alone"),
            new InertAttribute(RELATIONSHIP, "dependsOn", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "dependsOnField", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "display", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "displayFields", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "displayTemplate", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "fetchType", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "filter", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "icon", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "labelField", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "orderBy", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "required", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, "searchFields", NOT_EMITTED),
            new InertAttribute(RELATIONSHIP, SEARCHABLE_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("Saga", MODULE_ATTRIBUTE, NOT_EMITTED),
            new InertAttribute("Saga", "tags", NOT_EMITTED),
            new InertAttribute("SagaStep", "kind", NOT_EMITTED),
            new InertAttribute("SagaStep", PARALLEL_ATTRIBUTE,
                    "it is carried in SagaStepMetadata.parallel and no emitter reads it: the kernel "
                            + "FlowDefinition cannot express concurrent steps, so the emitted flow is a "
                            + "strict linear chain whatever it says"),
            new InertAttribute("SagaStep", "tags", NOT_EMITTED),
            new InertAttribute("SagaStep", TIMEOUT_ATTRIBUTE,
                    "it is carried in SagaStepMetadata.timeout and no emitter reads it: the kernel "
                            + "FlowStepDescriptor has no per-step deadline, and only the flow as a whole "
                            + "carries a timeout, which @Saga.timeout sets"),
            new InertAttribute("UIGroup", "icon",
                    "it is carried into UIGroupMetadata and no emitter reads it, so the generated "
                            + "group shows no icon"),
            new InertAttribute(VALIDATION, "asyncValidator", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "customValidator", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "decimalMax", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "decimalMin", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "email", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "future", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "futureOrPresent", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "groups", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "message", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "negative", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "negativeOrZero", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "past", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "pastOrPresent", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "positive", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "positiveOrZero", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "url", VALIDATION_NOT_EXTRACTED),
            new InertAttribute(VALIDATION, "uuid", VALIDATION_NOT_EXTRACTED),
            new InertAttribute("View", "titleKey", VIEW_ATTRIBUTE_NOT_EMITTED),
            new InertAttribute("PrimaryKey", STRATEGY_ATTRIBUTE,
                    "the processor reads it only to refuse SEQUENCE, IDENTITY and NONE, which the "
                            + "generated repository cannot honour; any other value changes no emitted output"));

    /**
     * Hand-maintained registry of whole type-level annotations that are extracted
     * into {@code DomainMetadata} but consumed by no generator. Same discipline as
     * {@link #INERT_ATTRIBUTES}: an entry means the annotation does nothing today
     * because the emitting generator does not exist yet (a build gap, not a
     * runtime contract — SOURCE retention precludes a runtime consumer).
     *
     * <p>{@code @Saga} and {@code @Graph} are deliberately <em>absent</em>: their
     * generators ({@code KernelSagaGenerator}, {@code KernelGraphSyncGenerator})
     * do consume them. When the event-sourcing generator lands, DELETE the
     * {@code @EventSourced} entry in the same change.
     *
     * <p>{@code @View} is also <em>absent</em> (RFC-2026-06-28 §4): the codegen-ts
     * presentation-IR emitter (the {@code view-gen} ViewGenerator) consumes
     * {@code view_*.json}, so {@code @View} is not inert. Consumption is the
     * Java∪TS union; an annotation read by the TS emitter is NOT inert even though
     * no Java generator touches it (views are a front-only facet — there is no Java
     * emitter counterpart, by construction).
     */
    private static final List<InertAnnotation> INERT_ANNOTATIONS = List.of(
            new InertAnnotation("eu.exeris.sdk.annotation.EventSourced", "EventSourced",
                    "event-sourcing emission is not yet implemented, so the extracted "
                            + "EventSourcedMetadata reaches no generator (see ROADMAP EV2). This "
                            + "is a tooling gap, NOT a kernel gate: the kernel line this repo "
                            + "pins ships both halves — EventStreamReader."
                            + "replayFromVersion(StreamId, long) is the replayable per-aggregate "
                            + "read and EventStreamAppender.append(StreamId, expectedVersion, ...) "
                            + "the optimistic-concurrency write, with JDBC and Kafka Community "
                            + "bindings and a TCK. Two traps worth naming, because both have been "
                            + "walked into: eu.exeris.kernel.spi.persistence.EventStore is NOT "
                            + "that SPI (it is the transactional outbox — append / pollPending / "
                            + "markPublished — so it holds no stream to rehydrate from), and "
                            + "KernelProviders.eventStreamReader() returns an Optional because a "
                            + "broker may not support replay, so generated code must handle "
                            + "absence rather than assume a binding"),
            new InertAnnotation("eu.exeris.sdk.annotation.InternalApi", "InternalApi",
                    "the processor reads only its presence, into InternalApiMetadata.internal, and "
                            + "no generator reads that: the entity stays in the public OpenAPI document "
                            + "and the TypeScript app, and its routes take no scope from it. Its "
                            + "attributes (consumers, documented, rateLimit, requireMtls, timeout) "
                            + "have no effect either"),
            new InertAnnotation("eu.exeris.sdk.annotation.security.Encrypted", "Encrypted",
                    "the processor does not extract it and no generator consumes it; it is "
                            + "deprecated for removal at 1.0.0. Kernel ADR-012 §4c.1 rules field-level "
                            + "encryption at rest outside kernel scope in every tier, and no "
                            + "principal session key at 1.0. Use @ExerisDomain(dataScope = TENANT) "
                            + "for tenant isolation; roles / permissions / @RouteAccess for role checks"),
            new InertAnnotation("eu.exeris.sdk.annotation.security.RowLevelSecurity", "RowLevelSecurity",
                    "the processor does not extract it and no generator consumes it; it is "
                            + "deprecated for removal at 1.0.0. Kernel ADR-012 §4c.1 rules no principal "
                            + "session key at 1.0, and field-level encryption at rest outside kernel "
                            + "scope in every tier. Use @ExerisDomain(dataScope = TENANT) for tenant "
                            + "isolation; roles / permissions / @RouteAccess for role checks"));

    /**
     * Every SDK annotation this processor extracts, by simple name. <strong>C0: this set is the
     * audit's authority, and it is an allowlist on purpose.</strong>
     *
     * <p>Before C0, strict mode could only report what somebody had written into
     * {@link #INERT_ATTRIBUTES} / {@link #INERT_ANNOTATIONS} — a denylist, driven from the
     * extraction call sites. That made it structurally blind to exactly the largest gap: an
     * annotation this processor never reads has no extraction site, so it has no
     * {@code warnInert*} call, so no entry in either registry could ever fire for it. Sixteen of
     * the SDK's thirty-five annotations were in that state, silently.
     *
     * <p>Inverting it closes the class rather than the instances. Anything present on a visited
     * element and absent from this set is reported without anyone having to notice it first, and
     * a new extraction must be added here in the same change — the mirror image of the
     * delete-your-registry-entry rule that already governs {@link #INERT_ATTRIBUTES}.
     *
     * <p>Membership means "the processor reads it", strictly — NOT "it reaches emitted output",
     * and NOT "the audit stays quiet about it". The narrower consumption question stays with the
     * two inert registries: {@code @EventSourced} is in this set and is still reported, by
     * {@link #INERT_ANNOTATIONS}. And an unextracted annotation that already has a registry entry
     * ({@code @Encrypted}, {@code @RowLevelSecurity}) is deliberately absent here and
     * silenced by {@link #isAlreadyAudited} instead, so that this set never claims an extraction
     * that does not exist. Every SDK annotation is answered by exactly one of the two passes.
     */
    private static final Set<String> EXTRACTED_ANNOTATIONS = Set.of(
            "Action", "ActionParam", "AuditCreatedAt", "AuditCreatedBy", "AuditUpdatedAt",
            "AuditUpdatedBy", "Bind", "Blob", "Block", "CapabilityLifecycle", "CapabilityModule",
            DOMAIN_EVENT, "EventSourced", "ExerisDomain", "Field", GRAPH, GRAPH_EDGE,
            GRAPH_PROPERTY, "InternalApi", NAV_MENU, "PrimaryKey", "Provides", "QueryParam", "Region",
            RELATIONSHIP, "Requires", "RouteAccess", "Saga", SAGA_TRIGGER, "SagaStep", "SharedScope", "SoftDelete",
            "SoftDeleteTimestamp", "SoftDeletedBy", "Tab", "TenantId", "UI", "UIGroup", VALIDATION,
            "Version", "View");

    /**
     * The members of {@link #EXTRACTED_ANNOTATIONS} the processor reads on a type declaration and
     * nowhere else, although the SDK lets them target a field as well. Membership of the set above
     * is by simple name, so without this a field-level use would count as read when no extraction
     * ever looks at it.
     *
     * <p>On a type, such an annotation is answered by the first pass as usual. On any other
     * element it is answered by the unread pass, with its {@link #UNREAD_NOTES} entry, and the
     * first pass skips it — so each use is still reported exactly once.
     */
    private static final Set<String> TYPE_LEVEL_EXTRACTION = Set.of("UI");

    /**
     * Reasons for the annotations {@link #EXTRACTED_ANNOTATIONS} does not contain. Optional by
     * design: the audit reports an unread annotation whether or not it has an entry here, which
     * is what makes the set above sufficient on its own. An entry only replaces the generic
     * sentence with the specific one.
     *
     * <p>The distinction these notes carry is real and worth the words: {@code @Derived},
     * {@code @Rule}, {@code @EventHandler} and {@code @Projection} are <em>reserved</em> — AST
     * carriers exist and the emission is design-gated on the behavioural corpus — whereas
     * {@code @Channel} is simply unbuilt. Both are "no effect on output" and an
     * author deserves to know which one they have hit.
     */
    private static final List<UnreadAnnotation> UNREAD_NOTES = List.of(
            new UnreadAnnotation("Derived",
                    "DerivedMetadata exists in the source model and is filled by nobody: the "
                            + "processor performs no extraction and no emitter names the type. "
                            + "Reserved rather than overlooked — emission is design-gated on the "
                            + "behavioural corpus (ROADMAP, behavioural AST)"),
            new UnreadAnnotation("Rule",
                    "RuleMetadata exists in the source model and is filled by nobody, for the same "
                            + "reason as @Derived: reserved, design-gated on the behavioural corpus"),
            new UnreadAnnotation("EventHandler",
                    "reserved for the event-reaction verb, which is design-gated on the behavioural "
                            + "corpus. Not to be confused with @DomainEvent, which IS extracted and "
                            + "does reach the emitters"),
            new UnreadAnnotation("Projection",
                    "reserved. Its open question is cross-service exposure, which is the same fork "
                            + "T12 and the @View mesh binding sit on — so it is design-gated on a "
                            + "topology decision, not on an extractor"),
            new UnreadAnnotation("GraphQuery",
                    "the type-level @Graph and the field-level @GraphEdge are read — this one is "
                            + "not, and GraphMetadata.queries is passed as null in consequence"),
            new UnreadAnnotation("SagaTransition",
                    "held back, and the gate is the kernel, not "
                            + "a generator. The kernel's flow plan precomputes exactly one next "
                            + "step per step — the \"default\"-tagged transition, else the first "
                            + "declared one, else the following step — and never evaluates an "
                            + "outcome or a condition tag: CONTINUE takes that one step, and FAIL "
                            + "unwinds the compensation stack instead of following an edge. So "
                            + "only an unguarded SUCCESS edge is expressible; a FAILURE, TIMEOUT or "
                            + "COMPENSATED edge, a guard, or a second SUCCESS edge out of one step "
                            + "is not. Until the kernel routes by outcome or tag, "
                            + "KernelSagaGenerator chains SagaMetadata.steps() in declaration "
                            + "order and a declared transition changes nothing"),
            new UnreadAnnotation("Channel",
                    "reserved. The kernel side exists — WebSocketProvider / WebSocketExchange / "
                            + "WebSocketSession with a TCK, an RFC 6455 codec in Core and a "
                            + "Community binding — but no generator opens a WebSocket endpoint or "
                            + "emits a typed client from this declaration, and DomainMetadata "
                            + "carries no channel. realTimeApi and @Action.streaming are the "
                            + "server-push (SSE) surfaces that do reach emitted code. The WebSocket "
                            + "emitter is tracked in ROADMAP.md"),
            // Reached only from a non-type element: on a type, @UI is extracted (TYPE_LEVEL_EXTRACTION).
            new UnreadAnnotation("UI",
                    "the processor reads @UI on a type only. On a field it reaches no metadata, so "
                            + "the field renders from @Field alone. A field's presentation facet "
                            + "arrives with @View's field facet"));

    /** The {@code @View} annotation family, read by {@link #processViewAnnotations}. */
    private static final String VIEW_FQN = "eu.exeris.sdk.annotation.View";
    private static final String REGION_FQN = "eu.exeris.sdk.annotation.Region";
    private static final String BLOCK_FQN = "eu.exeris.sdk.annotation.Block";
    private static final String BIND_FQN = "eu.exeris.sdk.annotation.Bind";

    /** The {@code @SharedScope} marker, and the {@code SystemFieldsMetadata} component it fills. */
    private static final String SHARED_SCOPE_FQN = "eu.exeris.sdk.annotation.system.SharedScope";
    private static final String SHARED_SCOPE_ATTRIBUTE = "sharedScopeField";

    /** The primary key's field when {@code @ExerisDomain(primaryKeyField)} names no other. */
    private static final String ID_FIELD = "id";

    /** The one type a primary key may have (ADR-104), and one of the two a shared-scope key may. */
    private static final String UUID_FQN = "java.util.UUID";

    /** The Lombok annotations that generate accessors, matched by name. */
    private static final String LOMBOK_GETTER = "lombok.Getter";
    private static final String LOMBOK_SETTER = "lombok.Setter";
    private static final String LOMBOK_DATA = "lombok.Data";
    private static final String LOMBOK_VALUE = "lombok.Value";

    /** The suffix the generated application strips from an entity's package to place its other types. */
    private static final String DOMAIN_PACKAGE_SUFFIX = ".domain";


    /** A type-use annotation as {@code TypeMirror.toString()} renders it, with its arguments. */
    private static final Pattern TYPE_USE_ANNOTATION = Pattern.compile("@(?:[\\w.]+\\.)?\\w+(?:\\([^()]*\\))?\\s*");

    /** The declared types a generated handler converts from a query-string value; enums as well. */
    private static final Set<String> QUERY_PARAMETER_TYPES = Set.of(
            "java.lang.String", "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
            "java.lang.Boolean", "java.lang.Float", "java.lang.Double", "java.lang.Character",
            "java.math.BigDecimal", "java.util.UUID", "java.time.LocalDate", "java.time.LocalDateTime",
            "java.time.Instant", "java.time.OffsetDateTime");

    /** The {@code @ExerisDomain} attribute naming the primary key field. */
    private static final String PRIMARY_KEY_FIELD = "primaryKeyField";

    /** The {@code @PrimaryKey.strategy} values the processor refuses (ADR-104). */
    private static final Set<String> REFUSED_PRIMARY_KEY_STRATEGIES = Set.of("SEQUENCE", "IDENTITY", "NONE");

    /**
     * The eleven roles read from {@code annotation.system.*}. Ordered, and iterated in this order,
     * so a diagnostic sequence is stable across runs.
     *
     * <p>{@code @SharedScope} has no {@code @ExerisDomain} override attribute, so its
     * {@code sharedScopeField} lookup is always empty and the override-conflict refusal never
     * fires for it; the repeated-carrier refusal applies exactly as it does to the other ten.
     */
    private static final List<SystemFieldRole> SYSTEM_FIELD_ROLES = List.of(
            new SystemFieldRole("PrimaryKey", PRIMARY_KEY_FIELD),
            new SystemFieldRole("TenantId", "tenantIdField"),
            new SystemFieldRole("Version", "versionField"),
            new SystemFieldRole("SoftDelete", "softDeleteField"),
            new SystemFieldRole("SoftDeleteTimestamp", "softDeleteTimestampField"),
            new SystemFieldRole("SoftDeletedBy", "softDeletedByField"),
            new SystemFieldRole("AuditCreatedAt", "createdAtField"),
            new SystemFieldRole("AuditCreatedBy", "createdByField"),
            new SystemFieldRole("AuditUpdatedAt", "updatedAtField"),
            new SystemFieldRole("AuditUpdatedBy", "updatedByField"),
            new SystemFieldRole("SharedScope", SHARED_SCOPE_ATTRIBUTE));

    private ObjectMapper objectMapper;
    private Messager messager;
    private Filer filer;
    /** javac Compiler Tree API, used to read entity source text for the ADR-042 digest; null off javac. */
    private Trees trees;
    private boolean verbose;
    private boolean strict;
    private boolean metadataOnly;

    /** Enum types referenced by the fields of processed entities, including as type arguments. */
    private final Set<TypeElement> discoveredEnums = new HashSet<>();

    /**
     * Default constructor required by annotation processing framework.
     */
    public ExerisDomainProcessor() {
        // Initialized in init()
    }

    /**
     * Tracks the running compiler instead of a pinned constant — a literal in
     * {@code @SupportedSourceVersion} warns on any consumer compiling at a higher release
     * (the kernel's {@code preview} line compiles at 28). Safe because nothing read here is
     * release-sensitive: annotations and {@code TypeMirror}s only, all {@code SOURCE}-retained.
     */
    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        this.messager = processingEnv.getMessager();
        this.filer = processingEnv.getFiler();
        this.objectMapper = createObjectMapper();
        // Compiler Tree API gives the entity's raw source text for the ADR-042
        // sourceDigest. Absent off a real javac (e.g. some IDE/incremental envs) —
        // degrade gracefully to a schemaVersion-only stamp rather than failing.
        try {
            this.trees = Trees.instance(processingEnv);
        } catch (IllegalArgumentException notJavac) {
            this.trees = null;
        }
        this.verbose = booleanOption(processingEnv, OPTION_VERBOSE);
        this.strict = booleanOption(processingEnv, OPTION_STRICT);
        this.metadataOnly = booleanOption(processingEnv, OPTION_METADATA_ONLY);
    }

    /** A boolean processor option: {@code true} only when passed as {@code -A<name>=true}. */
    private static boolean booleanOption(ProcessingEnvironment processingEnv, String name) {
        return Boolean.parseBoolean(processingEnv.getOptions().get(name));
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (roundEnv.processingOver()) {
            // On final round, write all discovered enum metadata
            processDiscoveredEnums();
            return false;
        }

        // Refuse @Schedule declarations (kernel ADR-057 Amendment A1)
        refuseScheduleAnnotations(roundEnv);

        // Process @ExerisDomain annotated classes
        processExerisDomainAnnotations(roundEnv);

        // Process standalone @Saga annotated classes
        processSagaAnnotations(roundEnv);

        // Process @CapabilityModule annotated classes (parallel JSON, not part of
        // DomainMetadata — capabilities are app-wide, not per-entity)
        processCapabilityModuleAnnotations(roundEnv);

        // Process @View annotated classes (parallel JSON, not part of DomainMetadata
        // — views are an app-wide, front-only facet; RFC-2026-06-28)
        processViewAnnotations(roundEnv);

        return true;
    }

    private void processDiscoveredEnums() {
        if (discoveredEnums.isEmpty()) {
            return;
        }

        note(DiagnosticId.VERBOSE_PROGRESS, "Processing " + discoveredEnums.size() + " discovered enum(s)");

        List<TypeElement> ordered = new ArrayList<>(discoveredEnums);
        ordered.sort(Comparator.comparing(e -> e.getQualifiedName().toString()));
        for (TypeElement enumElement : ordered) {
            try {
                EnumMetadata metadata = buildEnumMetadata(enumElement);
                writeMetadata("enum_" + enumElement.getSimpleName(), metadata);
                note(DiagnosticId.VERBOSE_PROGRESS, "Generated enum metadata: " + enumElement.getSimpleName());
            } catch (Exception e) {
                reportProcessingFailure(DiagnosticId.PROCESSING_FAILURE, enumElement, "Failed to process enum", e);
            }
        }
    }

    private EnumMetadata buildEnumMetadata(TypeElement enumElement) {
        String name = enumElement.getSimpleName().toString();
        String qualifiedName = enumElement.getQualifiedName().toString();
        String packageName = getPackageName(enumElement);

        // Extract description from Javadoc if available
        String description = processingEnv.getElementUtils().getDocComment(enumElement);
        if (description != null) {
            description = description.trim().split("\n")[0]; // First line only
        }

        List<EnumMetadata.EnumValueMetadata> values = new ArrayList<>();
        int ordinal = 0;

        for (Element enclosed : enumElement.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.ENUM_CONSTANT) {
                String valueName = enclosed.getSimpleName().toString();
                String valueDoc = processingEnv.getElementUtils().getDocComment(enclosed);
                String valueDescription = valueDoc != null ? valueDoc.trim() : null;

                // Convert to display name
                String displayName = toDisplayName(valueName);

                values.add(new EnumMetadata.EnumValueMetadata(
                        valueName,
                        displayName,
                        valueDescription,
                        ordinal
                ));
                ordinal++;
            }
        }

        return new EnumMetadata(name, qualifiedName, packageName, description, values);
    }

    private String toDisplayName(String enumConstant) {
        // Convert SCREAMING_CASE to Title Case
        StringBuilder sb = new StringBuilder();
        boolean capitalizeNext = true;
        for (char c : enumConstant.toCharArray()) {
            if (c == '_') {
                sb.append(' ');
                capitalizeNext = true;
            } else if (capitalizeNext) {
                sb.append(Character.toUpperCase(c));
                capitalizeNext = false;
            } else {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    /**
     * Refuses {@code @Schedule} declarations on any element (kernel ADR-057 Amendment A1).
     * At 1.0 the kernel issues no service principal, so a declared background job is refused
     * whatever its action requires.
     */
    private void refuseScheduleAnnotations(RoundEnvironment roundEnv) {
        TypeElement scheduleElement = processingEnv.getElementUtils().getTypeElement(SCHEDULE_FQN);
        if (scheduleElement == null) {
            return;
        }
        for (Element element : roundEnv.getElementsAnnotatedWith(scheduleElement)) {
            AnnotationMirror mirror = findAnnotation(element, SCHEDULE_FQN);
            error(DiagnosticId.SCHEDULE_REFUSED,
                    "@Schedule is refused at build time: the kernel issues no service principal at 1.0, "
                            + "so a declared job is refused whatever its action requires (kernel ADR-057 "
                            + "Amendment A1). Remove @Schedule; schedule the work outside the generated "
                            + "application until the kernel issues a service principal.",
                    element, mirror);
        }
    }

    private void processExerisDomainAnnotations(RoundEnvironment roundEnv) {
        TypeElement domainAnnotation = processingEnv.getElementUtils()
                .getTypeElement("eu.exeris.sdk.annotation.ExerisDomain");

        if (domainAnnotation == null) {
            return;
        }

        for (Element element : roundEnv.getElementsAnnotatedWith(domainAnnotation)) {
            if (element.getKind() != ElementKind.CLASS) {
                error(DiagnosticId.ANNOTATION_ON_WRONG_ELEMENT,
                        "@ExerisDomain can only be applied to classes", element);
                continue;
            }

            TypeElement typeElement = (TypeElement) element;
            processDomainEntity(typeElement);
        }
    }

    private void processSagaAnnotations(RoundEnvironment roundEnv) {
        TypeElement sagaAnnotation = processingEnv.getElementUtils()
                .getTypeElement(SAGA_FQN);

        if (sagaAnnotation == null) {
            return;
        }

        for (Element element : roundEnv.getElementsAnnotatedWith(sagaAnnotation)) {
            if (element.getKind() != ElementKind.CLASS) {
                error(DiagnosticId.ANNOTATION_ON_WRONG_ELEMENT,
                        "@Saga can only be applied to classes", element);
                continue;
            }

            // Skip if also annotated with @ExerisDomain (processed above)
            TypeElement exerisDomainType = processingEnv.getElementUtils()
                    .getTypeElement("eu.exeris.sdk.annotation.ExerisDomain");
            if (exerisDomainType != null && hasAnnotation(element, exerisDomainType)) {
                continue;
            }

            TypeElement typeElement = (TypeElement) element;
            processSaga(typeElement);
        }
    }

    private boolean hasAnnotation(Element element, TypeElement annotationType) {
        return element.getAnnotationMirrors().stream()
                .anyMatch(am -> processingEnv.getTypeUtils()
                        .isSameType(am.getAnnotationType(), annotationType.asType()));
    }

    private void processCapabilityModuleAnnotations(RoundEnvironment roundEnv) {
        TypeElement capabilityModuleType = processingEnv.getElementUtils()
                .getTypeElement("eu.exeris.sdk.annotation.capability.CapabilityModule");

        if (capabilityModuleType == null) {
            return;
        }

        for (Element element : roundEnv.getElementsAnnotatedWith(capabilityModuleType)) {
            if (element.getKind() != ElementKind.CLASS && element.getKind() != ElementKind.INTERFACE) {
                error(DiagnosticId.ANNOTATION_ON_WRONG_ELEMENT,
                        "@CapabilityModule can only be applied to a type", element);
                continue;
            }
            processCapabilityModule((TypeElement) element);
        }
    }

    private void processCapabilityModule(TypeElement element) {
        String name = element.getSimpleName().toString();
        String packageName = getPackageName(element);
        String qualifiedName = element.getQualifiedName().toString();

        note(DiagnosticId.VERBOSE_PROGRESS, "Processing capability module: " + qualifiedName);

        try {
            CapabilityModuleMetadata module = buildCapabilityModuleMetadata(element);
            writeMetadata("capability_" + name,
                    new CapabilityModuleJson(name, packageName, qualifiedName, module));
            note(DiagnosticId.VERBOSE_PROGRESS, "Generated capability metadata for: " + name);
        } catch (Exception e) {
            reportProcessingFailure(DiagnosticId.PROCESSING_FAILURE, element, "Failed to process capability module", e);
        }
    }

    private CapabilityModuleMetadata buildCapabilityModuleMetadata(TypeElement element) {
        List<ProvidesMetadata> provides = new ArrayList<>();
        List<RequiresMetadata> requires = new ArrayList<>();

        for (AnnotationMirror am : element.getAnnotationMirrors()) {
            String type = am.getAnnotationType().toString();
            switch (type) {
                case "eu.exeris.sdk.annotation.capability.Provides" ->
                        provides.add(extractProvides(am));
                case "eu.exeris.sdk.annotation.capability.Provides.List" ->
                        forEachContained(am, contained -> provides.add(extractProvides(contained)));
                case "eu.exeris.sdk.annotation.capability.Requires" ->
                        requires.add(extractRequires(am));
                case "eu.exeris.sdk.annotation.capability.Requires.List" ->
                        forEachContained(am, contained -> requires.add(extractRequires(contained)));
                default -> { /* not a capability declaration */ }
            }
        }

        // @CapabilityLifecycle is @Target(TYPE); when present on the module class
        // itself, the module owns its own lifecycle. (A separate lifecycle-owner
        // class would need an SDK-side identity attribute, which does not exist.)
        String lifecycleOwner =
                findAnnotation(element, "eu.exeris.sdk.annotation.capability.CapabilityLifecycle") != null
                        ? element.getQualifiedName().toString()
                        : null;

        return CapabilityModuleMetadata.builder()
                .provides(List.copyOf(provides))
                .requires(List.copyOf(requires))
                .lifecycleOwner(lifecycleOwner)
                .build();
    }

    /** Iterates the {@code value} array of a {@code @Provides.List}/{@code @Requires.List} container. */
    private void forEachContained(AnnotationMirror container, java.util.function.Consumer<AnnotationMirror> action) {
        Object value = extractAnnotationValues(container).get(VALUE_ELEMENT);
        if (value instanceof List<?> entries) {
            for (Object entry : entries) {
                if (entry instanceof AnnotationMirror contained) {
                    action.accept(contained);
                }
            }
        }
    }

    private ProvidesMetadata extractProvides(AnnotationMirror annotation) {
        Map<String, Object> values = extractAnnotationValues(annotation);
        String service = serviceFqn(values.get("service"));
        String version = getString(values, VERSION_ATTRIBUTE, null);
        return new ProvidesMetadata(service, blankToNull(version));
    }

    private RequiresMetadata extractRequires(AnnotationMirror annotation) {
        Map<String, Object> values = extractAnnotationValues(annotation);
        String service = serviceFqn(values.get("service"));
        String versionRange = getString(values, "versionRange", null);
        boolean optional = getBoolean(values, "optional", false);
        return new RequiresMetadata(service, blankToNull(versionRange), optional);
    }

    /**
     * Resolves a {@code Class<?>} annotation attribute (a {@link TypeMirror}) to
     * the service interface's fully-qualified name. {@code @Provides}/{@code @Requires}
     * reference services by class literal, so a provider and a requirer of the
     * same interface yield the identical FQN — the key the capability graph
     * matches on.
     */
    private String serviceFqn(Object serviceValue) {
        if (serviceValue instanceof TypeMirror tm && tm instanceof DeclaredType dt) {
            return ((TypeElement) dt.asElement()).getQualifiedName().toString();
        }
        // void.class / unresolved — surface the raw form rather than dropping it.
        return serviceValue != null ? serviceValue.toString() : null;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }

    // ---------------------------------------------------------------------
    // @View presentation IR extraction (RFC-2026-06-28).
    //
    // Mirrors the @CapabilityModule round: a separate, app-wide JSON family
    // (view_*.json) parallel to DomainMetadata, never nested in it. The SDK
    // resolved "class-structure-derived" composition (RFC-2026-06-25); this
    // processor fixes the exact walk (RFC-2026-06-28 §1):
    //
    //   @View class          → ViewMetadata
    //     member @Region     → RegionMetadata (slot = @Region.slot or field name;
    //                          source declaration order)
    //       region field TYPE is a region/block class whose members carry @Block
    //                          → that region's ComponentNodeMetadata list (decl order)
    //         @Block member   → ComponentNodeMetadata (type / customType / props
    //                          passthrough; binding from @Bind on the same member)
    //           @Block whose TYPE is itself block-shaped → children (recursive),
    //                          guarded by a visited-set against cycles
    //         @Bind-only member (no @Block) → a leaf binding node
    //
    // Blank annotation strings normalise to null (matching the SDK records'
    // compact constructors); enums come straight from the annotation. The leaf
    // field:UIFieldMetadata facet is left null in this slice (modelled by the
    // record, minimal emission per RFC §1).
    // ---------------------------------------------------------------------

    private void processViewAnnotations(RoundEnvironment roundEnv) {
        TypeElement viewAnnotation = processingEnv.getElementUtils().getTypeElement(VIEW_FQN);
        if (viewAnnotation == null) {
            return;
        }

        for (Element element : roundEnv.getElementsAnnotatedWith(viewAnnotation)) {
            // @View is @Target(TYPE) — a class, record, or interface carrier.
            if (!(element instanceof TypeElement typeElement)) {
                error(DiagnosticId.ANNOTATION_ON_WRONG_ELEMENT,
                        "@View can only be applied to a type", element);
                continue;
            }
            processView(typeElement);
        }
    }

    private void processView(TypeElement element) {
        String name = element.getSimpleName().toString();
        String packageName = getPackageName(element);
        String qualifiedName = element.getQualifiedName().toString();

        note(DiagnosticId.VERBOSE_PROGRESS, "Processing view: " + qualifiedName);

        try {
            ViewMetadata view = buildViewMetadata(element);
            writeMetadata("view_" + name,
                    new ViewJson(name, packageName, qualifiedName, view));

            // RFC-2026-06-28 §4: the codegen-ts presentation-IR emitter
            // (view-gen) consumes @View, so it is not in INERT_ANNOTATIONS.
            // The call audits any *other* inert annotation on a @View type
            // (Java∪TS union).
            auditAnnotations(element);

            note(DiagnosticId.VERBOSE_PROGRESS, "Generated view metadata for: " + name);
        } catch (Exception e) {
            reportProcessingFailure(DiagnosticId.PROCESSING_FAILURE, element, "Failed to process view", e);
        }
    }

    /**
     * Builds the {@link ViewMetadata} for a {@code @View} class by the
     * class-structure-derived walk (RFC-2026-06-28 §1). The {@code @View}
     * attributes (name / kind / route / title / titleKey / layout) come straight
     * off the annotation; the regions are derived from the class's
     * {@code @Region}-carrying members in source declaration order.
     */
    private ViewMetadata buildViewMetadata(TypeElement element) {
        AnnotationMirror viewAnnotation = findAnnotation(element, VIEW_FQN);
        Map<String, Object> values = viewAnnotation != null
                ? extractAnnotationValues(viewAnnotation)
                : Map.of();
        if (viewAnnotation != null) {
            warnInertAttributes("View", values, element, viewAnnotation);
        }

        // name is required on @View; fall back to the simple name defensively.
        String name = nonBlankOr(getString(values, "name", null),
                element.getSimpleName().toString());

        ViewMetadata.Builder builder = ViewMetadata.builder(name)
                .kind(viewKind(values.get("kind")))
                .route(blankToNull(getString(values, "route", null)))
                .title(blankToNull(getString(values, "title", null)))
                .titleKey(blankToNull(getString(values, "titleKey", null)))
                .layout(blankToNull(getString(values, "layout", null)));

        // A visited-set guards the recursive block walk against cycles in the
        // class graph (a block class that reaches itself). Seed it with the view
        // root so a region/block typed as the view itself does not recurse forever.
        Set<String> visited = new HashSet<>();
        visited.add(element.getQualifiedName().toString());

        builder.regions(extractRegions(element, visited));
        return builder.build();
    }

    /**
     * The {@code @Region}-carrying members of {@code viewClass}, in source
     * declaration order, each as a {@link RegionMetadata}. The slot is
     * {@code @Region.slot} or the member name when blank; the region's components
     * are walked from the member's declared TYPE (a region/block-shaped class).
     */
    private List<RegionMetadata> extractRegions(TypeElement viewClass, Set<String> visited) {
        List<RegionMetadata> regions = new ArrayList<>();
        for (Element member : memberFieldsInOrder(viewClass)) {
            AnnotationMirror region = findAnnotation(member, REGION_FQN);
            if (region == null) {
                continue;
            }
            Map<String, Object> values = extractAnnotationValues(region);
            String slot = nonBlankOr(getString(values, "slot", null),
                    member.getSimpleName().toString());

            TypeElement regionType = declaredTypeElement(member.asType());
            List<ComponentNodeMetadata> components = regionType != null
                    ? extractComponents(regionType, visited)
                    : List.of();

            regions.add(new RegionMetadata(slot, components));
        }
        return regions;
    }

    /**
     * The {@code @Block} / {@code @Bind}-carrying members of {@code blockClass},
     * in source declaration order, each as a {@link ComponentNodeMetadata}. A
     * member carrying {@code @Block} becomes a block node (its {@code type} /
     * {@code customType} / {@code props} from the annotation, {@code binding} from
     * an optional {@code @Bind} on the same member); when its declared TYPE is
     * itself a block-shaped class the walk recurses into {@code children} (cycle
     * guarded). A member carrying only {@code @Bind} (no {@code @Block}) becomes a
     * leaf binding node.
     */
    private List<ComponentNodeMetadata> extractComponents(TypeElement blockClass, Set<String> visited) {
        // Cycle guard: if we are already inside this class on the current path,
        // stop — emit no children rather than recursing forever.
        if (!visited.add(blockClass.getQualifiedName().toString())) {
            return List.of();
        }
        try {
            List<ComponentNodeMetadata> components = new ArrayList<>();
            for (Element member : memberFieldsInOrder(blockClass)) {
                AnnotationMirror block = findAnnotation(member, BLOCK_FQN);
                AnnotationMirror bind = findAnnotation(member, BIND_FQN);

                if (block != null) {
                    components.add(blockNode(member, block, bind, visited));
                } else if (bind != null) {
                    // @Bind without @Block → a leaf binding node. No declared
                    // BlockType, so the record's CONTAINER default applies on read.
                    components.add(ComponentNodeMetadata.leaf(null, bindingOf(member, bind, null)));
                }
            }
            return components;
        } finally {
            // Pop the path entry so a sibling region/block of the same type is not
            // mistaken for a cycle (the guard is path-scoped, not global).
            visited.remove(blockClass.getQualifiedName().toString());
        }
    }

    /**
     * Builds one {@link ComponentNodeMetadata} from a {@code @Block} member:
     * {@code type} / {@code customType} / {@code props} from {@code @Block},
     * {@code binding} from an optional sibling {@code @Bind}, and {@code children}
     * by recursing into the member's declared TYPE when that type is itself
     * block-shaped.
     */
    private ComponentNodeMetadata blockNode(Element member,
                                            AnnotationMirror block,
                                            AnnotationMirror bind,
                                            Set<String> visited) {
        Map<String, Object> values = extractAnnotationValues(block);
        BlockType type = blockType(values.get("type"));
        String customType = blankToNull(getString(values, "customType", null));
        String props = blankToNull(getString(values, "props", null));
        BindingMetadata binding = bind != null ? bindingOf(member, bind, type) : null;

        TypeElement memberType = declaredTypeElement(member.asType());
        List<ComponentNodeMetadata> children = memberType != null
                ? extractComponents(memberType, visited)
                : List.of();

        return new ComponentNodeMetadata(type, customType, binding, props, children, null);
    }

    /**
     * Builds a {@link BindingMetadata} from a {@code @Bind} mirror; blanks → null. Warns at the
     * {@code @Bind} when a source that draws from nothing carries attributes it cannot use.
     */
    private BindingMetadata bindingOf(Element member, AnnotationMirror bind, BlockType blockType) {
        Map<String, Object> values = extractAnnotationValues(bind);
        BindingMetadata binding = new BindingMetadata(
                bindSource(values.get("source")),
                blankToNull(getString(values, "ref", null)),
                blankToNull(getString(values, "path", null)),
                blankToNull(getString(values, "expression", null)),
                blankToNull(getString(values, "language", null)));
        warnWrongAttributesOnStaticBind(member, bind, blockType, binding);
        return binding;
    }

    /**
     * {@code @Bind(source = STATIC)} and {@code NONE} draw from nothing, so a {@code ref}, {@code path},
     * {@code expression} or {@code language} on one is ignored and the node renders no bound value.
     * {@code ref} is exempt on a {@code SLOT} block, where it names the slot whatever the source.
     *
     * <p>The TypeScript view emitter makes the same diagnosis by source, in a wrong-attribute comment
     * on the emitted node; this reports it where the author can act on it, at the declaration.
     * Not strict-gated: this is a mistake in the source, not an unconsumed attribute.
     */
    private void warnWrongAttributesOnStaticBind(Element member, AnnotationMirror bind,
                                                 BlockType blockType, BindingMetadata binding) {
        BindSource source = binding.effectiveSource();
        if (source != BindSource.STATIC && source != BindSource.NONE) {
            return;
        }
        List<String> ignored = new ArrayList<>();
        if (binding.ref() != null && blockType != BlockType.SLOT) {
            ignored.add("ref");
        }
        if (binding.path() != null) {
            ignored.add("path");
        }
        if (binding.expression() != null) {
            ignored.add("expression");
        }
        if (binding.language() != null) {
            ignored.add("language");
        }
        if (ignored.isEmpty()) {
            return;
        }
        warning(DiagnosticId.BIND_WITHOUT_SOURCE_IGNORED,
                "@Bind(source = " + source + ") draws from nothing, so its "
                        + String.join(", ", ignored) + (ignored.size() == 1 ? " is" : " are")
                        + " ignored and this node renders no bound value. Put authored content in "
                        + "@Block(props), or bind data with source = ENTITY, PROJECTION or ACTION.",
                member, bind);
    }

    /**
     * Fields / record-components of {@code type} in source declaration order.
     * Under javac, {@link Element#getEnclosedElements()} returns members in the
     * order they appear in the source — the same ordering the field / capability
     * extraction already relies on — so the emitted regions / blocks are
     * deterministic (hard-constraint #3) without an explicit sort key.
     */
    private List<Element> memberFieldsInOrder(TypeElement type) {
        List<Element> members = new ArrayList<>();
        for (Element enclosed : type.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.FIELD
                    || enclosed.getKind() == ElementKind.RECORD_COMPONENT) {
                members.add(enclosed);
            }
        }
        return members;
    }

    /** Resolves a member's declared (class / record / interface) type, or null for primitives / arrays / type vars. */
    private TypeElement declaredTypeElement(TypeMirror type) {
        if (type instanceof DeclaredType declaredType
                && declaredType.asElement() instanceof TypeElement typeElement) {
            return typeElement;
        }
        return null;
    }

    /**
     * Maps a {@code @View.Kind} enum constant (a {@link VariableElement}) to the AST {@link ViewKind};
     * null when unset.
     */
    private ViewKind viewKind(Object value) {
        String constant = enumConstantName(value);
        return constant != null ? ViewKind.valueOf(constant) : null;
    }

    /** Maps a {@code @Block.BlockType} enum constant to the AST {@link BlockType}; null when unset. */
    private BlockType blockType(Object value) {
        String constant = enumConstantName(value);
        return constant != null ? BlockType.valueOf(constant) : null;
    }

    /**
     * Maps an {@code @ExerisDomain.DataScope} enum constant to the AST
     * {@link DataScope}, or null when no tier was declared.
     *
     * <p>Null covers two cases the AST expresses identically — the attribute
     * absent, and the attribute written as {@code UNSPECIFIED}. That constant
     * exists only on the annotation side, because an annotation attribute
     * cannot default to {@code null}; the AST expresses "no tier declared" as
     * an absent field and therefore has no {@code UNSPECIFIED} (ADR-059).
     * Everything else round-trips by constant name, the
     * {@code SagaStep.StepKind} precedent.
     */
    private DataScope dataScope(Object value) {
        String constant = enumConstantName(value);
        if (constant == null || "UNSPECIFIED".equals(constant)) {
            return null;
        }
        return DataScope.valueOf(constant);
    }

    /**
     * The tier the deprecated {@code tenantScoped} boolean stands for. The
     * mapping is total, which is what makes the contradiction check exact:
     * declaring a tier and a boolean that means a different tier is an error,
     * never a precedence puzzle.
     */
    private static DataScope fallbackTier(boolean tenantScoped) {
        return tenantScoped ? DataScope.TENANT : DataScope.GLOBAL;
    }

    /**
     * Warns that a build is still resolving its tier through the deprecated
     * boolean. ADR-059 obligation 5 requires the fallback to be audible: a
     * silent equivalence would let the whole deprecation window pass without
     * anyone noticing the attribute is going away at 1.0.0.
     */
    private void warnDeprecatedTenantScoped(TypeElement element, boolean tenantScoped) {
        DataScope tier = fallbackTier(tenantScoped);
        warning(DiagnosticId.TENANT_SCOPED_DEPRECATED,
                "@ExerisDomain.tenantScoped is deprecated for removal in SDK 1.0.0; "
                        + "declare dataScope = DataScope." + tier + " instead. Reading the boolean "
                        + "as a fallback for this build (tenantScoped = " + tenantScoped + " → "
                        + tier + "). See MIGRATION.md in exeris-sdk.",
                element);
    }

    /**
     * Rejects a declared tier that disagrees with a declared {@code tenantScoped}.
     * ADR-059 rules this a build error rather than something to resolve by
     * precedence: whichever side lost would be a silent tenancy decision, and the
     * author has already said two different things about one entity.
     */
    private void errorContradictingDataScope(
            TypeElement element, DataScope declared, boolean tenantScoped) {
        error(DiagnosticId.DATA_SCOPE_CONTRADICTS_TENANT_SCOPED,
                "@ExerisDomain declares dataScope = DataScope." + declared
                        + " and tenantScoped = " + tenantScoped + ", which contradict each other — "
                        + "tenantScoped = " + tenantScoped + " means DataScope."
                        + fallbackTier(tenantScoped) + ". Declare the tier once: drop tenantScoped, "
                        + "which is deprecated for removal in SDK 1.0.0.",
                element);
    }

    /**
     * Refuses {@code @RouteAccess(PUBLIC)} on a route that also declares permissions.
     *
     * <p>A permit-all route runs its handler with no principal bound, so a scope check on it can
     * never be satisfied: the pair is a contradiction, not a redundancy. {@code @RouteAccess}
     * resolves nearest-declaration-first — a method-level declaration beside {@code @Action}
     * overrides the type-level one — so the check runs against the level each route actually
     * gets:
     * <ul>
     *   <li>the entity: its own {@code @RouteAccess} against {@code @ExerisDomain.permissions};</li>
     *   <li>an action with its own {@code @RouteAccess}: that one against
     *       {@code @Action.permissions};</li>
     *   <li>an action without one: the entity's level, inherited, against
     *       {@code @Action.permissions}.</li>
     * </ul>
     */
    private void validateRouteAccess(TypeElement element, AnnotationMirror domainAnnotation) {
        AnnotationMirror typeAccess = findAnnotation(element, ROUTE_ACCESS_FQN);
        boolean typeIsPublic = isPublicRoute(typeAccess);
        if (typeIsPublic && domainAnnotation != null
                && declaresPermissions(extractAnnotationValues(domainAnnotation))) {
            error(DiagnosticId.PUBLIC_ROUTE_WITH_PERMISSIONS,
                    "@RouteAccess(PUBLIC) on '" + element.getSimpleName()
                            + "' contradicts its @ExerisDomain.permissions. A public route runs "
                            + "with no principal bound, so a permission on it can never be "
                            + "satisfied. Drop the permissions, or declare "
                            + "@RouteAccess(AUTHENTICATED).",
                    element, typeAccess);
        }

        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.METHOD) {
                continue;
            }
            AnnotationMirror action = findAnnotation(enclosed, ACTION_FQN);
            if (action == null || !declaresPermissions(extractAnnotationValues(action))) {
                continue;
            }
            AnnotationMirror methodAccess = findAnnotation(enclosed, ROUTE_ACCESS_FQN);
            if (methodAccess != null) {
                if (isPublicRoute(methodAccess)) {
                    error(DiagnosticId.PUBLIC_ROUTE_WITH_PERMISSIONS,
                            "@RouteAccess(PUBLIC) on action method '"
                                    + enclosed.getSimpleName() + "' contradicts its "
                                    + "@Action.permissions. A public route runs with no principal "
                                    + "bound, so a permission on it can never be satisfied. Drop "
                                    + "the permissions, or declare @RouteAccess(AUTHENTICATED).",
                            enclosed, methodAccess);
                }
            } else if (typeIsPublic) {
                error(DiagnosticId.ACTION_PERMISSIONS_ON_INHERITED_PUBLIC_ROUTE,
                        "action method '" + enclosed.getSimpleName()
                                + "' declares @Action.permissions but no @RouteAccess of its own, "
                                + "so it inherits @RouteAccess(PUBLIC) from type '"
                                + element.getSimpleName() + "' and its route is public. A public "
                                + "route runs with no principal bound, so a permission on it can "
                                + "never be satisfied. Drop the permissions, or declare "
                                + "@RouteAccess(AUTHENTICATED) on the method.",
                        enclosed, action);
            }
        }
    }

    /** Whether {@code routeAccess} is present and declares {@code Level.PUBLIC}. */
    private boolean isPublicRoute(AnnotationMirror routeAccess) {
        return routeAccess != null
                && "PUBLIC".equals(enumConstantName(
                        extractAnnotationValues(routeAccess).get(VALUE_ELEMENT)));
    }

    /** Maps a {@code @RouteAccess} annotation mirror to the AST {@link RouteAccess}; null when unset. */
    private RouteAccess extractRouteAccess(AnnotationMirror mirror) {
        if (mirror == null) {
            return null;
        }
        String constant = enumConstantName(extractAnnotationValues(mirror).get(VALUE_ELEMENT));
        return constant != null ? RouteAccess.valueOf(constant) : null;
    }

    /** Whether an explicit {@code permissions} attribute names at least one permission. */
    private static boolean declaresPermissions(Map<String, Object> values) {
        return values.get(PERMISSIONS_ATTRIBUTE) instanceof List<?> permissions && !permissions.isEmpty();
    }

    /**
     * Refuses a {@code UNIVERSE} declaration that cannot be transcribed, at the declaration site.
     * A transcribable one passes silently and is emitted: the TENANT shape for the
     * owner, plus a shared-scope migration and a repository stamp for the {@code @SharedScope}
     * column.
     *
     * <p><b>A UNIVERSE row is owned.</b> Kernel ADR-012 §4b.2 makes a shared-scope key without an
     * isolation key unrepresentable, and the SDK's {@code @SharedScope} accompanies
     * {@code @TenantId} rather than replacing it: reads widen across the shared scope, writes stay
     * pinned to the owner. So every UNIVERSE entity gets the owner column, the owner-pinned policy
     * and the tenant stamp {@code DataScopeSupport.isTenantPartitioned} gives it, and the checks
     * below are exactly the ways a declaration can fail to name the two columns those predicates
     * compare.
     *
     * <p>Each refusal is one the emitted code would otherwise hit later and further from its
     * cause:
     * <ul>
     *   <li><b>no {@code @SharedScope} field</b> — there is no column to widen reads on, and the
     *       tier would be behaviourally TENANT while claiming otherwise;</li>
     *   <li><b>no owner field</b> — the repository binds the owner's accessor, so the build would
     *       fail with {@code cannot find symbol} inside a generated file;</li>
     *   <li><b>a type other than {@code UUID} or {@code String}</b> — the two types the SDK marker
     *       supports and the two the policy can compare against a session setting;</li>
     *   <li><b>the owner field carrying the marker</b> — one column cannot be both predicates;</li>
     *   <li><b>{@code @Field(required = true)}</b> — the generated handler would answer 400 to a
     *       body without it and the column would be {@code NOT NULL}, both before the repository's
     *       stamp could fill it from the bound context.</li>
     * </ul>
     *
     * <p>Two fields carrying the marker are refused by {@link #resolveSystemFields}, like any
     * repeated role, and are not reported a second time here.
     */
    private void validateUniverseTier(TypeElement element, SystemFieldsMetadata systemFields) {
        String ownerName = systemFields != null && systemFields.tenantIdField() != null
                ? systemFields.tenantIdField() : "tenantId";
        VariableElement owner = instanceField(element, ownerName);
        if (owner == null) {
            error(DiagnosticId.UNIVERSE_WITHOUT_OWNER_FIELD,
                    "@ExerisDomain(dataScope = DataScope.UNIVERSE) needs an owning tenant, "
                            + "and this entity declares no field '" + ownerName + "'. A UNIVERSE row is owned "
                            + "by a tenant and readable across its shared scope: reads widen, writes stay "
                            + "pinned to the owner (kernel ADR-012 §4b.2 — a shared-scope key requires an "
                            + "isolation key). Declare the owner field — 'private UUID tenantId;', or mark "
                            + "the field that plays the role with @TenantId — beside the @SharedScope one.",
                    element);
        }

        List<VariableElement> scopeCarriers = fieldsCarrying(element, SHARED_SCOPE_FQN);
        if (scopeCarriers.isEmpty()) {
            error(DiagnosticId.UNIVERSE_WITHOUT_SHARED_SCOPE,
                    "@ExerisDomain(dataScope = DataScope.UNIVERSE) needs a field marked "
                            + "@SharedScope: it is the column the generated policy compares against the "
                            + "shared scope the kernel publishes, so without one nothing widens and the "
                            + "tier would behave as TENANT. Mark the UUID or String field that holds the "
                            + "row's shared-scope key with @SharedScope, or declare dataScope = TENANT.",
                    element);
            return;
        }
        if (scopeCarriers.size() > 1) {
            return; // refused once already, by resolveSystemFields, naming every carrier
        }

        VariableElement scope = scopeCarriers.getFirst();
        AnnotationMirror mirror = findAnnotation(scope, SHARED_SCOPE_FQN);
        String type = scope.asType().toString();
        if (!UUID_FQN.equals(type) && !"java.lang.String".equals(type)) {
            error(DiagnosticId.SHARED_SCOPE_WRONG_TYPE,
                    "@SharedScope is on field '" + scope.getSimpleName() + "' of type "
                            + type + ". The shared-scope key is compared with the session setting "
                            + "the kernel publishes, which is a UUID or a string: declare the field "
                            + "as java.util.UUID or java.lang.String.",
                    scope, mirror);
        }
        if (scope.equals(owner)) {
            error(DiagnosticId.SHARED_SCOPE_ON_OWNER_FIELD,
                    "@SharedScope is on '" + scope.getSimpleName() + "', which is also "
                            + "the owning tenant field. They are two predicates over two columns — "
                            + "the owner pins writes, the shared scope widens reads — so one field "
                            + "cannot be both. Put @SharedScope on a separate field.",
                    scope, mirror);
        }
        if (declaresRequired(scope)) {
            error(DiagnosticId.SHARED_SCOPE_REQUIRED,
                    "@SharedScope field '" + scope.getSimpleName() + "' is required. "
                            + "The generated repository fills an absent shared scope from the bound "
                            + "StorageContext, but a required field is refused with 400 by the "
                            + "generated handler and made NOT NULL by the migration, both before that "
                            + "stamp can run. Drop required = true: a row with no shared scope is "
                            + "simply owner-private.",
                    scope, mirror);
        }
    }

    /**
     * The non-static, non-transient field named {@code name} declared directly on {@code element},
     * or null.
     */
    private static VariableElement instanceField(TypeElement element, String name) {
        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.FIELD
                    && !enclosed.getModifiers().contains(Modifier.STATIC)
                    && !enclosed.getModifiers().contains(Modifier.TRANSIENT)
                    && enclosed.getSimpleName().contentEquals(name)) {
                return (VariableElement) enclosed;
            }
        }
        return null;
    }

    /**
     * The non-static, non-transient fields of {@code element} carrying the annotation {@code fqn},
     * in declaration order.
     */
    private List<VariableElement> fieldsCarrying(TypeElement element, String fqn) {
        List<VariableElement> carriers = new ArrayList<>();
        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.FIELD
                    && !enclosed.getModifiers().contains(Modifier.STATIC)
                    && !enclosed.getModifiers().contains(Modifier.TRANSIENT)
                    && findAnnotation(enclosed, fqn) != null) {
                carriers.add((VariableElement) enclosed);
            }
        }
        return carriers;
    }

    /**
     * Whether the field would reach the metadata as {@code required}: {@code @Field(required =
     * true)}, or the deprecated {@code @Validation(required = true)} on a field whose
     * {@code @Field} does not say — the same precedence {@link #applyDeprecatedValidationFallbacks}
     * applies.
     */
    private boolean declaresRequired(VariableElement field) {
        AnnotationMirror fieldAnnotation = findAnnotation(field, "eu.exeris.sdk.annotation.Field");
        Map<String, Object> fieldValues = fieldAnnotation == null
                ? Map.of() : extractAnnotationValues(fieldAnnotation);
        if (fieldValues.containsKey("required")) {
            return getBoolean(fieldValues, "required", false);
        }
        AnnotationMirror validation = findAnnotation(field, VALIDATION_FQN);
        return validation != null && getBoolean(extractAnnotationValues(validation), "required", false);
    }

    /** Maps a {@code @Bind.Source} enum constant to the AST {@link BindSource}; null when unset. */
    private BindSource bindSource(Object value) {
        String constant = enumConstantName(value);
        return constant != null ? BindSource.valueOf(constant) : null;
    }

    /**
     * The simple constant name of an enum-typed annotation attribute. javac
     * surfaces an enum attribute value as a {@link VariableElement} (the enum
     * constant); its simple name is the constant. The annotation and AST enums
     * share their constant names by contract (the SDK enums "mirror" the
     * annotation ones), so the name round-trips through {@code Enum.valueOf}.
     * Returns null when the attribute was not written (default applies).
     */
    private String enumConstantName(Object value) {
        if (value instanceof VariableElement enumConstant) {
            return enumConstant.getSimpleName().toString();
        }
        return null;
    }

    private void processDomainEntity(TypeElement element) {
        String entityName = element.getSimpleName().toString();
        String packageName = getPackageName(element);
        String fqn = element.getQualifiedName().toString();

        note(DiagnosticId.VERBOSE_PROGRESS, "Processing domain entity: " + fqn);

        try {
            // Build full metadata using DomainMetadata model
            DomainMetadata metadata = buildFullDomainMetadata(element, entityName, packageName);

            // Write JSON metadata file + ADR-042 baseline-trust sibling fields
            writeDomainMetadataWithTrust(entityName, metadata, element);

            note(DiagnosticId.VERBOSE_PROGRESS, "Generated metadata for: " + entityName);
        } catch (Exception e) {
            reportProcessingFailure(DiagnosticId.PROCESSING_FAILURE, element, "Failed to process domain entity", e);
        }
    }

    private void processSaga(TypeElement element) {
        String sagaName = element.getSimpleName().toString();
        String packageName = getPackageName(element);

        note(DiagnosticId.VERBOSE_PROGRESS, "Processing saga: " + sagaName);

        try {
            // Extract saga metadata
            SagaMetadata sagaMetadata = extractSagaMetadata(element, true);
            NavMenuMetadata navMenu = extractNavMenuMetadata(element);

            // Build domain metadata with saga configuration
            DomainMetadata.Builder builder = DomainMetadata.builder(sagaName, packageName)
                    .sagaMetadata(sagaMetadata);
            if (navMenu != null) {
                builder.navMenu(navMenu);
            }
            DomainMetadata metadata = builder.build();

            // A standalone @Saga still emits a DomainMetadata JSON, so stamp the
            // ADR-042 baseline-trust fields here too — same treatment as @ExerisDomain,
            // so no exeris-metadata/*.json is left without a trust stamp.
            writeDomainMetadataWithTrust(sagaName, metadata, element, true);

            // Under -Aexeris.strict, audit the type-level annotations here too. A standalone
            // @Saga class is where the SDK documents @SagaTransition, and without this call its
            // unread note could fire only on an @ExerisDomain entity that also carries @Saga.
            auditAnnotations(element);

            note(DiagnosticId.VERBOSE_PROGRESS, "Generated saga metadata for: " + sagaName);
        } catch (Exception e) {
            reportProcessingFailure(DiagnosticId.PROCESSING_FAILURE, element, "Failed to process saga", e);
        }
    }

    private DomainMetadata buildFullDomainMetadata(TypeElement element, String entityName, String packageName) {
        DomainMetadata.Builder builder = DomainMetadata.builder(entityName, packageName);

        // Extract @ExerisDomain annotation values
        AnnotationMirror domainAnnotation = findAnnotation(element, "eu.exeris.sdk.annotation.ExerisDomain");
        boolean scopeContradicted = false;
        if (domainAnnotation != null) {
            scopeContradicted = extractDomainAnnotationValues(domainAnnotation, builder, element);
        }

        // Extract fields with @Field annotations
        List<FieldMetadata> fields = extractFieldsMetadata(element);
        builder.fields(fields);

        // Extract actions with @Action annotations
        List<ActionSite> actionSites = new ArrayList<>();
        List<ActionMetadata> actions = extractActionsMetadata(element, actionSites);
        builder.actions(actions);

        // Extract events with @DomainEvent annotations
        List<EventSite> eventSites = new ArrayList<>();
        List<DomainEventMetadata> events = extractEventsMetadata(element, eventSites);
        builder.events(events);
        refuseCollidingResultFrames(actionSites, events);

        // Extract relationships with @Relationship annotations
        List<RelationshipMetadata> relationships = extractRelationshipsMetadata(element);
        builder.relationships(relationships);

        // Extract UI metadata
        UIMetadata uiMetadata = extractUIMetadata(element);
        if (uiMetadata != null) {
            builder.uiMetadata(uiMetadata);
        }

        // Extract graph metadata
        GraphMetadata graphMetadata = extractGraphMetadata(element);
        if (graphMetadata != null) {
            builder.graphMetadata(graphMetadata);
        }

        // Extract event sourcing metadata
        EventSourcedMetadata eventSourced = extractEventSourcedMetadata(element);
        if (eventSourced != null) {
            builder.eventSourced(eventSourced);
        }

        // Check for saga configuration
        SagaMetadata sagaMetadata = extractSagaMetadata(element, false);
        if (sagaMetadata != null) {
            builder.sagaMetadata(sagaMetadata);
        }

        // Check for internal API configuration
        InternalApiMetadata internalApi = extractInternalApiMetadata(element);
        if (internalApi != null) {
            builder.internalApi(internalApi);
        }

        // Extract navigation menu configuration
        NavMenuMetadata navMenu = extractNavMenuMetadata(element);
        if (navMenu != null) {
            builder.navMenu(navMenu);
        }

        AnnotationMirror routeAccessAnnotation = findAnnotation(element, ROUTE_ACCESS_FQN);
        if (routeAccessAnnotation != null) {
            builder.routeAccess(extractRouteAccess(routeAccessAnnotation));
        }

        validateRouteAccess(element, domainAnnotation);

        // Under -Aexeris.strict, flag type-level annotations that are
        // extracted but consumed by no generator (e.g. @EventSourced).
        auditAnnotations(element);

        DomainMetadata metadata = builder.build();
        refuseInvalidBlobDeclarations(element, metadata, scopeContradicted);
        if (domainAnnotation != null) {
            refuseDomainDeclarations(element, domainAnnotation, metadata, scopeContradicted, actionSites);
            if (!metadata.restApi()) {
                refuseRestSurfaceWithoutRestApi(element, domainAnnotation, metadata, actionSites, eventSites);
                warnRouteDeclarationsWithoutRestApi(element, domainAnnotation);
            }
        }
        return metadata;
    }

    /**
     * The refusals that read the built metadata of an {@code @ExerisDomain} type. A declaration
     * whose {@code dataScope} and {@code tenantScoped} contradict each other has an undecided tier
     * until the author fixes the line EXT-PROC-1003 already reports, so the checks that follow the
     * tier skip it: the realtime refusal, and the accessors, since the owner column follows the tier.
     */
    private void refuseDomainDeclarations(TypeElement element, AnnotationMirror domainAnnotation,
                                          DomainMetadata metadata, boolean scopeContradicted,
                                          List<ActionSite> actionSites) {
        refuseInvalidPrimaryKey(element, domainAnnotation, metadata);
        if (!scopeContradicted) {
            refuseRealTimeApiOnTenantPartitioned(element, domainAnnotation, metadata);
        }
        if (metadataOnly) {
            return;
        }
        refuseOutsideDomainPackage(element, domainAnnotation, metadata);
        if (!scopeContradicted) {
            refuseMissingAccessors(element, domainAnnotation, metadata);
        }
        refuseStaticActions(actionSites, metadata);
        refuseWriteOnlyFields(element, metadata);
    }

    /**
     * Refuses an {@code @Action} on a {@code static} method (EXT-PROC-1040). The generated handler
     * loads one row, calls the method on it and writes the row back, so a static method has no row
     * to run on. An entity that declares {@code restApi = false} has no handler, and its
     * {@code @Action} is already refused by EXT-PROC-1035.
     */
    private void refuseStaticActions(List<ActionSite> actionSites, DomainMetadata metadata) {
        if (!metadata.restApi()) {
            return;
        }
        for (ActionSite site : actionSites) {
            if (!site.method().getModifiers().contains(Modifier.STATIC)) {
                continue;
            }
            String method = site.method().getSimpleName().toString();
            error(DiagnosticId.STATIC_ACTION,
                    "@Action '" + site.action().name() + "' is on the static method " + method
                            + "(...): the generated handler loads one row, calls the action on it and "
                            + "writes the row back, and a static method has no row. Make " + method
                            + " an instance method; an operation over several rows is a method of the "
                            + "application's own service.",
                    site.method(), site.annotation());
        }
    }

    /**
     * Refuses {@code @Field(writeOnly = true)}, written explicitly, on a field of an entity whose
     * {@code restApi} is true (EXT-PROC-1039). No generator keeps a field out of a response, so the
     * generated routes return it. An entity with {@code restApi = false} has no response and
     * accepts the declaration.
     */
    private void refuseWriteOnlyFields(TypeElement element, DomainMetadata metadata) {
        if (!metadata.restApi()) {
            return;
        }
        String entity = element.getSimpleName().toString();
        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD || !declaresWriteOnly((VariableElement) enclosed)) {
                continue;
            }
            String field = enclosed.getSimpleName().toString();
            error(DiagnosticId.WRITE_ONLY_FIELD_ON_REST_ENTITY,
                    "@Field(writeOnly = true) on '" + field + "' of " + entity + ": no generator keeps a "
                            + "field out of a response, so the generated routes of " + entity
                            + " would return it. Remove writeOnly and keep the value out of " + entity
                            + " (in a type without REST routes), or declare restApi = false.",
                    enclosed, findAnnotation(enclosed, FIELD_FQN));
        }
    }

    /** Whether a persisted field writes {@code @Field(writeOnly = true)} explicitly. */
    private boolean declaresWriteOnly(VariableElement field) {
        if (field.getModifiers().contains(Modifier.STATIC) || field.getModifiers().contains(Modifier.TRANSIENT)) {
            return false;
        }
        AnnotationMirror annotation = findAnnotation(field, FIELD_FQN);
        return annotation != null && getBoolean(extractAnnotationValues(annotation), WRITE_ONLY_ATTRIBUTE, false);
    }

    /**
     * Whether {@link #refuseWriteOnlyFields} and {@link #refuseStaticActions} report on
     * {@code element}, which the strict audit then leaves out of its own report of the same
     * attribute.
     */
    private boolean refusesOnRestEntity(TypeElement element) {
        if (metadataOnly) {
            return false;
        }
        AnnotationMirror domain = findAnnotation(element, "eu.exeris.sdk.annotation.ExerisDomain");
        return domain != null && getBoolean(extractAnnotationValues(domain), REST_API_ATTRIBUTE, true);
    }

    /**
     * Refuses, on an entity that declares {@code restApi = false}, each declaration only the
     * generated HTTP surface honours (EXT-PROC-1035): an {@code @Action}, {@code realTimeApi}, an
     * {@code internalClient}, an {@code API} saga trigger, and a {@code @DomainEvent} whose trigger
     * the generated handler publishes. The {@code @Blob} case is reported with the other field checks.
     *
     * <p>Each declaration is reported once, on its own element and annotation, independently of
     * every other refusal.
     */
    private void refuseRestSurfaceWithoutRestApi(TypeElement element, AnnotationMirror domainAnnotation,
                                                 DomainMetadata metadata, List<ActionSite> actionSites,
                                                 List<EventSite> eventSites) {
        String entityName = element.getSimpleName().toString();
        String declares = entityName + ", which declares @ExerisDomain(restApi = false)";

        for (ActionSite site : actionSites) {
            String name = site.action().name();
            error(DiagnosticId.REST_SURFACE_WITHOUT_REST_API,
                    "@Action '" + name + "' on " + declares + ": an action runs only in the generated "
                            + "handler, at POST " + metadata.path() + "/{id}/actions/" + kebabCase(name)
                            + ", and " + entityName + " has no handler. Set restApi = true, or remove "
                            + "@Action and call the entity method from your own code.",
                    site.method(), site.annotation());
        }

        if (metadata.realTimeApi()) {
            error(DiagnosticId.REST_SURFACE_WITHOUT_REST_API,
                    "@ExerisDomain(realTimeApi = true) on " + entityName + ", which declares restApi = "
                            + "false: the live view is served at GET " + metadata.path() + "/stream, and "
                            + entityName + " has no routes. Drop one of the two.",
                    element, domainAnnotation);
        }

        if (metadata.internalClient()) {
            error(DiagnosticId.REST_SURFACE_WITHOUT_REST_API,
                    "@ExerisDomain(internalClient = true) on " + declares + ": " + entityName
                            + "Client calls " + entityName + "'s routes, and there are none. Drop one of "
                            + "the two.",
                    element, domainAnnotation);
        }

        SagaMetadata saga = metadata.sagaMetadata();
        if (saga != null && saga.trigger() != null && saga.trigger().type() == SagaMetadata.TriggerType.API) {
            error(DiagnosticId.REST_SURFACE_WITHOUT_REST_API,
                    "@Saga.SagaTrigger(type = API) on " + declares + ": the saga is started at POST "
                            + metadata.path() + "/{id}/saga, a route of the generated handler, and "
                            + entityName + " has no handler. Set restApi = true, or start the saga from "
                            + "an event (EVENT) or from application code (MANUAL).",
                    element, findAnnotation(element, SAGA_FQN));
        }

        for (EventSite site : eventSites) {
            DomainEventMetadata.Trigger trigger = site.event().trigger();
            if (trigger != DomainEventMetadata.Trigger.CREATE
                    && trigger != DomainEventMetadata.Trigger.UPDATE
                    && trigger != DomainEventMetadata.Trigger.DELETE
                    && trigger != DomainEventMetadata.Trigger.ACTION) {
                continue;
            }
            error(DiagnosticId.REST_SURFACE_WITHOUT_REST_API,
                    "@DomainEvent '" + site.event().name() + "' (trigger = " + trigger + ") on " + declares
                            + ": the generated handler publishes " + trigger + " events (ADR-075), and "
                            + entityName + " has no handler, so the event would never be published. "
                            + "Declare trigger = MANUAL and publish through " + entityName
                            + "EventPublisher, or set restApi = true.",
                    site.anchor(), site.annotation());
        }
    }

    /**
     * Warns, on an entity that declares {@code restApi = false}, about each declaration that only
     * shapes routes or navigation (EXT-PROC-1110): {@code @RouteAccess}, a non-empty
     * {@code @ExerisDomain.permissions} and {@code @NavMenu}. Reported once per annotation.
     */
    private void warnRouteDeclarationsWithoutRestApi(TypeElement element, AnnotationMirror domainAnnotation) {
        String entityName = element.getSimpleName().toString();
        AnnotationMirror routeAccess = findAnnotation(element, ROUTE_ACCESS_FQN);
        if (routeAccess != null) {
            warnNoEffectWithoutRestApi("RouteAccess", entityName, element, routeAccess);
        }
        if (declaresPermissions(extractAnnotationValues(domainAnnotation))) {
            warnNoEffectWithoutRestApi("ExerisDomain.permissions", entityName, element, domainAnnotation);
        }
        AnnotationMirror navMenu = findAnnotation(element, NAV_MENU_FQN);
        if (navMenu != null) {
            warnNoEffectWithoutRestApi(NAV_MENU, entityName, element, navMenu);
        }
    }

    private void warnNoEffectWithoutRestApi(String annotation, String entityName, Element element,
                                            AnnotationMirror mirror) {
        warning(DiagnosticId.ROUTE_DECLARATION_WITHOUT_REST_API,
                "@" + annotation + " on " + entityName + " has no effect: " + entityName
                        + " declares @ExerisDomain(restApi = false), so it has no route to guard and no "
                        + "page to list in navigation.",
                element, mirror);
    }

    private static String kebabCase(String name) {
        return name.replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
    }

    /**
     * Refuses {@code @Blob} placed on a {@code GLOBAL}-scoped entity (EXT-PROC-1031) or on a field
     * whose type is not {@code BlobRef} (EXT-PROC-1032).
     */
    private void refuseInvalidBlobDeclarations(TypeElement element, DomainMetadata metadata,
                                               boolean scopeContradicted) {
        boolean isGlobal = !scopeContradicted && metadata.effectiveDataScope() == DataScope.GLOBAL;

        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD) {
                continue;
            }
            VariableElement field = (VariableElement) enclosed;
            AnnotationMirror blobAnnotation = findAnnotation(field, BLOB_FQN);
            if (blobAnnotation == null) {
                continue;
            }

            String entityName = element.getSimpleName().toString();
            String fieldName = field.getSimpleName().toString();

            if (isGlobal) {
                error(DiagnosticId.BLOB_ON_GLOBAL_ENTITY,
                        "@Blob on field '" + fieldName + "' of @ExerisDomain entity '" + entityName
                                + "' whose dataScope is GLOBAL. Global scope leaves StorageContext.isolationKey "
                                + "empty, and the kernel blob store terminally denies blob operations without an "
                                + "isolation key. Declare dataScope = TENANT or UNIVERSE on '" + entityName
                                + "', or remove @Blob from '" + fieldName + "'.",
                        field, blobAnnotation);
            }

            if (!metadata.restApi()) {
                error(DiagnosticId.REST_SURFACE_WITHOUT_REST_API,
                        "@Blob field '" + fieldName + "' on " + entityName + ", which declares "
                                + "@ExerisDomain(restApi = false): a blob is stored and read only through "
                                + "PUT/GET/DELETE " + metadata.path() + "/{id}/blobs/" + fieldName
                                + " (ADR-108), and " + entityName + " has no routes. Set restApi = true, "
                                + "or remove @Blob.",
                        field, blobAnnotation);
            }

            if (!isBlobRef(field.asType())) {
                error(DiagnosticId.BLOB_FIELD_NOT_BLOB_REF,
                        "@Blob on field '" + fieldName + "' of entity '" + entityName
                                + "' has type '" + field.asType() + "'; it must be " + BLOB_REF_FQN + ". "
                                + "The generated application serves @Blob fields on dedicated upload and "
                                + "download routes backed by the kernel blob store. Declare 'private BlobRef "
                                + fieldName + ";', or remove @Blob from '" + fieldName + "'.",
                        field, blobAnnotation);
            }
        }
    }

    private static boolean isBlobRef(TypeMirror type) {
        return type instanceof DeclaredType declared
                && declared.asElement() instanceof TypeElement typeElement
                && typeElement.getQualifiedName().contentEquals(BLOB_REF_FQN);
    }


    /**
     * Refuses {@code realTimeApi = true} on an entity whose rows have an owning tenant.
     *
     * <p>The live view the flag generates subscribes to the entity's {@code @DomainEvent}s on the
     * kernel bus and forwards every one to every open stream. A kernel {@code EventDescriptor}
     * carries no isolation key, so the stream handler has nothing to filter on: each subscriber
     * would receive every tenant's events. Until events carry that key, the declaration is refused
     * rather than emitted with a cross-tenant feed.
     *
     * <p>Tenant-partitioned is {@code effectiveDataScope() != GLOBAL}, the predicate
     * {@code DataScopeSupport.isTenantPartitioned} applies on the emitter side: {@code UNIVERSE}
     * rows are owned too, and the deprecated {@code tenantScoped = true} resolves to
     * {@code TENANT}. An entity with no {@code @DomainEvent} is refused as well, although its
     * stream sends keep-alives only: declaring an event later would start the feed with no
     * further diagnostic.
     */
    private void refuseRealTimeApiOnTenantPartitioned(TypeElement element, AnnotationMirror domainAnnotation,
                                                      DomainMetadata metadata) {
        DataScope tier = metadata.effectiveDataScope();
        if (!metadata.realTimeApi() || tier == DataScope.GLOBAL) {
            return;
        }
        error(DiagnosticId.REAL_TIME_API_ON_TENANT_PARTITIONED,
                "@ExerisDomain(realTimeApi = true) on a DataScope." + tier + " entity: the generated "
                        + "live view forwards every " + metadata.entityName() + " event on the bus to "
                        + "every subscriber, and kernel events carry no tenant to filter on, so each "
                        + "tenant would receive every other tenant's events. Declare dataScope = "
                        + "DataScope.GLOBAL if the rows are not tenant-owned, or drop realTimeApi "
                        + "until stream events carry an isolation key.",
                element, domainAnnotation);
    }

    /**
     * Refuses an {@code @ExerisDomain} type whose primary key the generated code cannot use (ADR-104).
     *
     * <p>The key is the field {@code primaryKeyField} names, else {@code id}. Every generated
     * artefact identifies a row by it: the migration's key column, the repository's identity clause
     * and its save, the accessors the handler, service and graph sync call, the foreign keys that
     * reference the entity, and the model the Angular list, detail, form and store read. A
     * superclass field counts: the generated Java reaches it through the inherited accessors.
     *
     * <p>Three declarations are refused:
     * <ul>
     *   <li>no field with the key's name ({@code EXT-PROC-1015});</li>
     *   <li>a key field of any type but {@code java.util.UUID} ({@code EXT-PROC-1018}): the kernel
     *       identifies an entity's event stream and graph node by a UUID, and the repository fills
     *       a new row's key with {@code UUID.randomUUID()};</li>
     *   <li>a renamed key beside a field {@code id} ({@code EXT-PROC-1019}): moving the key off an
     *       existing {@code id} column changes the entity's {@code CREATE TABLE} migration, which
     *       fails Flyway's checksum on every database that applied it.</li>
     * </ul>
     */
    private void refuseInvalidPrimaryKey(TypeElement element, AnnotationMirror domainAnnotation,
                                         DomainMetadata metadata) {
        String key = primaryKeyField(metadata);
        String entity = element.getSimpleName().toString();
        VariableElement keyField = inheritedInstanceField(element, key);
        if (keyField == null) {
            error(DiagnosticId.ENTITY_WITHOUT_ID_FIELD, missingKeyMessage(entity, key), element, domainAnnotation);
        } else if (!isUuid(keyField.asType())) {
            String message = "The primary key '" + key + "' of @ExerisDomain type '" + entity + "' is "
                    + keyField.asType() + "; it must be java.util.UUID. The kernel identifies an "
                    + "entity's event stream and graph node by a UUID, and the generated repository "
                    + "fills a new row's key with UUID.randomUUID(). Declare 'private UUID " + key
                    + ";', and keep any other identifier as an ordinary unique field.";
            if (keyField.getEnclosingElement().equals(element)) {
                error(DiagnosticId.PRIMARY_KEY_NOT_UUID, message, keyField);
            } else {
                error(DiagnosticId.PRIMARY_KEY_NOT_UUID, message, element, domainAnnotation);
            }
        }
        if (!ID_FIELD.equals(key) && inheritedInstanceField(element, ID_FIELD) != null) {
            error(DiagnosticId.PRIMARY_KEY_RENAMED_BESIDE_ID,
                    "@ExerisDomain type '" + entity + "' names '" + key + "' as its primary key and "
                            + "also declares a field 'id'. Moving the key off an 'id' column changes "
                            + "the entity's CREATE TABLE migration, which then fails Flyway's checksum "
                            + "on every database that applied it. Drop primaryKeyField, or move "
                            + "@PrimaryKey to 'id', to keep 'id' as the key; if no database has applied "
                            + "the migration, rename or remove the field 'id' instead.",
                    element, domainAnnotation);
        }
    }

    /**
     * Refuses an {@code @ExerisDomain} type whose package does not end in {@code .domain}
     * ({@code EXT-PROC-1033}). The generated application puts the entity's repository, service,
     * handler, event and graph types in sibling packages it derives by replacing that suffix, and
     * its bootstrap imports them from there.
     */
    private void refuseOutsideDomainPackage(TypeElement element, AnnotationMirror domainAnnotation,
                                            DomainMetadata metadata) {
        String packageName = metadata.packageName();
        if (packageName.endsWith(DOMAIN_PACKAGE_SUFFIX)) {
            return;
        }
        String entity = element.getSimpleName().toString();
        String base = packageName.isEmpty() ? "com.example" : packageName;
        error(DiagnosticId.ENTITY_PACKAGE_NOT_DOMAIN,
                "@ExerisDomain entity '" + entity + "' is in "
                        + (packageName.isEmpty() ? "the unnamed package" : "package '" + packageName + "'")
                        + ", which does not end in '.domain'. The generated application puts the entity's "
                        + "repository, service, handler and event types in sibling packages it derives by "
                        + "replacing that suffix. Move '" + entity + "' into a package ending in '.domain', "
                        + "such as '" + base + DOMAIN_PACKAGE_SUFFIX + "', whose repository is then generated in '"
                        + base + ".repository'.",
                element, domainAnnotation);
    }

    /**
     * Refuses an {@code @ExerisDomain} type that lacks a public accessor the generated application
     * calls on it ({@code EXT-PROC-1034}); {@link KernelAccessors} names them. One error per
     * property, on the field when the entity declares it and on the type otherwise. A missing key
     * field is left to {@code EXT-PROC-1015}, which already asks for it with its accessors.
     */
    private void refuseMissingAccessors(TypeElement element, AnnotationMirror domainAnnotation,
                                        DomainMetadata metadata) {
        String entity = element.getSimpleName().toString();
        for (Map.Entry<String, List<KernelAccessors.Accessor>> entry : missingAccessors(element, metadata).entrySet()) {
            String property = entry.getKey();
            VariableElement field = inheritedInstanceField(element, property);
            String message = missingAccessorMessage(entity, property, field, entry.getValue());
            if (field != null && field.getEnclosingElement().equals(element)) {
                error(DiagnosticId.ENTITY_ACCESSOR_MISSING, message, field);
            } else {
                error(DiagnosticId.ENTITY_ACCESSOR_MISSING, message, element, domainAnnotation);
            }
        }
    }

    /**
     * The accessors the entity neither declares nor has Lombok generate, by property, in the
     * order {@link KernelAccessors} names them; the key's are left out when no key field exists.
     */
    private Map<String, List<KernelAccessors.Accessor>> missingAccessors(TypeElement element,
                                                                        DomainMetadata metadata) {
        String key = primaryKeyField(metadata);
        boolean keyDeclared = inheritedInstanceField(element, key) != null;
        List<ExecutableElement> methods = ElementFilter.methodsIn(
                processingEnv.getElementUtils().getAllMembers(element));
        Map<String, List<KernelAccessors.Accessor>> missing = new LinkedHashMap<>();
        for (KernelAccessors.Accessor accessor : KernelAccessors.required(metadata)) {
            boolean skipped = accessor.field().equals(key) && !keyDeclared;
            if (!skipped && !declaresAccessor(methods, accessor)
                    && !lombokGenerates(inheritedInstanceField(element, accessor.field()), accessor)) {
                missing.computeIfAbsent(accessor.field(), name -> new ArrayList<>()).add(accessor);
            }
        }
        return missing;
    }

    /** The EXT-PROC-1034 text for one property, naming the calls and the declarations to add. */
    private static String missingAccessorMessage(String entity, String property, VariableElement field,
                                                 List<KernelAccessors.Accessor> accessors) {
        List<String> calls = new ArrayList<>();
        for (KernelAccessors.Accessor accessor : accessors) {
            calls.add(accessor.method() + (accessor.setter() ? "(…)" : "()"));
        }
        String prefix = "The generated application calls " + String.join(" and ", calls)
                + " on @ExerisDomain entity '" + entity + "' for ";
        if (field == null) {
            return prefix + "the property '" + property + "', which '" + entity + "' declares no field for, and '"
                    + entity + "' has no such public instance method. Add them as public instance methods, "
                    + "usually by declaring the field '" + property + "' with its getter and setter.";
        }
        String type = simpleTypeText(field.asType());
        List<String> declarations = new ArrayList<>();
        for (KernelAccessors.Accessor accessor : accessors) {
            declarations.add(accessorDeclaration(accessor, property, type));
        }
        return prefix + "its field '" + property + "', and '" + entity + "' has no such public instance method. Add "
                + String.join(" and ", declarations) + ".";
    }

    /**
     * Whether {@code methods} hold a public instance method of the accessor's name and arity: no
     * parameter and a value for a getter, one parameter for a setter.
     */
    private static boolean declaresAccessor(List<ExecutableElement> methods, KernelAccessors.Accessor accessor) {
        for (ExecutableElement method : methods) {
            if (method.getSimpleName().contentEquals(accessor.method())
                    && method.getModifiers().contains(Modifier.PUBLIC)
                    && !method.getModifiers().contains(Modifier.STATIC)
                    && method.getParameters().size() == (accessor.setter() ? 1 : 0)
                    && (accessor.setter() || method.getReturnType().getKind() != TypeKind.VOID)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether Lombok generates {@code accessor} on {@code field}: a public {@code @Getter} or
     * {@code @Setter} on the field, or one on the type declaring it, or {@code @Data} (getters, and
     * setters for non-final fields) or {@code @Value} (getters) on that type. A field-level
     * annotation overrides the type's, so {@code @Getter(AccessLevel.NONE)} on the field withholds
     * the getter a type-level annotation would generate, and an access level other than
     * {@code PUBLIC} generates nothing the generated code can call from its own packages. Lombok
     * runs as an annotation processor of its own and may add the methods after this one reads the
     * type, so its annotations stand for the methods. They are matched by name: the processor has
     * no Lombok dependency. Lombok names a getter {@code is<Name>} for a primitive {@code boolean}
     * and {@code get<Name>} otherwise, and its setter {@code set<Name>}, so it provides an accessor
     * only when that name is the one the generated code calls.
     */
    private boolean lombokGenerates(VariableElement field, KernelAccessors.Accessor accessor) {
        if (field == null || !accessor.method().equals(lombokAccessorName(field, accessor.setter()))) {
            return false;
        }
        String annotation = accessor.setter() ? LOMBOK_SETTER : LOMBOK_GETTER;
        AnnotationMirror onField = findAnnotation(field, annotation);
        if (onField != null) {
            return isPublicAccessLevel(onField) && !(accessor.setter() && isFinal(field));
        }
        Element type = field.getEnclosingElement();
        AnnotationMirror onType = findAnnotation(type, annotation);
        if (onType != null) {
            return isPublicAccessLevel(onType) && !(accessor.setter() && isFinal(field));
        }
        if (findAnnotation(type, LOMBOK_DATA) != null) {
            return !(accessor.setter() && isFinal(field));
        }
        return !accessor.setter() && findAnnotation(type, LOMBOK_VALUE) != null;
    }

    /** The accessor name Lombok gives {@code field}. */
    private static String lombokAccessorName(VariableElement field, boolean setter) {
        String name = field.getSimpleName().toString();
        boolean primitiveBoolean = field.asType().getKind() == TypeKind.BOOLEAN;
        if (primitiveBoolean && name.length() > 2 && name.startsWith("is")
                && Character.isUpperCase(name.charAt(2))) {
            return setter ? "set" + name.substring(2) : name;
        }
        String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        if (setter) {
            return "set" + suffix;
        }
        return (primitiveBoolean ? "is" : "get") + suffix;
    }

    /** Whether a Lombok {@code @Getter} or {@code @Setter} declares {@code AccessLevel.PUBLIC}, its default. */
    private static boolean isPublicAccessLevel(AnnotationMirror annotation) {
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry
                : annotation.getElementValues().entrySet()) {
            if (entry.getKey().getSimpleName().contentEquals(VALUE_ELEMENT)) {
                return entry.getValue().getValue() instanceof VariableElement level
                        && level.getSimpleName().contentEquals("PUBLIC");
            }
        }
        return true;
    }

    private static boolean isFinal(VariableElement field) {
        return field.getModifiers().contains(Modifier.FINAL);
    }

    /** The declaration the fix names, typed by the declared field. */
    private static String accessorDeclaration(KernelAccessors.Accessor accessor, String property, String type) {
        return accessor.setter()
                ? "'public void " + accessor.method() + "(" + type + " " + property + ")'"
                : "'public " + type + " " + accessor.method() + "()'";
    }

    /**
     * A type as source writes it with imports: every package qualifier dropped. A qualifier is a
     * dot-terminated segment that starts with a lower-case letter, {@code _} or {@code $}, inside
     * a dotted name ({@code java.util.} in {@code java.util.List}); a nested type keeps its outer
     * type ({@code Order.Status}).
     */
    private static String simpleTypeText(TypeMirror type) {
        String text = type.toString();
        StringBuilder out = new StringBuilder(text.length());
        int segmentStart = 0;
        boolean inQualifier = true;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isJavaIdentifierPart(c)) {
                continue;
            }
            String segment = text.substring(segmentStart, i);
            boolean qualifier = c == '.' && inQualifier && isPackageSegment(segment);
            if (!qualifier) {
                out.append(segment).append(c);
                inQualifier = c != '.';
            }
            segmentStart = i + 1;
        }
        return out.append(text, segmentStart, text.length()).toString();
    }

    private static boolean isPackageSegment(String segment) {
        if (segment.isEmpty()) {
            return false;
        }
        char first = segment.charAt(0);
        return Character.isLowerCase(first) || first == '_' || first == '$';
    }

    /** The EXT-PROC-1015 text, naming the key the entity lacks and where its name came from. */
    private static String missingKeyMessage(String entity, String key) {
        String declare = "Declare 'private UUID " + key + ";' with its getter and setter";
        if (ID_FIELD.equals(key)) {
            return "@ExerisDomain type '" + entity + "' declares no field 'id', its primary key. "
                    + "The generated schema, repository and Angular model identify a row by the "
                    + "primary key, which is 'id' unless primaryKeyField names another field. "
                    + declare + ".";
        }
        return "@ExerisDomain type '" + entity + "' declares no field '" + key + "', the primary key "
                + "primaryKeyField names. The generated schema, repository and Angular model "
                + "identify a row by that field. " + declare + ", or name an existing UUID field "
                + "in primaryKeyField.";
    }

    /**
     * The entity's primary key field name: {@code systemFields.primaryKeyField} when present and
     * non-blank, else {@code id}. The rule the generators resolve the key with.
     */
    private static String primaryKeyField(DomainMetadata metadata) {
        SystemFieldsMetadata declared = metadata.systemFields();
        String named = declared == null ? null : declared.primaryKeyField();
        return named == null || named.isBlank() ? ID_FIELD : named;
    }

    /** Whether {@code type} is {@code java.util.UUID}. */
    private static boolean isUuid(TypeMirror type) {
        return type instanceof DeclaredType declared
                && declared.asElement() instanceof TypeElement typeElement
                && typeElement.getQualifiedName().contentEquals(UUID_FQN);
    }

    /**
     * The non-static field {@code name} of {@code element}, or of its nearest superclass that
     * declares one; null when none does.
     */
    private static VariableElement inheritedInstanceField(TypeElement element, String name) {
        TypeElement current = element;
        while (current != null) {
            VariableElement field = instanceField(current, name);
            if (field != null) {
                return field;
            }
            current = current.getSuperclass() instanceof DeclaredType superType
                    && superType.asElement() instanceof TypeElement superElement
                    ? superElement : null;
        }
        return null;
    }

    /**
     * Copies the {@code @ExerisDomain} attributes onto {@code builder} and runs the checks that
     * need only the annotation and the entity's fields.
     *
     * @return whether {@code dataScope} and {@code tenantScoped} contradict each other, which
     *         leaves the entity's tier undecided for every later check
     */
    private boolean extractDomainAnnotationValues(
            AnnotationMirror annotation, DomainMetadata.Builder builder, TypeElement element) {
        Map<String, Object> values = extractAnnotationValues(annotation);
        warnInertAttributes("ExerisDomain", values, element, annotation);

        // Identity
        if (values.containsKey(MODULE_ATTRIBUTE)) {
            builder.module((String) values.get(MODULE_ATTRIBUTE));
        }
        if (values.containsKey("path")) {
            builder.path((String) values.get("path"));
        }
        if (values.containsKey(AGGREGATE_ATTRIBUTE)) {
            builder.aggregate((String) values.get(AGGREGATE_ATTRIBUTE));
        }
        if (values.containsKey("description")) {
            builder.description((String) values.get("description"));
        }

        // API Configuration
        if (values.containsKey(REST_API_ATTRIBUTE)) {
            builder.restApi((Boolean) values.get(REST_API_ATTRIBUTE));
        }
        if (values.containsKey(GRAPHQL_API_ATTRIBUTE)) {
            builder.graphqlApi((Boolean) values.get(GRAPHQL_API_ATTRIBUTE));
        }
        if (values.containsKey("realTimeApi")) {
            builder.realTimeApi((Boolean) values.get("realTimeApi"));
        }
        if (values.containsKey(INTERNAL_CLIENT_ATTRIBUTE)) {
            builder.internalClient((Boolean) values.get(INTERNAL_CLIENT_ATTRIBUTE));
        }

        // Data Management
        //
        // ADR-059: `dataScope` is the canonical data-scope tier and
        // `tenantScoped` is its deprecated predecessor. Both are extracted —
        // the AST keeps the raw boolean so a pre-0.10.0 baseline reads back
        // with exactly the meaning it always had — but no generator reads
        // either directly. `DomainMetadata.effectiveDataScope()` is the single
        // canonical read (explicit tier wins, else the boolean's fallback).
        DataScope declaredScope = dataScope(values.get("dataScope"));
        if (declaredScope != null) {
            builder.dataScope(declaredScope);
        }
        boolean contradicted = false;
        if (values.containsKey("tenantScoped")) {
            boolean tenantScoped = (Boolean) values.get("tenantScoped");
            builder.tenantScoped(tenantScoped);
            if (declaredScope == null) {
                warnDeprecatedTenantScoped(element, tenantScoped);
            } else if (declaredScope != fallbackTier(tenantScoped)) {
                errorContradictingDataScope(element, declaredScope, tenantScoped);
                contradicted = true;
            }
        }
        if (values.containsKey("softDelete")) {
            builder.softDelete((Boolean) values.get("softDelete"));
        }
        if (values.containsKey("audited")) {
            builder.audited((Boolean) values.get("audited"));
        }
        if (values.containsKey("versioned")) {
            builder.versioned((Boolean) values.get("versioned"));
        }

        // Security
        if (values.containsKey(PERMISSIONS_ATTRIBUTE)) {
            builder.permissions(getStringArray(values, PERMISSIONS_ATTRIBUTE));
        }
        if (values.containsKey("sensitive")) {
            builder.sensitive((Boolean) values.get("sensitive"));
        }

        // Caching
        if (values.containsKey(CACHEABLE_ATTRIBUTE)) {
            builder.cacheable((Boolean) values.get(CACHEABLE_ATTRIBUTE));
        }
        if (values.containsKey(CACHE_TTL_ATTRIBUTE)) {
            builder.cacheTtl((String) values.get(CACHE_TTL_ATTRIBUTE));
        }
        if (values.containsKey(CACHE_REGION_ATTRIBUTE)) {
            builder.cacheRegion((String) values.get(CACHE_REGION_ATTRIBUTE));
        }

        // Search
        if (values.containsKey(FULL_TEXT_SEARCH_ATTRIBUTE)) {
            builder.fullTextSearch((Boolean) values.get(FULL_TEXT_SEARCH_ATTRIBUTE));
        }
        if (values.containsKey(SEARCH_CONFIG_ATTRIBUTE)) {
            builder.searchConfig((String) values.get(SEARCH_CONFIG_ATTRIBUTE));
        }

        // Database. Stored as written, like the SDK's -io reader: a blank value means "derive
        // it", and DomainMetadata.effectiveTableName() is the one place that applies that rule.
        if (values.containsKey("tableName")) {
            builder.tableName((String) values.get("tableName"));
        }

        // System fields come from two sources: annotation.system.* markers on fields and
        // @ExerisDomain override attributes. Only build a SystemFieldsMetadata when
        // something was declared; otherwise leave it null so the default-case JSON stays
        // byte-identical (determinism invariant).
        SystemFieldsMetadata systemFields = resolveSystemFields(values, element, declaredScope);
        // A UNIVERSE declaration is checked once its owner and shared-scope fields
        // are resolved. Suppressed when the declaration is already contradicted — two errors
        // about one line, the second describing an emission a fixed declaration may never reach,
        // is noise on top of an error the author has to fix first.
        if (declaredScope == DataScope.UNIVERSE && !contradicted) {
            validateUniverseTier(element, systemFields);
        }
        if (systemFields != null) {
            builder.systemFields(systemFields);
        }
        return contradicted;
    }

    /**
     * One system-field role: the {@code annotation.system} annotation that declares it on a field,
     * and the {@code @ExerisDomain} attribute that names the same field remotely.
     */
    private record SystemFieldRole(String annotation, String overrideAttribute) {
        String fqn() {
            return "eu.exeris.sdk.annotation.system." + annotation;
        }
    }

    /**
     * Which field plays each system role, from two sources: a
     * {@code annotation.system} annotation on the field itself, and the matching
     * {@code @ExerisDomain} override attribute.
     *
     * <p>Returns {@code null} when neither source declared anything, so the record stays absent and
     * the emitted JSON is byte-identical to the default case.
     *
     * <p><b>Two refusals, both at the declaration.</b> Several fields carrying one role cannot be
     * compiled — {@code SystemFieldsMetadata} holds one name per role — and neither can an override
     * naming a different field than the annotation does. Accepting either would produce metadata
     * that builds here and contradicts itself downstream, which is also why a repeated
     * {@code @GraphEdge} is refused.
     *
     * <p><b>{@code @SharedScope} is recorded on a UNIVERSE entity only</b> — see
     * {@link #dropSharedScopeOffTheUniverseTier}.
     */
    private SystemFieldsMetadata resolveSystemFields(Map<String, Object> values, TypeElement element,
                                                     DataScope declaredScope) {
        Map<String, String> declared = new LinkedHashMap<>();

        for (SystemFieldRole role : SYSTEM_FIELD_ROLES) {
            List<VariableElement> carriers = new ArrayList<>();
            for (Element enclosed : element.getEnclosedElements()) {
                if (enclosed.getKind() != ElementKind.FIELD
                        || enclosed.getModifiers().contains(Modifier.STATIC)
                        || enclosed.getModifiers().contains(Modifier.TRANSIENT)) {
                    continue;
                }
                AnnotationMirror mirror = findAnnotation(enclosed, role.fqn());
                if (mirror == null) {
                    continue;
                }

                Map<String, Object> carrierValues = new LinkedHashMap<>(extractAnnotationValues(mirror));
                String declaredStrategy = enumConstantName(carrierValues.get(STRATEGY_ATTRIBUTE));
                if ("PrimaryKey".equals(role.annotation())
                        && declaredStrategy != null && REFUSED_PRIMARY_KEY_STRATEGIES.contains(declaredStrategy)) {
                    // A refused strategy has its own error; the audit would be a second diagnostic.
                    carrierValues.remove(STRATEGY_ATTRIBUTE);
                }
                warnInertAttributes(role.annotation(), carrierValues, enclosed, mirror);
                carriers.add((VariableElement) enclosed);
            }
            if (carriers.isEmpty()) {
                continue;
            }

            if (carriers.size() > 1) {
                // One diagnostic naming the whole set, not one per field past the first. The
                // author has to choose which single field survives, and cannot choose from a
                // list that repeats the same "first" field against every later one.
                VariableElement offender = carriers.get(1);
                error(DiagnosticId.SYSTEM_FIELD_ROLE_REPEATED,
                        "@" + role.annotation() + " is declared on " + carriers.size()
                                + " fields (" + quotedNames(carriers) + "). SystemFieldsMetadata "
                                + "carries one field name per role, so the pipeline cannot express "
                                + "more than one. Declare it once.",
                        offender, findAnnotation(offender, role.fqn()));
                continue;
            }

            VariableElement carrier = carriers.getFirst();
            String annotated = carrier.getSimpleName().toString();
            if ("PrimaryKey".equals(role.annotation())) {
                AnnotationMirror marker = findAnnotation(carrier, role.fqn());
                String strategy = enumConstantName(extractAnnotationValues(marker).get(STRATEGY_ATTRIBUTE));
                if (strategy != null && REFUSED_PRIMARY_KEY_STRATEGIES.contains(strategy)) {
                    error(DiagnosticId.PRIMARY_KEY_STRATEGY_REFUSED,
                            refusedPrimaryKeyStrategyMessage(element.getSimpleName().toString(), annotated, strategy),
                            carrier, marker);
                    continue;
                }
            }
            String override = blankToNull(getString(values, role.overrideAttribute(), null));
            if (override != null && !override.equals(annotated)) {
                error(DiagnosticId.SYSTEM_FIELD_ROLE_CONFLICTS_WITH_OVERRIDE,
                        "@" + role.annotation() + " is on field '" + annotated
                                + "' while @ExerisDomain(" + role.overrideAttribute() + " = \""
                                + override + "\") names a different one. One role resolves to one "
                                + "field; drop whichever is wrong.",
                        carrier, findAnnotation(carrier, role.fqn()));
                continue;
            }
            declared.put(role.overrideAttribute(), annotated);
        }

        dropSharedScopeOffTheUniverseTier(declared, values, element, declaredScope);
        return extractSystemFieldsOverrides(values, declared);
    }

    /**
     * Removes a {@code @SharedScope} role from anything but a UNIVERSE entity, with a warning on the
     * marker.
     *
     * <p>The marker names the column a UNIVERSE policy widens reads on, and no other tier emits
     * such a policy, so on a GLOBAL or TENANT entity it does nothing. Recording it anyway would put
     * a {@code sharedScopeField} into the metadata of an entity that declares no shared tier, which
     * the SDK record documents as never happening. UNIVERSE is
     * reachable only through an explicit {@code dataScope} — the deprecated boolean cannot say it —
     * so the declared tier is the whole test.
     */
    private void dropSharedScopeOffTheUniverseTier(Map<String, String> declared, Map<String, Object> values,
                                                   TypeElement element, DataScope declaredScope) {
        String field = declared.get(SHARED_SCOPE_ATTRIBUTE);
        if (field == null || declaredScope == DataScope.UNIVERSE) {
            return;
        }
        declared.remove(SHARED_SCOPE_ATTRIBUTE);
        DataScope tier = declaredScope != null
                ? declaredScope
                : fallbackTier(Boolean.TRUE.equals(values.get("tenantScoped")));
        // Exactly one carrier: a repeated marker was refused above and never reached `declared`.
        VariableElement carrier = fieldsCarrying(element, SHARED_SCOPE_FQN).getFirst();
        warning(DiagnosticId.SHARED_SCOPE_OUTSIDE_UNIVERSE,
                "@SharedScope on '" + field + "' marks the column a DataScope.UNIVERSE "
                        + "policy widens reads on; this entity is " + tier + ", so it has no effect "
                        + "and is not recorded. Declare dataScope = DataScope.UNIVERSE (the entity "
                        + "also needs its owning tenant field), or remove the marker.",
                carrier, findAnnotation(carrier, SHARED_SCOPE_FQN));
    }

    /** {@code 'a', 'b', 'c'} — the fields carrying one role, in declaration order. */
    private static String quotedNames(List<VariableElement> fields) {
        return fields.stream()
                .map(f -> "'" + f.getSimpleName() + "'")
                .collect(Collectors.joining(", "));
    }

    private static String refusedPrimaryKeyStrategyMessage(String entity, String field, String strategy) {
        return "@PrimaryKey on field '" + field + "' of @ExerisDomain type '" + entity + "' declares strategy = "
                + strategy + "; only UUID and UUID_DATABASE are accepted. The kernel identifies an entity's "
                + "event stream and graph node by a UUID, and the generated repository fills a new row's key "
                + "with UUID.randomUUID().";
    }

    /**
     * Builds a {@link SystemFieldsMetadata} from the {@code @ExerisDomain} override attributes and
     * the field roles resolved above. Returns {@code null} when neither source said anything.
     *
     * <p>Unset components are filled from {@link SystemFieldsMetadata#defaults()} so the record is
     * internally complete. {@code primaryKeyField} defaults to {@code "id"}; it names the field the
     * generated code identifies a row by (ADR-104).
     */
    private SystemFieldsMetadata extractSystemFieldsOverrides(
            Map<String, Object> values, Map<String, String> declared) {
        SystemFieldsMetadata d = SystemFieldsMetadata.defaults();

        // The primary key resolves from the @PrimaryKey marker, else the primaryKeyField
        // override, else the annotation default "id". Everything else is "".
        String primaryKeyField = resolved(declared, values, PRIMARY_KEY_FIELD, d.primaryKeyField());
        String tenantIdField = resolved(declared, values, "tenantIdField", d.tenantIdField());
        String softDeleteField = resolved(declared, values, "softDeleteField", d.softDeleteField());
        String softDeleteTimestampField =
                resolved(declared, values, "softDeleteTimestampField", d.softDeleteTimestampField());
        String softDeletedByField = resolved(declared, values, "softDeletedByField", d.softDeletedByField());
        String versionField = resolved(declared, values, "versionField", d.versionField());
        String createdAtField = resolved(declared, values, "createdAtField", d.createdAtField());
        String createdByField = resolved(declared, values, "createdByField", d.createdByField());
        String updatedAtField = resolved(declared, values, "updatedAtField", d.updatedAtField());
        String updatedByField = resolved(declared, values, "updatedByField", d.updatedByField());
        // Present only on a UNIVERSE entity (dropSharedScopeOffTheUniverseTier), and
        // null otherwise — the SDK record's own contract, which NON_NULL keeps off the wire.
        String sharedScopeField = declared.get(SHARED_SCOPE_ATTRIBUTE);

        // Did the user explicitly override anything (other than the implicit
        // primaryKeyField="id" annotation default)? primaryKeyField counts only
        // if it was written AND differs from the default "id".
        boolean anyOverride =
                isExplicitNonBlank(values, "tenantIdField")
                || isExplicitNonBlank(values, "softDeleteField")
                || isExplicitNonBlank(values, "softDeleteTimestampField")
                || isExplicitNonBlank(values, "softDeletedByField")
                || isExplicitNonBlank(values, "versionField")
                || isExplicitNonBlank(values, "createdAtField")
                || isExplicitNonBlank(values, "createdByField")
                || isExplicitNonBlank(values, "updatedAtField")
                || isExplicitNonBlank(values, "updatedByField")
                || (isExplicitNonBlank(values, PRIMARY_KEY_FIELD)
                        && !"id".equals(getString(values, PRIMARY_KEY_FIELD, "id")));

        if (!anyOverride && declared.isEmpty()) {
            return null;
        }

        // Every component is set, including the nulls: the record carries what was resolved
        // above, not the builder's preset defaults.
        return SystemFieldsMetadata.builder()
                .primaryKeyField(primaryKeyField)
                .createdAtField(createdAtField)
                .createdByField(createdByField)
                .updatedAtField(updatedAtField)
                .updatedByField(updatedByField)
                .tenantIdField(tenantIdField)
                .versionField(versionField)
                .softDeleteField(softDeleteField)
                .softDeleteTimestampField(softDeleteTimestampField)
                .softDeletedByField(softDeletedByField)
                .sharedScopeField(sharedScopeField)
                .build();
    }

    private static String nonBlankOr(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value : fallback;
    }

    /**
     * The field playing one role: what an {@code annotation.system} annotation declared, else the
     * {@code @ExerisDomain} override, else the canonical default. The two sources cannot disagree
     * here — {@link #resolveSystemFields} refuses that at the declaration.
     */
    private static String resolved(Map<String, String> declared, Map<String, Object> values,
                                   String attribute, String fallback) {
        String fromAnnotation = declared.get(attribute);
        return fromAnnotation != null
                ? fromAnnotation
                : nonBlankOr(getString(values, attribute, null), fallback);
    }

    private static boolean isExplicitNonBlank(Map<String, Object> values, String key) {
        Object v = values.get(key);
        return v instanceof String s && !s.isBlank();
    }

    private List<FieldMetadata> extractFieldsMetadata(TypeElement element) {
        boolean writeOnlyRefused = refusesOnRestEntity(element);
        List<FieldMetadata> fields = new ArrayList<>();

        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD) {
                continue;
            }

            VariableElement field = (VariableElement) enclosed;

            // Persisted fields are instance fields: static and transient fields do not reach metadata.
            boolean isStatic = field.getModifiers().contains(Modifier.STATIC);
            boolean isTransient = field.getModifiers().contains(Modifier.TRANSIENT);
            if (isStatic || isTransient) {
                AnnotationMirror fieldAnnotation = findAnnotation(field, "eu.exeris.sdk.annotation.Field");
                if (fieldAnnotation != null) {
                    String modifier = isStatic && isTransient ? "static transient" : isStatic ? "static" : "transient";
                    warning(DiagnosticId.FIELD_ON_STATIC_OR_TRANSIENT,
                            "@Field is on " + modifier + " field '" + field.getSimpleName()
                                    + "', which is not persisted.",
                            field, fieldAnnotation);
                }
                continue;
            }

            // Detect and collect enum types
            collectEnumType(field.asType());

            // The inert-annotation sweep sits in the loop, NOT inside
            // extractFieldMetadata — that extractor is reached only when @Field is
            // present, and a field-level inert annotation on a field without @Field
            // is a real shape. The else branch below still admits such a field to the
            // AST through FieldMetadata.simple(...) or FieldMetadata.builder(...), so
            // gating this call on @Field would suppress a warning for a field that
            // is nonetheless in the model.
            auditAnnotations(field);
            AnnotationMirror validationMirror = findAnnotation(field, VALIDATION_FQN);
            if (validationMirror != null) {
                warnInertAttributes(VALIDATION, extractAnnotationValues(validationMirror), field, validationMirror);
            }

            AnnotationMirror fieldAnnotation = findAnnotation(field, "eu.exeris.sdk.annotation.Field");
            AnnotationMirror blobAnnotation = findAnnotation(field, BLOB_FQN);

            if (fieldAnnotation != null) {
                fields.add(extractFieldMetadata(field, fieldAnnotation, blobAnnotation, writeOnlyRefused));
            } else {
                // Add basic field metadata even without @Field annotation
                FieldMetadata.Builder builder = FieldMetadata.builder(
                        field.getSimpleName().toString(),
                        field.asType().toString()
                ).searchable(true).sortable(true).filterable(true);
                if (blobAnnotation != null) {
                    builder.blob(extractBlobMetadata(blobAnnotation));
                }
                fields.add(builder.build());
            }
        }

        return fields;
    }

    private void collectEnumType(TypeMirror typeMirror) {
        // Handle declared types (classes, enums, interfaces)
        if (typeMirror instanceof DeclaredType declaredType) {
            Element typeElement = declaredType.asElement();
            if (typeElement.getKind() == ElementKind.ENUM) {
                discoveredEnums.add((TypeElement) typeElement);
            }
            // Also check generic type arguments (e.g., List<Status>)
            for (TypeMirror typeArg : declaredType.getTypeArguments()) {
                collectEnumType(typeArg);
            }
        }
    }

    private FieldMetadata extractFieldMetadata(VariableElement field, AnnotationMirror annotation,
                                               AnnotationMirror blobAnnotation, boolean writeOnlyRefused) {
        String name = field.getSimpleName().toString();
        String type = field.asType().toString();

        FieldMetadata.Builder builder = FieldMetadata.builder(name, type);
        Map<String, Object> values = extractAnnotationValues(annotation);
        // A writeOnly the build refuses (EXT-PROC-1039) is reported once, as the refusal.
        Map<String, Object> inertValues = writeOnlyRefused && getBoolean(values, WRITE_ONLY_ATTRIBUTE, false)
                ? withoutKey(values, WRITE_ONLY_ATTRIBUTE) : values;
        warnInertAttributes("Field", inertValues, field, annotation);

        // @Field attribute surface (see exeris-sdk-annotations Field.java).
        // Each check below is verified live against the SDK declaration
        // and exercised by FieldAttributeMatrixTests. Attributes the
        // processor checks elsewhere but @Field does NOT declare
        // (columnName, hidden, minLength, maxLength) remain absent —
        // their containsKey checks were genuinely unreachable and are
        // not restored. The min/max/pattern reads in
        // applyDeprecatedValidationFallbacks come from @Validation,
        // not @Field.
        if (values.containsKey("label")) {
            builder.displayName((String) values.get("label"));
        }
        if (values.containsKey("description")) {
            builder.description((String) values.get("description"));
        }
        if (values.containsKey("required")) {
            builder.required((Boolean) values.get("required"));
        }
        if (values.containsKey(UNIQUE_ATTRIBUTE)) {
            builder.unique((Boolean) values.get(UNIQUE_ATTRIBUTE));
        }
        if (values.containsKey("indexed")) {
            builder.indexed((Boolean) values.get("indexed"));
        }
        if (values.containsKey(SEARCHABLE_ATTRIBUTE)) {
            builder.searchable((Boolean) values.get(SEARCHABLE_ATTRIBUTE));
        }
        if (values.containsKey("sortable")) {
            builder.sortable((Boolean) values.get("sortable"));
        }
        if (values.containsKey("filterable")) {
            builder.filterable((Boolean) values.get("filterable"));
        }
        if (values.containsKey("readOnly")) {
            builder.readOnly((Boolean) values.get("readOnly"));
        }
        if (values.containsKey("inCreate")) {
            builder.inCreate((Boolean) values.get("inCreate"));
        }
        if (values.containsKey("inUpdate")) {
            builder.inUpdate((Boolean) values.get("inUpdate"));
        }
        // @Field.dataType — the front-presentation type hint (currency/percent/url/…).
        // The builder normalizes blank -> null, so an explicit "" default does not
        // survive on the wire under @JsonInclude(NON_DEFAULT) (determinism-safe).
        if (values.containsKey(DATA_TYPE_ATTRIBUTE)) {
            builder.dataType((String) values.get(DATA_TYPE_ATTRIBUTE));
        }

        // Computed fields (only computed + computedFrom on @Field).
        if (values.containsKey("computed")) {
            builder.computed((Boolean) values.get("computed"));
        }
        if (values.containsKey("computedFrom")) {
            // extractAnnotationValues unwraps array attributes from
            // List<AnnotationValue> to List<Object>; for String[] each
            // element is already a String, so the cast below is safe.
            // (Previously this site used `instanceof String[]` which never
            // matched the javac-surfaced List form — silently dropping
            // every user-supplied computedFrom value.)
            Object computedFromValue = values.get("computedFrom");
            if (computedFromValue instanceof List<?> list) {
                List<String> strings = list.stream()
                        .filter(String.class::isInstance)
                        .map(String.class::cast)
                        .toList();
                builder.computedFrom(strings);
            }
        }

        // Check for validation annotation
        AnnotationMirror validationAnnotation = findAnnotation(field, VALIDATION_FQN);
        if (validationAnnotation != null) {
            Map<String, Object> validationValues = extractAnnotationValues(validationAnnotation);
            if (validationValues.containsKey("min")) {
                builder.min(((Number) validationValues.get("min")).longValue());
            }
            if (validationValues.containsKey("max")) {
                builder.max(((Number) validationValues.get("max")).longValue());
            }
            // Only explicitly-set attributes appear in the values map (annotation
            // defaults are excluded), so reading minLength/maxLength here does NOT
            // flood every @Validation field with the 0 / Integer.MAX_VALUE defaults.
            if (validationValues.containsKey("minLength")) {
                builder.minLength(((Number) validationValues.get("minLength")).intValue());
            }
            if (validationValues.containsKey("maxLength")) {
                builder.maxLength(((Number) validationValues.get("maxLength")).intValue());
            }
            if (validationValues.containsKey("pattern")) {
                builder.pattern((String) validationValues.get("pattern"));
            }

            applyDeprecatedValidationFallbacks(field, values, validationValues, builder);
        }

        if (blobAnnotation != null) {
            builder.blob(extractBlobMetadata(blobAnnotation));
        }

        return builder.build();
    }

    private BlobMetadata extractBlobMetadata(AnnotationMirror blobAnnotation) {
        Map<String, Object> values = extractAnnotationValues(blobAnnotation);
        String container = getString(values, "container", null);
        List<String> contentTypes = getStringArray(values, "contentTypes");
        return new BlobMetadata(container, contentTypes);
    }

    /**
     * Read-and-warn fallback for the two attributes deprecated in SDK 0.2.0:
     * {@code @Validation.required} and {@code @Validation.validateOn}. Both
     * are scheduled for removal in SDK 1.0.0. During the 0.2.x window we carry
     * the value over to the canonical {@code @Field} attribute when the
     * canonical one is unset, and emit a build warning so users see a
     * mechanical migration path before 1.0.0 turns the silent drop into a
     * footgun.
     *
     * <p><strong>Why {@code @Validation(required = false)} does not warn:</strong>
     * {@code false} is the annotation default — a user who writes it
     * explicitly is using the deprecated attribute meaninglessly (no
     * required-ness is conveyed either way). Warning here would nag without
     * giving the user anything to fix on their side beyond removing a no-op
     * attribute. The {@code forRemoval=true} on the SDK side already produces
     * a javac removal warning at the call site, which is sufficient nudge.
     *
     * <p><strong>Unrecognized {@code validateOn} values:</strong> only
     * {@code "CREATE"} and {@code "UPDATE"} are mapped. Any other non-empty
     * string emits an additional warning so the user sees that their intent
     * is being silently dropped during the deprecation window — not at SDK
     * 1.0.0, when the attribute is gone and the silent drop is permanent.
     */
    private void applyDeprecatedValidationFallbacks(
            VariableElement field,
            Map<String, Object> fieldValues,
            Map<String, Object> validationValues,
            FieldMetadata.Builder builder) {

        if (validationValues.containsKey("required")) {
            Boolean validationRequired = (Boolean) validationValues.get("required");
            if (Boolean.TRUE.equals(validationRequired)) {
                if (!fieldValues.containsKey("required")) {
                    builder.required(true);
                }
                warnDeprecatedValidationAttribute(field, "required", "@Field.required",
                        "required-ness is a field-shape property, not a validation rule");
            }
        }

        if (validationValues.containsKey("validateOn")) {
            String validateOn = (String) validationValues.get("validateOn");
            if (validateOn != null && !validateOn.isEmpty()) {
                boolean recognized = "CREATE".equals(validateOn) || "UPDATE".equals(validateOn);
                if ("CREATE".equals(validateOn) && !fieldValues.containsKey("inUpdate")) {
                    builder.inUpdate(false);
                } else if ("UPDATE".equals(validateOn) && !fieldValues.containsKey("inCreate")) {
                    builder.inCreate(false);
                }
                warnDeprecatedValidationAttribute(field, "validateOn",
                        "@Field.inCreate / @Field.inUpdate",
                        "form-lifecycle scope is a field property, not a validation rule");
                if (!recognized) {
                    warning(DiagnosticId.VALIDATE_ON_UNRECOGNISED,
                            "@Validation.validateOn = \"" + validateOn + "\" is not a "
                                    + "recognized value (expected \"CREATE\" or \"UPDATE\"); "
                                    + "no fallback applied — your intent is being silently "
                                    + "dropped now and will continue to be when SDK 1.0.0 "
                                    + "removes the attribute. Migrate to @Field.inCreate / "
                                    + "@Field.inUpdate.",
                            field);
                }
            }
        }
    }

    private void warnDeprecatedValidationAttribute(
            VariableElement field, String attribute, String canonical, String reason) {
        warning(DiagnosticId.VALIDATION_ATTRIBUTE_DEPRECATED,
                "@Validation." + attribute + " is deprecated for removal in SDK 1.0.0; "
                        + "use " + canonical + " instead — " + reason
                        + ". See MIGRATION.md in exeris-sdk.",
                field);
    }

    private List<ActionMetadata> extractActionsMetadata(TypeElement element, List<ActionSite> sites) {
        List<ActionMetadata> actions = new ArrayList<>();

        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.METHOD) {
                continue;
            }

            ExecutableElement method = (ExecutableElement) enclosed;

            // In the loop rather than in extractActionMetadata, for the reason spelled out
            // at the field sweep — a method-level inert annotation must not have its
            // reachability decided by whether @Action is also present.
            auditAnnotations(method);

            AnnotationMirror actionAnnotation = findAnnotation(method, "eu.exeris.sdk.annotation.Action");

            if (actionAnnotation != null) {
                ActionMetadata action = extractActionMetadata(element, method, actionAnnotation);
                actions.add(action);
                sites.add(new ActionSite(action, method, actionAnnotation));
            }
        }

        return actions;
    }

    private ActionMetadata extractActionMetadata(
            TypeElement entity, ExecutableElement method, AnnotationMirror annotation) {
        Map<String, Object> values = extractAnnotationValues(annotation);
        // A static @Action the build refuses (EXT-PROC-1040) is reported once, as the refusal.
        boolean refusedStatic = method.getModifiers().contains(Modifier.STATIC) && refusesOnRestEntity(entity);
        warnInertAttributes("Action", refusedStatic ? withoutKey(values, "bulk") : values, method, annotation);

        // Action identity is the @Action(name=…) attribute, not the method name.
        // This decouples the action identity from bean-accessor-shaped method names
        // that might otherwise collide with generated setters. Fall back to the
        // method name defensively if a blank name reaches here.
        String declaredName = getString(values, "name", null);
        String name = (declaredName != null && !declaredName.isBlank())
                ? declaredName
                : method.getSimpleName().toString();

        ActionMetadata.Builder builder = ActionMetadata.builder(name)
                // Carry the real JVM method name so the handler generator can emit
                // server-side dispatch to the actual aggregate method. This is distinct
                // from `name` (the @Action identity), which may differ.
                .methodName(method.getSimpleName().toString())
                .resultType(actionResultType(method.getReturnType()));

        // @Action attribute surface (see exeris-sdk-annotations Action.java).
        // Each check below is verified live against the SDK declaration
        // and exercised by ActionAttributeMatrixTests. Attributes the
        // processor checked elsewhere but @Action does NOT declare
        // (idempotent, dangerous, requiresConfirmation) remain absent.
        // displayName is @Action.label, as the SDK reader reads it (ADR-042).
        if (values.containsKey("label")) {
            builder.displayName((String) values.get("label"));
        }
        if (values.containsKey("description")) {
            builder.description((String) values.get("description"));
        }
        if (values.containsKey("httpMethod")) {
            builder.httpMethod((String) values.get("httpMethod"));
        }
        if (values.containsKey(ASYNC_ATTRIBUTE)) {
            builder.async((Boolean) values.get(ASYNC_ATTRIBUTE));
        }

        // ADR-044: the per-action streaming driver. @Action(streaming=true)
        // (boolean, default false) + @Action(streamEventType=…) (String, default "")
        // are verified live against exeris-sdk-annotations Action.java, like the
        // attributes above. They drive KernelActionStreamHandlerGenerator (one
        // HttpStreamHandler per streaming action) + the Application generator's
        // streamRoute(POST, {base}/{id}/actions/{kebab}, …) registration, and the
        // TS RxJS streaming-action client.
        if (values.containsKey("streaming")) {
            builder.streaming((Boolean) values.get("streaming"));
        }
        if (values.containsKey("streamEventType")) {
            builder.streamEventType((String) values.get("streamEventType"));
        }
        // NOTE: @Action(realTimeUpdates) is deliberately NOT extracted here. It is a
        // separate "subscribe-to-progress" affordance (response shape vs. progress
        // channel) with no generator consumer. Extracting it would only create an inert
        // ActionMetadata attribute; add extraction when the consumer exists.

        if (values.containsKey(PERMISSIONS_ATTRIBUTE)) {
            builder.permissions(getStringArray(values, PERMISSIONS_ATTRIBUTE));
        }
        AnnotationMirror routeAccessAnnotation = findAnnotation(method, ROUTE_ACCESS_FQN);
        if (routeAccessAnnotation != null) {
            builder.routeAccess(extractRouteAccess(routeAccessAnnotation));
        }

        // Extract parameters
        List<ActionParamMetadata> params = new ArrayList<>();
        for (VariableElement param : method.getParameters()) {
            auditAnnotations(param);

            AnnotationMirror actionParamMirror = findAnnotation(param, "eu.exeris.sdk.annotation.ActionParam");
            AnnotationMirror queryParamMirror = findAnnotation(param, "eu.exeris.sdk.annotation.QueryParam");
            if (actionParamMirror != null || queryParamMirror != null) {
                if (queryParamMirror != null) {
                    refuseUnreadableQueryParam(entity, method, param, queryParamMirror,
                            Boolean.TRUE.equals(values.get("streaming")));
                }
                params.add(extractActionParamMetadata(param, actionParamMirror, queryParamMirror));
            } else {
                error(DiagnosticId.ACTION_PARAMETER_WITHOUT_ACTION_PARAM,
                        "Entity '" + entity.getSimpleName() + "', action method '"
                                + method.getSimpleName() + "': parameter '"
                                + param.getSimpleName()
                                + "' carries neither @ActionParam nor @QueryParam, so the generated"
                                + " handler could not pass it. Add @ActionParam(label = \"...\") or"
                                + " @QueryParam(\"key\").",
                        param);
            }
        }
        builder.params(params);

        return builder.build();
    }

    /**
     * Extracts an action method's return type into canonical form: fully qualified,
     * nested types joined by {@code .}, generic arguments joined by {@code ,} with no space,
     * primitives as keywords, {@code void} for void, and type variables by simple name,
     * with type-use annotations omitted.
     */
    static String actionResultType(TypeMirror returnType) {
        return resultTypeName(returnType);
    }

    /** One type in the result-type form; recursive over arrays, type arguments and wildcards. */
    private static String resultTypeName(TypeMirror type) {
        return switch (type.getKind()) {
            case VOID -> "void";
            case BOOLEAN, BYTE, SHORT, INT, LONG, CHAR, FLOAT, DOUBLE ->
                    type.getKind().name().toLowerCase(Locale.ROOT);
            case ARRAY -> resultTypeName(((ArrayType) type).getComponentType()) + "[]";
            case TYPEVAR -> ((TypeVariable) type).asElement().getSimpleName().toString();
            case WILDCARD -> wildcardName((WildcardType) type);
            case DECLARED -> declaredName((DeclaredType) type);
            default -> TYPE_USE_ANNOTATION.matcher(type.toString()).replaceAll("");
        };
    }

    private static String declaredName(DeclaredType type) {
        if (!(type.asElement() instanceof TypeElement element)) {
            return TYPE_USE_ANNOTATION.matcher(type.toString()).replaceAll("");
        }
        StringBuilder name = new StringBuilder();
        if (type.getEnclosingType() instanceof DeclaredType enclosing
                && enclosing.getKind() == TypeKind.DECLARED
                && !enclosing.getTypeArguments().isEmpty()) {
            name.append(declaredName(enclosing)).append('.').append(element.getSimpleName());
        } else {
            name.append(element.getQualifiedName());
        }
        List<? extends TypeMirror> arguments = type.getTypeArguments();
        if (!arguments.isEmpty()) {
            name.append(arguments.stream().map(ExerisDomainProcessor::resultTypeName)
                    .collect(Collectors.joining(",", "<", ">")));
        }
        return name.toString();
    }

    private static String wildcardName(WildcardType type) {
        if (type.getExtendsBound() != null) {
            return "? extends " + resultTypeName(type.getExtendsBound());
        }
        if (type.getSuperBound() != null) {
            return "? super " + resultTypeName(type.getSuperBound());
        }
        return "?";
    }

    /**
     * Refuses a streaming action whose result-frame name is a reserved frame name, or the name of a
     * {@code @DomainEvent} the action triggers.
     *
     * <p>A per-action stream carries the frames of the events its action triggers, each named by
     * the event, and names one result frame by {@code @Action.streamEventType} — the action name
     * when that is blank (ADR-044 Amendment 2, decision 3). A result frame named like one of those
     * events, or like a reserved frame, could not be told apart from it on the wire. The refusal
     * holds whether or not the generated handler emits the result frame, so whether a declaration
     * compiles does not depend on it.
     */
    private void refuseCollidingResultFrames(List<ActionSite> sites, List<DomainEventMetadata> events) {
        for (ActionSite site : sites) {
            ActionMetadata action = site.action();
            if (!action.streaming()) {
                continue;
            }
            boolean declared = action.hasStreamEventType();
            String frame = declared ? action.streamEventType() : action.name();
            String source = declared
                    ? "@Action(streamEventType = \"" + frame + "\")"
                    : "the action name \"" + frame + "\" (streamEventType is blank)";
            if (RESERVED_FRAME_NAMES.contains(frame)) {
                error(DiagnosticId.STREAM_EVENT_TYPE_COLLIDES,
                        "Streaming action \"" + action.name() + "\": its result frame is named by " + source
                                + ", which is a frame name the generated streams reserve "
                                + RESERVED_FRAME_NAMES + ". Set streamEventType to another name.",
                        site.method(), site.annotation());
                continue;
            }
            for (DomainEventMetadata event : events) {
                if (event.trigger() == DomainEventMetadata.Trigger.ACTION
                        && action.name().equals(event.actionName())
                        && frame.equals(event.name())) {
                    error(DiagnosticId.STREAM_EVENT_TYPE_COLLIDES,
                            "Streaming action \"" + action.name() + "\": its result frame is named by "
                                    + source + ", which is also the name of the @DomainEvent the "
                                    + "action triggers, so the stream would carry two kinds of frame "
                                    + "under one name. Set streamEventType to another name.",
                            site.method(), site.annotation());
                    break;
                }
            }
        }
    }

    /**
     * Refuses a {@code @DomainEvent} whose name is a frame name the generated streams reserve:
     * every stream forwards an event as a frame named by the event, so the client would read it as
     * the reserved frame (ADR-044 Amendment 2, decision 2).
     */
    private void refuseReservedEventName(String eventName, Element element, AnnotationMirror annotation) {
        if (RESERVED_FRAME_NAMES.contains(eventName)) {
            error(DiagnosticId.DOMAIN_EVENT_NAME_RESERVED,
                    "@DomainEvent \"" + eventName + "\": the name is a frame name the generated streams "
                            + "reserve " + RESERVED_FRAME_NAMES + ", and a stream frame carrying this event "
                            + "would be read as the reserved one. Rename the event.",
                    element, annotation);
        }
    }

    /**
     * Refuses a {@code @QueryParam} action parameter the generated handler could not read: one on a
     * streaming action, whose stream handler decodes its parameters from the body only, and one
     * whose type has no conversion from a query-string value.
     */
    private void refuseUnreadableQueryParam(TypeElement entity, ExecutableElement method,
                                            VariableElement param, AnnotationMirror queryParam,
                                            boolean streaming) {
        String where = "Entity '" + entity.getSimpleName() + "', action method '" + method.getSimpleName()
                + "': parameter '" + param.getSimpleName() + "'";
        if (streaming) {
            error(DiagnosticId.QUERY_PARAMETER_ON_STREAMING_ACTION,
                    where + " carries @QueryParam on a streaming action, whose stream handler reads"
                            + " its parameters from the request body only. Bind it with @ActionParam"
                            + " alone, or make the action respond once.",
                    param, queryParam);
            return;
        }
        TypeMirror type = param.asType();
        boolean readable = type.getKind().isPrimitive()
                || (type.getKind() == TypeKind.DECLARED
                        && (QUERY_PARAMETER_TYPES.contains(
                                ((TypeElement) ((DeclaredType) type).asElement()).getQualifiedName().toString())
                            || ((DeclaredType) type).asElement().getKind() == ElementKind.ENUM));
        if (!readable) {
            error(DiagnosticId.QUERY_PARAMETER_TYPE_UNSUPPORTED,
                    where + " is bound from the query string but its type " + type + " has no"
                            + " conversion from text. Use a primitive or its box, String, BigDecimal,"
                            + " UUID, LocalDate, LocalDateTime, Instant, OffsetDateTime or an enum.",
                    param, queryParam);
        }
    }

    private ActionParamMetadata extractActionParamMetadata(
            VariableElement param, AnnotationMirror actionParamMirror, AnnotationMirror queryParamMirror) {
        Map<String, Object> actionValues = actionParamMirror != null
                ? extractAnnotationValues(actionParamMirror)
                : null;
        if (actionParamMirror != null) {
            warnInertAttributes("ActionParam", actionValues, param, actionParamMirror);
        }

        Map<String, Object> queryValues = queryParamMirror != null
                ? extractAnnotationValues(queryParamMirror)
                : null;
        if (queryParamMirror != null) {
            warnInertAttributes("QueryParam", queryValues, param, queryParamMirror);
        }

        String declaredName = actionValues != null ? getString(actionValues, "name", null) : null;
        // The name becomes a request-record component, a handler local and a TS method parameter,
        // so a declared one must be a Java name; a refused one falls back to the parameter's own.
        boolean namedValidly = declaredName == null || declaredName.isBlank() || SourceVersion.isName(declaredName);
        if (!namedValidly) {
            error(DiagnosticId.ACTION_PARAM_NAME_NOT_A_NAME,
                    "Parameter '" + param.getSimpleName() + "': @ActionParam(name = \"" + declaredName
                            + "\") is not a Java name, and the generated handler and client use it as one."
                            + " Use a Java identifier, or leave name unset to take the parameter's.",
                    param, actionParamMirror);
        }
        String name = (namedValidly && declaredName != null && !declaredName.isBlank())
                ? declaredName
                : param.getSimpleName().toString();
        String type = param.asType().toString();

        ActionParamMetadata.Builder builder = ActionParamMetadata.builder(name, type);

        if (actionValues != null && actionValues.containsKey("required")) {
            builder.required((Boolean) actionValues.get("required"));
        } else if (queryValues != null && queryValues.containsKey("required")) {
            builder.required((Boolean) queryValues.get("required"));
        } else {
            builder.required(true);
        }

        if (actionValues != null && actionValues.containsKey("label")) {
            String label = getString(actionValues, "label", null);
            if (label != null && !label.isBlank()) {
                builder.displayName(label);
            }
        }

        String actionDesc = actionValues != null ? getString(actionValues, "description", null) : null;
        String queryDesc = queryValues != null ? getString(queryValues, "description", null) : null;
        if (actionDesc != null && !actionDesc.isBlank()) {
            builder.description(actionDesc);
        } else if (queryDesc != null && !queryDesc.isBlank()) {
            builder.description(queryDesc);
        }

        String actionDefault = actionValues != null ? getString(actionValues, "defaultValue", null) : null;
        String queryDefault = queryValues != null ? getString(queryValues, "defaultValue", null) : null;
        if (actionDefault != null && !actionDefault.isBlank()) {
            builder.defaultValue(actionDefault);
        } else if (queryDefault != null && !queryDefault.isBlank()) {
            builder.defaultValue(queryDefault);
        }

        if (queryParamMirror != null) {
            builder.bindingSource(ParamSource.QUERY);
            String qKey = getString(queryValues, "value", null);
            if (qKey != null) {
                builder.queryKey(qKey);
            }
        }

        return builder.build();
    }

    private List<DomainEventMetadata> extractEventsMetadata(TypeElement element, List<EventSite> sites) {
        List<DomainEventMetadata> events = new ArrayList<>();

        // Check all annotations on the element
        for (AnnotationMirror am : element.getAnnotationMirrors()) {
            String annotationType = am.getAnnotationType().toString();

            // Check for @DomainEvents container (from @Repeatable)
            if ("eu.exeris.sdk.annotation.DomainEvent.DomainEvents".equals(annotationType)) {
                Map<String, Object> containerValues = extractAnnotationValues(am);
                Object valueObj = containerValues.get(VALUE_ELEMENT);
                if (valueObj instanceof List<?> eventAnnotations) {
                    for (Object eventAnnotation : eventAnnotations) {
                        if (eventAnnotation instanceof AnnotationMirror eventAm) {
                            DomainEventMetadata event = extractSingleEventMetadata(eventAm, element);
                            if (event != null) {
                                events.add(event);
                                sites.add(new EventSite(event, element, eventAm));
                            }
                        }
                    }
                }
            }

            // Check for single @DomainEvent
            if ("eu.exeris.sdk.annotation.DomainEvent".equals(annotationType)) {
                DomainEventMetadata event = extractSingleEventMetadata(am, element);
                if (event != null) {
                    events.add(event);
                    sites.add(new EventSite(event, element, am));
                }
            }
        }

        // Also check nested classes for event definitions (legacy support)
        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.CLASS) {
                continue;
            }

            TypeElement nestedClass = (TypeElement) enclosed;
            AnnotationMirror eventAnnotation = findAnnotation(nestedClass, "eu.exeris.sdk.annotation.DomainEvent");

            if (eventAnnotation != null) {
                Map<String, Object> values = extractAnnotationValues(eventAnnotation);
                warnInertAttributes(DOMAIN_EVENT, values, nestedClass, eventAnnotation);
                warnNestedEventName(values, nestedClass, eventAnnotation);
                String eventName = nestedClass.getSimpleName().toString();
                refuseReservedEventName(eventName, nestedClass, eventAnnotation);
                String topic = values.containsKey("topic") ? (String) values.get("topic") : null;
                String description = values.containsKey("description") ? (String) values.get("description") : null;
                // The inner-class event form resolves payload/sensitive fields
                // against the enclosing entity's @Field list, exactly like the
                // class-level form — it must not silently drop payloads just
                // because the event is declared as a nested class.
                List<String> payloadFields = resolvePayloadFields(values, element);
                List<String> sensitiveFields = getStringArray(values, "sensitiveFields");
                DomainEventMetadata nestedEvent = DomainEventMetadata.builder(eventName)
                        .topic(topic)
                        .description(description)
                        .aggregateType(element.getSimpleName().toString())
                        .payloadFields(payloadFields)
                        .sensitiveFields(sensitiveFields)
                        .trigger(eventTrigger(values))
                        .actionName(nonBlank(values, "action"))
                        .fieldName(nonBlank(values, EVENT_FIELD_ATTRIBUTE))
                        .build();
                events.add(nestedEvent);
                sites.add(new EventSite(nestedEvent, nestedClass, eventAnnotation));
            }
        }

        return events;
    }

    private DomainEventMetadata extractSingleEventMetadata(AnnotationMirror eventAnnotation, TypeElement element) {
        Map<String, Object> values = extractAnnotationValues(eventAnnotation);

        warnInertAttributes(DOMAIN_EVENT, values, element, eventAnnotation);

        String name = values.containsKey("name") ? (String) values.get("name") : null;
        if (name == null || name.isBlank()) {
            // Derive from trigger type
            String trigger = values.containsKey(TRIGGER_ATTRIBUTE)
                    ? values.get(TRIGGER_ATTRIBUTE).toString()
                    : "CREATE";
            name = element.getSimpleName().toString() + triggerToEventSuffix(trigger);
        }
        refuseReservedEventName(name, element, eventAnnotation);

        String topic = values.containsKey("topic") ? (String) values.get("topic") : null;
        String description = values.containsKey("description") ? (String) values.get("description") : null;

        // Resolve the payload field subset + sensitive fields. Shared semantics
        // with SourceModelReader.resolvePayloadFields (ADR-042 lock-step).
        // TODO(EV1): includeComputed / includePreviousValues are intentionally not
        // contributing to payloadFields yet — there is no computed-field source in
        // the persisted @Field list; revisit when that surface lands.
        List<String> payloadFields = resolvePayloadFields(values, element);
        List<String> sensitiveFields = getStringArray(values, "sensitiveFields");

        return DomainEventMetadata.builder(name)
                .topic(topic)
                .description(description)
                .aggregateType(element.getSimpleName().toString())
                .payloadFields(payloadFields)
                .sensitiveFields(sensitiveFields)
                .trigger(eventTrigger(values))
                .actionName(nonBlank(values, "action"))
                .fieldName(nonBlank(values, EVENT_FIELD_ATTRIBUTE))
                .build();
    }

    /**
     * Extracts {@code @DomainEvent.trigger} as an AST value rather than a suffix input.
     *
     * <p>Note the asymmetry with the name derivation above, which defaults an absent
     * trigger to {@code CREATE} because all it needs is a suffix. Here an absent trigger
     * stays {@code null}, because the AST component makes a claim downstream: {@code null}
     * means "this baseline predates trigger extraction", which differs from
     * "fires on CREATE". Same rule the {@code -io} reader applies
     * (ADR-042 lock-step).
     *
     * <p>An unrecognised constant also yields {@code null} rather than a guess. The
     * annotation's enum cannot hold a value this switch does not know without an SDK
     * change, so the branch is unreachable from a well-formed source — but silently
     * mapping an unknown trigger onto a known one would place a publish call in the wrong
     * handler method, which is worse than emitting none.
     */
    private DomainEventMetadata.Trigger eventTrigger(Map<String, Object> values) {
        if (!values.containsKey(TRIGGER_ATTRIBUTE)) {
            return null;
        }
        String declared = values.get(TRIGGER_ATTRIBUTE).toString();
        for (DomainEventMetadata.Trigger candidate : DomainEventMetadata.Trigger.values()) {
            if (candidate.name().equals(declared)) {
                return candidate;
            }
        }
        return null;
    }

    /** An annotation attribute's value, or {@code null} when absent or blank. */
    private static String nonBlank(Map<String, Object> values, String attribute) {
        Object value = values.get(attribute);
        if (!(value instanceof String text) || text.isBlank()) {
            return null;
        }
        return text;
    }

    /**
     * EV1 payload-field resolution: ({@code @DomainEvent.includeFields} if non-empty,
     * else ALL of the entity's {@code @Field} names) minus
     * {@code @DomainEvent.excludeFields}, preserving entity-declaration order
     * (deterministic). The deterministic mirror of
     * {@code SourceModelReader.resolvePayloadFields} — keep the two in lock-step
     * (ADR-042).
     */
    private List<String> resolvePayloadFields(Map<String, Object> eventValues, TypeElement element) {
        List<String> include = getStringArray(eventValues, "includeFields");
        List<String> base = include.isEmpty() ? entityFieldNames(element) : include;
        Set<String> exclude = new HashSet<>(getStringArray(eventValues, "excludeFields"));
        List<String> resolved = new ArrayList<>(base.size());
        for (String fieldName : base) {
            if (!exclude.contains(fieldName)) {
                resolved.add(fieldName);
            }
        }
        return resolved;
    }

    /**
     * The entity's {@code @Field}-annotated instance field names in declaration order — the
     * universe EV1 payload resolution selects from. {@code SourceModelReader.entityFieldNames}
     * must yield the same list (ADR-042 lock-step), which holds only where the reader also skips
     * static and transient fields. Fields without {@code @Field} (and {@code @Relationship}
     * fields) are not payload fields.
     */
    private List<String> entityFieldNames(TypeElement element) {
        List<String> names = new ArrayList<>();
        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD
                    || enclosed.getModifiers().contains(Modifier.STATIC)
                    || enclosed.getModifiers().contains(Modifier.TRANSIENT)) {
                continue;
            }
            if (findAnnotation(enclosed, "eu.exeris.sdk.annotation.Field") != null) {
                names.add(enclosed.getSimpleName().toString());
            }
        }
        return names;
    }

    /**
     * A {@code String[]} annotation attribute as an ordered list of its string
     * elements, or an empty list when absent. {@link #extractAnnotationValues}
     * unwraps array attributes from {@code List<AnnotationValue>} to
     * {@code List<Object>}; for {@code String[]} each element is already a
     * {@code String} (the same unwrap path the {@code @Field.computedFrom} read uses).
     */
    private static List<String> getStringArray(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value instanceof List<?> list) {
            return list.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .toList();
        }
        return List.of();
    }

    /**
     * Maps a {@code DomainEvent.Trigger} enum constant name to the suffix
     * appended to the entity name when the user did not supply an explicit
     * event name. Uses exact-string matching: a future or user-extended
     * enum value such as {@code BULK_CREATE} must not silently match
     * {@code CREATE} and produce {@code CreatedEvent}. Triggers without an
     * explicit suffix mapping (e.g., {@code STATE_TRANSITION},
     * {@code SCHEDULED}, {@code MANUAL}, {@code SNAPSHOT}) fall through to
     * the generic {@code "Event"} suffix.
     */
    private String triggerToEventSuffix(String trigger) {
        if (trigger == null) {
            return "Event";
        }
        return switch (trigger) {
            case "CREATE" -> "CreatedEvent";
            case "UPDATE" -> "UpdatedEvent";
            case "DELETE" -> "DeletedEvent";
            case "FIELD_CHANGED" -> "ChangedEvent";
            case "ACTION" -> "ActionEvent";
            default -> "Event";
        };
    }

    private List<RelationshipMetadata> extractRelationshipsMetadata(TypeElement element) {
        List<RelationshipMetadata> relationships = new ArrayList<>();

        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD
                    || enclosed.getModifiers().contains(Modifier.STATIC)
                    || enclosed.getModifiers().contains(Modifier.TRANSIENT)) {
                continue;
            }

            VariableElement field = (VariableElement) enclosed;
            AnnotationMirror relAnnotation = findAnnotation(field, "eu.exeris.sdk.annotation.Relationship");

            if (relAnnotation != null) {
                Map<String, Object> values = extractAnnotationValues(relAnnotation);
                warnInertAttributes(RELATIONSHIP, values, field, relAnnotation);
                String name = field.getSimpleName().toString();
                String targetEntity = resolveTargetEntity(values, field);

                RelationshipMetadata.Builder builder = RelationshipMetadata.builder(name, targetEntity);

                // The SDK attribute is `relationshipType`; `type` is the AST's name for it
                // and never existed on the annotation, so this read always missed and every
                // relationship was recorded with the builder default MANY_TO_ONE. Downstream
                // that is not cosmetic: KernelFlywayGenerator, KernelRepositoryGenerator,
                // KernelServiceGenerator and generateForeignKeys all gate on MANY_TO_ONE, so a
                // ONE_TO_MANY/MANY_TO_MANY side was emitting an FK column, its index, its
                // FOREIGN KEY constraint and a findBy…Id finder that belong on the other side.
                String relationType = enumConstantName(values.get("relationshipType"));
                if (relationType != null) {
                    // The annotation and AST enums mirror each other's constant names by
                    // contract (same four), so a mismatch means SDK/tooling version skew and
                    // must surface as a processing failure, not a silent default.
                    builder.type(RelationshipMetadata.RelationType.valueOf(relationType));
                }
                // @Relationship carries cascade as two booleans; the AST carries a JPA-shaped
                // enum, and KernelApplicationGenerator#deletePolicy reads ALL/REMOVE as
                // ON DELETE CASCADE, so a declared cascadeDelete reaches the emitted FK constraint.
                boolean cascadeDelete = Boolean.TRUE.equals(values.get("cascadeDelete"));
                boolean cascadeUpdate = Boolean.TRUE.equals(values.get("cascadeUpdate"));
                if (cascadeDelete || cascadeUpdate) {
                    builder.cascade(cascadeDelete && cascadeUpdate
                            ? RelationshipMetadata.CascadeType.ALL
                            : cascadeDelete
                                    ? RelationshipMetadata.CascadeType.REMOVE
                                    : RelationshipMetadata.CascadeType.MERGE);
                }
                if (values.containsKey("mappedBy")) {
                    builder.mappedBy((String) values.get("mappedBy"));
                }
                if (values.containsKey("displayField")) {
                    builder.displayField((String) values.get("displayField"));
                }

                relationships.add(builder.build());
            }
        }

        return relationships;
    }

    /**
     * Prefers explicit {@code @Relationship(targetEntity = Foo.class)} over the
     * field's Java type. The attribute is required on the SDK annotation, so it is
     * normally present as a {@link TypeMirror}. Reading the field type instead would make
     * the annotation work only on entity-typed fields, and would record {@code UUID} as the
     * target for the explicit-UUID-FK style ({@code @Relationship UUID ownerId}). Falls back
     * to the field type only when the attribute is absent or {@code void.class}.
     */
    private String resolveTargetEntity(Map<String, Object> values, VariableElement field) {
        Object declared = values.get("targetEntity");
        if (declared instanceof TypeMirror tm && tm.getKind() != TypeKind.VOID) {
            if (tm instanceof DeclaredType dt) {
                return dt.asElement().getSimpleName().toString();
            }
            return tm.toString();
        }
        return extractTargetEntityFromType(field.asType());
    }

    private String extractTargetEntityFromType(TypeMirror type) {
        if (type instanceof DeclaredType declaredType) {
            List<? extends TypeMirror> typeArgs = declaredType.getTypeArguments();
            if (!typeArgs.isEmpty()) {
                // LIMITATION: returns the first type argument unconditionally, which
                // is correct for List<Entity>/Set<Entity>/Optional<Entity> but wrong
                // for Map<K,V> (returns the key, not the value-side entity). Acceptable
                // today because @Relationship fields are by convention single-entity
                // references; revisit if Map-valued relationships become a real
                // pattern in user domains.
                return typeArgs.get(0).toString();
            }
            return declaredType.asElement().getSimpleName().toString();
        }
        return type.toString();
    }

    private UIMetadata extractUIMetadata(TypeElement element) {
        AnnotationMirror uiAnnotation = findAnnotation(element, UI_FQN);
        List<UIMetadata.UITabMetadata> tabs = uiTabs(element);
        List<UIMetadata.UIGroupMetadata> groups = uiGroups(element);
        if (uiAnnotation == null && tabs.isEmpty() && groups.isEmpty()) {
            return null;
        }

        UIMetadata.Builder builder = UIMetadata.builder();
        if (uiAnnotation != null) {
            Map<String, Object> values = extractAnnotationValues(uiAnnotation);
            warnInertAttributes("UI", values, element, uiAnnotation);

            builder.listView(getBoolean(values, "listView", true))
                    .detailView(getBoolean(values, "detailView", true))
                    .createForm(getBoolean(values, "createForm", true))
                    .editForm(getBoolean(values, "editForm", true))
                    .searchable(getBoolean(values, SEARCHABLE_ATTRIBUTE, true))
                    .filterable(getBoolean(values, "filterable", true))
                    .exportable(getBoolean(values, "exportable", false));
        }

        if (!tabs.isEmpty()) {
            builder.tabs(tabs);
        }
        builder.groups(groups);
        return builder.build();
    }

    private List<UIMetadata.UITabMetadata> uiTabs(TypeElement element) {
        Map<String, TabDeclarations> byName = new LinkedHashMap<>();
        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD
                    || enclosed.getModifiers().contains(Modifier.STATIC)
                    || enclosed.getModifiers().contains(Modifier.TRANSIENT)) {
                continue;
            }

            AnnotationMirror tabAnnotation = findAnnotation(enclosed, TAB_FQN);
            if (tabAnnotation == null) {
                continue;
            }

            Map<String, Object> values = extractAnnotationValues(tabAnnotation);
            warnInertAttributes("Tab", values, enclosed, tabAnnotation);

            String name = nonBlank(values, "name");
            if (name == null) {
                continue;
            }

            TabDeclarations declarations = byName.computeIfAbsent(name, TabDeclarations::new);
            declarations.absorb(values);
            declarations.fields.add(enclosed.getSimpleName().toString());
        }

        List<UIMetadata.UITabMetadata> result = new ArrayList<>();
        for (TabDeclarations tab : byName.values()) {
            result.add(tab.build());
        }
        return List.copyOf(result);
    }

    private static final class TabDeclarations {
        private final String name;
        private final List<String> fields = new ArrayList<>();
        private String label;
        private Integer order;
        private String icon;
        private Boolean lazy;
        private String badgeField;
        private String badgeColor;
        private Boolean disabled;
        private String disabledWhen;
        private String visibleWhen;
        private String cssClass;

        private TabDeclarations(String name) {
            this.name = name;
        }

        private void absorb(Map<String, Object> values) {
            label = firstNonBlank(label, values, "label");
            if (order == null && values.containsKey("order")) {
                order = getInt(values, "order", UIMetadata.UITabMetadata.DEFAULT_ORDER);
            }
            icon = firstNonBlank(icon, values, "icon");
            if (lazy == null && values.containsKey("lazy")) {
                lazy = getBoolean(values, "lazy", false);
            }
            badgeField = firstNonBlank(badgeField, values, "badgeField");
            badgeColor = firstNonBlank(badgeColor, values, BADGE_COLOR_ATTRIBUTE);
            if (disabled == null && values.containsKey("disabled")) {
                disabled = getBoolean(values, "disabled", false);
            }
            disabledWhen = firstNonBlank(disabledWhen, values, "disabledWhen");
            visibleWhen = firstNonBlank(visibleWhen, values, "visibleWhen");
            cssClass = firstNonBlank(cssClass, values, "cssClass");
        }

        private UIMetadata.UITabMetadata build() {
            return new UIMetadata.UITabMetadata(
                    name,
                    label,
                    order,
                    icon,
                    Boolean.TRUE.equals(lazy),
                    badgeField,
                    badgeColor,
                    Boolean.TRUE.equals(disabled),
                    disabledWhen,
                    visibleWhen,
                    cssClass,
                    List.copyOf(fields)
            );
        }
    }

    private static String firstNonBlank(String current, Map<String, Object> values, String key) {
        if (current != null) {
            return current;
        }
        return nonBlank(values, key);
    }

    private List<UIMetadata.UIGroupMetadata> uiGroups(TypeElement element) {
        Map<String, GroupDeclarations> byName = new LinkedHashMap<>();
        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD
                    || enclosed.getModifiers().contains(Modifier.STATIC)
                    || enclosed.getModifiers().contains(Modifier.TRANSIENT)) {
                continue;
            }

            AnnotationMirror groupAnnotation = findAnnotation(enclosed, UI_GROUP_FQN);
            if (groupAnnotation == null) {
                continue;
            }

            Map<String, Object> values = extractAnnotationValues(groupAnnotation);
            warnInertAttributes("UIGroup", values, enclosed, groupAnnotation);

            String name = getString(values, "name", null);
            if (name == null || name.isBlank()) {
                continue;
            }

            GroupDeclarations declarations = byName.computeIfAbsent(name, GroupDeclarations::new);
            declarations.absorb(values);
            declarations.fields.add(enclosed.getSimpleName().toString());
        }

        List<UIMetadata.UIGroupMetadata> result = new ArrayList<>();
        for (GroupDeclarations group : byName.values()) {
            result.add(group.build());
        }
        return List.copyOf(result);
    }

    private static final class GroupDeclarations {
        private final String name;
        private final List<String> fields = new ArrayList<>();
        private String label;
        private String description;
        private Integer order;
        private Boolean collapsible;
        private Boolean collapsed;
        private String icon;

        private GroupDeclarations(String name) {
            this.name = name;
        }

        private void absorb(Map<String, Object> values) {
            if (label == null) {
                String declaredLabel = getString(values, "label", null);
                if (declaredLabel != null && !declaredLabel.isBlank()) {
                    label = declaredLabel;
                }
            }
            if (description == null) {
                String declaredDesc = getString(values, "description", null);
                if (declaredDesc != null && !declaredDesc.isBlank()) {
                    description = declaredDesc;
                }
            }
            if (order == null && values.containsKey("order")) {
                order = getInt(values, "order", UIMetadata.UIGroupMetadata.DEFAULT_ORDER);
            }
            if (collapsible == null && values.containsKey("collapsible")) {
                collapsible = getBoolean(values, "collapsible", true);
            }
            if (collapsed == null && values.containsKey("collapsed")) {
                collapsed = getBoolean(values, "collapsed", false);
            }
            if (icon == null) {
                String declaredIcon = getString(values, "icon", null);
                if (declaredIcon != null && !declaredIcon.isBlank()) {
                    icon = declaredIcon;
                }
            }
        }

        private UIMetadata.UIGroupMetadata build() {
            return new UIMetadata.UIGroupMetadata(
                    name,
                    label,
                    description,
                    order != null ? order : UIMetadata.UIGroupMetadata.DEFAULT_ORDER,
                    !Boolean.FALSE.equals(collapsible),
                    Boolean.TRUE.equals(collapsed),
                    icon,
                    UIMetadata.UIGroupMetadata.DEFAULT_GRID_SPAN,
                    List.copyOf(fields)
            );
        }
    }

    private GraphMetadata extractGraphMetadata(TypeElement element) {
        AnnotationMirror graphAnnotation = findAnnotation(element, "eu.exeris.sdk.annotation.Graph");
        if (graphAnnotation == null) {
            return null;
        }

        Map<String, Object> values = extractAnnotationValues(graphAnnotation);
        warnInertAttributes(GRAPH, values, element, graphAnnotation);

        // nodeClass is the label in @Graph annotation
        String label = element.getSimpleName().toString();
        if (values.containsKey("nodeClass")) {
            label = (String) values.get("nodeClass");
        }

        return new GraphMetadata(
                label,
                graphProperties(element),
                graphEdges(element),
                null
        );
    }

    private List<GraphPropertyMetadata> graphProperties(TypeElement element) {
        List<GraphPropertyMetadata> properties = new ArrayList<>();
        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD
                    || enclosed.getModifiers().contains(Modifier.STATIC)
                    || enclosed.getModifiers().contains(Modifier.TRANSIENT)) {
                continue;
            }

            AnnotationMirror propertyAnnotation = findAnnotation(enclosed, GRAPH_PROPERTY_FQN);
            if (propertyAnnotation == null) {
                continue;
            }

            Map<String, Object> values = extractAnnotationValues(propertyAnnotation);
            warnInertAttributes(GRAPH_PROPERTY, values, enclosed, propertyAnnotation);

            String fieldName = enclosed.getSimpleName().toString();
            String declaredName = getString(values, "name", null);
            String name = (declaredName != null && !declaredName.isBlank()) ? declaredName : fieldName;

            String graphTypeConstant = enumConstantName(values.get("graphType"));
            String type = (graphTypeConstant != null && !"AUTO".equals(graphTypeConstant))
                    ? graphTypeConstant : null;

            boolean indexed = getBoolean(values, "indexed", false);

            properties.add(new GraphPropertyMetadata(name, type, indexed, fieldName));
        }
        return List.copyOf(properties);
    }

    /**
     * The entity's declared graph edges, from {@code @GraphEdge} on its fields.
     *
     * <p>{@code KernelGraphSyncGenerator} iterates {@code graph.edges()} to emit one
     * {@code GraphEdgeDescriptor} constant apiece, so this list is the whole of what reaches the
     * generated graph sync: an edge not extracted here is one the artefact never carries.
     *
     * <p>{@code @GraphEdge} is {@code @Repeatable(GraphEdges.class)}, so both the direct mirror and
     * the container are read, through the same helper as {@code @SagaStep}, and counted together.
     * A field with one edge identifies it by the field's name and leaves {@code field} null. A
     * field with several gives each the field's name followed by its relation type in title case
     * ({@code assignee} + {@code REVIEWED_BY} → {@code assigneeReviewedBy}), with a counter for a
     * repeated type, and carries the field's name in {@code field}, where the getter comes from.
     *
     * <p>Order is field declaration order, which decides the order of the emitted constants. That
     * is the assumption every other extraction here already makes.
     */
    private List<GraphEdgeMetadata> graphEdges(TypeElement element) {
        List<GraphEdgeMetadata> edges = new ArrayList<>();

        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.FIELD
                    || enclosed.getModifiers().contains(Modifier.STATIC)
                    || enclosed.getModifiers().contains(Modifier.TRANSIENT)) {
                continue;
            }

            List<AnnotationMirror> mirrors = new ArrayList<>();
            AnnotationMirror direct = findAnnotation(enclosed, GRAPH_EDGE_FQN);
            if (direct != null) {
                mirrors.add(direct);
            }
            AnnotationMirror container = findAnnotation(enclosed, GRAPH_EDGES_FQN);
            if (container != null) {
                forEachContained(container, mirrors::add);
            }

            if (mirrors.isEmpty()) {
                continue;
            }

            // Per mirror, so a repeated @GraphEdge is audited once per repeat, like its extraction.
            for (AnnotationMirror mirror : mirrors) {
                warnInertAttributes(GRAPH_EDGE, extractAnnotationValues(mirror), enclosed, mirror);
            }

            String fieldName = enclosed.getSimpleName().toString();
            if (mirrors.size() == 1) {
                edges.add(graphEdge(mirrors.getFirst(), fieldName, fieldName));
            } else {
                Map<String, Integer> counts = new HashMap<>();
                for (AnnotationMirror mirror : mirrors) {
                    Map<String, Object> values = extractAnnotationValues(mirror);
                    String relationType = blankToNull(getString(values, "type", null));
                    String suffix = relationType != null ? toTitleCase(relationType) : "";
                    String baseName = fieldName + suffix;
                    int count = counts.merge(baseName, 1, Integer::sum);
                    String edgeName = count > 1 ? baseName + count : baseName;
                    edges.add(graphEdge(mirror, edgeName, fieldName));
                }
            }
        }

        return List.copyOf(edges);
    }

    /**
     * Extracts one {@code @GraphEdge} mirror into {@link GraphEdgeMetadata}.
     *
     * <p>The label resolves from {@code targetLabel()}, the simple name of {@code target()}
     * (excluding {@code void.class}), or {@code targetName()}, in that order. Components
     * corresponding to optional annotation attributes are extracted only when declared
     * explicitly, matching the SDK source model reader.
     */
    private GraphEdgeMetadata graphEdge(AnnotationMirror mirror,
                                        String edgeName, String fieldName) {
        Map<String, Object> values = extractAnnotationValues(mirror);

        String label = blankToNull(getString(values, "targetLabel", null));
        if (label == null && values.containsKey("target")) {
            label = simpleNameOf(serviceFqn(values.get("target")));
        }
        if (label == null) {
            label = blankToNull(getString(values, "targetName", null));
        }

        String relationType = blankToNull(getString(values, "type", null));

        GraphEdgeMetadata.Direction direction = null;
        if (values.containsKey("direction")) {
            String dirName = enumConstantName(values.get("direction"));
            if (dirName != null) {
                try {
                    direction = GraphEdgeMetadata.Direction.valueOf(dirName);
                } catch (IllegalArgumentException e) {
                    // unrecognised constant reads as absent
                }
            }
        }

        Boolean bidirectional = values.containsKey("bidirectional")
                ? getBoolean(values, "bidirectional", false)
                : null;

        String inverseType = blankToNull(getString(values, "inverseType", null));
        String description = blankToNull(getString(values, "description", null));

        Boolean weighted = values.containsKey(WEIGHTED_ATTRIBUTE)
                ? getBoolean(values, WEIGHTED_ATTRIBUTE, false)
                : null;

        String weightField = blankToNull(getString(values, "weightField", null));

        Double staticWeight = null;
        if (values.containsKey("staticWeight")) {
            Object val = values.get("staticWeight");
            if (val instanceof Number n) {
                staticWeight = n.doubleValue();
            }
        }

        return new GraphEdgeMetadata(
                edgeName,
                label,
                relationType,
                fieldName,
                direction,
                bidirectional,
                inverseType,
                description,
                weighted,
                weightField,
                staticWeight);
    }

    private static String toTitleCase(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        if (text.contains("_") || text.contains("-")) {
            StringBuilder sb = new StringBuilder(text.length());
            boolean capitalizeNext = true;
            for (char c : text.toCharArray()) {
                if (c == '_' || c == '-') {
                    capitalizeNext = true;
                } else if (capitalizeNext) {
                    sb.append(Character.toUpperCase(c));
                    capitalizeNext = false;
                } else {
                    sb.append(Character.toLowerCase(c));
                }
            }
            return sb.toString();
        }
        if (Character.isLowerCase(text.charAt(0))) {
            return Character.toUpperCase(text.charAt(0)) + text.substring(1);
        }
        StringBuilder sb = new StringBuilder(text.length());
        sb.append(Character.toUpperCase(text.charAt(0)));
        for (int i = 1; i < text.length(); i++) {
            sb.append(Character.toLowerCase(text.charAt(i)));
        }
        return sb.toString();
    }

    /** The simple name of a fully-qualified type, or null for {@code void.class} / an absent one. */
    private static String simpleNameOf(String fqn) {
        if (fqn == null || fqn.isBlank() || "void".equals(fqn)) {
            return null;
        }
        int lastDot = fqn.lastIndexOf('.');
        return lastDot >= 0 ? fqn.substring(lastDot + 1) : fqn;
    }

    private EventSourcedMetadata extractEventSourcedMetadata(TypeElement element) {
        AnnotationMirror esAnnotation = findAnnotation(element, "eu.exeris.sdk.annotation.EventSourced");
        if (esAnnotation == null) {
            return null;
        }

        Map<String, Object> values = extractAnnotationValues(esAnnotation);

        // Translate from SDK annotation attribute names (streamPrefix /
        // snapshotThreshold — the user-visible surface on @EventSourced)
        // to SDK metadata-model field names (aggregateType / snapshotEvery
        // — the internal AST shape). The two are deliberately misaligned
        // on the SDK side; the processor owns the translation. Previously
        // this method read aggregateType / snapshotEvery directly from the
        // values map — neither of which is a real attribute on the
        // annotation, so every user value was silently dropped and replaced
        // with the class-name fallback / hardcoded default.
        String streamPrefix = values.containsKey("streamPrefix")
                ? (String) values.get("streamPrefix")
                : "";
        String aggregateType = streamPrefix.isEmpty()
                ? element.getSimpleName().toString()
                : streamPrefix;

        return EventSourcedMetadata.builder(aggregateType)
                // SDK @EventSourced.snapshotThreshold default is 50; preserve
                // that as our fallback when the attribute is omitted.
                .snapshotEvery(getInt(values, "snapshotThreshold", 50))
                .build();
    }

    /**
     * Reads the {@code @Saga} annotation of a type into the saga metadata, trigger and steps included.
     *
     * @param standalone {@code true} for a {@code @Saga} class that is not an {@code @ExerisDomain}
     *                   entity, which has no entity to host an {@code API} trigger's start route
     */
    private SagaMetadata extractSagaMetadata(TypeElement element, boolean standalone) {
        AnnotationMirror sagaAnnotation = findAnnotation(element, SAGA_FQN);
        if (sagaAnnotation == null) {
            return null;
        }

        Map<String, Object> values = extractAnnotationValues(sagaAnnotation);
        // Shared by a standalone @Saga class and an @ExerisDomain entity carrying @Saga, so one
        // call site audits both; each class reaches this method exactly once.
        warnInertAttributes("Saga", values, element, sagaAnnotation);
        String name = values.containsKey("name")
                ? (String) values.get("name")
                : element.getSimpleName().toString();

        SagaMetadata.Builder builder = SagaMetadata.builder(name);

        if (values.containsKey("description")) {
            builder.description((String) values.get("description"));
        }
        if (values.containsKey(TIMEOUT_ATTRIBUTE)) {
            builder.timeout((String) values.get(TIMEOUT_ATTRIBUTE));
        }
        if (values.containsKey("maxRetries")) {
            builder.maxRetries(getInt(values, "maxRetries", 0));
        }
        // `version` is read so that `@Saga(version = 3)` yields a metadata document that agrees
        // with its source; the record declares the field and the TypeScript schema mirrors it.
        // KernelSagaGenerator emits builder.version(n) for any n other than 1, and refuses
        // n < 1. Passed through unchecked here on purpose — the generator is the one place both
        // this path and metadata JSON from outside the processor reach.
        if (values.containsKey(VERSION_ATTRIBUTE)) {
            builder.version(getInt(values, VERSION_ATTRIBUTE, 1));
        }
        applyCompensation(builder, values);
        if (values.containsKey(TRIGGER_ATTRIBUTE)) {
            Object triggerValue = values.get(TRIGGER_ATTRIBUTE);
            if (triggerValue instanceof AnnotationMirror triggerMirror) {
                builder.trigger(extractSagaTrigger(triggerMirror, element, standalone));
            }
        }

        // Extract saga steps from methods
        List<SagaStepMetadata> steps = extractSagaSteps(element);
        builder.steps(steps);

        return builder.build();
    }

    /** Copies the compensation attributes the {@code @Saga} declares onto the builder. */
    private void applyCompensation(SagaMetadata.Builder builder, Map<String, Object> values) {
        if (values.containsKey("compensationTimeout")) {
            builder.compensationTimeout((String) values.get("compensationTimeout"));
        }
        if (values.containsKey("compensationMaxRetries")) {
            builder.compensationMaxRetries((Integer) values.get("compensationMaxRetries"));
        }
        if (values.containsKey("compensationRetryDelay")) {
            builder.compensationRetryDelay((String) values.get("compensationRetryDelay"));
        }
        if (values.containsKey("continueCompensationOnFailure")) {
            builder.continueCompensationOnFailure((Boolean) values.get("continueCompensationOnFailure"));
        }
        if (values.containsKey("compensationDlq")) {
            String dlq = (String) values.get("compensationDlq");
            if (dlq != null && !dlq.isBlank()) {
                builder.compensationDlq(dlq);
            }
        }
        if (values.containsKey("compensationFailureHandler")) {
            String handler = qualifiedClassFqn(values.get("compensationFailureHandler"));
            if (handler != null) {
                builder.compensationFailureHandler(handler);
            }
        }
        if (values.containsKey("manualInterventionOnCompensationFailure")) {
            builder.manualInterventionOnCompensationFailure(
                    (Boolean) values.get("manualInterventionOnCompensationFailure"));
        }
    }

    /**
     * The trigger type a {@code @Saga.SagaTrigger} declares, with a deprecated constant replaced by its
     * successor; {@code MANUAL} when none is declared and {@code null} when the constant is unknown.
     */
    private SagaMetadata.TriggerType triggerKind(Map<String, Object> values, TypeElement element,
                                                 AnnotationMirror triggerMirror) {
        if (!values.containsKey("type")) {
            return SagaMetadata.TriggerType.MANUAL;
        }
        String constantName = enumConstantName(values.get("type"));
        if (constantName == null) {
            return SagaMetadata.TriggerType.MANUAL;
        }
        String replacement = switch (constantName) {
            case "SCHEDULE" -> "SCHEDULED";
            case "HTTP" -> "API";
            case "COMMAND" -> "MANUAL";
            default -> null;
        };
        if (replacement != null) {
            warning(DiagnosticId.SAGA_TRIGGER_CONSTANT_DEPRECATED,
                    "@Saga.SagaTrigger(type = " + constantName + ") is deprecated for removal in SDK 1.0.0; "
                            + "use " + replacement + " instead. See MIGRATION.md in exeris-sdk.",
                    element, triggerMirror);
            constantName = replacement;
        }
        try {
            return SagaMetadata.TriggerType.valueOf(constantName);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    /** The string value of an attribute, or {@code null} when it is absent, {@code null} or blank. */
    private static String nonBlankString(Map<String, Object> values, String attribute) {
        if (!values.containsKey(attribute)) {
            return null;
        }
        String declared = (String) values.get(attribute);
        return declared != null && !declared.isBlank() ? declared : null;
    }

    private SagaMetadata.SagaTrigger extractSagaTrigger(AnnotationMirror triggerMirror, TypeElement element,
                                                        boolean standalone) {
        Map<String, Object> values = extractAnnotationValues(triggerMirror);
        SagaMetadata.TriggerType kind = triggerKind(values, element, triggerMirror);
        String source = qualifiedClassFqn(values.get("source"));
        if (source == null) {
            source = nonBlankString(values, "sourceName");
        }
        String topic = nonBlankString(values, SAGA_TRIGGER_TOPIC);
        String cron = nonBlankString(values, SAGA_TRIGGER_SCHEDULE);
        warnInertAttributes(SAGA_TRIGGER, values, element, triggerMirror);
        checkSagaTrigger(kind, source, topic, values, element, triggerMirror, standalone);
        return new SagaMetadata.SagaTrigger(kind, source, topic, cron, null);
    }

    /**
     * Refuses the trigger shapes the generated application cannot serve and warns about the route
     * attributes it ignores (ADR-113 obligations 2, 3, 8 and 12). The diagnostics anchor on the
     * trigger annotation itself.
     */
    private void checkSagaTrigger(SagaMetadata.TriggerType kind, String source, String topic,
                                  Map<String, Object> values, TypeElement element,
                                  AnnotationMirror triggerMirror, boolean standalone) {
        if (kind == SagaMetadata.TriggerType.SCHEDULED) {
            error(DiagnosticId.SAGA_TRIGGER_SCHEDULED_REFUSED,
                    "@Saga.SagaTrigger(type = SCHEDULED) is refused at build time: a scheduled start runs "
                            + "with no principal bound, and the kernel issues no service principal at 1.0 "
                            + "(kernel ADR-057 Amendment A1). Start the saga from application code (MANUAL), "
                            + "from an event (EVENT) or from a request (API).",
                    element, triggerMirror);
        } else if (kind == SagaMetadata.TriggerType.EVENT && source == null && topic == null) {
            error(DiagnosticId.SAGA_TRIGGER_EVENT_SOURCE_UNRESOLVED,
                    "An EVENT trigger names no event: set source, sourceName or topic to a "
                            + "@DomainEvent declared in this build.",
                    element, triggerMirror);
        } else if (kind == SagaMetadata.TriggerType.API) {
            if (standalone) {
                error(DiagnosticId.SAGA_TRIGGER_API_ON_STANDALONE_SAGA,
                        "An API trigger on a @Saga type without @ExerisDomain has no entity to start it on; "
                                + "declare the saga on the entity, or start it from an event or from "
                                + "application code.",
                        element, triggerMirror);
                return;
            }
            warnUnservedRouteAttribute(SAGA_TRIGGER_HTTP_PATH, values.get(SAGA_TRIGGER_HTTP_PATH) instanceof String path
                    && !path.isBlank(), element, triggerMirror);
            warnUnservedRouteAttribute(SAGA_TRIGGER_HTTP_METHOD,
                    values.get(SAGA_TRIGGER_HTTP_METHOD) instanceof String method
                            && !"POST".equalsIgnoreCase(method), element, triggerMirror);
        }
    }

    private void warnUnservedRouteAttribute(String attribute, boolean declared, TypeElement element,
                                            AnnotationMirror triggerMirror) {
        if (declared) {
            warning(DiagnosticId.SAGA_TRIGGER_ROUTE_NOT_DECLARABLE,
                    "@Saga.SagaTrigger." + attribute + " is not carried to the generated application; "
                            + "the start route is POST {base}/{id}/saga.",
                    element, triggerMirror);
        }
    }

    private String qualifiedClassFqn(Object classValue) {
        if (classValue instanceof TypeMirror tm) {
            if (tm.getKind() == TypeKind.VOID) {
                return null;
            }
            if (tm instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te) {
                return te.getQualifiedName().toString();
            }
            return tm.toString();
        }
        return null;
    }

    /**
     * The name of the method the generated flow emits for a step named {@code stepName}: the name
     * split on {@code -} and {@code _}, joined in camel case, {@code step} when nothing is left.
     * It must equal {@code KernelSagaGenerator}'s step method name, or a compensation that collides
     * with a step reaches the generator unrefused.
     */
    static String sagaStepMethodName(String stepName) {
        if (stepName == null || stepName.isBlank()) {
            return "step";
        }
        StringBuilder name = new StringBuilder(stepName.length());
        for (String part : stepName.split("[-_]+")) {
            if (part.isEmpty()) {
                continue;
            }
            char head = name.isEmpty() ? Character.toLowerCase(part.charAt(0)) : Character.toUpperCase(part.charAt(0));
            name.append(head).append(part, 1, part.length());
        }
        return name.isEmpty() ? "step" : name.toString();
    }

    private boolean hasCompensationMethod(TypeElement hostElement, String methodName) {
        if (methodName == null || methodName.isBlank()) {
            return false;
        }
        TypeElement current = hostElement;
        while (current != null) {
            for (Element enclosed : current.getEnclosedElements()) {
                if (enclosed.getKind() == ElementKind.METHOD
                        && enclosed.getSimpleName().contentEquals(methodName)) {
                    ExecutableElement method = (ExecutableElement) enclosed;
                    List<? extends VariableElement> params = method.getParameters();
                    if (params.isEmpty()) {
                        return true;
                    }
                    if (params.size() == 1) {
                        TypeMirror paramType = params.getFirst().asType();
                        String typeStr = paramType.toString();
                        if ("eu.exeris.kernel.spi.flow.model.FlowContext".equals(typeStr)
                                || typeStr.endsWith(".FlowContext")
                                || "FlowContext".equals(typeStr)) {
                            return true;
                        }
                    }
                }
            }
            current = current.getSuperclass() instanceof DeclaredType superType
                    && superType.asElement() instanceof TypeElement superElement
                    && !superElement.getQualifiedName().contentEquals("java.lang.Object")
                    ? superElement : null;
        }
        return false;
    }

    /**
     * The saga's steps, in {@code order}.
     *
     * <p><b>A repeated {@code @SagaStep} contributes every repeat.</b> The annotation is
     * {@code @Repeatable(SagaSteps.class)} and the container is public precisely so a step can be
     * repeated from any package — so repeating one is a supported authoring shape. {@code javac}
     * replaces the repeats with the synthesised container, and a lookup for the exact type
     * {@code eu.exeris.sdk.annotation.SagaStep} alone would find nothing and drop every step on that
     * method silently. Both shapes are read here, through the container helper the capability
     * extraction already uses for {@code @Provides.List}.
     */
    private List<SagaStepMetadata> extractSagaSteps(TypeElement element) {
        List<SagaStepSite> sites = new ArrayList<>();

        for (Element enclosed : element.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.METHOD) {
                continue;
            }

            ExecutableElement method = (ExecutableElement) enclosed;

            AnnotationMirror stepAnnotation = findAnnotation(method, SAGA_STEP_FQN);
            if (stepAnnotation != null) {
                sites.add(new SagaStepSite(sagaStep(stepAnnotation, method), method, stepAnnotation));
            }

            // Repeated: javac put the singles inside the container and left no direct mirror.
            AnnotationMirror container = findAnnotation(method, SAGA_STEPS_FQN);
            if (container != null) {
                forEachContained(container, contained ->
                        sites.add(new SagaStepSite(sagaStep(contained, method), method, contained)));
            }
        }

        if (sites.isEmpty()) {
            return List.of();
        }

        Set<String> stepMethodNames = new HashSet<>();
        for (SagaStepSite site : sites) {
            stepMethodNames.add(site.method().getSimpleName().toString());
            stepMethodNames.add(sagaStepMethodName(site.metadata().name()));
        }
        for (SagaStepSite site : sites) {
            String comp = site.metadata().compensation();
            if (comp != null && stepMethodNames.contains(comp)) {
                error(DiagnosticId.SAGA_STEP_COMPENSATION_NAMES_A_STEP,
                        "@SagaStep(compensation = \"" + comp + "\") on method '"
                                + site.method().getSimpleName() + "' names a saga step. The generated "
                                + "flow emits one method per step and one per compensation; name a "
                                + "method that is not a step.",
                        site.method(), site.mirror());
            } else if (comp != null && !comp.isBlank() && !hasCompensationMethod(element, comp)) {
                error(DiagnosticId.SAGA_STEP_COMPENSATION_METHOD_NOT_FOUND,
                        "@SagaStep(compensation = \"" + comp + "\") on method '"
                                + site.method().getSimpleName()
                                + "' names no method with a compatible signature on @Saga host '"
                                + element.getSimpleName()
                                + "'. Declare 'public void " + comp + "(FlowContext context)' or "
                                + "'public void " + comp + "()' on the host class.",
                        site.method(), site.mirror());
            }
        }

        validateSagaStepOrders(sites);

        List<SagaStepMetadata> steps = new ArrayList<>(sites.size());
        for (SagaStepSite site : sites) {
            steps.add(site.metadata());
        }

        // This is the saga-step sorter KernelSagaGenerator's Javadoc requires of its callers: the
        // steps leave the processor ordered by @SagaStep.order, and both emitters walk the list as
        // given — the Java flow chains its transitions in list order and the TypeScript state
        // machine lists its steps in list order. List.sort is stable, so equal orders keep
        // declaration sequence. Removing the sort silently reorders every emitted saga.
        steps.sort(Comparator.comparingInt(SagaStepMetadata::order));

        return steps;
    }

    private void validateSagaStepOrders(List<SagaStepSite> sites) {
        if (sites.isEmpty()) {
            return;
        }

        int minOrder = Integer.MAX_VALUE;
        for (SagaStepSite site : sites) {
            if (site.metadata().order() < minOrder) {
                minOrder = site.metadata().order();
            }
        }
        if (minOrder != 1) {
            SagaStepSite first = sites.getFirst();
            for (SagaStepSite s : sites) {
                if (s.metadata().order() == minOrder) {
                    first = s;
                    break;
                }
            }
            error(DiagnosticId.SAGA_STEP_ORDER_NOT_STARTING_AT_ONE,
                    "@SagaStep(order = " + first.metadata().order() + ") on method '"
                            + first.method().getSimpleName()
                            + "': saga step order sequence must start at 1.",
                    first.method(), first.mirror());
        }

        Map<Integer, List<SagaStepSite>> byOrder = new LinkedHashMap<>();
        for (SagaStepSite site : sites) {
            byOrder.computeIfAbsent(site.metadata().order(), k -> new ArrayList<>()).add(site);
        }
        for (Map.Entry<Integer, List<SagaStepSite>> entry : byOrder.entrySet()) {
            List<SagaStepSite> stepList = entry.getValue();
            if (stepList.size() > 1) {
                boolean allParallel = true;
                for (SagaStepSite s : stepList) {
                    if (!s.metadata().parallel()) {
                        allParallel = false;
                        break;
                    }
                }
                if (!allParallel) {
                    SagaStepSite offending = stepList.get(1);
                    for (SagaStepSite s : stepList) {
                        if (!s.metadata().parallel()) {
                            offending = s;
                            break;
                        }
                    }
                    error(DiagnosticId.SAGA_STEP_ORDER_DUPLICATE,
                            "@SagaStep(order = " + entry.getKey() + ") on method '"
                                    + offending.method().getSimpleName()
                                    + "' is duplicated among steps that are not all declared parallel = true.",
                            offending.method(), offending.mirror());
                }
            }
        }

        List<Integer> distinctOrders = new ArrayList<>(byOrder.keySet());
        distinctOrders.sort(null);
        for (int i = 0; i < distinctOrders.size() - 1; i++) {
            int current = distinctOrders.get(i);
            int next = distinctOrders.get(i + 1);
            if (next > current + 1) {
                SagaStepSite offending = byOrder.get(next).getFirst();
                error(DiagnosticId.SAGA_STEP_ORDER_GAP,
                        "@SagaStep(order = " + next + ") on method '"
                                + offending.method().getSimpleName()
                                + "' has a gap in the order sequence; expected " + (current + 1) + ".",
                        offending.method(), offending.mirror());
            }
        }
    }

    /** One {@code @SagaStep} mirror, whether it stood alone or came out of the container. */
    private SagaStepMetadata sagaStep(AnnotationMirror stepAnnotation, ExecutableElement method) {
        Map<String, Object> values = extractAnnotationValues(stepAnnotation);
        // Per mirror, so a repeated @SagaStep is audited once per repeat, like its extraction.
        warnInertAttributes("SagaStep", values, method, stepAnnotation);
        String name = getString(values, "name", method.getSimpleName().toString());
        int order = getInt(values, "order", 1);

        SagaStepMetadata.Builder builder = SagaStepMetadata.builder(name, order);

        if (values.containsKey("description")) {
            builder.description((String) values.get("description"));
        }
        if (values.containsKey("service")) {
            builder.service((String) values.get("service"));
        }
        if (values.containsKey("command")) {
            builder.command((String) values.get("command"));
        }
        if (values.containsKey("compensation")) {
            builder.compensation((String) values.get("compensation"));
        }
        if (values.containsKey(TIMEOUT_ATTRIBUTE)) {
            builder.timeout((String) values.get(TIMEOUT_ATTRIBUTE));
        }
        if (values.containsKey(PARALLEL_ATTRIBUTE)) {
            builder.parallel((Boolean) values.get(PARALLEL_ATTRIBUTE));
        }

        return builder.build();
    }

    /**
     * KNOWN SDK ↔ AST DRIFT: the SDK {@code @InternalApi} annotation
     * (consumers, rateLimit, requireMtls, timeout, documented) and the AST
     * {@code InternalApiMetadata} record (hidden, readOnly, internal, reason,
     * since, disabledActions, allowedRoles) describe two different concepts.
     * Until the SDK side is reconciled, the only signal we can extract from
     * {@code @InternalApi} is its presence — which we map to
     * {@code internal = true}, matching the {@code InternalApiMetadata.internal()}
     * static factory's intent. The other AST fields stay at their defaults
     * (all false / null / empty); reading them would be a noop today since
     * those attributes don't exist on the annotation.
     */
    private InternalApiMetadata extractInternalApiMetadata(TypeElement element) {
        AnnotationMirror internalAnnotation = findAnnotation(element, "eu.exeris.sdk.annotation.InternalApi");
        if (internalAnnotation == null) {
            return null;
        }

        return InternalApiMetadata.builder()
                .internal(true)
                .build();
    }

    /**
     * Type-level {@code @NavMenu} extraction: present-only read of navigation menu attributes,
     * or {@code null} when absent.
     */
    private NavMenuMetadata extractNavMenuMetadata(TypeElement element) {
        AnnotationMirror navMenuAnnotation = findAnnotation(element, NAV_MENU_FQN);
        if (navMenuAnnotation == null) {
            return null;
        }

        Map<String, Object> values = extractAnnotationValues(navMenuAnnotation);
        warnInertAttributes(NAV_MENU, values, element, navMenuAnnotation);

        NavMenuMetadata.Builder builder = NavMenuMetadata.builder();
        if (values.containsKey("group")) {
            builder.group(getString(values, "group", null));
        }
        if (values.containsKey("parent")) {
            builder.parent(getString(values, "parent", null));
        }
        if (values.containsKey("label")) {
            builder.label(getString(values, "label", null));
        }
        if (values.containsKey("icon")) {
            builder.icon(getString(values, "icon", null));
        }
        if (values.containsKey("order")) {
            builder.order(getInt(values, "order", NavMenuMetadata.DEFAULT_ORDER));
        }
        if (values.containsKey("groupOrder")) {
            builder.groupOrder(getInt(values, "groupOrder", NavMenuMetadata.DEFAULT_ORDER));
        }
        if (values.containsKey("groupIcon")) {
            builder.groupIcon(getString(values, "groupIcon", null));
        }
        builder.hidden(getBoolean(values, "hidden", false));
        if (values.containsKey("roles")) {
            builder.roles(getStringArray(values, "roles"));
        }
        if (values.containsKey(PERMISSIONS_ATTRIBUTE)) {
            builder.permissions(getStringArray(values, PERMISSIONS_ATTRIBUTE));
        }
        if (values.containsKey("badge")) {
            builder.badge(getString(values, "badge", null));
        }
        if (values.containsKey(BADGE_COLOR_ATTRIBUTE)) {
            builder.badgeColor(getString(values, BADGE_COLOR_ATTRIBUTE, null));
        }
        if (values.containsKey("tooltip")) {
            builder.tooltip(getString(values, "tooltip", null));
        }
        builder.openInNewTab(getBoolean(values, "openInNewTab", false));
        if (values.containsKey("routePath")) {
            builder.routePath(getString(values, "routePath", null));
        }
        if (values.containsKey("queryParams")) {
            builder.queryParams(getString(values, "queryParams", null));
        }
        builder.expanded(getBoolean(values, "expanded", false));
        if (values.containsKey("divider")) {
            NavMenuMetadata.Divider divider = navMenuDivider(values.get("divider"));
            if (divider != null) {
                builder.divider(divider);
            }
        }
        return builder.build();
    }

    /** Maps a {@code @NavMenu.Divider} enum constant to the AST {@link NavMenuMetadata.Divider}; null when unset. */
    private NavMenuMetadata.Divider navMenuDivider(Object value) {
        String constant = enumConstantName(value);
        if (constant != null) {
            for (NavMenuMetadata.Divider divider : NavMenuMetadata.Divider.values()) {
                if (divider.name().equals(constant)) {
                    return divider;
                }
            }
        }
        return null;
    }

    /**
     * Under {@code -Aexeris.strict}, emits a WARNING for every attribute the
     * author set explicitly on {@code annotationSimpleName} that no generator
     * consumes (per {@link #INERT_ATTRIBUTES}). No-op unless strict mode is on.
     *
     * <p>{@code values} must be the explicit-only map from
     * {@link #extractAnnotationValues} — defaults are absent there, so a warning
     * fires only for attributes the author actually wrote, never for an
     * annotation default the author never touched. {@code mirror} is the
     * annotation mirror the values came from, so the diagnostic anchors on the
     * annotation itself (IDE click-through) rather than the enclosing element.
     */
    private void warnInertAttributes(String annotationSimpleName,
                                     Map<String, Object> values,
                                     Element element,
                                     AnnotationMirror mirror) {
        if (!strict) {
            return;
        }
        // Linear scan over a tiny, ordered List — deterministic and allocation-free.
        for (InertAttribute inert : INERT_ATTRIBUTES) {
            if (inert.annotation().equals(annotationSimpleName)
                    && values.containsKey(inert.attribute())) {
                warning(DiagnosticId.STRICT_INERT_ATTRIBUTE,
                        "@" + annotationSimpleName + "." + inert.attribute()
                                + " is set but no code generator consumes it — "
                                + inert.note() + STRICT_SUFFIX,
                        element, mirror);
            }
        }
    }

    /**
     * Under {@code -Aexeris.strict}, reports a {@code name} written on a nested-class
     * {@code @DomainEvent}. That form takes its event name from the class's simple name, as the
     * SDK source-model reader does (ADR-042), so the attribute is read by neither side. The
     * type-level form consumes {@code name}, which is why the attribute is not an
     * {@link #INERT_ATTRIBUTES} entry: the report is specific to this form.
     */
    private void warnNestedEventName(Map<String, Object> values, Element nestedClass, AnnotationMirror mirror) {
        if (strict && values.containsKey(EVENT_NAME_ATTRIBUTE)) {
            warning(DiagnosticId.STRICT_INERT_ATTRIBUTE,
                    "@" + DOMAIN_EVENT + "." + EVENT_NAME_ATTRIBUTE + " is set but no code generator consumes it — "
                            + "a nested-class event is named after its class, " + nestedClass.getSimpleName()
                            + "; declare the event on the entity to name it" + STRICT_SUFFIX,
                    nestedClass, mirror);
        }
    }

    /**
     * Under {@code -Aexeris.strict}, audits every SDK annotation on {@code element}. No-op unless
     * strict mode is on. Reported once per element, not per attribute; each diagnostic anchors on
     * the offending annotation mirror.
     *
     * <p><strong>Two passes, and the second one is C0.</strong> The first reports the
     * <em>extracted but unconsumed</em> annotations somebody registered in
     * {@link #INERT_ANNOTATIONS}. The second reports every SDK annotation this processor never
     * reads at all, driven from {@link #EXTRACTED_ANNOTATIONS} — which needs no registration,
     * and so is not blind to the case nobody has noticed yet. Before it existed, an unread
     * annotation could not produce a warning by any path: no extraction means no call site, and
     * the audit was driven from call sites.
     *
     * <p>The passes cannot double-report: the second skips everything the first can see, because
     * an annotation is in {@link #EXTRACTED_ANNOTATIONS} exactly when the processor reads it.
     */
    private void auditAnnotations(Element element) {
        if (!strict) {
            return;
        }
        for (InertAnnotation inert : INERT_ANNOTATIONS) {
            if (readElsewhere(inert.display(), element)) {
                continue;
            }
            AnnotationMirror mirror = findAnnotation(element, inert.fqn());
            if (mirror != null) {
                warning(DiagnosticId.STRICT_INERT_ANNOTATION,
                        "@" + inert.display()
                                + " is set but no code generator consumes it — "
                                + inert.note() + STRICT_SUFFIX,
                        element, mirror);
            }
        }
        warnUnreadAnnotations(element);
    }

    /**
     * C0's half of {@link #auditAnnotations}: every {@code eu.exeris.sdk.annotation} mirror on
     * {@code element} whose simple name is absent from {@link #EXTRACTED_ANNOTATIONS}.
     *
     * <p>Iterates the element's own mirrors rather than a registry, which is what makes the audit
     * complete: an annotation nobody has classified still shows up, with a generic reason. A
     * {@code @Repeatable} container is reported under its member's name — the container is
     * synthesised by {@code javac} and the author never wrote it — and is skipped entirely when
     * that member is one the processor reads. Both the SDK's plain-plural containers
     * ({@code @SagaSteps}) and its nested ones ({@code @DomainEvent.DomainEvents},
     * {@code @Provides.List}) are covered, because the test is structural rather than by name;
     * the two {@code .List} containers share a simple name, which no name-keyed scheme could
     * have told apart.
     *
     * <p>Order is source order ({@code getAnnotationMirrors}), so a build's diagnostics are stable
     * across runs on the same input.
     */
    private void warnUnreadAnnotations(Element element) {
        for (AnnotationMirror mirror : element.getAnnotationMirrors()) {
            String display = unreadNameOf(mirror, element);
            if (display != null) {
                warning(DiagnosticId.STRICT_UNREAD_ANNOTATION,
                        "@" + display
                                + " is set but this processor never reads it, so no generator can "
                                + "consume it and the annotation has no effect on emitted output — "
                                + noteFor(display) + STRICT_SUFFIX,
                        element, mirror);
            }
        }
    }

    /**
     * The name to warn about for {@code mirror}, or {@code null} when there is nothing to say —
     * it is not an SDK annotation, the processor reads it, or the first pass already covers it.
     *
     * <p>Split out of the loop so the decision reads as one expression with one exit rather than
     * a chain of {@code continue}s, and so each reason for staying quiet can carry its own line.
     */
    private static String unreadNameOf(AnnotationMirror mirror, Element element) {
        String fqn = mirror.getAnnotationType().toString();
        if (!fqn.startsWith(SDK_ANNOTATION_PACKAGE)) {
            return null;
        }
        String simpleName = fqn.substring(fqn.lastIndexOf('.') + 1);
        // Extracted by name, but not from this kind of element — so unread here.
        if (readElsewhere(simpleName, element)) {
            return simpleName;
        }
        if (isAlreadyAudited(simpleName)) {
            return null;
        }
        // A repeatable member the processor DOES read — several @DomainEvent or @SagaStep on one
        // class synthesise their container. The container is an artefact of repetition, not an
        // unread annotation, so it reports under the member's name or not at all.
        String contained = containedAnnotationName(mirror);
        if (contained != null) {
            return isAlreadyAudited(contained) ? null : contained;
        }
        return simpleName;
    }

    /**
     * Whether {@code simpleName} is read only on a type declaration (per
     * {@link #TYPE_LEVEL_EXTRACTION}) and {@code element} is not one — so that, here, nothing
     * reads it.
     */
    private static boolean readElsewhere(String simpleName, Element element) {
        return TYPE_LEVEL_EXTRACTION.contains(simpleName) && !(element instanceof TypeElement);
    }

    /**
     * Whether the first pass already covers {@code simpleName} — either the processor extracts it,
     * or {@link #INERT_ANNOTATIONS} carries an entry for it, or it is refused at build time.
     *
     * <p>The registry half is derived rather than restated. {@code @Encrypted} and
     * {@code @RowLevelSecurity} are the live case: both are unextracted, so on name alone this
     * pass would report them — and both already have a registry entry whose note is far better
     * than the generic sentence. Listing them in {@link #EXTRACTED_ANNOTATIONS} would silence the
     * duplicate but make that set claim something false about them, and the next reader would believe
     * it. {@code @Schedule} is refused at build time (kernel ADR-057 Amendment A1), so it produces a
     * compiler error and never a strict-mode warning.
     */
    private static boolean isAlreadyAudited(String simpleName) {
        if ("Schedule".equals(simpleName)) {
            return true;
        }
        if (EXTRACTED_ANNOTATIONS.contains(simpleName)) {
            return true;
        }
        for (InertAnnotation inert : INERT_ANNOTATIONS) {
            if (inert.display().equals(simpleName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The simple name of the annotation a {@code @Repeatable} container holds, or {@code null}
     * when {@code mirror} is not a container.
     *
     * <p><strong>Detected structurally, not from a list.</strong> A hand-maintained container
     * registry was the first attempt and it was wrong in the way this whole change is about: it
     * covered the SDK's plain-plural idiom ({@code @Rules}, {@code @SagaSteps}) and silently
     * missed the nested one, so a perfectly ordinary entity with two {@code @DomainEvent}
     * triggers drew a false "never read" warning about {@code @DomainEvent.DomainEvents} — a type
     * the author never wrote, naming an annotation the processor plainly does read. Fixing that
     * by adding one entry would have left the next repeatable annotation to rediscover it.
     *
     * <p>JLS 9.6.3: a containing annotation type declares a {@code value()} element whose type is
     * an array of the repeatable annotation type, and every other element has a default. That is
     * checkable here, so the container class is closed rather than enumerated.
     */
    private static String containedAnnotationName(AnnotationMirror mirror) {
        Element annotationType = mirror.getAnnotationType().asElement();
        ExecutableElement valueElement = null;
        for (ExecutableElement method : ElementFilter.methodsIn(annotationType.getEnclosedElements())) {
            if (method.getSimpleName().contentEquals(VALUE_ELEMENT)) {
                valueElement = method;
            } else if (method.getDefaultValue() == null) {
                // An element without a default that is not `value` — not a containing type.
                return null;
            }
        }
        if (valueElement == null || valueElement.getReturnType().getKind() != TypeKind.ARRAY) {
            return null;
        }
        TypeMirror component = ((ArrayType) valueElement.getReturnType()).getComponentType();
        if (component.getKind() != TypeKind.DECLARED) {
            return null;
        }
        Element componentElement = ((DeclaredType) component).asElement();
        if (componentElement.getKind() != ElementKind.ANNOTATION_TYPE) {
            return null;
        }
        return componentElement.getSimpleName().toString();
    }

    /** The registered reason for an unread annotation, or the generic one when none is registered. */
    private static String noteFor(String display) {
        for (UnreadAnnotation unread : UNREAD_NOTES) {
            if (unread.display().equals(display)) {
                return unread.note();
            }
        }
        return "no extraction exists for it in ExerisDomainProcessor. Every SDK annotation is "
                + "@Retention(SOURCE), so the build-time pipeline is the only possible consumer "
                + "and an unextracted annotation is erased with nothing having read it";
    }

    private AnnotationMirror findAnnotation(Element element, String annotationFqn) {
        for (AnnotationMirror am : element.getAnnotationMirrors()) {
            if (am.getAnnotationType().toString().equals(annotationFqn)) {
                return am;
            }
        }
        return null;
    }

    private Map<String, Object> extractAnnotationValues(AnnotationMirror annotation) {
        Map<String, Object> values = new HashMap<>();

        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry
                : annotation.getElementValues().entrySet()) {
            String key = entry.getKey().getSimpleName().toString();
            Object value = entry.getValue().getValue();
            // Array-typed annotation attributes (String[], Class[], nested
            // @Annotation[]) come back from javac as List<? extends
            // AnnotationValue> — every element is BOXED in an AnnotationValue
            // wrapper. Unwrap once here so call sites can cast the elements
            // to their concrete types (String, TypeMirror, AnnotationMirror)
            // directly. Previously each call site that needed the array form
            // either had to unwrap manually or, worse, used `instanceof
            // String[]` and silently dropped the value when the cast failed
            // (the @Field.computedFrom bug fixed alongside this change).
            if (value instanceof List<?> rawList) {
                value = rawList.stream()
                        .map(v -> v instanceof AnnotationValue av ? av.getValue() : v)
                        .toList();
            }
            values.put(key, value);
        }

        return values;
    }

    // ---------------------------------------------------------------------
    // Typed accessors over the raw `Map<String, Object>` returned by
    // extractAnnotationValues. The map only contains keys for attributes
    // the user wrote *explicitly* — the JSR 269 API exposes defaults
    // separately, and we deliberately ignore them so callers can distinguish
    // "user wrote this" from "annotation default" (the warn-and-read fallback
    // for deprecated @Validation attributes depends on that distinction).
    //
    // Direct casts at call sites are fragile: a numeric attribute that the
    // SDK declares as `int` arrives as `Integer`, but `long` arrives as
    // `Long` — a cross-cast (`(Long) values.get("count")` when the attribute
    // is declared `int`) blows up the user's `mvn compile` with a
    // ClassCastException, not a useful error. These helpers do the typed
    // extraction once, with consistent default handling, so the rest of the
    // processor reads cleanly and fails predictably.
    // ---------------------------------------------------------------------

    private static String getString(Map<String, Object> values, String key, String fallback) {
        Object v = values.get(key);
        return v instanceof String s ? s : fallback;
    }

    private static Map<String, Object> withoutKey(Map<String, Object> values, String key) {
        Map<String, Object> copy = new LinkedHashMap<>(values);
        copy.remove(key);
        return copy;
    }

    private static boolean getBoolean(Map<String, Object> values, String key, boolean fallback) {
        Object v = values.get(key);
        return v instanceof Boolean b ? b : fallback;
    }

    private static int getInt(Map<String, Object> values, String key, int fallback) {
        Object v = values.get(key);
        return v instanceof Number n ? n.intValue() : fallback;
    }

    /**
     * Writes {@code exeris-metadata/<entity>.json} with the two ADR-042 baseline-trust
     * sibling fields ({@code sourceDigest} + {@code schemaVersion}) stamped alongside
     * the serialized {@link DomainMetadata} in the same JSON object — not a wrapper, so
     * a plain {@code DomainMetadata} read still works (it ignores unknown fields) and a
     * {@link BaselineTrust} read of the same file picks up just these two.
     *
     * <p>{@code sourceDigest} is {@link SourceDigest#of} over the entity's raw source
     * file text — the identical input the {@code -io} layer recomputes against, so the
     * concurrency token agrees byte-for-byte. When the source text is unavailable (no
     * javac Tree API), the digest is {@code null} (NON_NULL-omitted) and only
     * {@code schemaVersion} is stamped.
     */
    private void writeDomainMetadataWithTrust(String entityName, DomainMetadata metadata,
                                              TypeElement element) throws IOException {
        writeDomainMetadataWithTrust(entityName, metadata, element, false);
    }

    /**
     * As {@link #writeDomainMetadataWithTrust(String, DomainMetadata, TypeElement)}, for a type
     * whose file may also carry {@code "standaloneSaga": true}.
     *
     * @param standaloneSaga whether the type carries {@code @Saga} and not {@code @ExerisDomain}
     */
    private void writeDomainMetadataWithTrust(String entityName, DomainMetadata metadata,
                                              TypeElement element, boolean standaloneSaga) throws IOException {
        writeMetadata(entityName,
                buildMetadataNode(objectMapper, metadata, sourceTextOf(element), standaloneSaga));
    }

    /**
     * Builds the entity JSON tree with the two ADR-042 baseline-trust sibling fields.
     * Package-private + static so the degraded path (null {@code source} → no
     * {@code sourceDigest}) is unit-testable without a real javac.
     *
     * <p>Fields are stamped individually by their {@link BaselineTrust} contract names
     * (no cast of {@code valueToTree} to {@code ObjectNode}; a future serializer change
     * can't blow up the user's build with a {@code ClassCastException}). {@code schemaVersion}
     * is read off {@link BaselineTrust#current} (an SDK method) rather than referenced as
     * the {@code SchemaVersion.CURRENT} compile-time constant, so the processor never inlines
     * a stale value. A {@code null} digest is omitted (not written as JSON {@code null}),
     * independent of any {@code @JsonInclude} on the SDK type.
     */
    static ObjectNode buildMetadataNode(ObjectMapper mapper, DomainMetadata metadata, String source) {
        return buildMetadataNode(mapper, metadata, source, false);
    }

    /**
     * Builds the JSON tree as {@link #buildMetadataNode(ObjectMapper, DomainMetadata, String)}
     * does and, for a standalone saga, adds {@code "standaloneSaga": true} beside
     * {@code schemaVersion}. The key is tooling's own, not a member of the SDK record, and it is
     * omitted for every other type, so the file of an entity is byte-identical to one written
     * without it.
     *
     * @param standaloneSaga {@code true} for a type that carries {@code @Saga} and not
     *                       {@code @ExerisDomain}
     */
    static ObjectNode buildMetadataNode(ObjectMapper mapper, DomainMetadata metadata, String source,
                                        boolean standaloneSaga) {
        ObjectNode node = mapper.valueToTree(metadata);
        BaselineTrust trust = BaselineTrust.current(source != null ? SourceDigest.of(source) : null);
        node.put("schemaVersion", trust.schemaVersion());
        if (trust.sourceDigest() != null) {
            node.put("sourceDigest", trust.sourceDigest());
        }
        if (standaloneSaga) {
            node.put("standaloneSaga", true);
        }
        return node;
    }

    /**
     * The entity's raw source-file text via the javac Compiler Tree API, or {@code null}
     * when unavailable. {@link SourceDigest#of} normalizes (line endings / trailing
     * whitespace), so the raw text is the correct input — do not pre-normalize here.
     */
    private String sourceTextOf(TypeElement element) {
        if (trees == null) {
            return null;
        }
        try {
            var path = trees.getPath(element);
            if (path == null) {
                return null;
            }
            CharSequence content = path.getCompilationUnit().getSourceFile().getCharContent(true);
            return content == null ? null : content.toString();
        } catch (IOException | RuntimeException e) {
            note(DiagnosticId.VERBOSE_SOURCE_UNREADABLE,
                    "could not read source for ADR-042 digest (" + element.getSimpleName() + "): " + e);
            return null;
        }
    }

    private void writeMetadata(String entityName, Object metadata) throws IOException {
        String jsonFileName = METADATA_DIR + "/" + entityName + ".json";

        FileObject resource = filer.createResource(
                StandardLocation.CLASS_OUTPUT,
                "",
                jsonFileName
        );

        try (OutputStream out = resource.openOutputStream()) {
            objectMapper.writeValue(out, metadata);
        }
    }

    private String getPackageName(TypeElement element) {
        return processingEnv.getElementUtils()
                .getPackageOf(element)
                .getQualifiedName()
                .toString();
    }

    static ObjectMapper createObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.setSerializerFactory(
                mapper.getSerializerFactory().withSerializerModifier(new RecordPropertyOrder()));
        mapper.enable(SerializationFeature.INDENT_OUTPUT);
        mapper.setDefaultPrettyPrinter(new DefaultPrettyPrinter()
                .withObjectIndenter(new DefaultIndenter("  ", "\n")));
        return mapper;
    }

    /**
     * Emits a NOTE diagnostic, but only when {@code -Aexeris.verbose=true}
     * is set. Per-entity progress chatter pollutes downstream build output
     * (one line per processed entity is amplified by IDE incremental builds)
     * — opt-in keeps the default build clean while preserving the trail when
     * users need to debug processor behaviour.
     */
    private void note(DiagnosticId id, String message) {
        if (verbose) {
            print(Diagnostic.Kind.NOTE, id, message, null, null);
        }
    }

    private void error(DiagnosticId id, String message, Element element) {
        print(Diagnostic.Kind.ERROR, id, message, element, null);
    }

    private void error(DiagnosticId id, String message, Element element, AnnotationMirror mirror) {
        print(Diagnostic.Kind.ERROR, id, message, element, mirror);
    }

    private void warning(DiagnosticId id, String message, Element element) {
        print(Diagnostic.Kind.WARNING, id, message, element, null);
    }

    private void warning(DiagnosticId id, String message, Element element, AnnotationMirror mirror) {
        print(Diagnostic.Kind.WARNING, id, message, element, mirror);
    }

    /**
     * Surface a processing failure to the user. Always includes
     * {@code e.toString()} (class + message) rather than {@code e.getMessage()}
     * — many JDK exceptions return {@code null} from {@code getMessage()},
     * which would have produced "Failed to process …: null" with no signal
     * about what actually went wrong. Under {@code -Aexeris.verbose=true},
     * also dumps the stack trace.
     */
    private void reportProcessingFailure(DiagnosticId id, Element element, String prefix, Exception e) {
        StringBuilder message = new StringBuilder(prefix)
                .append(": ")
                .append(e);
        if (verbose) {
            message.append(System.lineSeparator());
            for (StackTraceElement frame : e.getStackTrace()) {
                message.append("    at ").append(frame).append(System.lineSeparator());
            }
        }
        error(id, message.toString(), element);
    }

    /**
     * The only call to {@link Messager#printMessage}. Every diagnostic reaches it through a helper
     * whose {@link DiagnosticId} parameter is required, so a diagnostic without a stable
     * identifier does not compile; {@link DiagnosticId#format} puts the identifier in its fixed
     * position.
     */
    private void print(Diagnostic.Kind kind, DiagnosticId id, String message,
                       Element element, AnnotationMirror mirror) {
        String text = id.format(message);
        if (element == null) {
            messager.printMessage(kind, text);
        } else if (mirror == null) {
            messager.printMessage(kind, text, element);
        } else {
            messager.printMessage(kind, text, element, mirror);
        }
    }
}

