package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.EmittedJavac;
import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A standalone saga, written by the real processor, held against the emitted application: the
 * metadata carries {@code standaloneSaga}, the emitted tree holds its flow and that flow's test and
 * nothing of an entity, and the tree compiles against the pinned kernel. The saga has no accessor
 * and no {@code .domain} package, which the processor does not ask of it.
 * {@code contract/standalone-saga/} holds the metadata the processor writes and the file sets of
 * both sides; {@code test/contract/standalone-saga.spec.ts} in {@code exeris-codegen-ts} reads the
 * same files and holds the TypeScript output to its half of the sets.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("Standalone saga: the processor marks it, and the emitted application holds its flow and no entity")
class StandaloneSagaE2ETest {

    private static final String BASE_PACKAGE = "eu.exeris.e2e.standalone";
    private static final String STANDALONE_SAGA = "standaloneSaga";
    private static final String RESOURCE = "/contract/standalone-saga/";
    private static final List<String> TRUST_FIELDS = List.of("schemaVersion", "sourceDigest");
    private static final String SETTLEMENT_FLOW = "eu/exeris/e2e/standalone/billing/saga/SettlementFlow.java";

    @TempDir
    static Path workspace;

    private static JsonMapper json;
    private static Path metadataDir;
    private static Path generatedMain;
    private static Path generatedTests;

    @BeforeAll
    static void generateAndCompile() throws IOException {
        json = JsonMapper.builder().build();
        Path classes = workspace.resolve("target/classes");
        generatedMain = workspace.resolve("src/main/generated/java");
        generatedTests = workspace.resolve("src/test/generated/java");

        ProcessorCompiler.compile(workspace.resolve("src"), classes, null, Map.of(
                "eu/exeris/e2e/standalone/domain/Order.java", """
                        package eu.exeris.e2e.standalone.domain;

                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;
                        import eu.exeris.sdk.annotation.Saga;
                        import eu.exeris.sdk.annotation.SagaStep;

                        import java.util.UUID;

                        @ExerisDomain(module = "orders", path = "/orders")
                        @Saga(name = "OrderFulfilment")
                        public class Order {
                            private UUID id;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }

                            @Field(label = "Title")
                            private String title;
                            public String getTitle() { return title; }
                            public void setTitle(String title) { this.title = title; }

                            @SagaStep(order = 1, name = "reserve", service = "inventory", command = "Reserve")
                            public void reserve() {}
                        }
                        """,
                "eu/exeris/e2e/standalone/billing/Settlement.java", """
                        package eu.exeris.e2e.standalone.billing;

                        import eu.exeris.sdk.annotation.Saga;
                        import eu.exeris.sdk.annotation.SagaStep;

                        @Saga(name = "Settlement")
                        public class Settlement {
                            @SagaStep(order = 1, name = "capture", service = "payments", command = "Capture",
                                    compensation = "Refund")
                            public void capture() {}

                            public void Refund() {}
                        }
                        """));
        metadataDir = classes.resolve("exeris-metadata");

        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        pipeline.run(metadataDir, generatedMain, BASE_PACKAGE);
        pipeline.runTests(metadataDir, generatedTests, BASE_PACKAGE);

        List<String> files = new ArrayList<>();
        for (Path root : List.of(generatedMain, generatedTests)) {
            try (Stream<Path> tree = Files.walk(root)) {
                tree.filter(p -> p.toString().endsWith(".java")).map(Path::toString).forEach(files::add);
            }
        }
        EmittedJavac.Result result = EmittedJavac.compile(files, workspace.resolve("target/test-classes"),
                System.getProperty("java.class.path") + File.pathSeparator + classes);
        assertThat(result.clean()).as("the emitted trees must compile cleanly:%n%s", result.render()).isTrue();
    }

    private static List<String> relativeFiles(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .map(path -> root.relativize(path).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    @Test
    @DisplayName("the processor writes standaloneSaga for the type with no @ExerisDomain and for no other")
    void processorMarksOnlyTheStandaloneSaga() throws IOException {
        JsonNode settlement = json.readTree(metadataDir.resolve("Settlement.json").toFile());
        JsonNode order = json.readTree(metadataDir.resolve("Order.json").toFile());

        assertThat(settlement.get(STANDALONE_SAGA).asBoolean()).isTrue();
        assertThat(order.has(STANDALONE_SAGA)).isFalse();
    }

    @Test
    @DisplayName("the standalone saga has its flow and the flow's test, and no file of an entity")
    void emitsTheFlowOnly() throws IOException {
        List<String> main = relativeFiles(generatedMain);
        List<String> tests = relativeFiles(generatedTests);

        assertThat(main).isNotEmpty();
        assertThat(main.stream().filter(file -> file.contains("Settlement")))
                .containsExactly(SETTLEMENT_FLOW);
        assertThat(tests.stream().filter(file -> file.contains("Settlement")))
                .containsExactly("eu/exeris/e2e/standalone/billing/saga/SettlementFlowTest.java");
        assertThat(main).anyMatch(file -> file.endsWith("repository/OrderRepository.java"))
                .noneMatch(file -> file.toLowerCase().contains("settlement")
                && (file.endsWith(".sql") || file.endsWith(".yaml")));
    }

    @Test
    @DisplayName("the application builds the flow and nothing else for the standalone saga")
    void applicationWiresTheFlow() throws IOException {
        String components = Files.readString(generatedMain.resolve("eu/exeris/e2e/standalone/RuntimeComponents.java"));
        String routePolicy = Files.readString(generatedMain.resolve("eu/exeris/e2e/standalone/GeneratedRoutePolicy.java"));

        assertThat(components).contains("SettlementFlow settlementFlow()")
                .doesNotContain("SettlementRepository", "SettlementService", "SettlementHandler");
        assertThat(routePolicy).doesNotContain("settlement");
    }

    @Test
    @DisplayName("the processor writes the metadata of the contract files, standaloneSaga on the saga only")
    void processorWritesTheContractFiles() throws IOException {
        for (String name : List.of("Order", "Settlement")) {
            assertThat(withoutTrust(json.readTree(metadataDir.resolve(name + ".json").toFile())))
                    .as(name)
                    .isEqualTo(withoutTrust(resource("exeris-metadata/" + name + ".json")));
        }
    }

    @Test
    @DisplayName("the pipeline over the contract files emits the file sets of the contract")
    void contractFilesEmitTheContractFileSets() throws IOException, URISyntaxException {
        JsonNode sets = resource("file-sets.json");
        Path contractMetadata = Path.of(StandaloneSagaE2ETest.class.getResource(RESOURCE + "exeris-metadata").toURI());
        Path main = workspace.resolve("contract/main");
        Path tests = workspace.resolve("contract/test");
        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        pipeline.run(contractMetadata, main, BASE_PACKAGE);
        pipeline.runTests(contractMetadata, tests, BASE_PACKAGE);

        List<String> emittedMain = relativeFiles(main);
        List<String> emittedTests = relativeFiles(tests);
        JsonNode settlement = sets.get("settlement").get("java");
        assertThat(emittedMain).isNotEmpty();
        assertThat(emittedMain.stream().filter(file -> file.contains("Settlement")))
                .containsExactlyElementsOf(strings(settlement.get("main")));
        assertThat(emittedTests.stream().filter(file -> file.contains("Settlement")))
                .containsExactlyElementsOf(strings(settlement.get("test")));
        for (String suffix : strings(sets.get("order").get("java"))) {
            assertThat(emittedMain).anyMatch(file -> file.endsWith(suffix));
        }
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    private static JsonNode withoutTrust(JsonNode tree) {
        return tree.deepCopy().withObject("").remove(TRUST_FIELDS);
    }

    private static JsonNode resource(String name) throws IOException {
        try (InputStream in = StandaloneSagaE2ETest.class.getResourceAsStream(RESOURCE + name)) {
            assertThat(in).as("%s%s on the test classpath", RESOURCE, name).isNotNull();
            return json.readTree(in);
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }
}
