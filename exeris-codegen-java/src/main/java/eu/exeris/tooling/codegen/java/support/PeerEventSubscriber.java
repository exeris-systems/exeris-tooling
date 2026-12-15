package eu.exeris.tooling.codegen.java.support;

import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;

import java.util.List;

/**
 * One generated subscriber of a peer: the events of one peer entity that the consumer lists, as the
 * peer's {@code events.json} records them (ADR-115 obligations 5 to 12).
 *
 * @param entity    the peer entity the events belong to
 * @param dataScope the entity's data scope as the entries record it
 * @param ownerField the field that carries the owning tenant, or {@code null} for a {@code GLOBAL} entity
 * @param events    the listed events, in the order the file carries them
 * @since 0.12
 */
public record PeerEventSubscriber(DomainMetadata entity, DataScope dataScope, String ownerField,
                                  List<Event> events) {

    /** The suffix of the subscriber's class name, after the entity's simple name. */
    public static final String SUFFIX = "EventSubscriber";

    /**
     * Whether the subscription is made once per isolation key, inside a bound storage context.
     *
     * @return {@code true} for {@code TENANT} and {@code UNIVERSE}
     */
    public boolean scoped() {
        return dataScope != DataScope.GLOBAL;
    }

    /**
     * The simple name of the generated class.
     *
     * @return the entity's simple name and {@value #SUFFIX}
     */
    public String className() {
        return entity.entityName() + SUFFIX;
    }

    /**
     * Whether any listed event decodes a payload, and so needs a codec registry.
     *
     * @return {@code true} when a listed event has a payload record
     */
    public boolean needsCodec() {
        return events.stream().anyMatch(Event::hasRecord);
    }

    /**
     * One listed event.
     *
     * @param entry      the recorded specification
     * @param components the payload elements the consumer can type, in element order
     * @param leftOut    the payload elements it cannot type, in element order
     */
    public record Event(PeerEvents.Entry entry, List<Component> components, List<PeerEvents.Element> leftOut) {

        /**
         * Whether the event has a payload record.
         *
         * @return {@code true} when at least one element is typed
         */
        public boolean hasRecord() {
            return !components.isEmpty();
        }
    }

    /**
     * A typed component of a payload record.
     *
     * @param element the recorded element
     * @param field   the field of the peer entity of the same name, which gives the component its type
     */
    public record Component(PeerEvents.Element element, FieldMetadata field) {
    }
}
