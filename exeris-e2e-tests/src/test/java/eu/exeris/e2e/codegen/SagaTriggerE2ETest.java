package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.EmittedJavac;
import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.tooling.codegen.java.kernel.KernelSagaGenerator;
import eu.exeris.tooling.codegen.java.kernel.SagaTriggerException;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.OpenAPIV3Parser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The trigger of a saga, from the annotation to the emitted application (ADR-113).
 *
 * <p>Four entities written by the real processor, held against {@code contract/saga-trigger/}:
 * {@code Order}, whose saga an {@code EVENT} starts and names its event by {@code sourceName},
 * {@code Refund}, whose saga an {@code EVENT} starts and names its event by {@code topic} alone,
 * {@code Shipment}, whose saga a request starts, and {@code Receipt}, whose saga is
 * {@code MANUAL}. The metadata the processor writes
 * is the contract file; the emitted flows, handler, router, route policy and OpenAPI document say
 * what the contract says; the emitted tree compiles against the pinned kernel and its generated
 * tests pass. {@code saga-trigger.spec.ts} in {@code exeris-codegen-ts} reads the same files and
 * holds the emitted service and detail view to them.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("Saga trigger: the processor's metadata == the contract, and the emitted application serves it")
class SagaTriggerE2ETest {

    private static final String RESOURCE = "/contract/saga-trigger/";
    private static final String BASE_PACKAGE = "eu.exeris.e2e.sagatrigger";
    private static final String DOMAIN_PATH = "eu/exeris/e2e/sagatrigger/domain/";
    private static final String SAGA_PATH = "eu/exeris/e2e/sagatrigger/saga/";
    private static final String HANDLER_PATH = "eu/exeris/e2e/sagatrigger/handler/";
    private static final String CORRELATION_MASK_MOST = "CORRELATION_MASK_MOST";
    private static final String REGISTER_TRIGGER = "registerTrigger";
    private static final String HANDLE_START_SAGA = "handleStartSaga";
    private static final String ENTITY_NAME = "entityName";
    private static final String SAGA_METADATA = "sagaMetadata";
    private static final String SAGA_START = "SagaStart";
    private static final String UNRESOLVED_SOURCE = "EXT-PROC-1038";
    private static final String JSON = ".json";
    private static final String ORDER = "Order";
    private static final String SHIPMENT = "Shipment";
    private static final String REFUND = "Refund";
    private static final String SOURCE = "source";
    private static final String TOPIC = "topic";
    private static final String EVENTS = "events";
    private static final String TITLE = "Title";
    private static final String TRIGGER = "trigger";

    @TempDir
    static Path workspace;

    private static JsonMapper json;
    private static Path entityClasses;
    private static Path metadataDir;
    private static Path generatedMain;
    private static Path generatedTests;
    private static Path compiled;
    private static List<DomainMetadata> domains;

    @BeforeAll
    static void generateAndCompile() throws IOException {
        json = JsonMapper.builder().build();
        entityClasses = workspace.resolve("target/classes");
        generatedMain = workspace.resolve("src/main/generated/java");
        generatedTests = workspace.resolve("src/test/generated/java");
        compiled = workspace.resolve("target/test-classes");

        ProcessorCompiler.compile(workspace.resolve("src"), entityClasses, null, sources());
        metadataDir = entityClasses.resolve("exeris-metadata");
        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        domains = pipeline.loadMetadata(metadataDir);
        pipeline.run(metadataDir, generatedMain, BASE_PACKAGE);
        pipeline.runTests(metadataDir, generatedTests, BASE_PACKAGE);

        List<String> files = new ArrayList<>();
        for (Path root : List.of(generatedMain, generatedTests)) {
            try (Stream<Path> tree = Files.walk(root)) {
                tree.filter(p -> p.toString().endsWith(".java")).map(Path::toString).forEach(files::add);
            }
        }
        EmittedJavac.Result result = EmittedJavac.compile(files, compiled,
                System.getProperty("java.class.path") + File.pathSeparator + entityClasses);
        assertThat(result.clean()).as("the emitted trees must compile cleanly:%n%s", result.render()).isTrue();
    }

    @Test
    @DisplayName("the processor writes the trigger of each saga as the contract file holds it")
    void processorWritesTheContractTriggers() throws IOException {
        for (String entity : List.of(ORDER, REFUND, SHIPMENT, "Receipt")) {
            JsonNode written = json.readTree(metadataDir.resolve(entity + JSON).toFile());
            assertThat(written.get(SAGA_METADATA)).as("sagaMetadata of %s", entity)
                    .isEqualTo(resource("exeris-metadata/" + entity + JSON).get(SAGA_METADATA));
        }
    }

    @Test
    @DisplayName("an EVENT saga subscribes through registerTrigger to the one event of the build its source names")
    void eventFlowSubscribes() throws IOException {
        String flow = read(generatedMain, SAGA_PATH + "OrderFulfilmentFlow.java");

        assertThat(flow)
                .contains("private static final String TRIGGER_EVENT_TYPE = \"OrderPlacedEvent\";")
                .contains("protected ChoreographyDecision onTrigger(EventDescriptor descriptor)")
                .contains("new ChoreographyDecision.Start(initialize(),")
                .contains("public void registerTrigger(EventBus bus)")
                .contains("flowEngine.registerChoreographyMapper(this::onTrigger, List.of(TRIGGER_EVENT_TYPE), bus);")
                .doesNotContain("public UUID start(UUID correlationId)");
        assertMask(flow, "OrderFulfilment");
        assertThat(read(generatedMain, "eu/exeris/e2e/sagatrigger/RuntimeLifecycle.java").replaceAll("\\s+", " "))
                .contains("components.orderFulfilmentFlow().initialize(); components.orderFulfilmentFlow()"
                        + ".registerTrigger(KernelProviders.eventEngine().bus());");
    }

    @Test
    @DisplayName("an EVENT saga that names only a topic subscribes to the one event of the build that carries it")
    void topicResolvesTheSubscription() throws IOException {
        String flow = read(generatedMain, SAGA_PATH + "RefundSettlementFlow.java");

        assertThat(domain(REFUND).sagaMetadata().trigger().source()).isNull();
        assertThat(domain(REFUND).sagaMetadata().trigger().topic()).isEqualTo("refunds.issued");
        assertThat(flow)
                .contains("private static final String TRIGGER_EVENT_TYPE = \"RefundIssuedEvent\";")
                .contains("flowEngine.registerChoreographyMapper(this::onTrigger, List.of(TRIGGER_EVENT_TYPE), bus);");
        assertThat(read(generatedMain, "eu/exeris/e2e/sagatrigger/RuntimeLifecycle.java").replaceAll("\\s+", " "))
                .contains("components.refundSettlementFlow().registerTrigger(KernelProviders.eventEngine().bus());");
    }

    @Test
    @DisplayName("an API saga starts through start(UUID) on a context shaped as the kernel's own Start builds it")
    void apiFlowStarts() throws IOException {
        String flow = read(generatedMain, SAGA_PATH + "ShipmentDispatchFlow.java");

        assertThat(flow)
                .contains("public UUID start(UUID correlationId)")
                .contains("private record StartContext(")
                .contains("FlowState.CREATED")
                .contains("System.nanoTime() + started.timeoutDurationNanos()")
                .doesNotContain(REGISTER_TRIGGER)
                .doesNotContain("TRIGGER_EVENT_TYPE");
        assertMask(flow, "ShipmentDispatch");
    }

    @Test
    @DisplayName("a MANUAL saga is emitted as it is without a trigger: the same bytes")
    void manualFlowIsByteIdenticalToNoTrigger() throws IOException {
        DomainMetadata manual = domain("Receipt");
        Path edited = Files.createDirectories(workspace.resolve("no-trigger"));
        ObjectNode receipt = (ObjectNode) json.readTree(metadataDir.resolve("Receipt.json").toFile());
        ((ObjectNode) receipt.get(SAGA_METADATA)).remove(TRIGGER);
        Files.writeString(edited.resolve("Receipt.json"), json.writeValueAsString(receipt));
        DomainMetadata untriggered = CodegenPipeline.createDefault().loadMetadata(edited).getFirst();

        assertThat(manual.sagaMetadata().trigger()).isNotNull();
        assertThat(untriggered.sagaMetadata().trigger()).isNull();
        GeneratedFile withManual = new KernelSagaGenerator().generate(manual);
        GeneratedFile without = new KernelSagaGenerator().generate(untriggered);
        assertThat(withManual.content()).isEqualTo(without.content())
                .doesNotContain(CORRELATION_MASK_MOST)
                .doesNotContain(REGISTER_TRIGGER)
                .doesNotContain("UUID start(")
                .doesNotContain("TRIGGER_EVENT_TYPE");
        assertThat(read(generatedMain, HANDLER_PATH + "ReceiptHandler.java")).doesNotContain(HANDLE_START_SAGA);
        assertThat(read(generatedMain, HANDLER_PATH + "OrderHandler.java")).doesNotContain(HANDLE_START_SAGA);
    }

    @Test
    @DisplayName("the start route: the handler, the router and the OpenAPI operation say what the contract says")
    void startRouteMatchesTheContract() throws IOException {
        JsonNode contract = resource("trigger-contract.json").get("start");
        String path = "/shipments" + contract.get("path").asString().substring("{base}".length());

        String handler = read(generatedMain, HANDLER_PATH + "ShipmentHandler.java");
        assertThat(handler)
                .contains("public void " + HANDLE_START_SAGA + "(HttpExchange exchange)")
                .contains("sagaFlow.start(id)")
                .contains("exchange.respond(HttpStatus.ACCEPTED, new SagaStart(instanceId, id))")
                .contains("catch (FlowEngineException e)")
                .contains("exchange.respond(HttpStatus.SERVICE_UNAVAILABLE)")
                .contains("public static record " + SAGA_START + "(UUID instanceId, UUID correlationId)");
        assertThat(read(generatedMain, "eu/exeris/e2e/sagatrigger/RuntimeLifecycle.java").replaceAll("\\s+", " "))
                .contains("routerBuilder.route(HttpMethod.POST, \"" + path + "\", shipmentHandler::handleStartSaga);");

        OpenAPI document = new OpenAPIV3Parser().readContents(
                read(generatedMain, "openapi/shipment-api.yaml")).getOpenAPI();
        var operation = document.getPaths().get(path).getPost();
        assertThat(operation.getOperationId()).isEqualTo(contract.get("operation").asString());
        assertThat(operation.getRequestBody()).isNull();
        assertThat(operation.getResponses().keySet())
                .containsExactlyElementsOf(contract.get("responses").propertyNames());
        assertThat(operation.getResponses().get("202").getContent().get("application/json").getSchema().get$ref())
                .isEqualTo("#/components/schemas/ShipmentSagaStart");
        assertThat(document.getComponents().getSchemas().get("ShipmentSagaStart").getRequired())
                .containsExactlyInAnyOrderElementsOf(contract.get("required").valueStream().map(JsonNode::asString).toList());
    }

    @Test
    @DisplayName("the generated tests of the four entities compile against the emitted flows and pass")
    void generatedTestsPass() throws Exception {
        List<String> executed = new ArrayList<>();
        try (URLClassLoader appLoader = new URLClassLoader(
                new URL[]{compiled.toUri().toURL(), entityClasses.toUri().toURL()},
                SagaTriggerE2ETest.class.getClassLoader())) {
            Launcher launcher = LauncherFactory.create();
            SummaryGeneratingListener summaryListener = new SummaryGeneratingListener();
            TestExecutionListener names = new TestExecutionListener() {
                @Override
                public void executionFinished(TestIdentifier id, TestExecutionResult result) {
                    if (id.isTest() && result.getStatus() == TestExecutionResult.Status.SUCCESSFUL) {
                        id.getSource().filter(MethodSource.class::isInstance).map(MethodSource.class::cast)
                                .ifPresent(m -> executed.add(m.getClassName() + "#" + m.getMethodName()));
                    }
                }
            };
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(appLoader);
            try {
                launcher.execute(LauncherDiscoveryRequestBuilder.request()
                        .selectors(DiscoverySelectors.selectPackage(BASE_PACKAGE))
                        .build(), summaryListener, names);
            } finally {
                Thread.currentThread().setContextClassLoader(previous);
            }
            TestExecutionSummary summary = summaryListener.getSummary();
            StringWriter failures = new StringWriter();
            summary.printFailuresTo(new PrintWriter(failures), 20);
            assertThat(summary.getTestsFailedCount()).as("generated-test failures:%n%s", failures).isZero();
        }

        String flow = BASE_PACKAGE + ".saga.";
        String handler = BASE_PACKAGE + ".handler.ShipmentHandlerTest#";
        assertThat(executed).contains(
                flow + "OrderFulfilmentFlowTest#registerTriggerSubscribesExactlyTheTriggerEvent",
                flow + "OrderFulfilmentFlowTest#onTriggerStartsTheInstanceOfTheEventsStream",
                flow + "RefundSettlementFlowTest#registerTriggerSubscribesExactlyTheTriggerEvent",
                flow + "ShipmentDispatchFlowTest#startSchedulesTheInitializedPlanUnderTheAggregatesInstanceId",
                handler + "handleStartSagaRespondsAcceptedWithTheInstanceAndTheCorrelationId",
                handler + "handleStartSagaRespondsWithTheSameIdsOnARepeatedStart",
                handler + "handleStartSagaRespondsNotFoundWhenTheEntityIsAbsent",
                handler + "handleStartSagaRespondsBadRequestOnAMalformedId",
                handler + "handleStartSagaRespondsServiceUnavailableWhenTheFlowEngineRefuses")
                .noneMatch(name -> name.contains("ReceiptFlowTest#registerTrigger")
                || name.contains("ReceiptArchiveFlowTest#registerTrigger")
                || name.contains("ReceiptHandlerTest#handleStartSaga"));
    }

    @Test
    @DisplayName("the pipeline refuses a SCHEDULED trigger with EXT-PROC-1036 before it writes anything")
    void pipelineRefusesScheduled() throws IOException {
        Path edited = editedCopy("scheduled", saga -> ((ObjectNode) saga.get(TRIGGER)).put("type", "SCHEDULED"),
                SHIPMENT);
        Path out = workspace.resolve("scheduled-out");
        CodegenPipeline pipeline = CodegenPipeline.createDefault();

        assertThatThrownBy(() -> pipeline.run(edited, out, BASE_PACKAGE))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining("EXT-PROC-1036")
                .hasMessageContaining("kernel ADR-057 Amendment A1");
        assertThat(out).doesNotExist();
    }

    @Test
    @DisplayName("the pipeline refuses an EVENT source that matches no event, and one that matches two, with EXT-PROC-1038")
    void pipelineRefusesAnUnresolvedSource() throws IOException {
        Path none = editedCopy("no-event", saga -> ((ObjectNode) saga.get(TRIGGER)).put(SOURCE, "com.other.Nothing"),
                ORDER);
        Path noneOut = workspace.resolve("none-out");
        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        assertThatThrownBy(() -> pipeline.run(none, noneOut, BASE_PACKAGE))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining(UNRESOLVED_SOURCE)
                .hasMessageContaining("com.other.Nothing")
                .hasMessageContaining("no @DomainEvent in this build has that type name");
        assertThat(noneOut).doesNotExist();

        Path two = editedCopy("two-events", saga -> { }, ORDER);
        shareEvent(two, ORDER, SHIPMENT, null);
        Path twoOut = workspace.resolve("two-out");
        assertThatThrownBy(() -> pipeline.run(two, twoOut, BASE_PACKAGE))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining(UNRESOLVED_SOURCE)
                .hasMessageContaining("Order.OrderPlacedEvent and Shipment.OrderPlacedEvent");
    }

    @Test
    @DisplayName("the pipeline refuses an EVENT topic that no event carries, and one that two carry, with EXT-PROC-1038")
    void pipelineRefusesAnUnresolvedTopic() throws IOException {
        Path none = editedCopy("no-topic", saga -> ((ObjectNode) saga.get(TRIGGER)).put(TOPIC, "refunds.unknown"),
                REFUND);
        Path noTopicOut = workspace.resolve("no-topic-out");
        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        assertThatThrownBy(() -> pipeline.run(none, noTopicOut, BASE_PACKAGE))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining(UNRESOLVED_SOURCE)
                .hasMessageContaining("names the topic refunds.unknown")
                .hasMessageContaining("no @DomainEvent in this build has that topic");
        assertThat(noTopicOut).doesNotExist();

        Path two = editedCopy("two-topics", saga -> { }, REFUND);
        shareEvent(two, REFUND, SHIPMENT, "ShipmentRefunded");
        Path twoTopicsOut = workspace.resolve("two-topics-out");
        assertThatThrownBy(() -> pipeline.run(two, twoTopicsOut, BASE_PACKAGE))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining(UNRESOLVED_SOURCE)
                .hasMessageContaining("the topic refunds.issued, which is carried by "
                        + "Refund.RefundIssuedEvent and Shipment.ShipmentRefundedEvent; name the event by sourceName");
        assertThat(twoTopicsOut).doesNotExist();
    }

    @Test
    @DisplayName("the pipeline reads no topic of a trigger that names its source")
    void pipelineIgnoresTheTopicOfANamedSource() throws IOException {
        Path named = editedCopy("named-source", saga -> ((ObjectNode) saga.get(TRIGGER)).put(TOPIC, "no.such.topic"),
                ORDER);
        Path out = workspace.resolve("named-source-out");

        CodegenPipeline.createDefault().run(named, out, BASE_PACKAGE);

        assertThat(read(out, SAGA_PATH + "OrderFulfilmentFlow.java"))
                .contains("private static final String TRIGGER_EVENT_TYPE = \"OrderPlacedEvent\";");
    }

    /**
     * Adds to {@code to} a copy of the first event of {@code from}, under {@code renamed} when it is
     * not {@code null}, so that two events of the build carry the same type name or topic.
     */
    private static void shareEvent(Path dir, String from, String to, String renamed) throws IOException {
        ObjectNode event = (ObjectNode) json.readTree(dir.resolve(from + JSON).toFile()).get(EVENTS).get(0).deepCopy();
        if (renamed != null) {
            event.put("name", renamed);
        }
        ObjectNode target = (ObjectNode) json.readTree(dir.resolve(to + JSON).toFile());
        target.putArray(EVENTS).add(event);
        Files.writeString(dir.resolve(to + JSON), json.writeValueAsString(target));
    }

    @Test
    @DisplayName("the processor refuses SCHEDULED, API on a standalone saga and an EVENT trigger with no event")
    void processorRefusals() throws IOException {
        Map<String, String> standalone = new LinkedHashMap<>();
        standalone.put("com/x/Standalone.java", saga("Standalone", "API", ""));
        Map<String, String> scheduled = new LinkedHashMap<>();
        scheduled.put("com/x/Scheduled.java", saga("Scheduled", "SCHEDULED", ", schedule = \"0 0 * * *\""));
        Map<String, String> noEvent = new LinkedHashMap<>();
        noEvent.put("com/x/NoEvent.java", saga("NoEvent", "EVENT", ""));

        assertRefused("standalone", standalone, "EXT-PROC-1037");
        assertRefused("scheduled", scheduled, "EXT-PROC-1036");
        assertRefused("no-event", noEvent, UNRESOLVED_SOURCE);
    }

    private static void assertRefused(String name, Map<String, String> sources, String id) throws IOException {
        ProcessorCompiler.Result result = ProcessorCompiler.run(workspace.resolve("refused-" + name + "/src"),
                workspace.resolve("refused-" + name + "/classes"), null, sources, List.of());
        assertThat(result.success()).as("%s compiles", name).isFalse();
        assertThat(result.diagnostics()).extracting(d -> d.getMessage(null))
                .anyMatch(message -> message.contains(id));
    }

    private static String saga(String name, String type, String extra) {
        return """
                package com.x;

                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                @Saga(name = "%s", trigger = @Saga.SagaTrigger(type = Saga.SagaTrigger.TriggerType.%s%s))
                public class %s {
                    @SagaStep(order = 1, name = "run", service = "svc", command = "cmd")
                    public void run() {}
                }
                """.formatted(name, type, extra, name);
    }

    /** The processor's metadata copied to a fresh directory, with {@code edit} applied to the saga of {@code entity}. */
    private static Path editedCopy(String name, java.util.function.Consumer<ObjectNode> edit, String entity)
            throws IOException {
        Path copy = Files.createDirectories(workspace.resolve("edited-" + name));
        try (Stream<Path> files = Files.list(metadataDir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                ObjectNode root = (ObjectNode) json.readTree(file.toFile());
                if (entity.equals(root.get(ENTITY_NAME).asString())) {
                    edit.accept((ObjectNode) root.get(SAGA_METADATA));
                }
                Files.writeString(copy.resolve(file.getFileName().toString()), json.writeValueAsString(root));
            }
        }
        return copy;
    }

    /** The mask of the definition, computed here and not read back from the emitter. */
    private static void assertMask(String flow, String definitionName) {
        UUID seed = UUID.nameUUIDFromBytes(("exeris-saga:" + definitionName).getBytes(StandardCharsets.UTF_8));
        long most = seed.getMostSignificantBits() & ~0xF000L;
        long least = seed.getLeastSignificantBits() & 0x3FFF_FFFF_FFFF_FFFFL;
        assertThat(flow)
                .contains("private static final long CORRELATION_MASK_MOST = 0x" + "%016x".formatted(most) + "L;")
                .contains("private static final long CORRELATION_MASK_LEAST = 0x" + "%016x".formatted(least) + "L;");
    }

    private static DomainMetadata domain(String entity) {
        return domains.stream().filter(d -> d.entityName().equals(entity)).findFirst().orElseThrow();
    }

    private static String read(Path root, String relative) throws IOException {
        return Files.readString(root.resolve(relative));
    }

    private static JsonNode resource(String name) throws IOException {
        try (InputStream in = SagaTriggerE2ETest.class.getResourceAsStream(RESOURCE + name)) {
            assertThat(in).as("%s%s on the test classpath", RESOURCE, name).isNotNull();
            return json.readTree(in);
        }
    }

    private static Map<String, String> sources() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put(DOMAIN_PATH + "Order.java", """
                package eu.exeris.e2e.sagatrigger.domain;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;
                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                import java.util.UUID;

                @ExerisDomain(module = "orders", path = "/orders")
                @DomainEvent(name = "OrderPlaced", trigger = DomainEvent.Trigger.CREATE, topic = "orders.placed")
                @Saga(name = "OrderFulfilment", timeout = "PT30M", trigger = @Saga.SagaTrigger(
                        type = Saga.SagaTrigger.TriggerType.EVENT, sourceName = "OrderPlacedEvent"))
                public class Order {

                    private UUID id;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }

                    @Field(label = "Title")
                    private String title;
                    public String getTitle() { return title; }
                    public void setTitle(String title) { this.title = title; }

                    @SagaStep(order = 1, name = "reserve", service = "inventory", command = "Reserve",
                            compensation = "release")
                    public void reserve() {}

                    public void release() {}

                    @SagaStep(order = 2, name = "charge", service = "payments", command = "Charge")
                    public void charge() {}
                }
                """);
        sources.put(DOMAIN_PATH + "Refund.java", """
                package eu.exeris.e2e.sagatrigger.domain;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;
                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                import java.util.UUID;

                @ExerisDomain(module = "refunds", path = "/refunds")
                @DomainEvent(name = "RefundIssued", trigger = DomainEvent.Trigger.CREATE, topic = "refunds.issued")
                @Saga(name = "RefundSettlement", trigger = @Saga.SagaTrigger(
                        type = Saga.SagaTrigger.TriggerType.EVENT, topic = "refunds.issued"))
                public class Refund {

                    private UUID id;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }

                    @Field(label = "Title")
                    private String title;
                    public String getTitle() { return title; }
                    public void setTitle(String title) { this.title = title; }

                    @SagaStep(order = 1, name = "settle", service = "payments", command = "Settle")
                    public void settle() {}
                }
                """);
        sources.put(DOMAIN_PATH + "Shipment.java", """
                package eu.exeris.e2e.sagatrigger.domain;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;
                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                import java.util.UUID;

                @ExerisDomain(module = "shipping", path = "/shipments")
                @Saga(name = "ShipmentDispatch", timeout = "PT30M", trigger = @Saga.SagaTrigger(
                        type = Saga.SagaTrigger.TriggerType.API))
                public class Shipment {

                    private UUID id;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }

                    @Field(label = "Title")
                    private String title;
                    public String getTitle() { return title; }
                    public void setTitle(String title) { this.title = title; }

                    @SagaStep(order = 1, name = "pack", service = "warehouse", command = "Pack")
                    public void pack() {}

                    @SagaStep(order = 2, name = "ship", service = "carrier", command = "Ship")
                    public void ship() {}
                }
                """);
        sources.put(DOMAIN_PATH + "Receipt.java", """
                package eu.exeris.e2e.sagatrigger.domain;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;
                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                import java.util.UUID;

                @ExerisDomain(module = "billing", path = "/receipts")
                @Saga(name = "ReceiptArchive", trigger = @Saga.SagaTrigger(
                        type = Saga.SagaTrigger.TriggerType.MANUAL))
                public class Receipt {

                    private UUID id;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }

                    @Field(label = "Title")
                    private String title;
                    public String getTitle() { return title; }
                    public void setTitle(String title) { this.title = title; }

                    @SagaStep(order = 1, name = "archive", service = "archive", command = "Archive")
                    public void archive() {}
                }
                """);
        return sources;
    }
}
