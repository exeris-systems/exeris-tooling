package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.java.support.PeerModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("KernelPeerEventSubscriberGenerator: the subscriber of a peer's listed events (ADR-115 obligations 5 to 11, 14, 16)")
class KernelPeerEventSubscriberGeneratorTest {

    private static final String PEER_PACKAGE = "eu.acme.shop.peers.shipping";

    private final KernelPeerEventSubscriberGenerator generator = new KernelPeerEventSubscriberGenerator();

    private Map<String, String> raw(String... listed) {
        PeerModel model = PeerModel.of(PeerFixtures.shipping("shipping", List.of(listed)));
        return generator.generate(model, PEER_PACKAGE).stream()
                .collect(Collectors.toMap(GeneratedFile::className, GeneratedFile::content));
    }

    /**
     * The sources with every Javadoc margin and run of white space reduced to one space, so a
     * wrapped line reads as one.
     */
    private Map<String, String> sources(String... listed) {
        return raw(listed).entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                e -> e.getValue().replaceAll("\\s++\\*\\s++", " ").replaceAll("\\s+", " ")));
    }

    @Test
    @DisplayName("one subscriber per peer entity with a listed event, in the peer's package, and none for a peer listing nothing")
    void oneSubscriberPerEntity() {
        assertThat(sources("ShipmentHeldEvent", "ParcelLostEvent", "ShipmentDroppedEvent"))
                .containsOnlyKeys("ParcelEventSubscriber", "ShipmentEventSubscriber");
        assertThat(sources()).isEmpty();
        assertThat(sources("ShipmentHeldEvent").get("ShipmentEventSubscriber"))
                .contains("package " + PEER_PACKAGE + ";")
                .contains("public class ShipmentEventSubscriber");
    }

    @Test
    @DisplayName("the spec is registered with the values the contract records, topic included")
    void specIsTheRecordedOne() {
        String source = sources("ShipmentDispatchedEvent", "ShipmentDroppedEvent").get("ShipmentEventSubscriber");

        assertThat(source)
                .contains("new EventTypeSpec(\"ShipmentDispatchedEvent\", 21, true, false, \"shipments.dispatched\")")
                .contains("new EventTypeSpec(\"ShipmentDroppedEvent\", 23, true, true, \"shipments.dropped\")")
                .contains("eventEngine.registry().register(SHIPMENT_DISPATCHED_EVENT)")
                .contains("public ShipmentEventSubscriber(EventEngine eventEngine, "
                        + "EventPayloadCodecRegistry codecRegistry)");
    }

    @Test
    @DisplayName("an event with a typed element has a payload record and a two-argument method; one without has neither")
    void payloadRecordAndOverridableMethod() {
        String source = sources("ShipmentDispatchedEvent", "ShipmentDroppedEvent").get("ShipmentEventSubscriber");

        assertThat(source)
                .contains("public static record ShipmentDispatchedEventPayload(String ref, BigDecimal weight, Address dest)")
                .contains("protected void onShipmentDispatchedEvent(EventDescriptor descriptor, "
                        + "ShipmentDispatchedEventPayload payload)")
                .contains("protected void onShipmentDroppedEvent(EventDescriptor descriptor)")
                .doesNotContain("ShipmentDroppedEventPayload")
                .contains("descriptor.toEventUuid(), descriptor.toStreamUuid()");
    }

    @Test
    @DisplayName("the handler closes the payload, decodes it, and drops what it cannot decode, logging no bytes")
    void handlerDecodesAndDrops() {
        String source = sources("ShipmentDispatchedEvent").get("ShipmentEventSubscriber");

        assertThat(source)
                .contains("try (payload)")
                .contains("codecRegistry.resolve(ShipmentDispatchedEventPayload.class, EventCodecContext.JSON)")
                .contains("(ShipmentDispatchedEventPayload) codec.decode(payload, "
                        + "ShipmentDispatchedEventPayload.class, EventCodecContext.json(\"ShipmentDispatchedEvent\"))")
                .contains("No event-payload codec resolved for ShipmentDispatchedEvent; dropped: eventId={0}")
                .contains("Payload of ShipmentDispatchedEvent could not be decoded ({0}); dropped: eventId={1}")
                .contains("Payload of ShipmentDispatchedEvent is empty; dropped: eventId={0}")
                .contains("e.getClass().getName()")
                .doesNotContain("e.getMessage()")
                .doesNotContain("e.toString()");
        assertThat(source.indexOf("catch (RuntimeException e)"))
                .as("the application method sits outside the decode try")
                .isLessThan(source.indexOf("onShipmentDispatchedEvent(descriptor, decoded)"));
    }

    @Test
    @DisplayName("a GLOBAL entity subscribes with subscribe, refuses a second call, and needs a codec only for a record")
    void globalSubscription() {
        String source = sources("ShipmentDispatchedEvent", "ShipmentDroppedEvent").get("ShipmentEventSubscriber");

        assertThat(source)
                .contains("eventEngine.bus().subscribe(SHIPMENT_DISPATCHED_EVENT.name(), "
                        + "this::handleShipmentDispatchedEvent)")
                .contains("eventEngine.bus().subscribe(SHIPMENT_DROPPED_EVENT.name(), "
                        + "this::handleShipmentDroppedEvent)")
                .doesNotContain("subscribeScoped")
                .doesNotContain("STORAGE_CONTEXT")
                .contains("Already subscribed; call unsubscribe() before subscribing again")
                .contains("requireCodec();")
                .contains("these events decode a payload: ShipmentDispatchedEvent.")
                .doesNotContain("ShipmentDispatchedEvent, ShipmentDroppedEvent");
        assertThat(sources("ShipmentDroppedEvent").get("ShipmentEventSubscriber")).doesNotContain("requireCodec");
    }

    @Test
    @DisplayName("a TENANT entity subscribes scoped, once per isolation key, and calls the method in its context")
    void scopedSubscription() {
        String source = sources("ParcelDeliveredEvent", "ParcelLostEvent").get("ParcelEventSubscriber");

        assertThat(source)
                .contains("@throws eu.exeris.kernel.spi.exceptions.events.EventBusException {@code EX-EVENT-6011} "
                        + "if the bound isolation key"
                        + " is not registered in")
                .contains("StorageContext context = KernelProviders.storageContext()")
                .contains("context.isolationKey().orElseThrow(")
                .contains("if (subscriptions.containsKey(isolationKey))")
                .contains("eventEngine.bus().subscribeScoped(PARCEL_DELIVERED_EVENT.name(), (descriptor, payload) ->")
                .contains("ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context)")
                .contains("handleParcelDeliveredEvent(isolationKey, descriptor, payload)")
                .contains("handleParcelLostEvent(descriptor, payload)")
                .contains("subscriptions.put(isolationKey, tokens)")
                .contains("private final Map<String, List<SubscriptionToken>> subscriptions")
                .contains("for (List<SubscriptionToken> tokens : subscriptions.values())")
                .doesNotContain("eventEngine.bus().subscribe(");
    }

    @Test
    @DisplayName("a scoped handler drops a payload whose owner differs from the subscription's isolation key")
    void ownerCheck() {
        String source = sources("ParcelDeliveredEvent", "ParcelLostEvent").get("ParcelEventSubscriber");

        assertThat(source)
                .contains("isolationKey.equalsIgnoreCase(String.valueOf(decoded.tenantId()))")
                .contains("names an owner other than the isolation key of the subscription; dropped: eventId={0}");
        assertThat(sources("ShipmentDispatchedEvent").get("ShipmentEventSubscriber")).doesNotContain("equalsIgnoreCase");
    }

    @Test
    @DisplayName("a failed subscribe releases what it had subscribed, and unsubscribe releases every set")
    void releaseOnFailure() {
        String source = sources("ParcelDeliveredEvent", "ParcelLostEvent").get("ParcelEventSubscriber");

        assertThat(source)
                .contains("} catch (RuntimeException e) { release(tokens); throw e; }")
                .contains("private void release(List<SubscriptionToken> tokens)")
                .contains("subscriptions.clear()");
    }

    @Test
    @DisplayName("the Javadoc states the delivery the binding gives, and for a scoped entity the scope's limits")
    void javadocStatesDelivery() {
        String global = sources("ShipmentDispatchedEvent").get("ShipmentEventSubscriber");
        String scoped = sources("ParcelDeliveredEvent").get("ParcelEventSubscriber");

        assertThat(global)
                .contains("Under auto commit, consumption is at-most-once.")
                .contains("Under manual commit, an exception from an {@code on<Event>} method ends the consumer loop")
                .contains("Every event type of the engine stops with it, and a restart redelivers the batch")
                .contains("There is no dead-letter topic. Deduplication on {@code descriptor.toEventUuid()} is the application's")
                .contains("No order is promised. A new consumer group reads each topic from its start")
                .contains("{@code processingGuarantee}, {@code requiresIdempotency} and {@code useOutbox} do not reach the generated code")
                .doesNotContain("Scope.");
        assertThat(scoped)
                .contains("<b>Scope.</b> The entity's data scope is TENANT")
                .contains("An event consumed before its tenant subscribes is not delivered, and under manual commit it is committed.")
                .contains("Both services register every tenant key with the same ordinal.");
    }

    @Test
    @DisplayName("the Javadoc lists the payload elements left out of the record")
    void javadocListsLeftOutElements() {
        assertThat(sources("ShipmentDispatchedEvent").get("ShipmentEventSubscriber"))
                .contains("<b>Payload elements left out.</b>")
                .contains("<li>ShipmentDispatchedEvent: carrier (string), ref2 (integer, int32)</li>");
        assertThat(sources("ShipmentHeldEvent").get("ShipmentEventSubscriber"))
                .doesNotContain("Payload elements left out");
    }

    @Test
    @DisplayName("every import is java.*, the kernel SPI, or the build's own packages")
    void importsAreKernelOnly() {
        for (String source : raw("ShipmentDispatchedEvent", "ParcelDeliveredEvent").values()) {
            Matcher imports = Pattern.compile("(?m)^import (?:static )?([\\w.]+);").matcher(source);
            int count = 0;
            while (imports.find()) {
                count++;
                assertThat(imports.group(1)).matches("java\\..*|eu\\.exeris\\.kernel\\.spi\\..*|eu\\.acme\\.shop\\..*");
            }
            assertThat(count).isPositive();
            assertThat(source).doesNotContain("slf4j").doesNotContain("jackson");
        }
    }

    @Test
    @DisplayName("the same contract gives the same bytes")
    void deterministic() {
        Function<Map<String, String>, String> flat = m -> m.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue).collect(Collectors.joining("\n"));

        assertThat(flat.apply(sources("ShipmentDispatchedEvent", "ParcelDeliveredEvent")))
                .isEqualTo(flat.apply(sources("ParcelDeliveredEvent", "ShipmentDispatchedEvent")));
    }
}
