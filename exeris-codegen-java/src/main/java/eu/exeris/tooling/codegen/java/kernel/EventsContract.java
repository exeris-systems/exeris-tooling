package eu.exeris.tooling.codegen.java.kernel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.java.kernel.KernelEventGenerator.PayloadComponent;
import eu.exeris.tooling.codegen.java.openapi.TypeMapper;
import eu.exeris.tooling.codegen.java.support.DataScopeSupport;
import eu.exeris.tooling.codegen.java.support.KernelEventSupport;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The content of a contract's {@code events.json}: for every {@code @DomainEvent} of every entity,
 * the name, ordinal and topic the event travels under and the schema of its payload.
 *
 * <p>The ordinal, the name and the payload components come from the functions the publisher is
 * generated from, so the file states what the publisher sends. A sensitive field is never listed,
 * because the publisher's payload record has no component for it.
 *
 * @since 0.12
 */
public final class EventsContract {

    /** The {@code schemaVersion} of the file; a member added at any level does not change it. */
    public static final int SCHEMA_VERSION = 1;

    /** The content type every payload is encoded with. */
    public static final String CONTENT_TYPE = "application/json";

    /**
     * Whether the publisher's {@code EventTypeSpec} is persistent and ordered. The publisher
     * registers {@code EventTypeSpec.ofPersistent}, which sets both.
     */
    private static final boolean PERSISTENT = true;
    private static final boolean ORDERED = true;

    private EventsContract() {
    }

    /**
     * Builds the document.
     *
     * @param mapper  creates the nodes
     * @param domains the entities of the contract, in any order
     * @return the document, or empty when no entity declares an event
     */
    public static Optional<ObjectNode> build(ObjectMapper mapper, List<DomainMetadata> domains) {
        List<DomainMetadata> withEvents = new ArrayList<>();
        for (DomainMetadata domain : domains) {
            if (domain.hasEvents()) {
                withEvents.add(domain);
            }
        }
        if (withEvents.isEmpty()) {
            return Optional.empty();
        }
        withEvents.sort(Comparator.comparing(EventsContract::qualifiedName));

        ObjectNode root = mapper.createObjectNode();
        root.put("schemaVersion", SCHEMA_VERSION);
        ArrayNode events = root.putArray("events");
        for (DomainMetadata domain : withEvents) {
            KernelEventSupport.assertDistinctEventNames(domain);
            List<DomainEventMetadata> sorted = new ArrayList<>(domain.events());
            sorted.sort(Comparator.comparing(e -> KernelEventSupport.eventName(e, domain.entityName())));
            for (DomainEventMetadata event : sorted) {
                events.add(entry(mapper, domain, event));
            }
        }
        return Optional.of(root);
    }

    private static ObjectNode entry(ObjectMapper mapper, DomainMetadata domain, DomainEventMetadata event) {
        String name = KernelEventSupport.eventName(event, domain.entityName());
        String topic = KernelEventSupport.declaredTopic(event);
        ObjectNode node = mapper.createObjectNode();
        node.put("entity", qualifiedName(domain));
        node.put("name", name);
        node.put("ordinal", KernelEventSupport.ordinal(domain.entityName(), name));
        node.put("persistent", PERSISTENT);
        node.put("ordered", ORDERED);
        node.put("topic", topic == null ? name : topic);
        node.put("contentType", CONTENT_TYPE);
        ArrayNode payload = node.putArray("payload");
        for (PayloadComponent component : KernelEventGenerator.payloadComponents(event, domain)) {
            ObjectNode element = payload.addObject();
            element.put("name", component.name());
            element.put("type", TypeMapper.toOpenApiType(component.javaType()));
            String format = TypeMapper.toOpenApiFormat(component.javaType());
            if (format != null) {
                element.put("format", format);
            }
        }
        node.put("dataScope", domain.effectiveDataScope().name());
        DataScopeSupport.ownerFieldName(domain).ifPresent(owner -> node.put("ownerField", owner));
        return node;
    }

    private static String qualifiedName(DomainMetadata domain) {
        String packageName = domain.packageName();
        return packageName == null || packageName.isEmpty()
                ? domain.entityName()
                : packageName + "." + domain.entityName();
    }
}
