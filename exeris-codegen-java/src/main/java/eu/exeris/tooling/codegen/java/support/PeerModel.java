package eu.exeris.tooling.codegen.java.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.EnumMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.tooling.codegen.core.DomainMetadataDefaults;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A peer's contract bound to the source model: the entities and enums the Java peer types and the
 * peer client are generated from, and which of the entities get a type.
 *
 * <p>An entity is bound the way the local pipeline binds one: each field's {@code enumType} is set
 * to the enum it resolves to ({@link EnumTypes#resolveInto}), and an absent {@code restApi}
 * reads as {@code true} (applied by the contract reader).
 *
 * <p>A standalone saga of the contract is not an entity and is left out: it has no type and no
 * client (ADR-113 Amendment 2).
 *
 * <p>Every entity that serves an HTTP API ({@code restApi = true}) gets a type and a client. An
 * entity with {@code restApi = false} gets a type only when an entity that has a type refers to it
 * from a field, and so on transitively (ADR-048 Amendment 3, section 14). Every enum gets a type.
 * The simple name of a type is its entity or enum name, and the client of a served entity is
 * {@code <Entity>Client} in the same package, so two entities, an entity and an enum, or a type and
 * a client that share a simple name in the files that are emitted are refused.
 *
 * <p>A peer event subscriber is a reference too (ADR-048 Amendment 4): an entity named by a component
 * of a subscriber's payload record gets a type whatever its {@code restApi}, and the subscriber's
 * class name, {@code <Entity>EventSubscriber}, takes part in the simple-name check.
 *
 * @param peer     the consumer-declared peer name
 * @param entities every entity of the contract, sorted by qualified name
 * @param enums    every enum of the contract, sorted by qualified name
 * @param typed    the entities that get a type, in {@code entities} order
 * @param subscribers the subscribers of the events the consumer lists, sorted by entity
 * @since 0.12
 */
public record PeerModel(String peer, List<DomainMetadata> entities, List<EnumMetadata> enums,
                        List<DomainMetadata> typed, List<PeerEventSubscriber> subscribers) {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    /**
     * Binds a contract.
     *
     * @param contract the peer's contract as read
     * @return the bound model
     * @throws PeerContractException when a file does not bind to the source model, or two emitted
     *                               types share a simple name
     */
    public static PeerModel of(PeerContract contract) {
        String peer = contract.name();
        List<EnumMetadata> enums = new ArrayList<>();
        for (PeerContract.File file : contract.enums()) {
            enums.add(bind(peer, file, EnumMetadata.class));
        }
        List<EnumMetadata> sortedEnums = EnumTypes.sorted(enums);

        List<DomainMetadata> entities = new ArrayList<>();
        for (PeerContract.File file : contract.entities()) {
            if (DomainMetadataDefaults.isStandaloneSaga(file.metadata())) {
                continue;
            }
            JsonNode tree = file.metadata().deepCopy();
            EnumTypes.resolveInto(tree, sortedEnums);
            DomainMetadata domain = bind(peer, tree, file.fileName(), DomainMetadata.class);
            entities.add(domain);
        }
        entities.sort(Comparator.comparing(PeerModel::qualifiedName));

        List<PeerEventSubscriber> subscribers = PeerEvents.subscribers(contract, entities);
        List<DomainMetadata> typed = typed(entities, subscribers);
        PeerModel model = new PeerModel(peer, List.copyOf(entities), List.copyOf(sortedEnums), List.copyOf(typed),
                subscribers);
        requireDistinctNames(model);
        return model;
    }

    /**
     * The entities that serve an HTTP API.
     *
     * @return those with {@code restApi = true}, in the model's order
     */
    public List<DomainMetadata> served() {
        return entities.stream().filter(DomainMetadata::restApi).toList();
    }

    /**
     * The qualified name of an entity.
     *
     * @param domain the entity
     * @return its package and name, or its name alone in the default package
     */
    public static String qualifiedName(DomainMetadata domain) {
        String pkg = domain.packageName();
        return pkg == null || pkg.isEmpty() ? domain.entityName() : pkg + "." + domain.entityName();
    }

    /**
     * The entities a peer's generated types must include: every served entity and each entity
     * reachable from one through the types its fields mention.
     *
     * @param entities    every entity of the peer, in the model's order
     * @param subscribers the peer's event subscribers, whose payload components are references
     * @return the reachable entities, in the model's order
     */
    private static List<DomainMetadata> typed(List<DomainMetadata> entities,
            List<PeerEventSubscriber> subscribers) {
        Map<String, DomainMetadata> byQualified = new HashMap<>();
        Map<String, List<DomainMetadata>> bySimple = new HashMap<>();
        for (DomainMetadata entity : entities) {
            byQualified.put(qualifiedName(entity), entity);
            bySimple.computeIfAbsent(entity.entityName(), k -> new ArrayList<>()).add(entity);
        }
        Set<DomainMetadata> included = new LinkedHashSet<>();
        entities.stream().filter(DomainMetadata::restApi).forEach(included::add);
        subscribers.stream()
                .flatMap(subscriber -> subscriber.events().stream())
                .flatMap(event -> event.components().stream())
                .flatMap(component -> TypeNames.mentioned(component.field().type()).stream())
                .map(name -> resolveMentioned(name, byQualified, bySimple))
                .filter(Objects::nonNull)
                .forEach(included::add);
        List<DomainMetadata> pending = new ArrayList<>(included);
        while (!pending.isEmpty()) {
            DomainMetadata next = pending.remove(pending.size() - 1);
            for (DomainMetadata target : referencedBy(next, byQualified, bySimple)) {
                if (included.add(target)) {
                    pending.add(target);
                }
            }
        }
        return entities.stream().filter(included::contains).toList();
    }

    /**
     * The entities the fields of one entity mention by type.
     *
     * @param entity      the entity whose fields are read
     * @param byQualified every entity of the peer by qualified name
     * @param bySimple    every entity of the peer by simple name
     * @return the mentioned entities that resolve, in field order
     */
    private static List<DomainMetadata> referencedBy(DomainMetadata entity,
            Map<String, DomainMetadata> byQualified, Map<String, List<DomainMetadata>> bySimple) {
        List<DomainMetadata> targets = new ArrayList<>();
        if (entity.fields() == null) {
            return targets;
        }
        for (FieldMetadata field : entity.fields()) {
            for (String name : TypeNames.mentioned(field.type())) {
                DomainMetadata target = resolveMentioned(name, byQualified, bySimple);
                if (target != null) {
                    targets.add(target);
                }
            }
        }
        return targets;
    }

    /**
     * The entity a type name denotes: the one with that qualified name, else the only one with
     * that simple name.
     *
     * @param name        a type name as a field mentions it
     * @param byQualified every entity of the peer by qualified name
     * @param bySimple    every entity of the peer by simple name
     * @return the entity, or {@code null} when none or several match
     */
    private static DomainMetadata resolveMentioned(String name, Map<String, DomainMetadata> byQualified,
            Map<String, List<DomainMetadata>> bySimple) {
        DomainMetadata target = byQualified.get(name);
        if (target != null) {
            return target;
        }
        List<DomainMetadata> candidates = bySimple.get(name);
        return candidates != null && candidates.size() == 1 ? candidates.get(0) : null;
    }

    private static void requireDistinctNames(PeerModel model) {
        Map<String, String> seen = new HashMap<>();
        for (DomainMetadata entity : model.typed()) {
            claim(model.peer(), seen, entity.entityName(), qualifiedName(entity));
        }
        for (EnumMetadata e : model.enums()) {
            claim(model.peer(), seen, e.name(), e.qualifiedName());
        }
        for (DomainMetadata entity : model.served()) {
            claim(model.peer(), seen, entity.entityName() + "Client", qualifiedName(entity) + "Client");
        }
        for (PeerEventSubscriber subscriber : model.subscribers()) {
            claim(model.peer(), seen, subscriber.className(),
                    qualifiedName(subscriber.entity()) + PeerEventSubscriber.SUFFIX);
        }
    }

    private static void claim(String peer, Map<String, String> seen, String simple, String qualified) {
        String first = seen.putIfAbsent(simple, qualified);
        if (first != null) {
            throw new PeerContractException(peer, "'" + first + "' and '" + qualified + "' are both named '"
                    + simple + "'; its types share one package, so they cannot both be generated");
        }
    }

    private static <T> T bind(String peer, PeerContract.File file, Class<T> type) {
        return bind(peer, file.metadata(), file.fileName(), type);
    }

    private static <T> T bind(String peer, JsonNode tree, String fileName, Class<T> type) {
        try {
            return MAPPER.treeToValue(tree instanceof ObjectNode ? tree : tree.deepCopy(), type);
        } catch (JsonProcessingException e) {
            throw new PeerContractException(peer, fileName + " does not read as " + type.getSimpleName() + ": " + e,
                    e);
        }
    }
}
