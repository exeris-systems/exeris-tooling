package eu.exeris.e2e.boot;

import eu.exeris.e2e.codegen.compile.GeneratedTree;
import eu.exeris.e2e.codegen.compile.PeerContracts;
import eu.exeris.tooling.codegen.core.contract.PeerContract;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Two generated services for the delivery test of ADR-115 obligation 19.
 *
 * <p>{@code shipping} publishes a {@code GLOBAL} event ({@code ShipmentSentEvent}) and a
 * {@code TENANT} event ({@code ParcelOwnedEvent}). {@code dispatch} declares {@code shipping} as a
 * peer, lists both events, and receives them through the generated subscribers. Each service is
 * built as a consumer's build builds it, with its own base package, and runs in a JVM of its own
 * ({@link ServiceProcess}).
 *
 * <p>Each service overrides {@code eventPayloadCodecRegistry()} with the Community JSON codec,
 * because the Kafka provider binds none. Both register the same tenant keys with the same
 * isolation ordinals. Neither hand-written class names a broker type.
 */
final class PeerEventsFixture {

    static final String SHIPPING_APPLICATION = "eu.exeris.e2e.shipping.ShippingApplication";
    static final String DISPATCH_APPLICATION = "eu.exeris.e2e.dispatch.DispatchApplication";

    /** The two tenants both services register, with isolation ordinals 1 and 2. */
    static final String TENANT_A = "00000000-0000-0000-0000-00000000000a";
    static final String TENANT_B = "00000000-0000-0000-0000-00000000000b";

    private static final String SHIPPING_PACKAGE = "eu.exeris.e2e.shipping";
    private static final String DISPATCH_PACKAGE = "eu.exeris.e2e.dispatch";

    private PeerEventsFixture() {
    }

    /**
     * The two built services.
     *
     * @param shipping the publisher
     * @param dispatch the consumer of {@code shipping}'s events
     */
    record Services(GeneratedTree shipping, GeneratedTree dispatch) implements AutoCloseable {

        @Override
        public void close() throws IOException {
            shipping.close();
            dispatch.close();
        }
    }

    /**
     * Builds both services under {@code workspace}.
     *
     * @param workspace a fresh directory
     * @return the services; close them to release their class loaders
     * @throws IOException if a file cannot be written
     */
    static Services build(Path workspace) throws IOException {
        PeerContract shipping = PeerContracts.read(workspace.resolve("contract"), "shipping",
                List.of("ParcelOwnedEvent", "ShipmentSentEvent"), PeerSubscriberBootE2ETest.producerSources());
        GeneratedTree publisher = GeneratedTree.build(workspace.resolve("shipping"), SHIPPING_PACKAGE,
                PeerSubscriberBootE2ETest.producerSources(), shippingHarness(), metadataDir -> { });
        GeneratedTree consumer = GeneratedTree.build(workspace.resolve("dispatch"), DISPATCH_PACKAGE,
                dispatchSources(), dispatchHarness(), metadataDir -> { }, List.of(shipping));
        return new Services(publisher, consumer);
    }

    private static Map<String, String> dispatchSources() {
        return Map.of("eu/exeris/e2e/dispatch/domain/Lamp.java", """
                package eu.exeris.e2e.dispatch.domain;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;

                import java.util.UUID;

                @ExerisDomain(module = "dispatch", path = "/lamps")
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
     * What {@code shipping} writes around the emitted tree: routes that publish, under the tenant's
     * storage context for the {@code TENANT} event, and routes that report its configuration and the
     * ordinal it registered for an event.
     */
    private static Map<String, String> shippingHarness() {
        return Map.of(
                "eu/exeris/e2e/shipping/ShippingApplication.java", application(SHIPPING_PACKAGE, "Shipping", true),
                "eu/exeris/e2e/shipping/ShippingComponents.java", """
                package eu.exeris.e2e.shipping;

                import eu.exeris.e2e.shipping.domain.Parcel;
                import eu.exeris.e2e.shipping.domain.Shipment;
                import eu.exeris.kernel.community.events.CommunityJsonEventPayloadCodec;
                import eu.exeris.kernel.core.http.routing.HttpRouter;
                import eu.exeris.kernel.spi.context.KernelProviders;
                import eu.exeris.kernel.spi.events.EventEngine;
                import eu.exeris.kernel.spi.events.IsolationKeySpec;
                import eu.exeris.kernel.spi.events.codec.EventPayloadCodecRegistry;
                import eu.exeris.kernel.spi.http.HttpHandler;
                import eu.exeris.kernel.spi.http.HttpMethod;
                import eu.exeris.kernel.spi.http.HttpStatus;
                import eu.exeris.kernel.spi.persistence.TransactionalExecutor;
                import eu.exeris.kernel.spi.security.StorageContext;

                import java.util.List;
                import java.util.Optional;
                import java.util.UUID;
                import java.util.concurrent.CopyOnWriteArrayList;

                public class ShippingComponents extends RuntimeComponents {

                    private static final List<String> CONFIG = new CopyOnWriteArrayList<>();
                    private static final EventPayloadCodecRegistry CODECS = EventPayloadCodecRegistry.of(List.of(
                            new CommunityJsonEventPayloadCodec(tools.jackson.databind.json.JsonMapper.builder().build())));
                    private static volatile EventEngine engine;

                    public ShippingComponents(TransactionalExecutor transactionalExecutor) {
                        super(transactionalExecutor);
                    }

                    @Override
                    protected EventPayloadCodecRegistry eventPayloadCodecRegistry() {
                        return CODECS;
                    }

                    @Override
                    public void configureRoutes(HttpRouter.Builder routes) {
                        routes.route(HttpMethod.GET, "/probe", exchange -> exchange.respond(HttpStatus.OK));
                        routes.route(HttpMethod.GET, "/config", exchange -> exchange.respond(HttpStatus.OK, CONFIG));
                        routes.route(HttpMethod.GET, "/ordinal/{event}", exchange -> exchange.respond(HttpStatus.OK,
                                List.of(Integer.toString(engine.registry().ordinalOf(exchange.pathParams().get("event"))))));
                        routes.route(HttpMethod.POST, "/publish/global/{label}", exchange -> {
                            Shipment shipment = new Shipment();
                            shipment.setId(UUID.randomUUID());
                            shipment.setLabel(exchange.pathParams().get("label"));
                            shipmentEventPublisher().publishShipmentSentEvent(shipment.getId(), shipment);
                            exchange.respond(HttpStatus.ACCEPTED);
                        });
                        routes.route(HttpMethod.POST, "/publish/tenant/{tenant}/{label}", exchange -> {
                            UUID tenant = UUID.fromString(exchange.pathParams().get("tenant"));
                            Parcel parcel = new Parcel();
                            parcel.setId(UUID.randomUUID());
                            parcel.setTenantId(tenant);
                            parcel.setLabel(exchange.pathParams().get("label"));
                            ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context(tenant))
                                    .run(() -> parcelEventPublisher().publishParcelOwnedEvent(parcel.getId(), parcel));
                            exchange.respond(HttpStatus.ACCEPTED);
                        });
                    }

                    /** Runs in the boot scope: registers the tenant keys, builds the publishers, records the settings. */
                    @Override
                    public HttpHandler decorate(HttpRouter router) {
                        engine = KernelProviders.eventEngine();
                        engine.isolationRegistry().register(IsolationKeySpec.of("@A@", 1));
                        engine.isolationRegistry().register(IsolationKeySpec.of("@B@", 2));
                        shipmentEventPublisher();
                        parcelEventPublisher();
                        eu.exeris.kernel.spi.config.ConfigProvider config = KernelProviders.config();
                        for (String key : List.of("events.kafka.group-id", "events.kafka.topic-prefix")) {
                            CONFIG.add(key + "=" + config.getString(key).orElse("none"));
                        }
                        return super.decorate(router);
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
                """.replace("@A@", TENANT_A).replace("@B@", TENANT_B));
    }

    /**
     * What {@code dispatch} writes around the emitted tree: subscribers that record what they receive
     * and the isolation key they receive it under, the {@code TENANT} subscriptions made once per key
     * from {@code decorate}, and routes that report what was received and how it is configured.
     */
    private static Map<String, String> dispatchHarness() {
        return Map.of(
                "eu/exeris/e2e/dispatch/DispatchApplication.java", application(DISPATCH_PACKAGE, "Dispatch", false),
                "eu/exeris/e2e/dispatch/DispatchComponents.java", """
                package eu.exeris.e2e.dispatch;

                import eu.exeris.e2e.dispatch.peers.shipping.ParcelEventSubscriber;
                import eu.exeris.e2e.dispatch.peers.shipping.ShipmentEventSubscriber;
                import eu.exeris.kernel.community.events.CommunityJsonEventPayloadCodec;
                import eu.exeris.kernel.core.http.routing.HttpRouter;
                import eu.exeris.kernel.spi.config.ConfigProvider;
                import eu.exeris.kernel.spi.context.KernelProviders;
                import eu.exeris.kernel.spi.events.EventDescriptor;
                import eu.exeris.kernel.spi.events.EventEngine;
                import eu.exeris.kernel.spi.events.IsolationKeySpec;
                import eu.exeris.kernel.spi.events.codec.EventPayloadCodecRegistry;
                import eu.exeris.kernel.spi.http.HttpHandler;
                import eu.exeris.kernel.spi.http.HttpMethod;
                import eu.exeris.kernel.spi.http.HttpStatus;
                import eu.exeris.kernel.spi.persistence.TransactionalExecutor;
                import eu.exeris.kernel.spi.security.StorageContext;

                import java.io.IOException;
                import java.io.UncheckedIOException;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.List;
                import java.util.Optional;
                import java.util.Properties;
                import java.util.UUID;
                import java.util.concurrent.CopyOnWriteArrayList;

                public class DispatchComponents extends RuntimeComponents {

                    private static final List<String> RECEIVED = new CopyOnWriteArrayList<>();
                    private static final List<String> CONFIG = new CopyOnWriteArrayList<>();
                    private static final EventPayloadCodecRegistry CODECS = EventPayloadCodecRegistry.of(List.of(
                            new CommunityJsonEventPayloadCodec(tools.jackson.databind.json.JsonMapper.builder().build())));
                    private static volatile EventEngine engine;

                    public DispatchComponents(TransactionalExecutor transactionalExecutor) {
                        super(transactionalExecutor);
                    }

                    @Override
                    protected EventPayloadCodecRegistry eventPayloadCodecRegistry() {
                        return CODECS;
                    }

                    @Override
                    public void configureRoutes(HttpRouter.Builder routes) {
                        routes.route(HttpMethod.GET, "/probe", exchange -> exchange.respond(HttpStatus.OK));
                        routes.route(HttpMethod.GET, "/received", exchange -> exchange.respond(HttpStatus.OK, RECEIVED));
                        routes.route(HttpMethod.GET, "/config", exchange -> exchange.respond(HttpStatus.OK, CONFIG));
                        routes.route(HttpMethod.GET, "/ordinal/{event}", exchange -> exchange.respond(HttpStatus.OK,
                                List.of(Integer.toString(engine.registry().ordinalOf(exchange.pathParams().get("event"))))));
                    }

                    /**
                     * Runs in the boot scope, after the lifecycle subscribed the GLOBAL subscriber: registers the
                     * tenant keys, subscribes the TENANT subscriber once per key, records the settings.
                     */
                    @Override
                    public HttpHandler decorate(HttpRouter router) {
                        engine = KernelProviders.eventEngine();
                        engine.isolationRegistry().register(IsolationKeySpec.of("@A@", 1));
                        engine.isolationRegistry().register(IsolationKeySpec.of("@B@", 2));
                        for (String key : List.of("@A@", "@B@")) {
                            ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context(UUID.fromString(key)))
                                    .run(() -> shippingPeerParcelEventSubscriber().subscribe());
                        }
                        recordConfig();
                        return super.decorate(router);
                    }

                    private static void recordConfig() {
                        ConfigProvider config = KernelProviders.config();
                        for (String key : List.of("events.kafka.group-id", "events.kafka.topic-prefix")) {
                            CONFIG.add(key + "=" + config.getString(key).orElse("none"));
                        }
                        Optional<String> file = config.getString("events.kafka.consumer-properties-file");
                        CONFIG.add("events.kafka.consumer-properties-file=" + file.isPresent());
                        file.ifPresent(path -> {
                            Properties properties = new Properties();
                            try {
                                properties.load(Files.newBufferedReader(Path.of(path)));
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                            CONFIG.add("enable.auto.commit=" + properties.getProperty("enable.auto.commit"));
                        });
                    }

                    @Override
                    protected ShipmentEventSubscriber createShippingPeerShipmentEventSubscriber() {
                        return new ShipmentEventSubscriber(KernelProviders.eventEngine(), eventPayloadCodecRegistry()) {
                            @Override
                            protected void onShipmentSentEvent(EventDescriptor descriptor,
                                                               ShipmentSentEventPayload payload) {
                                RECEIVED.add("global:" + payload.label() + ":" + descriptor.eventTypeOrdinal());
                            }
                        };
                    }

                    @Override
                    protected ParcelEventSubscriber createShippingPeerParcelEventSubscriber() {
                        return new ParcelEventSubscriber(KernelProviders.eventEngine(), eventPayloadCodecRegistry()) {
                            @Override
                            protected void onParcelOwnedEvent(EventDescriptor descriptor,
                                                              ParcelOwnedEventPayload payload) {
                                RECEIVED.add("tenant:" + KernelProviders.storageContext().isolationKey().orElse("none")
                                        + ":" + payload.label() + ":" + descriptor.eventTypeOrdinal());
                            }
                        };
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
                """.replace("@A@", TENANT_A).replace("@B@", TENANT_B));
    }

    /**
     * The application class of a service. The consumer of a peer's events keeps the generated
     * subsystem list, since it declares no event of its own and the list has to carry the events
     * subsystem for it.
     */
    private static String application(String basePackage, String prefix, boolean overrideSubsystems) {
        String override = overrideSubsystems ? """

                    @Override
                    protected String subsystems() {
                        return "http,events";
                    }
                """ : "";
        return """
                package %s;

                import eu.exeris.kernel.spi.persistence.TransactionalExecutor;

                public class %sApplication extends Application {
                %s
                    @Override
                    protected RuntimeComponents components(TransactionalExecutor transactionalExecutor) {
                        return new %sComponents(transactionalExecutor);
                    }
                }
                """.formatted(basePackage, prefix, override, prefix);
    }
}
