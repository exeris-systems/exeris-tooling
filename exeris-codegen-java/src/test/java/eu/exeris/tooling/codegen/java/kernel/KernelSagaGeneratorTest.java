package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.SagaMetadata;
import eu.exeris.sdk.sourcemodel.ast.SagaStepMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Per-generator test for {@link KernelSagaGenerator} (emits the per-entity
 * {@code *Flow} skeleton against Open-Core SPI {@code spi.flow.FlowEngine}
 * + {@code spi.flow.FlowDefinitionBuilder} + {@code spi.flow.model.*}).
 */
@DisplayName("KernelSagaGenerator")
class KernelSagaGeneratorTest {

    private KernelGeneratorStrategy strategy;

    @BeforeEach
    void setup() {
        strategy = new KernelGeneratorStrategy();
    }

    @Test
    @DisplayName("Should generate SagaFlow skeleton emitting against Open-Core SPI FlowEngine")
    void shouldGenerateSagaFlow() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.builder("OrderFulfillment")
                        .timeout("PT45M")
                        .maxRetries(5)
                        .steps(List.of(
                                SagaStepMetadata.builder("reserve-inventory", 0)
                                        .compensation("restoreInventory")
                                        .build(),
                                SagaStepMetadata.simple("send-email", 1, null)))
                        .build())
                .build();

        List<GeneratedFile> files = strategy.generate(metadata);

        GeneratedFile sagaFlow = files.stream()
                .filter(f -> f.artifactType() == ArtifactType.SAGA)
                .findFirst()
                .orElseThrow();

        assertThat(sagaFlow.className()).isEqualTo("OrderFulfillmentFlow");
        assertThat(sagaFlow.packageName()).isEqualTo("com.example.saga");
        assertThat(sagaFlow.content())
                .contains("import eu.exeris.kernel.spi.flow.FlowEngine")
                .contains("import eu.exeris.kernel.spi.flow.FlowDefinitionBuilder")
                .contains("import eu.exeris.kernel.spi.flow.model.FlowContext")
                .contains("import eu.exeris.kernel.spi.flow.model.FlowExecutionPlan")
                .contains("import eu.exeris.kernel.spi.flow.model.FlowOutcome")
                .contains("public class OrderFulfillmentFlow")
                .contains("private static final String DEFINITION_NAME = \"OrderFulfillment\"")
                .contains("private static final long TIMEOUT_NANOS = Duration.parse(\"PT45M\").toNanos()")
                .contains("private static final int MAX_RETRIES = 5")
                .contains("public OrderFulfillmentFlow(FlowEngine flowEngine)")
                .contains("public synchronized FlowExecutionPlan initialize()")
                .contains("FlowDefinitionBuilder builder = flowEngine.plans().newDefinition(DEFINITION_NAME)")
                .contains("builder.step(\"reserve-inventory\", this::reserveInventory, this::restoreInventory)")
                .contains("builder.step(\"send-email\", this::sendEmail, null)")
                .contains("builder.transition(0, 1)")
                .contains("builder.timeoutDuration(TIMEOUT_NANOS).maxRetries(MAX_RETRIES)")
                .contains("flowEngine.plans().compile(builder.build())")
                .contains("public void schedule(FlowContext context)")
                .contains("flowEngine.scheduler().schedule(initialize(), context)")
                .contains("protected FlowOutcome reserveInventory(FlowContext context)")
                .contains("protected FlowOutcome restoreInventory(FlowContext context)")
                .contains("protected FlowOutcome sendEmail(FlowContext context)")
                .contains("return FlowOutcome.CONTINUE");
    }

    @Test
    @DisplayName("Should not emit SagaFlow when no saga metadata is declared")
    void shouldSkipSagaWhenNoSagaMetadata() {
        DomainMetadata metadata = DomainMetadata.builder("Tenant", "com.example.domain")
                .build();

        List<GeneratedFile> files = strategy.generate(metadata);

        assertThat(files).isNotEmpty()
                .extracting(GeneratedFile::artifactType)
                .doesNotContain(ArtifactType.SAGA);
    }

    @Test
    @DisplayName("Should emit a placeholder step when saga declares no steps")
    void shouldEmitPlaceholderWhenNoSteps() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.simple("OrderSaga"))
                .build();

        List<GeneratedFile> files = strategy.generate(metadata);

        String sagaFlow = files.stream()
                .filter(f -> f.artifactType() == ArtifactType.SAGA)
                .findFirst().orElseThrow().content();
        assertThat(sagaFlow)
                .contains("builder.step(\"process\", this::process, null)")
                .contains("protected FlowOutcome process(FlowContext context)");
    }

    @Test
    @DisplayName("Should reject step names that normalise to the same Java method identifier")
    void shouldRejectNormalisedStepNameCollision() {
        // "my-step" and "my_step" both normalise to camelCase "myStep";
        // a raw-name check would miss this. The guard runs on the
        // emitted method names, so it catches the collision.
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.builder("OrderSaga")
                        .steps(List.of(
                                SagaStepMetadata.simple("my-step", 0, null),
                                SagaStepMetadata.simple("my_step", 1, null)))
                        .build())
                .build();

        assertThatThrownBy(() -> strategy.generate(metadata))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Saga step method-name collision")
                .hasMessageContaining("myStep");
    }

    @Test
    @DisplayName("Should reject action-vs-compensation method-name collision across steps")
    void shouldRejectActionVsCompensationCollision() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.builder("OrderSaga")
                        .steps(List.of(
                                SagaStepMetadata.simple("rollback", 0, null),
                                SagaStepMetadata.builder("foo", 1)
                                        .compensation("rollback")
                                        .build()))
                        .build())
                .build();

        assertThatThrownBy(() -> strategy.generate(metadata))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Saga step method-name collision")
                .hasMessageContaining("rollback");
    }

    @Test
    @DisplayName("two steps naming one compensation share one emitted method, registered for both")
    void sharedCompensationIsEmittedOnceAndRegisteredForEachStep() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.builder("OrderSaga")
                        .steps(List.of(
                                SagaStepMetadata.builder("reserve", 1).compensation("rollback").build(),
                                SagaStepMetadata.builder("charge", 2).compensation("rollback").build()))
                        .build())
                .build();

        String sagaFlow = strategy.generate(metadata).stream()
                .filter(f -> f.artifactType() == ArtifactType.SAGA)
                .findFirst().orElseThrow().content();
        assertThat(sagaFlow)
                .contains("builder.step(\"reserve\", this::reserve, this::rollback)")
                .contains("builder.step(\"charge\", this::charge, this::rollback)");
        assertThat(sagaFlow.split("protected FlowOutcome rollback\\(", -1)).hasSize(2);
    }

    @Test
    @DisplayName("a declared maxRetries = 0 stays 0 in emitted MAX_RETRIES")
    void declaredMaxRetriesZeroIsKept() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.builder("OrderSaga")
                        .maxRetries(0)
                        .build())
                .build();

        List<GeneratedFile> files = strategy.generate(metadata);
        String sagaFlow = files.stream()
                .filter(f -> f.artifactType() == ArtifactType.SAGA)
                .findFirst().orElseThrow().content();
        assertThat(sagaFlow)
                .contains("private static final int MAX_RETRIES = 0");
    }

    @Test
    @DisplayName("an absent timeout emits no TIMEOUT_NANOS and no timeoutDuration call")
    void absentTimeoutEmitsNoTimeoutDurationCall() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.builder("OrderSaga")
                        .timeout(null)
                        .build())
                .build();

        List<GeneratedFile> files = strategy.generate(metadata);
        String sagaFlow = files.stream()
                .filter(f -> f.artifactType() == ArtifactType.SAGA)
                .findFirst().orElseThrow().content();
        assertThat(sagaFlow)
                .doesNotContain("TIMEOUT_NANOS")
                .doesNotContain("timeoutDuration(")
                .contains("builder.maxRetries(MAX_RETRIES)");
    }

    // --- kernel ADR-064: @Saga.version reaches the flow definition -----------------------------

    @Test
    @DisplayName("K5: a saga at the default version 1 emits no version — byte-identical to an explicit version(1)")
    void unversionedSagaEmitsNoVersion() {
        // Version 1 is FlowDefinition.INITIAL_VERSION, what an unversioned builder produces anyway.
        // Emitting nothing keeps every saga that declares no version byte-identical, and keeps the
        // call off engines whose builder does not override the throwing default.
        String byDefault = sagaFlow(sagaVersioned(null));
        String explicitOne = sagaFlow(sagaVersioned(1));

        assertThat(explicitOne).isEqualTo(byDefault);
        assertThat(byDefault)
                .doesNotContain("DEFINITION_VERSION")
                .doesNotContain(".version(")
                .contains("FlowDefinitionBuilder builder = flowEngine.plans().newDefinition(DEFINITION_NAME);");
    }

    @Test
    @DisplayName("K5: a declared version > 1 emits DEFINITION_VERSION and builder.version(...) before the plan is compiled")
    void versionedSagaDeclaresItsVersion() {
        String flow = sagaFlow(sagaVersioned(3));

        assertThat(flow)
                .contains("private static final int DEFINITION_VERSION = 3;")
                .contains("From {@code @Saga(version = 3)}")
                .contains("builder.version(DEFINITION_VERSION);");
        // The identity pair sits together, and the version is told to the builder after it exists
        // and before build() — a call placed after build() would compile and version nothing.
        assertThat(flow.indexOf("DEFINITION_VERSION = 3"))
                .isGreaterThan(flow.indexOf("DEFINITION_NAME = \"OrderFulfillment\""))
                .isLessThan(flow.indexOf("TIMEOUT_NANOS ="));
        assertThat(flow.indexOf("builder.version(DEFINITION_VERSION);"))
                .isGreaterThan(flow.indexOf("newDefinition(DEFINITION_NAME);"))
                .isLessThan(flow.indexOf("builder.step("))
                .isLessThan(flow.indexOf("compile(builder.build())"));
    }

    @Test
    @DisplayName("K5: declaring a version is purely additive — the field and the call, nothing else moves")
    void versionIsPurelyAdditive() {
        List<String> unversioned = sagaFlow(sagaVersioned(null)).lines().toList();
        List<String> versioned = sagaFlow(sagaVersioned(7)).lines().toList();

        // Walk the versioned flow in order, consuming the unversioned one as a subsequence: every
        // line that does not advance it was added. Order-aware, so a moved or rewritten line shows
        // up as both an unconsumed original and an extra rather than hiding behind a set match.
        List<String> added = new ArrayList<>();
        int next = 0;
        for (String line : versioned) {
            if (next < unversioned.size() && line.equals(unversioned.get(next))) {
                next++;
            } else {
                added.add(line);
            }
        }
        assertThat(next)
                .as("every line of the unversioned flow survives, in order")
                .isEqualTo(unversioned.size());
        assertThat(added).containsExactly(
                "    /**",
                "     * From {@code @Saga(version = 7)}. With {@link #DEFINITION_NAME} it is",
                "     * this plan's identity in the kernel plan catalog (ADR-064): a parked",
                "     * instance resumes only on the version it parked under, and moving it",
                "     * across versions takes a registered migration.",
                "     */",
                "    private static final int DEFINITION_VERSION = 7;",
                "",
                "        builder.version(DEFINITION_VERSION);");
    }

    @Test
    @DisplayName("K5: a version below 1 is refused at generation time, not at the saga's first initialize()")
    void versionBelowOneIsRefused() {
        assertThatThrownBy(() -> strategy.generate(sagaVersioned(0)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Saga 'OrderFulfillment' on entity 'Order' declares version 0")
                .hasMessageContaining("FlowDefinition.INITIAL_VERSION");
        assertThatThrownBy(() -> strategy.generate(sagaVersioned(-2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares version -2");
    }

    /** The two-step saga from {@link #shouldGenerateSagaFlow()}; {@code null} leaves the builder default. */
    private static DomainMetadata sagaVersioned(Integer version) {
        SagaMetadata.Builder saga = SagaMetadata.builder("OrderFulfillment")
                .steps(List.of(
                        SagaStepMetadata.builder("reserve-inventory", 0)
                                .compensation("restoreInventory")
                                .build(),
                        SagaStepMetadata.simple("send-email", 1, null)));
        if (version != null) {
            saga.version(version);
        }
        return DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(saga.build())
                .build();
    }

    private String sagaFlow(DomainMetadata metadata) {
        return strategy.generate(metadata).stream()
                .filter(f -> f.artifactType() == ArtifactType.SAGA)
                .findFirst().orElseThrow().content();
    }

    @Test
    @DisplayName("A saga and a step that declare no description emit no description paragraph")
    void emptyDescriptionsEmitNothing() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.builder("OrderFulfillment")
                        .steps(List.of(SagaStepMetadata.builder("reserve", 0).description("  ").build()))
                        .build())
                .build();

        String source = sagaSource(metadata);

        assertThat(source).doesNotContain("<p>  ")
                .contains(" * Generated saga skeleton for Order.\n * <p>Subclass and override")
                .contains("     * Action for saga step {@code reserve}.\n     * <p>Default implementation");
    }

    @Test
    @DisplayName("A description reaches the Javadoc of the flow class and of the step method, escaped")
    void descriptionsReachTheJavadocEscaped() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(SagaMetadata.builder("OrderFulfillment")
                        .description("Fulfils */ an order\n{@link X} <b>now</b> & @deprecated")
                        .steps(List.of(SagaStepMetadata.builder("reserve", 0)
                                .description("Holds */ stock\\u002a/ @author x {@code y}")
                                .build()))
                        .build())
                .build();

        String source = sagaSource(metadata);

        assertThat(source)
                .contains("<p>Fulfils *&#47; an order &#123;&#64;link X&#125; &lt;b&gt;now&lt;/b&gt; &amp; &#64;deprecated")
                .contains("<p>Holds *&#47; stock&#92;u002a/ &#64;author x &#123;&#64;code y&#125;");
        assertThat(source).doesNotContain("Fulfils */").doesNotContain("Holds */")
                .doesNotContain("{@link X}").doesNotContain("@author");
    }

    private static DomainMetadata triggered(String sagaName, SagaMetadata.SagaTrigger trigger,
                                            DomainEventMetadata... events) {
        return DomainMetadata.builder("Order", "com.example.domain")
                .events(List.of(events))
                .sagaMetadata(SagaMetadata.builder(sagaName)
                        .steps(List.of(SagaStepMetadata.simple("reserve", 0, null)))
                        .trigger(trigger)
                        .build())
                .build();
    }

    private static SagaMetadata.SagaTrigger trigger(SagaMetadata.TriggerType type, String source) {
        return new SagaMetadata.SagaTrigger(type, source, null, null, null);
    }

    private static SagaMetadata.SagaTrigger topicTrigger(String source, String topic) {
        return new SagaMetadata.SagaTrigger(SagaMetadata.TriggerType.EVENT, source, topic, null, null);
    }

    private static DomainEventMetadata eventOnTopic(String name, String topic) {
        return DomainEventMetadata.builder(name).topic(topic).build();
    }

    @Test
    @DisplayName("an EVENT trigger emits the mask, the correlation rule and the subscription to the one event it names")
    void eventTriggerEmitsTheSubscription() {
        String source = sagaSource(triggered("OrderFulfilment",
                trigger(SagaMetadata.TriggerType.EVENT, "com.example.domain.OrderPlaced"),
                DomainEventMetadata.simple("OrderPlaced")));

        java.util.UUID seed = java.util.UUID.nameUUIDFromBytes(
                "exeris-saga:OrderFulfilment".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(source)
                .contains("private static final long CORRELATION_MASK_MOST = 0x"
                        + "%016x".formatted(seed.getMostSignificantBits() & ~0xF000L) + "L;")
                .contains("private static final long CORRELATION_MASK_LEAST = 0x"
                        + "%016x".formatted(seed.getLeastSignificantBits() & 0x3FFF_FFFF_FFFF_FFFFL) + "L;")
                .contains("private static final String TRIGGER_EVENT_TYPE = \"OrderPlacedEvent\";")
                .contains("public static UUID instanceId(UUID correlationId)")
                .contains("protected static UUID correlationId(FlowContext context)")
                .contains("protected ChoreographyDecision onTrigger(EventDescriptor descriptor)")
                .contains("descriptor.streamIdHigh() ^ CORRELATION_MASK_MOST")
                .contains("descriptor.streamIdLow() ^ CORRELATION_MASK_LEAST")
                .contains("public void registerTrigger(EventBus bus)")
                .contains("flowEngine.registerChoreographyMapper(this::onTrigger, List.of(TRIGGER_EVENT_TYPE), bus)")
                .contains("With a snapshot store bound")
                .doesNotContain("public UUID start(UUID correlationId)");
    }

    @Test
    @DisplayName("an API trigger emits start(UUID) over a context shaped as the kernel's own Start builds it")
    void apiTriggerEmitsStart() {
        String source = sagaSource(triggered("OrderFulfilment", trigger(SagaMetadata.TriggerType.API, null)));

        assertThat(source)
                .contains("public UUID start(UUID correlationId)")
                .contains("private record StartContext(")
                .contains("FlowState state")
                .contains("DEFINITION_NAME, 0, FlowState.CREATED,")
                .contains("System.nanoTime() + started.timeoutDurationNanos()")
                .contains("public static UUID instanceId(UUID correlationId)")
                .doesNotContain("registerTrigger")
                .doesNotContain("TRIGGER_EVENT_TYPE");
    }

    @Test
    @DisplayName("a MANUAL trigger and an absent one are emitted as the same bytes, without a trigger member")
    void manualTriggerChangesNothing() {
        String manual = sagaSource(triggered("OrderFulfilment", trigger(SagaMetadata.TriggerType.MANUAL, null)));
        String absent = sagaSource(triggered("OrderFulfilment", null));

        assertThat(manual).isEqualTo(absent)
                .doesNotContain("CORRELATION_MASK").doesNotContain("registerTrigger").doesNotContain("start(")
                .doesNotContain("StartContext");
    }

    @Test
    @DisplayName("two definitions over one aggregate are masked differently, and the version is not part of the mask")
    void maskFollowsTheDefinitionName() {
        long[] first = SagaTriggers.mask("OrderFulfilment");

        assertThat(SagaTriggers.mask("OrderRefund")).isNotEqualTo(first);
        assertThat(SagaTriggers.mask("OrderFulfilment")).isEqualTo(first);
        assertThat(first[0] & 0xF000L).as("version nibble cleared").isZero();
        assertThat(first[1] >>> 62).as("variant cleared").isZero();
    }

    @Test
    @DisplayName("a SCHEDULED trigger is refused with EXT-PROC-1036")
    void scheduledTriggerRefused() {
        DomainMetadata saga = triggered("OrderFulfilment",
                trigger(SagaMetadata.TriggerType.SCHEDULED, null));

        assertThatThrownBy(() -> sagaSource(saga))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining("EXT-PROC-1036");
    }

    @Test
    @DisplayName("an EVENT source that names no event of the build is refused with EXT-PROC-1038")
    void unresolvedEventSourceRefused() {
        DomainMetadata saga = triggered("OrderFulfilment",
                trigger(SagaMetadata.TriggerType.EVENT, "com.other.Nothing"), DomainEventMetadata.simple("OrderPlaced"));

        assertThatThrownBy(() -> sagaSource(saga))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining("EXT-PROC-1038")
                .hasMessageContaining("no @DomainEvent in this build has that type name");
    }

    @Test
    @DisplayName("an EVENT trigger that names no source and no topic is refused with EXT-PROC-1038")
    void eventTriggerWithoutAnythingRefused() {
        DomainMetadata saga = triggered("OrderFulfilment", trigger(SagaMetadata.TriggerType.EVENT, null));

        assertThatThrownBy(() -> sagaSource(saga))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining("EXT-PROC-1038")
                .hasMessageContaining("names no event: set source, sourceName or topic");
    }

    @Test
    @DisplayName("an EVENT trigger that names only a topic subscribes to the one event that carries it")
    void topicResolvesTheEvent() {
        String source = sagaSource(triggered("OrderFulfilment", topicTrigger(null, "orders.placed"),
                eventOnTopic("OrderPlaced", "orders.placed"), eventOnTopic("OrderShipped", "orders.shipped")));

        assertThat(source).contains("private static final String TRIGGER_EVENT_TYPE = \"OrderPlacedEvent\";");
    }

    @Test
    @DisplayName("a named source resolves the event and its topic is not read")
    void namedSourceIgnoresTheTopic() {
        String source = sagaSource(triggered("OrderFulfilment", topicTrigger("OrderPlaced", "no.such.topic"),
                eventOnTopic("OrderPlaced", "orders.placed")));

        assertThat(source).contains("private static final String TRIGGER_EVENT_TYPE = \"OrderPlacedEvent\";");
    }

    @Test
    @DisplayName("a topic is matched as an exact string")
    void topicIsAnExactMatch() {
        DomainMetadata saga = triggered("OrderFulfilment", topicTrigger(null, "orders.placed"),
                eventOnTopic("OrderPlaced", "Orders.Placed"), eventOnTopic("OrderShipped", "orders.placed "));

        assertThatThrownBy(() -> sagaSource(saga))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining("EXT-PROC-1038");
    }

    @Test
    @DisplayName("a topic that no event of the build carries is refused with EXT-PROC-1038")
    void unknownTopicRefused() {
        DomainMetadata saga = triggered("OrderFulfilment", topicTrigger(null, "orders.placed"),
                eventOnTopic("OrderShipped", "orders.shipped"));

        assertThatThrownBy(() -> sagaSource(saga))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining("EXT-PROC-1038")
                .hasMessageContaining("names the topic orders.placed")
                .hasMessageContaining("no @DomainEvent in this build has that topic")
                .hasMessageContaining("an event of another service is not a trigger before W6");
    }

    @Test
    @DisplayName("a topic that two events carry is refused, naming both and asking for sourceName")
    void ambiguousTopicRefused() {
        DomainMetadata order = triggered("OrderFulfilment", topicTrigger(null, "orders.placed"),
                eventOnTopic("OrderPlaced", "orders.placed"));
        DomainMetadata cart = DomainMetadata.builder("Cart", "com.example.domain")
                .events(List.of(eventOnTopic("CartPlaced", "orders.placed"))).build();

        KernelSagaGenerator generator = new KernelSagaGenerator();
        List<DomainMetadata> build = List.of(order, cart);

        assertThatThrownBy(() -> generator.generateMultiple(order, build))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining("EXT-PROC-1038")
                .hasMessageContaining("the topic orders.placed, which is carried by "
                        + "Order.OrderPlacedEvent and Cart.CartPlacedEvent; name the event by sourceName");
    }

    @Test
    @DisplayName("an event type name two entities share is refused as ambiguous, naming both")
    void ambiguousEventSourceRefused() {
        DomainMetadata order = triggered("OrderFulfilment",
                trigger(SagaMetadata.TriggerType.EVENT, "OrderPlaced"), DomainEventMetadata.simple("OrderPlaced"));
        DomainMetadata other = DomainMetadata.builder("Cart", "com.example.domain")
                .events(List.of(DomainEventMetadata.simple("OrderPlaced"))).build();

        KernelSagaGenerator generator = new KernelSagaGenerator();
        List<DomainMetadata> build = List.of(order, other);

        assertThatThrownBy(() -> generator.generateMultiple(order, build))
                .isInstanceOf(SagaTriggerException.class)
                .hasMessageContaining("Order.OrderPlacedEvent and Cart.OrderPlacedEvent");
    }

    @Test
    @DisplayName("resolving the event of a saga that declares no event trigger is refused as an illegal argument")
    void eventTypeOfASagaWithoutATriggerRefused() {
        DomainMetadata manual = triggered("OrderFulfilment", trigger(SagaMetadata.TriggerType.MANUAL, null));
        List<DomainMetadata> build = List.of(manual);

        assertThatThrownBy(() -> SagaTriggers.eventType(manual, build))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares no trigger");
    }

    private String sagaSource(DomainMetadata metadata) {
        return strategy.generate(metadata).stream()
                .filter(f -> f.artifactType() == ArtifactType.SAGA)
                .findFirst().orElseThrow().content();
    }
}
