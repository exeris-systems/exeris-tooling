package eu.exeris.e2e.boot;

import eu.exeris.e2e.codegen.compile.GeneratedTree;
import eu.exeris.e2e.codegen.compile.PeerContracts;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The emitted {@code RuntimeLifecycle.run()} with the subscribers of a declared peer, on a real
 * kernel boot (ADR-115 obligations 11 and 13).
 *
 * <p>The peer {@code shipping} publishes a {@code GLOBAL} entity {@code Shipment} and a {@code TENANT}
 * entity {@code Parcel}. The lifecycle subscribes the first at boot. The application subscribes the
 * second from an override of {@code RuntimeComponents.decorate(HttpRouter)}, inside a bound storage
 * context. One event of each is published from a request thread; both reach their {@code on<Event>}
 * method, and the application's shutdown releases both subscriptions.
 */
@Tag("e2e")
@Tag("boot")
@DisplayName("The emitted lifecycle subscribes a GLOBAL peer subscriber, the application subscribes a TENANT one "
        + "from decorate, and shutdown releases both")
class PeerSubscriberBootE2ETest {

    private static final String BASE_PACKAGE = "eu.exeris.e2e.peerboot";
    private static final String COMPONENTS = BASE_PACKAGE + ".PeerComponents";
    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(20);
    private static final String TENANT = "00000000-0000-0000-0000-00000000000a";

    @TempDir
    static Path workspace;

    private static GeneratedTree app;

    @BeforeAll
    static void generateCompileAndLoad() throws IOException {
        PeerContract shipping = PeerContracts.read(workspace.resolve("shipping"), "shipping",
                List.of("ParcelOwnedEvent", "ShipmentSentEvent"), producerSources());
        app = GeneratedTree.build(workspace.resolve("consumer"), BASE_PACKAGE, consumerSources(), harnessSources(),
                metadataDir -> { }, List.of(shipping));
    }

    @AfterAll
    static void closeLoader() throws IOException {
        if (app != null) {
            app.close();
        }
    }

    @Test
    @DisplayName("a GLOBAL peer subscriber is subscribed by run(), a TENANT one by the decorate override, each "
            + "receives its event, and both are unsubscribed once the application stops")
    void bothSubscribersReceiveAndAreReleased() throws Exception {
        List<String> probe = probe();
        probe.clear();
        try (BootedApplication booted = BootedApplication.start(app.loader(), BASE_PACKAGE + ".PeerApplication")) {
            int port = booted.port();

            assertThat(probe).as("the lifecycle subscribes the GLOBAL one before decorate subscribes the TENANT one")
                    .containsExactly("global:subscribe", "tenant:subscribe@" + TENANT);

            assertThat(RawHttp.request(port, "POST", "/publish/global")).startsWith("HTTP/1.1 202");
            assertThat(RawHttp.request(port, "POST", "/publish/tenant")).startsWith("HTTP/1.1 202");

            awaitProbe(probe, "global:received:g1");
            awaitProbe(probe, "tenant:received:t1@" + TENANT);
        }

        assertThat(probe).as("the shutdown releases the subscribers it built")
                .contains("global:unsubscribe", "tenant:unsubscribe");
        assertThat(held("globalSubscriber")).as("the GLOBAL subscriber holds no subscription").isEmpty();
        assertThat(held("tenantSubscriber")).as("the TENANT subscriber holds no subscription").isEmpty();
    }

    @Test
    @DisplayName("the emitted subsystems() lists events although the consumer declares no event of its own")
    void theGeneratedSelectorListsEvents() throws Exception {
        java.lang.reflect.Method subsystems = app.loader().loadClass(BASE_PACKAGE + ".Application")
                .getDeclaredMethod("subsystems");
        subsystems.setAccessible(true);
        Object application = app.loader().loadClass(BASE_PACKAGE + ".PeerApplication")
                .getDeclaredConstructor().newInstance();

        assertThat((String) subsystems.invoke(application)).isEqualTo("http,persistence,events,crypto");
    }

    // ------------------------------------------------------------------ harness

    @SuppressWarnings("unchecked")
    private static List<String> probe() throws Exception {
        return (List<String>) app.loader().loadClass(COMPONENTS).getField("PROBE").get(null);
    }

    /** The subscriptions a subscriber still holds: its private {@code subscriptions} field, list or map. */
    private static Collection<?> held(String subscriberField) throws Exception {
        Object subscriber = app.loader().loadClass(COMPONENTS).getField(subscriberField).get(null);
        assertThat(subscriber).as(subscriberField + " was built").isNotNull();
        Field field = subscriber.getClass().getSuperclass().getDeclaredField("subscriptions");
        field.setAccessible(true);
        Object value = field.get(subscriber);
        return value instanceof Map<?, ?> map ? map.values() : (Collection<?>) value;
    }

    private static void awaitProbe(List<String> probe, String expected) throws InterruptedException {
        long deadline = System.nanoTime() + DELIVERY_TIMEOUT.toNanos();
        while (!probe.contains(expected)) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("never recorded " + expected + "; recorded " + probe);
            }
            Thread.sleep(20);
        }
    }

    static Map<String, String> producerSources() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("eu/exeris/e2e/shipping/domain/Parcel.java", """
                package eu.exeris.e2e.shipping.domain;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;

                import java.util.UUID;

                @ExerisDomain(module = "shipping", path = "/parcels", dataScope = ExerisDomain.DataScope.TENANT)
                @DomainEvent(name = "ParcelOwned", trigger = DomainEvent.Trigger.MANUAL,
                        topic = "shipping.parcels.owned", includeFields = {"tenantId", "label"})
                public class Parcel {
                    private UUID id;
                    @Field(label = "Label")
                    private String label;
                    private UUID tenantId;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getLabel() { return label; }
                    public void setLabel(String label) { this.label = label; }
                    public UUID getTenantId() { return tenantId; }
                    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
                }
                """);
        sources.put("eu/exeris/e2e/shipping/domain/Shipment.java", """
                package eu.exeris.e2e.shipping.domain;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;

                import java.util.UUID;

                @ExerisDomain(module = "shipping", path = "/shipments", dataScope = ExerisDomain.DataScope.GLOBAL)
                @DomainEvent(name = "ShipmentSent", trigger = DomainEvent.Trigger.MANUAL,
                        topic = "shipping.shipments.sent", includeFields = {"label"})
                public class Shipment {
                    private UUID id;
                    @Field(label = "Label")
                    private String label;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getLabel() { return label; }
                    public void setLabel(String label) { this.label = label; }
                }
                """);
        return sources;
    }

    private static Map<String, String> consumerSources() {
        return Map.of("eu/exeris/e2e/peerboot/domain/Lamp.java", """
                package eu.exeris.e2e.peerboot.domain;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;

                import java.util.UUID;

                @ExerisDomain(module = "quiet", path = "/lamps")
                public class Lamp {
                    private UUID id;
                    @Field(label = "Label", required = true)
                    private String label;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getLabel() { return label; }
                    public void setLabel(String label) { this.label = label; }
                }
                """);
    }

    /**
     * What a consumer writes around the emitted tree: an {@code Application} with its own components,
     * whose subscribers record what they do, whose {@code decorate} subscribes the {@code TENANT} one under
     * a bound storage context, and whose routes publish from a request thread.
     */
    private static Map<String, String> harnessSources() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("eu/exeris/e2e/peerboot/PeerApplication.java", """
                package eu.exeris.e2e.peerboot;

                import eu.exeris.kernel.spi.persistence.TransactionalExecutor;

                public class PeerApplication extends Application {

                    @Override
                    protected RuntimeComponents components(TransactionalExecutor transactionalExecutor) {
                        return new PeerComponents(transactionalExecutor);
                    }
                }
                """);
        sources.put("eu/exeris/e2e/peerboot/PeerComponents.java", """
                package eu.exeris.e2e.peerboot;

                import eu.exeris.e2e.peerboot.peers.shipping.ParcelEventSubscriber;
                import eu.exeris.e2e.peerboot.peers.shipping.ShipmentEventSubscriber;
                import eu.exeris.kernel.community.events.CommunityJsonEventPayloadCodec;
                import eu.exeris.kernel.core.http.routing.HttpRouter;
                import eu.exeris.kernel.spi.context.KernelProviders;
                import eu.exeris.kernel.spi.events.EventDescriptor;
                import eu.exeris.kernel.spi.events.EventEngine;
                import eu.exeris.kernel.spi.events.EventPayload;
                import eu.exeris.kernel.spi.events.IsolationKeySpec;
                import eu.exeris.kernel.spi.events.codec.EventCodecContext;
                import eu.exeris.kernel.spi.events.codec.EventPayloadCodec;
                import eu.exeris.kernel.spi.http.HttpHandler;
                import eu.exeris.kernel.spi.http.HttpMethod;
                import eu.exeris.kernel.spi.http.HttpStatus;
                import eu.exeris.kernel.spi.persistence.TransactionalExecutor;
                import eu.exeris.kernel.spi.security.StorageContext;

                import java.util.List;
                import java.util.Map;
                import java.util.Optional;
                import java.util.UUID;
                import java.util.concurrent.CopyOnWriteArrayList;

                public class PeerComponents extends RuntimeComponents {

                    /** What the application did, in order. */
                    public static final List<String> PROBE = new CopyOnWriteArrayList<>();

                    public static volatile ShipmentEventSubscriber globalSubscriber;
                    public static volatile ParcelEventSubscriber tenantSubscriber;

                    private static final UUID TENANT = UUID.fromString("%s");
                    private static final EventPayloadCodec CODEC =
                            new CommunityJsonEventPayloadCodec(tools.jackson.databind.json.JsonMapper.builder().build());
                    private static volatile EventEngine engine;

                    public PeerComponents(TransactionalExecutor transactionalExecutor) {
                        super(transactionalExecutor);
                    }

                    @Override
                    public void configureRoutes(HttpRouter.Builder routes) {
                        routes.route(HttpMethod.GET, "/probe", exchange -> exchange.respond(HttpStatus.OK));
                        routes.route(HttpMethod.POST, "/publish/global", exchange -> {
                            publish("ShipmentSentEvent", null, Map.of("label", "g1"));
                            exchange.respond(HttpStatus.ACCEPTED);
                        });
                        routes.route(HttpMethod.POST, "/publish/tenant", exchange -> {
                            publish("ParcelOwnedEvent", TENANT, Map.of("tenantId", TENANT.toString(), "label", "t1"));
                            exchange.respond(HttpStatus.ACCEPTED);
                        });
                    }

                    /** Subscribes the TENANT peer subscriber under the tenant's storage context, as the Javadoc says to. */
                    @Override
                    public HttpHandler decorate(HttpRouter router) {
                        engine = KernelProviders.eventEngine();
                        engine.isolationRegistry().register(IsolationKeySpec.of(TENANT.toString(), 1));
                        ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context(TENANT))
                                .run(() -> shippingPeerParcelEventSubscriber().subscribe());
                        return super.decorate(router);
                    }

                    @Override
                    protected ShipmentEventSubscriber createShippingPeerShipmentEventSubscriber() {
                        globalSubscriber = new ShipmentEventSubscriber(KernelProviders.eventEngine(),
                                eventPayloadCodecRegistry()) {
                            @Override
                            public void subscribe() {
                                super.subscribe();
                                PROBE.add("global:subscribe");
                            }

                            @Override
                            public void unsubscribe() {
                                super.unsubscribe();
                                PROBE.add("global:unsubscribe");
                            }

                            @Override
                            protected void onShipmentSentEvent(EventDescriptor descriptor,
                                                               ShipmentSentEventPayload payload) {
                                PROBE.add("global:received:" + payload.label());
                            }
                        };
                        return globalSubscriber;
                    }

                    @Override
                    protected ParcelEventSubscriber createShippingPeerParcelEventSubscriber() {
                        tenantSubscriber = new ParcelEventSubscriber(KernelProviders.eventEngine(),
                                eventPayloadCodecRegistry()) {
                            @Override
                            public void subscribe() {
                                super.subscribe();
                                PROBE.add("tenant:subscribe@" + KernelProviders.storageContext().isolationKey().orElse("none"));
                            }

                            @Override
                            public void unsubscribe() {
                                super.unsubscribe();
                                PROBE.add("tenant:unsubscribe");
                            }

                            @Override
                            protected void onParcelOwnedEvent(EventDescriptor descriptor,
                                                              ParcelOwnedEventPayload payload) {
                                PROBE.add("tenant:received:" + payload.label() + "@"
                                        + KernelProviders.storageContext().isolationKey().orElse("none"));
                            }
                        };
                        return tenantSubscriber;
                    }

                    /** Publishes from the calling thread, under the tenant's context when one is given. */
                    private static void publish(String event, UUID tenant, Map<String, Object> body) {
                        EventPayload payload = CODEC.encode(body, EventCodecContext.json(event));
                        EventDescriptor descriptor = EventDescriptor.of(1L, 2L, 3L, 4L,
                                engine.registry().ordinalOf(event), EventDescriptor.FLAG_ORDERED,
                                System.currentTimeMillis());
                        if (tenant == null) {
                            engine.bus().publish(descriptor, payload);
                        } else {
                            ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context(tenant))
                                    .run(() -> engine.bus().publish(descriptor, payload));
                        }
                    }

                    private static StorageContext context(UUID key) {
                        return new StorageContext() {
                            @Override
                            public Optional<String> isolationKey() {
                                return Optional.of(key.toString());
                            }

                            @Override
                            public IsolationStrategy strategy() {
                                return IsolationStrategy.SHARED;
                            }

                            @Override
                            public Optional<String> schemaName() {
                                return Optional.empty();
                            }

                            @Override
                            public Optional<String> dataSourceKey() {
                                return Optional.empty();
                            }
                        };
                    }
                }
                """.formatted(TENANT));
        return sources;
    }
}
