package eu.exeris.e2e.codegen;

import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.e2e.codegen.compile.EmittedJavac;
import eu.exeris.e2e.codegen.compile.PeerContracts;
import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.kernel.community.events.CommunityEventProvider;
import eu.exeris.kernel.community.events.CommunityJsonEventPayloadCodec;
import eu.exeris.kernel.spi.events.EventDescriptor;
import eu.exeris.kernel.spi.events.EventEngine;
import eu.exeris.kernel.spi.events.EventEngineConfig;
import eu.exeris.kernel.spi.events.EventPayload;
import eu.exeris.kernel.spi.events.codec.EventCodecContext;
import eu.exeris.kernel.spi.events.codec.EventPayloadCodec;
import eu.exeris.kernel.spi.events.codec.EventPayloadCodecRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A producer's {@code events.json}, written by a real producer build, read by a consumer that lists
 * one event of it (ADR-115). The consumer's generated tree is compiled against the pinned kernel
 * with {@code -Xlint:all}, and its subscriber is then run against the Community event engine.
 */
@Tag("e2e")
@Tag("codegen")
@Tag("compile")
@DisplayName("A listed peer event gives a subscriber that compiles and receives the event")
class PeerEventSubscriberE2ETest {

    private static final String CONSUMER_PACKAGE = "eu.exeris.e2e.eventconsumer";
    private static final String PEER_DIRECTORY = "eu/exeris/e2e/eventconsumer/peers/shipping/";
    private static final String PRODUCER_PACKAGE = "eu.exeris.e2e.eventproducer";

    @TempDir
    Path workspace;

    @Test
    @DisplayName("the consumer's tree compiles without a warning, and names no producer type")
    void treeCompiles() throws IOException {
        Path generated = generateConsumer(workspace.resolve("a"), List.of("ParcelDeliveredEvent"));

        List<String> files = javaFiles(generated);
        EmittedJavac.Result result = EmittedJavac.compile(files, workspace.resolve("classes"),
                classpath(workspace.resolve("a")));

        assertThat(result.clean()).as("emitted tree compiles:%n%s", result.render()).isTrue();
        String subscriber = Files.readString(generated.resolve(PEER_DIRECTORY + "ParcelEventSubscriber.java"));
        assertThat(subscriber)
                .contains("import eu.exeris.kernel.spi.events.EventTypeSpec;")
                .contains("import eu.exeris.kernel.spi.events.codec.EventPayloadCodecRegistry;")
                .doesNotContain(PRODUCER_PACKAGE)
                .doesNotContain("org.springframework")
                .doesNotContain("eu.exeris.kernel.core");
        assertThat(files).filteredOn(f -> f.contains("/peers/")).allSatisfy(f ->
                assertThat(read(f)).doesNotContain(PRODUCER_PACKAGE));
    }

    @Test
    @DisplayName("the same contract and consumer write the same bytes twice")
    void deterministic() throws IOException {
        Path first = generateConsumer(workspace.resolve("x"), List.of("ParcelDeliveredEvent"));
        Path second = generateConsumer(workspace.resolve("y"), List.of("ParcelDeliveredEvent"));

        List<String> names = javaFiles(first).stream().map(f -> first.relativize(Path.of(f)).toString()).toList();
        assertThat(names).isNotEmpty();
        for (String name : names) {
            assertThat(read(second.resolve(name).toString())).as(name).isEqualTo(read(first.resolve(name).toString()));
        }
    }

    @Test
    @DisplayName("a listed name the producer's file lacks is refused naming the peer")
    void unknownNameIsRefused() {
        assertThatThrownBy(() -> generateConsumer(workspace.resolve("z"), List.of("ParcelVanished")))
                .hasMessageContaining("peer 'shipping'").hasMessageContaining("ParcelVanished");
    }


    private static final String HARNESS = """
            package eu.exeris.e2e.eventconsumer.peers.shipping;

            import eu.exeris.kernel.spi.events.EventDescriptor;
            import eu.exeris.kernel.spi.events.EventEngine;
            import eu.exeris.kernel.spi.events.codec.EventPayloadCodecRegistry;

            import java.util.List;
            import java.util.concurrent.CopyOnWriteArrayList;
            
            public class RecordingParcelSubscriber extends ParcelEventSubscriber {
                public static final List<Object> SEEN = new CopyOnWriteArrayList<>();

                public RecordingParcelSubscriber(EventEngine engine, EventPayloadCodecRegistry codecs) {
                    super(engine, codecs);
                }

                @Override
                protected void onParcelDeliveredEvent(EventDescriptor descriptor, ParcelDeliveredEventPayload payload) {
                    SEEN.add(payload);
                }
            }
            """;
    private static final int ORDINAL = 2082547108;

    @Test
    @DisplayName("a delivered event reaches on<Event> decoded, an extra member is ignored, and a payload that "
            + "does not decode is dropped without failing the bus")
    void subscriberReceivesTheEvent() throws Exception {
        Path root = workspace.resolve("rt");
        Path generated = generateConsumer(root, List.of("ParcelDeliveredEvent"));
        Path harness = Files.createDirectories(generated.resolve(PEER_DIRECTORY)).resolve("RecordingParcelSubscriber.java");
        Files.writeString(harness, HARNESS);
        Path classes = workspace.resolve("rt-classes");
        EmittedJavac.Result result = EmittedJavac.compile(javaFiles(generated), classes, classpath(root));
        assertThat(result.clean()).as("tree and harness compile:%n%s", result.render()).isTrue();

        EventPayloadCodec codec = new CommunityJsonEventPayloadCodec(tools.jackson.databind.json.JsonMapper.builder().build());
        EventPayloadCodecRegistry registry = EventPayloadCodecRegistry.of(List.of(codec));
        EventEngine engine = new CommunityEventProvider().createEngine(EventEngineConfig.communityDefaults());
        engine.start();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()},
                getClass().getClassLoader())) {
            Class<?> type = loader.loadClass(CONSUMER_PACKAGE + ".peers.shipping.RecordingParcelSubscriber");
            List<Object> seen = seen(type);
            Object subscriber = type.getConstructor(EventEngine.class, EventPayloadCodecRegistry.class)
                    .newInstance(engine, registry);
            type.getMethod("subscribe").invoke(subscriber);

            ReleaseTrackedPayload delivered = publish(engine, codec,
                    Map.of("label", "L1", "weight", 3, "carrier", "extra member"));
            ReleaseTrackedPayload dropped = publish(engine, codec, Map.of("label", "L2", "weight", "not a number"));
            assertThat(delivered.closes()).as("a delivered payload is released once").isEqualTo(1);
            assertThat(dropped.closes()).as("a payload that does not decode is released once").isEqualTo(1);
            assertThat(seen).as("the payload with an extra member decodes; the one that does not is dropped")
                    .hasSize(1);
            assertThat(seen.get(0)).hasToString("ParcelDeliveredEventPayload[label=L1, weight=3]");

            type.getMethod("unsubscribe").invoke(subscriber);
            publish(engine, codec, Map.of("label", "L3", "weight", 1));
            assertThat(seen).as("after unsubscribe nothing is delivered").hasSize(1);

            Object bare = type.getConstructor(EventEngine.class, EventPayloadCodecRegistry.class)
                    .newInstance(engine, null);
            assertThatThrownBy(() -> {
                try {
                    type.getMethod("subscribe").invoke(bare);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            }).isInstanceOf(IllegalStateException.class).hasMessageContaining("ParcelDeliveredEvent");
        } finally {
            engine.close();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> seen(Class<?> type) throws ReflectiveOperationException {
        List<Object> list = (List<Object>) type.getField("SEEN").get(null);
        list.clear();
        return list;
    }

    /** Publishes with the asynchronous {@code publish}, so the handler receives the payload and must release it. */
    private static ReleaseTrackedPayload publish(EventEngine engine, EventPayloadCodec codec,
                                                 Map<String, Object> body) throws InterruptedException {
        EventPayload payload = codec.encode(body, EventCodecContext.json("ParcelDeliveredEvent"));
        return ReleaseTrackedPayload.publishAndAwaitRelease(engine, EventDescriptor.of(1L, 2L, 3L, 4L, ORDINAL,
                EventDescriptor.FLAG_ORDERED, System.currentTimeMillis()), payload);
    }

    private Path generateConsumer(Path root, List<String> listed) throws IOException {
        return generateConsumer(root, listed, PARCEL_PRODUCER);
    }

    /** A consumer generated against the producer whose sources are given. */
    static Path generateConsumer(Path root, List<String> listed, Map<String, String> producer) throws IOException {
        return generateConsumerOf(root, List.of(producerContract(root.resolve("producer"), "shipping", listed, producer)));
    }

    /** A consumer with an {@code Order} of its own, generated against the contracts given. */
    static Path generateConsumerOf(Path root, List<PeerContract> contracts) throws IOException {
        Path classes = root.resolve("consumer/target/classes");
        ProcessorCompiler.compile(root.resolve("consumer/src/main/java"), classes, null, Map.of(
                "eu/exeris/e2e/eventconsumer/domain/Order.java", """
                        package eu.exeris.e2e.eventconsumer.domain;

                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;

                        import java.util.UUID;

                        @ExerisDomain(module = "sales", path = "/orders")
                        public class Order {
                            private UUID id;
                            @Field(label = "Number", required = true)
                            private String number;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }
                            public String getNumber() { return number; }
                            public void setNumber(String number) { this.number = number; }
                        }
                        """));
        Path generated = root.resolve("consumer/src/main/generated/java");
        CodegenPipeline.createDefault().run(classes.resolve("exeris-metadata"), generated, CONSUMER_PACKAGE, false,
                false, contracts);
        return generated;
    }

    /** What a backend's {@code exeris:contract} publishes, read as a consumer that lists {@code listed}. */
    static PeerContract producerContract(Path root, String peer, List<String> listed,
                                            Map<String, String> sources) throws IOException {
        PeerContract read = PeerContracts.read(root, peer, listed, sources);
        Path contract = root.resolve("META-INF/exeris/contract");
        assertThat(new ObjectMapper().readTree(contract.resolve("events.json").toFile()).path("events")).isNotEmpty();
        return read;
    }

    static final Map<String, String> PARCEL_PRODUCER = Map.of(
                "eu/exeris/e2e/eventproducer/domain/Parcel.java", """
                        package eu.exeris.e2e.eventproducer.domain;

                        import eu.exeris.sdk.annotation.DomainEvent;
                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;

                        import java.util.UUID;

                        @ExerisDomain(module = "shipping", path = "/parcels")
                        @DomainEvent(name = "ParcelDelivered", trigger = DomainEvent.Trigger.MANUAL,
                                topic = "shipping.parcels.delivered")
                        public class Parcel {
                            private UUID id;
                            @Field(label = "Label", required = true)
                            private String label;
                            @Field(label = "Weight")
                            private int weight;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }
                            public String getLabel() { return label; }
                            public void setLabel(String label) { this.label = label; }
                            public int getWeight() { return weight; }
                            public void setWeight(int weight) { this.weight = weight; }
                        }
                        """);

    static String classpath(Path root) {
        return System.getProperty("java.class.path") + File.pathSeparator + root.resolve("consumer/target/classes");
    }

    static List<String> javaFiles(Path root) throws IOException {
        try (Stream<Path> tree = Files.walk(root)) {
            return tree.filter(p -> p.toString().endsWith(".java")).map(Path::toString).sorted().toList();
        }
    }

    static String read(String file) {
        try {
            return Files.readString(Path.of(file));
        } catch (IOException e) {
            throw new IllegalStateException(e.toString(), e);
        }
    }
}
