package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Per-generator test for {@link KernelEventGenerator} (emits the per-entity
 * {@code *EventPublisher} against Open-Core SPI
 * {@code spi.events.{EventEngine, EventDescriptor, EventPayload,
 * EventTypeSpec}}).
 */
@DisplayName("KernelEventGenerator")
class KernelEventGeneratorTest {

    private KernelGeneratorStrategy strategy;

    @BeforeEach
    void setup() {
        strategy = new KernelGeneratorStrategy();
    }

    @Test
    @DisplayName("The publisher's Javadoc states when an event is published and what the bus promises")
    void publisherJavadocStatesDelivery() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .events(List.of(DomainEventMetadata.simple("OrderCreated")))
                .build();

        String publisher = strategy.generate(metadata).stream()
                .filter(f -> f.artifactType() == ArtifactType.EVENT)
                .findFirst().orElseThrow().content().replaceAll("\\s++\\*\\s++", " ").replaceAll("\\s+", " ");

        assertThat(publisher)
                .contains("An event is published after the write commits, not in its transaction, so a crash "
                        + "between the two loses it.")
                .contains("On a brokered bus a return from {@code publish} means the event was accepted, not "
                        + "acknowledged.")
                .contains("The Kafka binding runs no outbox.")
                .doesNotContain("transactional outbox")
                .doesNotContain("processingGuarantee")
                .doesNotContain("useOutbox");
    }

    @Test
    @DisplayName("Should generate EventPublisher emitting against Open-Core SPI EventEngine")
    void shouldGenerateEventPublisher() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .events(List.of(
                        DomainEventMetadata.simple("OrderCreated"),
                        DomainEventMetadata.withTopic("OrderShipped", "orders.shipped")))
                .build();

        List<GeneratedFile> files = strategy.generate(metadata);

        GeneratedFile publisher = files.stream()
                .filter(f -> f.artifactType() == ArtifactType.EVENT)
                .findFirst()
                .orElseThrow();

        assertThat(publisher.className()).isEqualTo("OrderEventPublisher");
        assertThat(publisher.packageName()).isEqualTo("com.example.event");
        assertThat(publisher.content())
                .contains("import eu.exeris.kernel.spi.events.EventEngine")
                .contains("import eu.exeris.kernel.spi.events.EventDescriptor")
                .contains("import eu.exeris.kernel.spi.events.EventPayload")
                .contains("import eu.exeris.kernel.spi.events.EventTypeSpec")
                // Non-final since T48: the publisher is a RuntimeComponents component, and
                // that seam invites a consumer to override its factory and decorate the
                // default by calling super — which a final class forecloses.
                .contains("public class OrderEventPublisher")
                .doesNotContain("public final class OrderEventPublisher")
                .contains("EventTypeSpec ORDER_CREATED_EVENT")
                .contains("EventTypeSpec ORDER_SHIPPED_EVENT")
                // ADR-050: a declared @DomainEvent.topic lands on the per-type spec
                // via the three-arg factory; an event without a topic keeps the
                // two-arg form (topic = null → "no override").
                .contains("EventTypeSpec.ofPersistent(\"OrderShippedEvent\", "
                        + "1393336469, \"orders.shipped\")")
                .contains("EventTypeSpec.ofPersistent(\"OrderCreatedEvent\", 1195226144)")
                .contains("public OrderEventPublisher(EventEngine eventEngine)")
                // No payload anywhere → nothing to encode, so no registry is held or taken.
                .doesNotContain("EventPayloadCodecRegistry")
                .doesNotContain("KernelProviders")
                .contains("publishOrderCreatedEvent(UUID streamId)")
                .contains("publishOrderShippedEvent(UUID streamId)")
                .contains("eventEngine.bus().publish(descriptor, EventPayload.empty())")
                .contains("private void registerEventTypes()")
                .contains("eventEngine.registry().register(ORDER_CREATED_EVENT)")
                .contains("eventEngine.registry().register(ORDER_SHIPPED_EVENT)");
    }

    @Test
    @DisplayName("A list field is a parameterised component of the payload record, never a raw List")
    void listFieldIsAParameterisedComponent() {
        DomainMetadata metadata = DomainMetadata.builder("Parcel", "com.example.domain")
                .fields(List.of(
                        FieldMetadata.builder("tags", "java.util.List<java.lang.String>").build(),
                        FieldMetadata.builder("refs", "java.util.List<java.util.UUID>").build(),
                        FieldMetadata.builder("states", "java.util.List<com.example.domain.State>").build()))
                .events(List.of(DomainEventMetadata.builder("ParcelTagged")
                        .payloadFields(List.of("tags", "refs", "states")).build()))
                .build();

        String publisher = strategy.generate(metadata).stream()
                .filter(f -> f.artifactType() == ArtifactType.EVENT)
                .findFirst().orElseThrow().content();

        assertThat(publisher)
                .contains("List<String> tags")
                .contains("List<UUID> refs")
                .contains("List<State> states")
                .doesNotContain("List tags")
                .doesNotContain("List refs");
    }

    @Test
    @DisplayName("Event with payloadFields emits a redacted record + ADR-046 codec-resolved publish (EV1)")
    void shouldEmitPayloadRecordAndCodecResolution() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(
                        FieldMetadata.builder("total", "BigDecimal").build(),
                        FieldMetadata.builder("active", "boolean").build(),
                        FieldMetadata.builder("secret", "String").build()))
                .events(List.of(
                        DomainEventMetadata.builder("OrderCreated")
                                .payloadFields(List.of("total", "active", "secret"))
                                .sensitiveFields(List.of("secret"))
                                .build()))
                .build();

        GeneratedFile publisher = strategy.generate(metadata).stream()
                .filter(f -> f.artifactType() == ArtifactType.EVENT)
                .findFirst()
                .orElseThrow();

        assertThat(publisher.content())
                // Redacted payload record — `total` + `active` kept, `secret`
                // (sensitive) dropped: neither its component nor its getter is emitted.
                .contains("record OrderCreatedEventPayload(BigDecimal total, boolean active)")
                .doesNotContain("String secret")
                .doesNotContain("entity.getSecret()")
                // publish takes the entity and builds the record from its getters;
                // the boolean field uses the `isX()` accessor (B3), not `getX()`.
                .contains("publishOrderCreatedEvent(UUID streamId, Order entity)")
                .contains("new OrderCreatedEventPayload(entity.getTotal(), entity.isActive())")
                // ADR-046 "site B" — resolve the codec from the registry captured at
                // construction, never from the provider slot per publish: a
                // publish runs on the request thread, where the kernel binds no registry.
                .contains("private final EventPayloadCodecRegistry codecRegistry;")
                .contains("public OrderEventPublisher(EventEngine eventEngine, "
                        + "EventPayloadCodecRegistry codecRegistry)")
                .contains("this.codecRegistry = codecRegistry;")
                .contains("private EventPayload encodePayload(")
                .contains("if (codecRegistry == null)")
                .contains("EventPayloadCodec codec = codecRegistry.resolve(payloadType, EventCodecContext.JSON)")
                // The one-argument constructor captures at construction too.
                .contains("public OrderEventPublisher(EventEngine eventEngine) {\n"
                        + "        this(eventEngine, KernelProviders.eventPayloadCodecRegistry().orElse(null));")
                .doesNotContain("private static EventPayload encodePayload(")
                .doesNotContain("Optional<EventPayloadCodecRegistry> registry")
                .contains("codec.encode(payload, EventCodecContext.json(")
                // Fallback to empty payload + producer-side codec-resolution JFR.
                .contains("return EventPayload.empty()")
                .contains("class CodecUnresolvedEvent extends Event")
                // The Wall: no driver / Jackson symbol leaks into the generated publisher.
                .doesNotContain("tools.jackson")
                .doesNotContain("CommunityJsonEventPayloadCodec");
    }

    @Test
    @DisplayName("T48 slice C1: hasPayloadEvents is the predicate the RuntimeComponents factory "
            + "shares — redaction to nothing counts as no payload")
    void hasPayloadEventsMatchesTheConstructorShape() {
        DomainMetadata payload = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("total", "BigDecimal").build()))
                .events(List.of(DomainEventMetadata.builder("OrderCreated")
                        .payloadFields(List.of("total")).build()))
                .build();
        DomainMetadata allSensitive = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("secret", "String").build()))
                .events(List.of(DomainEventMetadata.builder("OrderCreated")
                        .payloadFields(List.of("secret")).sensitiveFields(List.of("secret")).build()))
                .build();

        assertThat(KernelEventGenerator.hasPayloadEvents(payload)).isTrue();
        assertThat(KernelEventGenerator.hasPayloadEvents(allSensitive)).isFalse();
        assertThat(KernelEventGenerator.hasPayloadEvents(
                DomainMetadata.builder("Tag", "com.example.domain").build())).isFalse();
        assertThat(publisherOf(allSensitive)).doesNotContain("EventPayloadCodecRegistry codecRegistry");
        assertThat(publisherOf(payload)).contains("EventPayloadCodecRegistry codecRegistry)");
    }

    private String publisherOf(DomainMetadata metadata) {
        return strategy.generate(metadata).stream()
                .filter(f -> f.artifactType() == ArtifactType.EVENT)
                .findFirst().orElseThrow().content();
    }

    @Test
    @DisplayName("Should not emit an event publisher for domains without events")
    void shouldSkipEventPublisherWhenNoEvents() {
        DomainMetadata metadata = DomainMetadata.builder("Tenant", "com.example.domain")
                .build();

        List<GeneratedFile> files = strategy.generate(metadata);

        assertThat(files).isNotEmpty()
                .extracting(GeneratedFile::artifactType)
                .doesNotContain(ArtifactType.EVENT);
    }

    @Test
    @DisplayName("Should reject duplicate event names after normalisation")
    void shouldRejectDuplicateNormalisedEventNames() {
        // Both entries normalise to "OrderEvent": a null name on entity Order
        // becomes "<entity>Event", and an explicit "Order" also gets the Event
        // suffix → same constant name + same hash ordinal → duplicate field
        // in the generated class and a guaranteed registry conflict at runtime.
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .events(List.of(
                        DomainEventMetadata.simple(null),
                        DomainEventMetadata.simple("Order")))
                .build();

        assertThatThrownBy(() -> strategy.generate(metadata))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Duplicate event names after normalisation");
    }
}
