package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.SagaMetadata;
import eu.exeris.sdk.sourcemodel.ast.SagaMetadata.TriggerType;
import eu.exeris.tooling.codegen.java.support.KernelEventSupport;
import eu.exeris.tooling.diagnostics.DiagnosticId;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * What a saga's trigger asks of the generated application (ADR-113).
 *
 * <p>{@code MANUAL} and an absent trigger ask for nothing, so a saga that declares neither
 * emits no trigger members. {@code EVENT} subscribes the flow to one
 * event of the build, {@code API} serves a start route on the entity that hosts the saga, and
 * {@code SCHEDULED} is refused.
 *
 * @since 0.12
 */
public final class SagaTriggers {

    /** The route of the entity's saga start, relative to the entity's path. */
    public static final String ROUTE_SUFFIX = "/{id}/saga";

    private static final String CORRELATION_SEED_PREFIX = "exeris-saga:";

    /** Bits 12-15 of the most significant half: the version nibble of a UUID. */
    private static final long VERSION_NIBBLE = 0xF000L;

    /** Bits 62-63 of the least significant half: the variant of a UUID. */
    private static final long VARIANT_BITS = 0xC000_0000_0000_0000L;

    private SagaTriggers() {
        // static helpers only
    }

    /** The trigger the saga declares, or {@code null} when it declares none or {@code MANUAL}. */
    static SagaMetadata.SagaTrigger started(DomainMetadata metadata) {
        if (!metadata.isSaga() || metadata.sagaMetadata() == null) {
            return null;
        }
        SagaMetadata.SagaTrigger trigger = metadata.sagaMetadata().trigger();
        return trigger == null || trigger.type() == null || trigger.type() == TriggerType.MANUAL
                ? null : trigger;
    }

    /** Whether the saga is started by an event of the build. */
    static boolean isEvent(DomainMetadata metadata) {
        SagaMetadata.SagaTrigger trigger = started(metadata);
        return trigger != null && trigger.type() == TriggerType.EVENT;
    }

    /**
     * Whether the entity serves a start route for its saga.
     *
     * @param metadata the entity
     * @return {@code true} for a saga with an {@code API} trigger on an entity that has an HTTP
     *         surface; an entity with {@code restApi = false} has no handler to serve the route
     */
    public static boolean isApi(DomainMetadata metadata) {
        SagaMetadata.SagaTrigger trigger = started(metadata);
        return trigger != null && trigger.type() == TriggerType.API && metadata.restApi();
    }

    /**
     * Refuses the saga triggers the generated application cannot serve, before anything is
     * written.
     *
     * @param domains every entity of the build
     * @throws SagaTriggerException ({@code EXT-PROC-1036}) for a {@code SCHEDULED} trigger, and
     *         ({@code EXT-PROC-1038}) for an {@code EVENT} trigger whose source or topic is not
     *         carried by exactly one {@code @DomainEvent} of the build
     */
    public static void require(List<DomainMetadata> domains) {
        for (DomainMetadata domain : domains) {
            refuseScheduled(domain);
            if (isEvent(domain)) {
                eventType(domain, domains);
            }
        }
    }

    /** Refuses a {@code SCHEDULED} trigger: a scheduled start runs with no principal bound. */
    static void refuseScheduled(DomainMetadata metadata) {
        if (metadata.isSaga() && metadata.sagaMetadata() != null
                && metadata.sagaMetadata().trigger() != null
                && metadata.sagaMetadata().trigger().type() == TriggerType.SCHEDULED) {
            throw new SagaTriggerException(DiagnosticId.SAGA_TRIGGER_SCHEDULED_REFUSED,
                    "The saga '" + metadata.entityName() + "' declares a SCHEDULED trigger, which is "
                            + "refused: a scheduled start runs with no principal bound, and the kernel "
                            + "issues no service principal at 1.0 (kernel ADR-057 Amendment A1). Start "
                            + "the saga from application code (MANUAL), from an event (EVENT) or from "
                            + "a request (API).");
        }
    }

    /**
     * The event type name an {@code EVENT} saga subscribes to. A trigger that names a source
     * resolves it: reduced to a simple name, normalised as {@link KernelEventSupport#eventName}
     * does, and matched against the event type name of every {@code @DomainEvent} of the build; its
     * topic is not read. A trigger that names none resolves by its topic: the one
     * {@code @DomainEvent} of the build whose topic equals it as an exact string.
     *
     * @param saga  the entity whose saga declares the trigger
     * @param build every entity of the build
     * @return the event type name the generated publisher registers
     * @throws SagaTriggerException ({@code EXT-PROC-1038}) when the trigger names no source and no
     *         topic, or its source or topic matches no event, or more than one
     */
    static String eventType(DomainMetadata saga, List<DomainMetadata> build) {
        SagaMetadata.SagaTrigger trigger = started(saga);
        if (trigger == null) {
            throw new IllegalArgumentException("The saga '" + saga.entityName()
                    + "' declares no trigger, so it subscribes to no event.");
        }
        String source = trigger.source();
        boolean bySource = source != null && !source.isBlank();
        String topic = trigger.topic();
        if (!bySource && (topic == null || topic.isBlank())) {
            throw new SagaTriggerException(DiagnosticId.SAGA_TRIGGER_EVENT_SOURCE_UNRESOLVED,
                    "An EVENT trigger on the saga '" + saga.entityName() + "' names no event: set "
                            + "source, sourceName or topic to a @DomainEvent declared in this build.");
        }
        List<String> matches = matchingEvents(bySource ? normalised(source) : topic, bySource, build);
        String subject = "The EVENT trigger of the saga '" + saga.entityName() + "' ";
        if (matches.isEmpty()) {
            throw new SagaTriggerException(DiagnosticId.SAGA_TRIGGER_EVENT_SOURCE_UNRESOLVED,
                    subject + (bySource ? "names " + source : "names the topic " + topic)
                            + ", and no @DomainEvent in this build has that "
                            + (bySource ? "type name" : "topic")
                            + "; an event of another service is not a trigger before W6.");
        }
        if (matches.size() > 1) {
            throw new SagaTriggerException(DiagnosticId.SAGA_TRIGGER_EVENT_SOURCE_UNRESOLVED,
                    bySource
                            ? subject + "names " + source + ", which matches " + String.join(" and ", matches)
                                    + "; name it by sourceName."
                            : subject + "names the topic " + topic + ", which is carried by "
                                    + String.join(" and ", matches) + "; name the event by sourceName.");
        }
        String resolved = matches.getFirst();
        return resolved.substring(resolved.indexOf('.') + 1);
    }

    /**
     * The {@code Entity.eventName} of every {@code @DomainEvent} of the build whose event type name
     * (when {@code bySource}) or topic equals {@code wanted}.
     */
    private static List<String> matchingEvents(String wanted, boolean bySource, List<DomainMetadata> build) {
        List<String> matches = new ArrayList<>();
        for (DomainMetadata domain : build) {
            for (DomainEventMetadata event : domain.events()) {
                String name = KernelEventSupport.eventName(event, domain.entityName());
                if (wanted.equals(bySource ? name : event.topic())) {
                    matches.add(domain.entityName() + "." + name);
                }
            }
        }
        return matches;
    }

    private static String normalised(String source) {
        String simple = source.substring(source.lastIndexOf('.') + 1);
        return simple.endsWith("Event") ? simple : simple + "Event";
    }

    /**
     * The mask a definition's instance ids carry: the name-based UUID of the definition, without
     * the bits that make a UUID a version-3 one, so that XOR with an aggregate's id leaves the
     * aggregate's own version and variant bits untouched. The definition name alone is hashed, so
     * an instance keeps its id across a version migration.
     *
     * @param definitionName the emitted {@code DEFINITION_NAME}
     * @return the two halves, most significant first
     */
    static long[] mask(String definitionName) {
        UUID seed = UUID.nameUUIDFromBytes(
                (CORRELATION_SEED_PREFIX + definitionName).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new long[] {
                seed.getMostSignificantBits() & ~VERSION_NIBBLE,
                seed.getLeastSignificantBits() & ~VARIANT_BITS};
    }
}
