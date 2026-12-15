package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.EmittedJavac;
import eu.exeris.kernel.community.events.CommunityEventProvider;
import eu.exeris.kernel.community.events.CommunityJsonEventPayloadCodec;
import eu.exeris.kernel.spi.context.KernelProviders;
import eu.exeris.kernel.spi.events.EventDescriptor;
import eu.exeris.kernel.spi.events.EventEngine;
import eu.exeris.kernel.spi.events.EventEngineConfig;
import eu.exeris.kernel.spi.events.EventPayload;
import eu.exeris.kernel.spi.events.IsolationKeySpec;
import eu.exeris.kernel.spi.events.codec.EventCodecContext;
import eu.exeris.kernel.spi.events.codec.EventPayloadCodec;
import eu.exeris.kernel.spi.events.codec.EventPayloadCodecRegistry;
import eu.exeris.kernel.spi.exceptions.events.EventBusException;
import eu.exeris.kernel.spi.exceptions.security.StorageContextMissingException;
import eu.exeris.kernel.spi.persistence.TransactionalExecutor;
import eu.exeris.kernel.spi.security.StorageContext;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The subscriber of a {@code TENANT} entity, generated from a real producer's contract, compiled
 * against the pinned kernel and run against the Community event engine (ADR-115 obligations 7, 10,
 * 11, 13 and 14).
 *
 * <p>The producer has a tenant-scoped {@code Parcel} whose event {@code ParcelOwnedEvent} carries
 * the owner field in its payload and whose {@code ParcelPingedEvent} has no payload, and a global
 * {@code Shipment} with {@code restApi = false} whose payload names an {@code Address} that is
 * published by no event of its own.
 */
@Tag("e2e")
@Tag("codegen")
@Tag("compile")
@DisplayName("A listed event of a TENANT peer entity gives a subscriber that compiles and delivers under its tenant")
class PeerEventScopedSubscriberE2ETest {

    private static final String CONSUMER_PACKAGE = "eu.exeris.e2e.eventconsumer";
    private static final String PEER_DIRECTORY = "eu/exeris/e2e/eventconsumer/peers/shipping/";
    private static final String SUBSCRIBER = CONSUMER_PACKAGE + ".peers.shipping.RecordingParcelSubscriber";
    private static final String COMPONENTS = CONSUMER_PACKAGE + ".RuntimeComponents";
    private static final List<String> LISTED = List.of("ParcelOwnedEvent", "ParcelPingedEvent", "ShipmentSentEvent");

    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private static final String PRODUCER_DOMAIN = "eu/exeris/e2e/eventproducer/domain/";

    private static final Map<String, String> PRODUCER = Map.of(
            PRODUCER_DOMAIN + "Parcel.java", """
                    package eu.exeris.e2e.eventproducer.domain;

                    import eu.exeris.sdk.annotation.DomainEvent;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    import java.util.UUID;

                    @ExerisDomain(module = "shipping", path = "/parcels", dataScope = ExerisDomain.DataScope.TENANT)
                    @DomainEvent(name = "ParcelOwned", trigger = DomainEvent.Trigger.MANUAL,
                            topic = "shipping.parcels.owned", includeFields = {"tenantId", "label"})
                    @DomainEvent(name = "ParcelPinged", trigger = DomainEvent.Trigger.MANUAL,
                            topic = "shipping.parcels.pinged", includeFields = {"none"})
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
                    """,
            PRODUCER_DOMAIN + "Shipment.java", """
                    package eu.exeris.e2e.eventproducer.domain;

                    import eu.exeris.sdk.annotation.DomainEvent;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    import java.util.UUID;

                    @ExerisDomain(module = "shipping", path = "/shipments",
                            dataScope = ExerisDomain.DataScope.GLOBAL, restApi = false)
                    @DomainEvent(name = "ShipmentSent", trigger = DomainEvent.Trigger.MANUAL,
                            topic = "shipping.shipments.sent")
                    public class Shipment {
                        private UUID id;
                        @Field(label = "Destination")
                        private Address dest;
                        public UUID getId() { return id; }
                        public void setId(UUID id) { this.id = id; }
                        public Address getDest() { return dest; }
                        public void setDest(Address dest) { this.dest = dest; }
                    }
                    """,
            PRODUCER_DOMAIN + "Address.java", """
                    package eu.exeris.e2e.eventproducer.domain;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    import java.util.UUID;

                    @ExerisDomain(module = "shipping", path = "/addresses",
                            dataScope = ExerisDomain.DataScope.GLOBAL, restApi = false)
                    public class Address {
                        private UUID id;
                        public UUID getId() { return id; }
                        public void setId(UUID id) { this.id = id; }
                    }
                    """);

    private static final String HARNESS = """
            package eu.exeris.e2e.eventconsumer.peers.shipping;

            import eu.exeris.kernel.spi.context.KernelProviders;
            import eu.exeris.kernel.spi.events.EventDescriptor;
            import eu.exeris.kernel.spi.events.EventEngine;
            import eu.exeris.kernel.spi.events.codec.EventPayloadCodecRegistry;

            import java.util.List;
            import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

            public class RecordingParcelSubscriber extends ParcelEventSubscriber {
                public static final List<String> SEEN = new CopyOnWriteArrayList<>();
                public static volatile boolean FAIL;

                public RecordingParcelSubscriber(EventEngine engine, EventPayloadCodecRegistry codecs) {
                    super(engine, codecs);
                }

                private static String key() {
                    return KernelProviders.storageContext().isolationKey().orElse("none");
                }

                @Override
                protected void onParcelOwnedEvent(EventDescriptor descriptor, ParcelOwnedEventPayload payload) {
                    SEEN.add(payload.label() + "@" + key());
                    if (FAIL) {
                        throw new IllegalArgumentException("application failure");
                    }
                }

                @Override
                protected void onParcelPingedEvent(EventDescriptor descriptor) {
                    SEEN.add("ping@" + key());
                }
            }
            """;

    @TempDir
    Path workspace;

    private EventEngine engine;
    private final List<String> logged = new CopyOnWriteArrayList<>();
    private Handler handler;
    private Logger logger;
    private EventPayloadCodec json;

    @BeforeEach
    void startEngine() {
        json = new CommunityJsonEventPayloadCodec(tools.jackson.databind.json.JsonMapper.builder().build());
        engine = new CommunityEventProvider().createEngine(EventEngineConfig.communityDefaults());
        engine.start();
        engine.isolationRegistry().register(IsolationKeySpec.of(TENANT_A.toString(), 1));
        engine.isolationRegistry().register(IsolationKeySpec.of(TENANT_B.toString(), 2));
        logger = Logger.getLogger(CONSUMER_PACKAGE + ".peers.shipping.ParcelEventSubscriber");
        logger.setLevel(Level.ALL);
        handler = new Handler() {
            private final SimpleFormatter formatter = new SimpleFormatter();

            @Override
            public void publish(LogRecord entry) {
                logged.add(entry.getLevel() + " " + formatter.formatMessage(entry));
            }

            @Override
            public void flush() {
                // nothing is buffered
            }

            @Override
            public void close() {
                // nothing is held
            }
        };
        logger.addHandler(handler);
    }

    @AfterEach
    void stopEngine() {
        logger.removeHandler(handler);
        engine.close();
    }

    @Test
    @DisplayName("the tree compiles without a warning, a restApi=false entity named by a payload gets its type, "
            + "and the scoped subscriber checks the owner")
    void treeCompiles() throws IOException {
        Path generated = PeerEventSubscriberE2ETest.generateConsumer(workspace.resolve("a"), LISTED, PRODUCER);

        EmittedJavac.Result result = EmittedJavac.compile(PeerEventSubscriberE2ETest.javaFiles(generated),
                workspace.resolve("classes"), PeerEventSubscriberE2ETest.classpath(workspace.resolve("a")));

        assertThat(result.clean()).as("emitted tree compiles:%n%s", result.render()).isTrue();
        assertThat(generated.resolve(PEER_DIRECTORY + "Address.java")).exists();
        assertThat(generated.resolve(PEER_DIRECTORY + "ShipmentEventSubscriber.java")).exists();
        assertThat(PeerEventSubscriberE2ETest.read(
                generated.resolve(PEER_DIRECTORY + "ParcelEventSubscriber.java").toString()))
                .contains("ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context)")
                .contains("isolationKey.equalsIgnoreCase(String.valueOf(decoded.tenantId()))");
    }

    @Test
    @DisplayName("the subscribers and the peer types compile against exeris-kernel-spi alone")
    void compilesAgainstTheSpiAlone() throws IOException {
        Path generated = PeerEventSubscriberE2ETest.generateConsumer(workspace.resolve("spi"), LISTED, PRODUCER);
        String spi = Path.of(EventEngine.class.getProtectionDomain().getCodeSource().getLocation().getPath()).toString();
        List<String> files;
        try (Stream<Path> tree = Files.walk(generated.resolve(PEER_DIRECTORY))) {
            files = tree.filter(p -> p.toString().endsWith(".java") && !p.toString().endsWith("Client.java"))
                    .map(Path::toString).sorted().toList();
        }

        EmittedJavac.Result result = EmittedJavac.compile(files, workspace.resolve("spi-classes"), spi);

        assertThat(files).anyMatch(f -> f.endsWith("ParcelEventSubscriber.java"))
                .anyMatch(f -> f.endsWith("ShipmentEventSubscriber.java")).anyMatch(f -> f.endsWith("Address.java"));
        assertThat(result.clean()).as("peer files compile with only the SPI on the class path:%n%s", result.render())
                .isTrue();
    }

    @Test
    @DisplayName("two peers that both declare Order, and the consumer's own Order, compile together")
    void twoPeersDeclaringOrder() throws IOException {
        Path root = workspace.resolve("two");
        PeerContract first = PeerEventSubscriberE2ETest.producerContract(root.resolve("p1"), "shipping",
                List.of("OrderShippedEvent"), orderProducer("eu.exeris.e2e.producerone.domain", "OrderShipped"));
        PeerContract second = PeerEventSubscriberE2ETest.producerContract(root.resolve("p2"), "billing",
                List.of("OrderBilledEvent"), orderProducer("eu.exeris.e2e.producertwo.domain", "OrderBilled"));
        Path generated = PeerEventSubscriberE2ETest.generateConsumerOf(root, List.of(first, second));

        EmittedJavac.Result result = EmittedJavac.compile(PeerEventSubscriberE2ETest.javaFiles(generated),
                root.resolve("classes"), PeerEventSubscriberE2ETest.classpath(root));

        assertThat(result.clean()).as("emitted tree compiles:%n%s", result.render()).isTrue();
        assertThat(generated.resolve("eu/exeris/e2e/eventconsumer/peers/shipping/OrderEventSubscriber.java")).exists();
        assertThat(generated.resolve("eu/exeris/e2e/eventconsumer/peers/billing/OrderEventSubscriber.java")).exists();
    }

    private static Map<String, String> orderProducer(String pkg, String event) {
        return Map.of(pkg.replace('.', '/') + "/Order.java", """
                package %s;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;

                import java.util.UUID;

                @ExerisDomain(module = "orders", path = "/orders", dataScope = ExerisDomain.DataScope.GLOBAL)
                @DomainEvent(name = "%s", trigger = DomainEvent.Trigger.MANUAL, topic = "orders.%s")
                public class Order {
                    private UUID id;
                    @Field(label = "Number")
                    private String number;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getNumber() { return number; }
                    public void setNumber(String number) { this.number = number; }
                }
                """.formatted(pkg, event, event.toLowerCase()));
    }

    /** What every runtime case needs: the consumer compiled with a recording subclass, and a loader for it. */
    private final class Compiled implements AutoCloseable {
        final URLClassLoader loader;
        final Class<?> type;

        Compiled(String name) throws Exception {
            Path root = workspace.resolve(name);
            Path generated = PeerEventSubscriberE2ETest.generateConsumer(root, LISTED, PRODUCER);
            Files.writeString(Files.createDirectories(generated.resolve(PEER_DIRECTORY))
                    .resolve("RecordingParcelSubscriber.java"), HARNESS);
            Path classes = root.resolve("harness-classes");
            EmittedJavac.Result result = EmittedJavac.compile(PeerEventSubscriberE2ETest.javaFiles(generated),
                    classes, PeerEventSubscriberE2ETest.classpath(root));
            assertThat(result.clean()).as("tree and harness compile:%n%s", result.render()).isTrue();
            loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader());
            type = loader.loadClass(SUBSCRIBER);
            seen().clear();
            type.getField("FAIL").setBoolean(null, false);
        }

        @SuppressWarnings("unchecked")
        List<String> seen() throws ReflectiveOperationException {
            return (List<String>) type.getField("SEEN").get(null);
        }

        Object create(EventPayloadCodecRegistry codecs) throws ReflectiveOperationException {
            return type.getConstructor(EventEngine.class, EventPayloadCodecRegistry.class).newInstance(engine, codecs);
        }

        @Override
        public void close() throws IOException {
            loader.close();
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

    private static Object invoke(Object target, String method, UUID tenant) throws Throwable {
        Callable<Object> call = () -> {
            try {
                return target.getClass().getMethod(method).invoke(target);
            } catch (InvocationTargetException e) {
                throw e.getCause() instanceof Exception ex ? ex : new IllegalStateException(e.getCause());
            }
        };
        if (tenant == null) {
            return call.call();
        }
        return ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context(tenant)).call(call::call);
    }

    private void subscribe(Object subscriber, UUID tenant) throws Throwable {
        invoke(subscriber, "subscribe", tenant);
    }

    private EventPayload encode(Map<String, Object> body) {
        return json.encode(body, EventCodecContext.json("ParcelOwnedEvent"));
    }

    private EventDescriptor descriptor(String event) {
        return EventDescriptor.of(1L, 2L, 3L, 4L, engine.registry().ordinalOf(event),
                EventDescriptor.FLAG_ORDERED, System.currentTimeMillis());
    }

    /**
     * Publishes under the context of {@code publisher}, which is where the bus takes the isolation ordinal from,
     * with the asynchronous {@code publish}: the handler receives the payload as it is and must release it. The
     * call returns once the payload is released or the bounded wait ends.
     */
    private ReleaseTrackedPayload publish(String event, UUID publisher, EventPayload payload) throws Exception {
        return ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context(publisher)).call(
                () -> ReleaseTrackedPayload.publishAndAwaitRelease(engine, descriptor(event), payload));
    }

    /** Publishes with {@code publishAndAwait}, which runs the handlers on the calling thread and reports their failure. */
    private void publishAndAwait(String event, UUID publisher, EventPayload payload) throws Exception {
        ScopedValue.where(KernelProviders.STORAGE_CONTEXT, context(publisher)).call(() -> {
            engine.bus().publishAndAwait(descriptor(event), payload);
            return null;
        });
    }

    private static Map<String, Object> owned(UUID tenant, String label) {
        return Map.of("tenantId", tenant.toString(), "label", label);
    }

    private static EventPayloadCodecRegistry registry(EventPayloadCodec codec) {
        return EventPayloadCodecRegistry.of(List.of(codec));
    }

    @Test
    @DisplayName("one tenant receives its own event, and an event of another isolation ordinal does not reach it")
    void oneTenant() throws Throwable {
        try (Compiled compiled = new Compiled("one")) {
            Object subscriber = compiled.create(registry(json));
            subscribe(subscriber, TENANT_A);

            ReleaseTrackedPayload mine = publish("ParcelOwnedEvent", TENANT_A, encode(owned(TENANT_A, "L1")));
            publish("ParcelOwnedEvent", TENANT_B, encode(owned(TENANT_B, "L2")));
            ReleaseTrackedPayload ping = publish("ParcelPingedEvent", TENANT_A, EventPayload.empty());

            assertThat(compiled.seen()).containsExactly("L1@" + TENANT_A, "ping@" + TENANT_A);
            assertThat(mine.closes()).as("the handler releases a delivered payload once").isEqualTo(1);
            assertThat(ping.closes()).as("the handler releases an event without a payload once").isEqualTo(1);
            assertThat(logged).isEmpty();

            invoke(subscriber, "unsubscribe", null);
            publish("ParcelOwnedEvent", TENANT_A, encode(owned(TENANT_A, "L3")));
            assertThat(compiled.seen()).hasSize(2);
        }
    }

    @Test
    @DisplayName("two tenants each receive their own events under their own context, and one tenant "
            + "cannot subscribe twice")
    void twoTenants() throws Throwable {
        try (Compiled compiled = new Compiled("two")) {
            Object subscriber = compiled.create(registry(json));
            subscribe(subscriber, TENANT_A);
            subscribe(subscriber, TENANT_B);

            publish("ParcelOwnedEvent", TENANT_A, encode(owned(TENANT_A, "A1")));
            publish("ParcelOwnedEvent", TENANT_B, encode(owned(TENANT_B, "B1")));

            assertThat(compiled.seen()).containsExactly("A1@" + TENANT_A, "B1@" + TENANT_B);
            assertThatThrownBy(() -> subscribe(subscriber, TENANT_A)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Already subscribed");

            invoke(subscriber, "unsubscribe", null);
            publish("ParcelOwnedEvent", TENANT_B, encode(owned(TENANT_B, "B2")));
            assertThat(compiled.seen()).hasSize(2);
        }
    }

    @Test
    @DisplayName("subscribe with no bound storage context fails with StorageContextMissingException, "
            + "which is not an IllegalStateException")
    void noBoundContext() throws Exception {
        try (Compiled compiled = new Compiled("none")) {
            Object subscriber = compiled.create(registry(json));

            assertThatThrownBy(() -> subscribe(subscriber, null)).isInstanceOf(StorageContextMissingException.class)
                    .isNotInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    @DisplayName("a missing codec registry refuses subscribe, naming the event")
    void missingCodecRegistry() throws Exception {
        try (Compiled compiled = new Compiled("nocodecreg")) {
            Object subscriber = compiled.create(null);

            assertThatThrownBy(() -> subscribe(subscriber, TENANT_A)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("ParcelOwnedEvent");
        }
    }

    @Test
    @DisplayName("an event whose payload names another owner is dropped and logged with its event id, "
            + "the message formatted as a message format")
    void ownerMismatch() throws Throwable {
        try (Compiled compiled = new Compiled("owner")) {
            Object subscriber = compiled.create(registry(json));
            subscribe(subscriber, TENANT_A);

            ReleaseTrackedPayload payload = publish("ParcelOwnedEvent", TENANT_A, encode(owned(TENANT_B, "wrong")));

            assertThat(compiled.seen()).isEmpty();
            assertThat(payload.closes()).as("the handler releases a dropped payload once").isEqualTo(1);
            assertThat(logged).singleElement().satisfies(line -> assertThat(line)
                    .startsWith("SEVERE Payload of ParcelOwnedEvent names an owner other than the isolation key "
                            + "of the subscription; dropped: eventId=")
                    .doesNotContain("{0}")
                    .matches(".*eventId=\\S+"));
        }
    }

    @Test
    @DisplayName("an empty payload, a codec that does not resolve and a payload that does not decode are "
            + "logged with the event id and dropped, and the payload is released on each path")
    void dropBranches() throws Throwable {
        try (Compiled compiled = new Compiled("drops")) {
            Object subscriber = compiled.create(registry(json));
            subscribe(subscriber, TENANT_A);
            ReleaseTrackedPayload empty = publish("ParcelOwnedEvent", TENANT_A, EventPayload.empty());
            ReleaseTrackedPayload broken = publish("ParcelOwnedEvent", TENANT_A,
                    encode(Map.of("tenantId", "not a uuid", "label", "x")));

            assertThat(compiled.seen()).isEmpty();
            assertThat(empty.closes()).as("an empty payload is released once").isEqualTo(1);
            assertThat(broken.closes()).as("a payload that does not decode is released once").isEqualTo(1);
            assertThat(logged).hasSize(2);
            assertThat(logged.get(0)).startsWith("SEVERE Payload of ParcelOwnedEvent is empty; dropped: eventId=")
                    .doesNotContain("{0}");
            assertThat(logged.get(1))
                    .startsWith("SEVERE Payload of ParcelOwnedEvent could not be decoded (")
                    .contains("); dropped: eventId=").doesNotContain("{0}").doesNotContain("{1}")
                    .doesNotContain("not a uuid");

            logged.clear();
            Object unresolved = compiled.create(EventPayloadCodecRegistry.empty());
            invoke(subscriber, "unsubscribe", null);
            subscribe(unresolved, TENANT_A);
            ReleaseTrackedPayload orphan = publish("ParcelOwnedEvent", TENANT_A, encode(owned(TENANT_A, "x")));

            assertThat(compiled.seen()).isEmpty();
            assertThat(orphan.closes()).as("a payload with no codec is released once").isEqualTo(1);
            assertThat(logged).singleElement().satisfies(line -> assertThat(line)
                    .startsWith("SEVERE No event-payload codec resolved for ParcelOwnedEvent; dropped: eventId=")
                    .doesNotContain("{0}"));
        }
    }

    @Test
    @DisplayName("an exception from the application method is released around, is not logged by the handler, "
            + "and reaches the bus as the application's own exception")
    void applicationExceptionPropagates() throws Throwable {
        try (Compiled compiled = new Compiled("fail")) {
            Object subscriber = compiled.create(registry(json));
            subscribe(subscriber, TENANT_A);
            compiled.type.getField("FAIL").setBoolean(null, true);

            AtomicReference<Throwable> uncaught = new AtomicReference<>();
            CountDownLatch thrownOut = new CountDownLatch(1);
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> {
                uncaught.set(failure);
                thrownOut.countDown();
            });
            ReleaseTrackedPayload released;
            try {
                released = publish("ParcelOwnedEvent", TENANT_A, encode(owned(TENANT_A, "boom")));
                assertThat(thrownOut.await(10, TimeUnit.SECONDS)).as("the exception reaches the thread").isTrue();
            } finally {
                Thread.setDefaultUncaughtExceptionHandler(previous);
            }

            assertThat(released.closes()).as("the payload is released although the application method threw")
                    .isEqualTo(1);
            assertThat(uncaught.get()).as("the handler lets the application's exception out")
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("application failure");

            EventBusException thrown = null;
            try {
                publishAndAwait("ParcelOwnedEvent", TENANT_A, encode(owned(TENANT_A, "boom2")));
            } catch (EventBusException e) {
                thrown = e;
            }

            assertThat(compiled.seen()).containsExactly("boom@" + TENANT_A, "boom2@" + TENANT_A);
            assertThat(logged).as("the handler does not log or swallow the application's failure").isEmpty();
            assertThat(thrown).as("the bus reports the failed handler").isNotNull();
            assertThat(thrown.getSuppressed()).singleElement().isInstanceOfSatisfying(IllegalArgumentException.class,
                    e -> assertThat(e).hasMessage("application failure"));
        }
    }

    @Test
    @DisplayName("a shutdown of an application whose scoped peer subscriber was never built registers no event type")
    void shutdownWithoutScopedSubscriber() throws Throwable {
        try (Compiled compiled = new Compiled("shutdown")) {
            Class<?> components = compiled.loader.loadClass(COMPONENTS);
            TransactionalExecutor executor = (TransactionalExecutor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {TransactionalExecutor.class}, (proxy, method, args) -> {
                        throw new UnsupportedOperationException(method.getName());
                    });
            Object instance = components.getConstructor(TransactionalExecutor.class).newInstance(executor);

            ScopedValue.where(KernelProviders.EVENT_ENGINE, engine).call(() -> {
                components.getMethod("releasePeerSubscribers").invoke(instance);
                return null;
            });

            assertThat(engine.registry().isRegistered("ParcelOwnedEvent")).isFalse();
            assertThat(engine.registry().isRegistered("ParcelPingedEvent")).isFalse();
            assertThat(engine.registry().isRegistered("ShipmentSentEvent")).isFalse();

            ScopedValue.where(KernelProviders.EVENT_ENGINE, engine).call(() -> {
                components.getMethod("shippingPeerShipmentEventSubscriber").invoke(instance);
                return null;
            });
            assertThat(engine.registry().isRegistered("ShipmentSentEvent")).as("the accessor builds").isTrue();
            assertThat(engine.registry().isRegistered("ParcelOwnedEvent")).isFalse();
        }
    }
}
