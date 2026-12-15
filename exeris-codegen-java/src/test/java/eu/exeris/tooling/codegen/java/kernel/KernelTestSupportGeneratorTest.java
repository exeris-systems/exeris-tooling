package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("KernelTestSupportGenerator")
class KernelTestSupportGeneratorTest {

    @Test
    @DisplayName("emits RecordingHttpExchange once per app, under <basePackage>.testsupport")
    void emitsTheExchangeDouble() {
        GeneratedFile file = new KernelTestSupportGenerator().generate("com.example");

        assertThat(file.className()).isEqualTo("RecordingHttpExchange");
        assertThat(file.packageName()).isEqualTo("com.example.testsupport");
        assertThat(file.artifactType()).isEqualTo(ArtifactType.TEST);
    }

    @Test
    @DisplayName("overrides every respond(...) overload, the interface defaults included")
    void overridesEveryRespondOverload() {
        // The defaults build an HttpResponse through the codec path, which needs an encoder bound
        // at runtime — a double that inherited them would drag kernel runtime state into a plain
        // handler unit test, which is the whole thing this type exists to avoid.
        String source = new KernelTestSupportGenerator().generate("com.example").content();

        assertThat(source)
                .contains("public void respond(HttpResponse response)")
                .contains("public void respond(HttpStatus status)")
                .contains("public void respond(HttpStatus status, Object body)")
                .contains("implements HttpExchange");
    }

    @Test
    @DisplayName("exposes what a handler test asserts on: status, body and path params")
    void exposesTheRecordedState() {
        String source = new KernelTestSupportGenerator().generate("com.example").content();

        assertThat(source)
                .contains("public HttpStatus status()")
                .contains("public Object body()")
                .contains("public RecordingHttpExchange withPathParam(String name, String value)")
                .contains("public static RecordingHttpExchange get(String path)")
                .contains("public static RecordingHttpExchange delete(String path)")
                // Bodyless POST/PUT: enough to reach the body-carrying routes' guard paths,
                // because those reject before anything reads the request body.
                .contains("public static RecordingHttpExchange post(String path)")
                .contains("public static RecordingHttpExchange put(String path)");
    }

    @Test
    @DisplayName("generateAll emits every shared double into the same support package")
    void emitsEveryDouble() {
        List<GeneratedFile> files = new KernelTestSupportGenerator().generateAll("com.example");

        assertThat(files).extracting(GeneratedFile::className)
                .containsExactly("RecordingHttpExchange", "RecordingPersistence", "RecordingFlow",
                        "RecordingRequestBody", "RecordingEventEngine", "RecordingStreamExchange");
        assertThat(files).allSatisfy(f ->
                assertThat(f.packageName()).isEqualTo("com.example.testsupport"));
    }

    @Test
    @DisplayName("RecordingStreamExchange records every frame and disconnects after the frames the peer takes")
    void streamExchangeRecordsFramesAndDisconnects() {
        String source = new KernelTestSupportGenerator().generateStreamExchange("com.example").content();

        assertThat(source)
                .contains("final class RecordingStreamExchange implements HttpStreamExchange")
                .contains("public final List<StreamEvent> frames = new ArrayList<>();")
                .contains("public int framesBeforeDisconnect = Integer.MAX_VALUE;")
                .contains("frames.add(frame);")
                .contains("if (frames.size() > framesBeforeDisconnect)")
                .contains("throw StreamClosedException.peerDisconnect(0L);")
                .contains("closes++;")
                .contains("public static RecordingStreamExchange get(String path)")
                .contains("public static RecordingStreamExchange post(String path, LoanedBuffer body)");
    }

    @Test
    @DisplayName("RecordingEventEngine delivers a publish to the subscribers of its type, and staged events on subscribe")
    void eventEngineDeliversToSubscribers() {
        String source = new KernelTestSupportGenerator().generateEventEngine("com.example").content();

        assertThat(source)
                .contains("deliver(descriptor, payload);")
                .contains(".filter(spec -> spec.ordinal() == ordinal)")
                .contains("if (subscription.eventType().equals(spec.name()))")
                .contains("handler.handle(event.descriptor(), new BytesPayload(event.data()));")
                .contains("public void stage(String eventType, EventDescriptor descriptor, String data)")
                .contains("public int activeSubscriptions()")
                .contains("unsubscribed.add(token);")
                .contains("return token;");
    }

    @Test
    @DisplayName("RecordingRequestBody plays all four roles parseBody resolves past hasBody()")
    void requestBodyDoubleImplementsTheWholeDecodePath() {
        String source = new KernelTestSupportGenerator().generateRequestBody("com.example").content();

        assertThat(source)
                .contains("class RecordingRequestBody implements HttpRequestBodyDecoderRegistry,")
                .contains("HttpRequestBodyDecoder,")
                .contains("LoanedBuffer,")
                // The allocator is the role that is easy to miss and impossible to omit:
                // HttpRequestDecodingContext rejects a null one.
                .contains("MemoryAllocator {")
                .contains("public Object next")
                .contains("return next")
                // A staged failure is thrown by the decode, ahead of the staged result, so a
                // handler test can drive each decode-failure answer.
                .contains("public RuntimeException failure")
                .containsSubsequence("this.decodedType = targetType", "if (failure != null)",
                        "throw failure;", "return next");
    }

    @Test
    @DisplayName("the buffer role is inert — it stages no bytes, because nothing reads any")
    void theBufferRoleAnswersNothing() {
        String source = new KernelTestSupportGenerator().generateRequestBody("com.example").content();

        // The emitted decoder ignores the buffer and answers with the staged object, so a double
        // that handed out bytes would be staging input no code path consumes.
        assertThat(source)
                .contains("the request buffer is never read")
                .contains("the decoding context requires an allocator to exist, not to allocate")
                .contains("public MemorySegment segment()")
                .contains("public MemoryStats stats()");
    }

    @Test
    @DisplayName("the exchange double gains body-carrying factories alongside the bodyless ones")
    void exchangeCarriesABody() {
        String source = new KernelTestSupportGenerator().generate("com.example").content();

        assertThat(source)
                .contains("public static RecordingHttpExchange post(String path, LoanedBuffer body)")
                .contains("public static RecordingHttpExchange put(String path, LoanedBuffer body)");
    }

    @Test
    @DisplayName("RecordingPersistence plays every persistence-SPI role a repository walks through")
    void persistenceDoubleImplementsTheWholeChain() {
        // The repository chains executor → connection → statement → result → cursor. One object
        // playing all five is what lets a test replay recorded binds back as a query result.
        String source = new KernelTestSupportGenerator().generatePersistence("com.example").content();

        assertThat(source)
                .contains("class RecordingPersistence implements TransactionalExecutor,")
                .contains("PersistenceConnection,")
                .contains("PersistenceStatement,")
                .contains("QueryResult,")
                .contains("RowCursor {")
                .contains("public PersistenceStatement prepare(String sql)")
                .contains("public Map<Integer, Object> recordedRow()");
    }

    @Test
    @DisplayName("the double records binds and stages rows, and closing does not erase either")
    void recordsAndStages() {
        String source = new KernelTestSupportGenerator().generatePersistence("com.example").content();

        assertThat(source)
                .contains("binds.put(index, value)")
                .contains("public Map<Integer, Object> row")
                .contains("public long rowsAffected = 1L")
                // close() is inert on purpose: the repository closes statements and results inside
                // try-with-resources, so a close that reset state would erase the recording.
                .contains("public void close() {\n    }");
    }

    @Test
    @DisplayName("unread cursor accessors throw rather than answer null")
    void unreadAccessorsThrow() {
        String source = new KernelTestSupportGenerator().generatePersistence("com.example").content();

        // No emitted repository reads a column as a segment; a double that returned null would
        // hide the day one starts.
        assertThat(source)
                .contains("public MemorySegment getSegment(int column)")
                .contains("no generated repository reads a column this way");
    }

    @Test
    @DisplayName("RecordingFlow plays every flow-SPI role a saga touches, and records both walks")
    void flowDoubleRecordsStepsAndTransitions() {
        String source = new KernelTestSupportGenerator().generateFlow("com.example").content();

        assertThat(source)
                .contains("class RecordingFlow implements FlowEngine,")
                .contains("FlowDefinitionBuilder,")
                .contains("FlowExecutionPlan,")
                .contains("FlowContext {")
                // Steps and transitions in one object is what lets a test compare the two walks.
                .contains("steps.add(name)")
                .contains("transitions.add(fromStep + \"->\" + toStep)")
                .contains("public int compiled");
    }

    @Test
    @DisplayName("the flow double's unreachable accessor explains ITSELF, not the persistence double")
    void flowDoubleHasItsOwnUnsupportedMessage() {
        // The message is only ever read at the moment it fires, so a persistence sentence emitted
        // on a flow double would misdescribe the one case it exists for.
        assertThat(new KernelTestSupportGenerator().generateFlow("com.example").content())
                .contains("public FlowStepDescriptor stepAt(int stepIndex)")
                .contains("a generated saga reads its steps back off this double's own recording")
                .doesNotContain("reads a column this way");
    }

    @Test
    @DisplayName("K5: the flow double records version(int) instead of inheriting the SPI default that throws")
    void flowDoubleRecordsTheDefinitionVersion() {
        // FlowDefinitionBuilder.version(int) is a default that throws UnsupportedOperationException
        // for a builder that does not override it. A saga with @Saga(version = n > 1) emits the
        // call, so without this override its generated test would die in initialize(). The double
        // also plays the plan, so definitionVersion() answers what the builder was told.
        assertThat(new KernelTestSupportGenerator().generateFlow("com.example").content())
                .contains("public int definitionVersion = FlowDefinition.INITIAL_VERSION;")
                .contains("public FlowDefinitionBuilder version(int version) {\n"
                        + "        this.definitionVersion = version;\n"
                        + "        return this;")
                .contains("public int definitionVersion() {\n        return definitionVersion;");
    }

    @Test
    @DisplayName("the flow double's build() returns null — the recorded calls carry more than it would")
    void flowDoubleDoesNotFakeTheDefinition() {
        // Nothing under test reads the FlowDefinition back; what a saga test asserts is what the
        // builder was told, and the call lists hold that.
        assertThat(new KernelTestSupportGenerator().generateFlow("com.example").content())
                .contains("public FlowDefinition build() {\n        return null;");
    }

    @Test
    @DisplayName("the dependency contract holds: no mocking framework in either double")
    void bindsNoMockingFramework() {
        for (GeneratedFile file : new KernelTestSupportGenerator().generateAll("com.example")) {
            assertThat(file.content())
                    .doesNotContain("org.mockito")
                    .doesNotContain("org.easymock");
            assertThat(file.artifactType()).isEqualTo(ArtifactType.TEST);
        }
    }

    @Test
    @DisplayName("emission is deterministic — byte-identical across runs")
    void emissionIsDeterministic() {
        assertThat(new KernelTestSupportGenerator().generateAll("com.example"))
                .extracting(GeneratedFile::content)
                .isEqualTo(new KernelTestSupportGenerator().generateAll("com.example").stream()
                        .map(GeneratedFile::content).toList());
    }

    @Test
    @DisplayName("the flow double records the context and the choreography mapper only for a build with a trigger")
    void flowDoubleRecordsTriggersOnlyWhereASagaHasOne() {
        String plain = new KernelTestSupportGenerator().generateFlow("com.example").content();
        String triggered = new KernelTestSupportGenerator().generateFlow("com.example", true).content();

        assertThat(plain).doesNotContain("scheduledContext").doesNotContain("registerChoreographyMapper");
        assertThat(triggered.replaceAll("\\s+", " "))
                .contains("public FlowContext scheduledContext;")
                .contains("this.scheduledContext = context;")
                .contains("public void registerChoreographyMapper(FlowChoreographyMapper mapper, "
                        + "Collection<String> eventTypeNames, EventBus bus)")
                .contains("this.choreographyEventTypes.addAll(eventTypeNames);");
    }
}
