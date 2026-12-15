package eu.exeris.tooling.codegen.java.support;

import com.fasterxml.jackson.databind.JsonNode;
import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;
import eu.exeris.tooling.codegen.java.openapi.TypeMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Reads the events a consumer lists out of a peer's {@code events.json} and turns them into
 * subscribers (ADR-115 obligations 3, 5 and 7).
 *
 * <p>A listed name selects every entry of the file with that name. A selected entry must carry the
 * members a subscriber is generated from; one that does not is refused. An entry that is not
 * selected is read only for the members the ordinal check needs, and is skipped when it lacks one.
 *
 * <p>A payload element is typed from the field of the same name in the peer's entity file. An
 * element that names no field, or whose {@code type} or {@code format} differs from what the field
 * maps to, is left out of the record: the consumer cannot give it a type the producer would
 * recognise.
 *
 * @since 0.12
 */
public final class PeerEvents {

    private static final String ENTITY = "entity";
    private static final String TOPIC = "topic";
    private static final String ORDINAL = "ordinal";
    private static final String PERSISTENT = "persistent";
    private static final String ORDERED = "ordered";
    private static final String DATA_SCOPE = "dataScope";

    private PeerEvents() {
    }

    /**
     * One element of an event's payload, as {@code events.json} records it.
     *
     * @param name   the component name
     * @param type   the OpenAPI type
     * @param format the OpenAPI format, or {@code null} when there is none
     */
    public record Element(String name, String type, String format) {

        /**
         * The element as the subscriber's Javadoc lists it.
         *
         * @return the name, then its type and format
         */
        public String describe() {
            return name + " (" + type + (format == null ? "" : ", " + format) + ")";
        }
    }

    /**
     * One event the producer registers.
     *
     * @param entity     the qualified name of the producer's entity
     * @param name       the event name
     * @param ordinal    the ordinal it travels under
     * @param persistent the spec's {@code persistent} flag
     * @param ordered    the spec's {@code ordered} flag
     * @param topic      the topic, never blank
     * @param dataScope  the entity's data scope
     * @param ownerField the field carrying the owning tenant, or {@code null} when none is recorded
     * @param payload    the payload elements, in component order
     */
    public record Entry(String entity, String name, int ordinal, boolean persistent, boolean ordered,
                        String topic, DataScope dataScope, String ownerField, List<Element> payload) {
    }

    /**
     * The members of an event the ordinal check compares.
     *
     * @param entity     the qualified name of the producer's entity
     * @param name       the event name
     * @param ordinal    the ordinal
     * @param persistent the spec's {@code persistent} flag
     * @param ordered    the spec's {@code ordered} flag
     * @param topic      the topic
     */
    public record Spec(String entity, String name, int ordinal, boolean persistent, boolean ordered,
                       String topic) {
    }

    /**
     * Whether a name can be the stem of a method name and a constant.
     *
     * @param name an event name
     * @return {@code true} for a non-empty Java identifier
     */
    static boolean isIdentifier(String name) {
        return !name.isEmpty() && Character.isJavaIdentifierStart(name.codePointAt(0))
                && name.codePoints().skip(1).allMatch(Character::isJavaIdentifierPart);
    }

    /**
     * The entries the consumer lists.
     *
     * @param contract the peer's contract
     * @return every entry whose name is listed, sorted by entity and name; empty when none is listed
     * @throws PeerContractException when a selected entry lacks a member a subscriber needs
     */
    public static List<Entry> selected(PeerContract contract) {
        if (contract.listed().isEmpty() || contract.events() == null) {
            return List.of();
        }
        Set<String> listed = Set.copyOf(contract.listed());
        List<Entry> entries = new ArrayList<>();
        for (JsonNode node : contract.events().path("events")) {
            String name = text(node.path("name"));
            if (name != null && listed.contains(name)) {
                entries.add(entry(contract.name(), node, name));
            }
        }
        entries.sort(Comparator.comparing(Entry::entity).thenComparing(Entry::name));
        return List.copyOf(entries);
    }

    /**
     * The events of the peer that are not listed and share a topic with a listed one, which the
     * binding consumes all the same.
     *
     * @param contract the peer's contract
     * @param selected the entries {@link #selected} returned
     * @return their specifications, sorted by entity and name
     */
    public static List<Spec> sharingTopic(PeerContract contract, List<Entry> selected) {
        if (selected.isEmpty()) {
            return List.of();
        }
        Set<String> topics = new java.util.HashSet<>();
        selected.forEach(e -> topics.add(e.topic()));
        Set<String> listed = Set.copyOf(contract.listed());
        List<Spec> specs = new ArrayList<>();
        for (JsonNode node : contract.events().path("events")) {
            String name = text(node.path("name"));
            String entity = text(node.path(ENTITY));
            String topic = text(node.path(TOPIC));
            if (name == null || entity == null || topic == null || listed.contains(name)
                    || !topics.contains(topic) || !node.path(ORDINAL).isInt()
                    || !node.path(PERSISTENT).isBoolean() || !node.path(ORDERED).isBoolean()) {
                continue;
            }
            specs.add(new Spec(entity, name, node.path(ORDINAL).intValue(), node.path(PERSISTENT).booleanValue(),
                    node.path(ORDERED).booleanValue(), topic));
        }
        specs.sort(Comparator.comparing(Spec::entity).thenComparing(Spec::name));
        return List.copyOf(specs);
    }

    /**
     * The specification a selected entry registers.
     *
     * @param entry the entry
     * @return its specification
     */
    public static Spec spec(Entry entry) {
        return new Spec(entry.entity(), entry.name(), entry.ordinal(), entry.persistent(), entry.ordered(),
                entry.topic());
    }

    /**
     * Builds the subscribers of a peer: one per peer entity with at least one listed event.
     *
     * @param contract the peer's contract
     * @param entities the peer's entities, bound to the source model
     * @return the subscribers, sorted by the entity's qualified name
     * @throws PeerContractException when a listed entry is incomplete, names an entity the contract
     *                               does not publish, or disagrees with another entry of its entity
     */
    public static List<PeerEventSubscriber> subscribers(PeerContract contract, List<DomainMetadata> entities) {
        List<Entry> selected = selected(contract);
        if (selected.isEmpty()) {
            return List.of();
        }
        Map<String, DomainMetadata> byQualified = new HashMap<>();
        entities.forEach(e -> byQualified.put(PeerModel.qualifiedName(e), e));
        Map<String, List<Entry>> byEntity = new LinkedHashMap<>();
        for (Entry entry : selected) {
            byEntity.computeIfAbsent(entry.entity(), k -> new ArrayList<>()).add(entry);
        }
        List<PeerEventSubscriber> subscribers = new ArrayList<>();
        for (Map.Entry<String, List<Entry>> group : byEntity.entrySet()) {
            DomainMetadata entity = byQualified.get(group.getKey());
            Entry first = group.getValue().getFirst();
            if (entity == null) {
                throw new PeerContractException(contract.name(), "event '" + first.name() + "' belongs to entity "
                        + group.getKey() + ", which the contract does not publish");
            }
            for (Entry entry : group.getValue()) {
                if (entry.dataScope() != first.dataScope() || !Objects.equals(entry.ownerField(), first.ownerField())) {
                    throw new PeerContractException(contract.name(), "events '" + first.name() + "' and '"
                            + entry.name() + "' of entity " + group.getKey() + " disagree on the data scope or the "
                            + "owner field; one subscriber serves one entity");
                }
            }
            List<PeerEventSubscriber.Event> events = new ArrayList<>();
            for (Entry entry : group.getValue()) {
                events.add(event(entity, entry));
            }
            subscribers.add(new PeerEventSubscriber(entity, first.dataScope(), first.ownerField(),
                    List.copyOf(events)));
        }
        return List.copyOf(subscribers);
    }

    private static PeerEventSubscriber.Event event(DomainMetadata entity, Entry entry) {
        Map<String, FieldMetadata> fields = new HashMap<>();
        if (entity.fields() != null) {
            entity.fields().forEach(f -> fields.putIfAbsent(f.name(), f));
        }
        List<PeerEventSubscriber.Component> components = new ArrayList<>();
        List<Element> leftOut = new ArrayList<>();
        for (Element element : entry.payload()) {
            FieldMetadata field = fields.get(element.name());
            if (field != null && field.type() != null
                    && element.type().equals(TypeMapper.toOpenApiType(field.type()))
                    && Objects.equals(element.format(), TypeMapper.toOpenApiFormat(field.type()))) {
                components.add(new PeerEventSubscriber.Component(element, field));
            } else {
                leftOut.add(element);
            }
        }
        return new PeerEventSubscriber.Event(entry, List.copyOf(components), List.copyOf(leftOut));
    }

    private static Entry entry(String peer, JsonNode node, String name) {
        if (!isIdentifier(name)) {
            throw new PeerContractException(peer, "event '" + name + "' is not a Java identifier, and the "
                    + "subscriber's method is named after it");
        }
        String entity = required(peer, name, ENTITY, text(node.path(ENTITY)));
        String topic = required(peer, name, TOPIC, text(node.path(TOPIC)));
        int ordinal = integer(peer, name, node.path(ORDINAL));
        boolean persistent = bool(peer, name, PERSISTENT, node.path(PERSISTENT));
        boolean ordered = bool(peer, name, ORDERED, node.path(ORDERED));
        DataScope scope;
        try {
            scope = DataScope.valueOf(required(peer, name, DATA_SCOPE, text(node.path(DATA_SCOPE))));
        } catch (IllegalArgumentException e) {
            throw new PeerContractException(peer, "event '" + name + "' declares dataScope '"
                    + node.path(DATA_SCOPE).asText() + "', which is not GLOBAL, TENANT or UNIVERSE", e);
        }
        if (!node.path("payload").isArray()) {
            throw new PeerContractException(peer, "event '" + name + "' carries no 'payload' array");
        }
        List<Element> payload = new ArrayList<>();
        for (JsonNode element : node.path("payload")) {
            String elementName = text(element.path("name"));
            String type = text(element.path("type"));
            if (elementName == null || type == null) {
                throw new PeerContractException(peer, "a payload element of event '" + name
                        + "' has no name or no type");
            }
            payload.add(new Element(elementName, type, text(element.path("format"))));
        }
        return new Entry(entity, name, ordinal, persistent, ordered, topic, scope, text(node.path("ownerField")),
                List.copyOf(payload));
    }

    private static String required(String peer, String event, String member, String value) {
        if (value == null) {
            throw new PeerContractException(peer, "event '" + event + "' carries no '" + member + "'");
        }
        return value;
    }

    private static int integer(String peer, String event, JsonNode node) {
        if (!node.isInt()) {
            throw new PeerContractException(peer, "event '" + event + "' carries no integer 'ordinal'");
        }
        return node.intValue();
    }

    private static boolean bool(String peer, String event, String member, JsonNode node) {
        if (!node.isBoolean()) {
            throw new PeerContractException(peer, "event '" + event + "' carries no boolean '" + member + "'");
        }
        return node.booleanValue();
    }

    private static String text(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank() ? node.asText() : null;
    }
}
