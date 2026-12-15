package eu.exeris.tooling.codegen.java;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.SagaMetadata;
import eu.exeris.sdk.sourcemodel.ast.SagaStepMetadata;
import eu.exeris.tooling.codegen.core.LoadedDomains;
import eu.exeris.tooling.codegen.core.driver.RequiredDrivers;
import eu.exeris.tooling.codegen.core.driver.RequiredSubsystems;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A standalone saga, a {@code @Saga} type declared without {@code @ExerisDomain}, is not an entity:
 * it gets its saga flow and that flow's test, and nothing that belongs to an entity. The metadata is
 * read the way the build reads it, with the {@code standaloneSaga} key the processor writes.
 * {@code StandaloneSagaE2ETest} and {@code standalone-saga.spec.ts} hold the same contract files
 * ({@code contract/standalone-saga/}) to the file sets of the Java and TypeScript sides.
 */
@DisplayName("CodegenPipeline — standalone saga")
class StandaloneSagaPipelineTest {

    private static final String STANDALONE_SAGA = "standaloneSaga";
    private static final String SETTLEMENT = "Settlement";
    private static final String BASE_PACKAGE = "com.shop";
    private static final String BILLING_PACKAGE = "com.shop.billing";

    @TempDir
    Path metadataDir;

    @TempDir
    Path outputDir;

    @TempDir
    Path testOutputDir;

    private final CodegenPipeline pipeline = CodegenPipeline.createDefault();
    private final ObjectMapper mapper = CodegenPipeline.defaultMapper();

    private static SagaMetadata saga(String name) {
        return SagaMetadata.builder(name)
                .steps(List.of(SagaStepMetadata.simple("capture", 0, "refund")))
                .build();
    }

    private void writeEntityWithSaga() throws IOException {
        DomainMetadata order = DomainMetadata.builder("Order", "com.shop.domain")
                .module("sales").path("/orders").sagaMetadata(saga("OrderFulfilment")).build();
        mapper.writeValue(metadataDir.resolve("Order.json").toFile(), order);
    }

    private void writeStandaloneSaga(Boolean flag) throws IOException {
        DomainMetadata settlement = DomainMetadata.builder(SETTLEMENT, BILLING_PACKAGE)
                .sagaMetadata(saga(SETTLEMENT)).build();
        ObjectNode tree = (ObjectNode) mapper.valueToTree(settlement);
        if (flag != null) {
            tree.put(STANDALONE_SAGA, flag);
        }
        mapper.writeValue(metadataDir.resolve(SETTLEMENT + ".json").toFile(), tree);
    }

    private static List<String> relativeFiles(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .map(path -> root.relativize(path).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    private static List<String> mentioning(List<String> files, String name) {
        return files.stream().filter(file -> file.contains(name)).toList();
    }

    @Test
    @DisplayName("a file with the key is loaded as a standalone saga, a file without it as an entity")
    void keyDecidesWhatTheFileIs() throws IOException {
        writeEntityWithSaga();
        writeStandaloneSaga(true);

        LoadedDomains loaded = pipeline.loadDomains(metadataDir);

        assertThat(loaded.entities()).extracting(DomainMetadata::entityName).containsExactly("Order");
        assertThat(loaded.standaloneSagas()).extracting(DomainMetadata::entityName).containsExactly(SETTLEMENT);
        assertThat(pipeline.loadMetadata(metadataDir)).hasSize(2);
    }

    @Test
    @DisplayName("an absent key and an explicit false both read as an entity")
    void absentKeyReadsAsFalse() throws IOException {
        writeStandaloneSaga(null);
        assertThat(pipeline.loadDomains(metadataDir).standaloneSagas()).isEmpty();
        assertThat(pipeline.loadDomains(metadataDir).entities()).hasSize(1);

        writeStandaloneSaga(false);
        assertThat(pipeline.loadDomains(metadataDir).standaloneSagas()).isEmpty();
        assertThat(pipeline.loadDomains(metadataDir).entities()).hasSize(1);
    }

    @Test
    @DisplayName("a standalone saga gets its flow and the flow's test, and no entity file")
    void emitsTheFlowAndNothingOfAnEntity() throws IOException {
        writeEntityWithSaga();
        writeStandaloneSaga(true);

        pipeline.run(metadataDir, outputDir, BASE_PACKAGE);
        pipeline.runTests(metadataDir, testOutputDir, BASE_PACKAGE);

        List<String> main = relativeFiles(outputDir);
        List<String> tests = relativeFiles(testOutputDir);
        assertThat(mentioning(main, SETTLEMENT)).containsExactly("com/shop/billing/saga/SettlementFlow.java");
        assertThat(mentioning(tests, SETTLEMENT)).containsExactly("com/shop/billing/saga/SettlementFlowTest.java");
        assertThat(mentioning(main, "Order")).isNotEmpty()
                .anyMatch(file -> file.endsWith("repository/OrderRepository.java"))
                .anyMatch(file -> file.endsWith("service/OrderService.java"))
                .anyMatch(file -> file.endsWith("saga/OrderFulfilmentFlow.java"));
        assertThat(main).noneMatch(file -> file.toLowerCase().contains("settlement")
                && (file.endsWith(".sql") || file.endsWith(".yaml")));
    }

    @Test
    @DisplayName("the application wires the standalone flow and routes nothing for it")
    void wiresTheFlowOnly() throws IOException {
        writeEntityWithSaga();
        writeStandaloneSaga(true);

        pipeline.run(metadataDir, outputDir, BASE_PACKAGE);

        String components = Files.readString(outputDir.resolve("com/shop/RuntimeComponents.java"));
        String lifecycle = Files.readString(outputDir.resolve("com/shop/RuntimeLifecycle.java"));
        assertThat(components).contains("SettlementFlow settlementFlow()")
                .doesNotContain("SettlementRepository", "SettlementService", "SettlementHandler");
        assertThat(lifecycle).contains("settlementFlow().initialize()")
                .doesNotContain("settlementHandler");
    }

    @Test
    @DisplayName("a build with a standalone saga and no entity needs no .domain package and emits only the flow")
    void sagaOnlyBuild() throws IOException {
        writeStandaloneSaga(true);

        pipeline.run(metadataDir, outputDir, null);

        List<String> main = relativeFiles(outputDir);
        assertThat(mentioning(main, SETTLEMENT)).containsExactly("com/shop/billing/saga/SettlementFlow.java");
        assertThat(main).contains("com/shop/billing/Application.java")
                .noneMatch(file -> file.contains("Repository") || file.contains("Handler"));
    }

    @Test
    @DisplayName("the flow subsystem and provider follow a standalone saga")
    void subsystemsAndDriversFollowTheSaga() throws IOException {
        writeStandaloneSaga(true);
        LoadedDomains loaded = pipeline.loadDomains(metadataDir);

        assertThat(RequiredSubsystems.forDomains(loaded.entities(), loaded.standaloneSagas())).contains("flow");
        assertThat(RequiredDrivers.forDomains(loaded.entities(), loaded.standaloneSagas()))
                .contains(RequiredDrivers.FLOW_PROVIDER);
        assertThat(RequiredSubsystems.forDomains(loaded.entities())).doesNotContain("flow");
    }

    @Test
    @DisplayName("the metadata file of a standalone saga enters the contract")
    void contractKeepsTheFile() throws IOException {
        writeEntityWithSaga();
        writeStandaloneSaga(true);
        Path contract = outputDir.resolve("META-INF/exeris/contract");

        pipeline.writeContract(metadataDir, contract);

        assertThat(relativeFiles(contract)).containsExactly("Order.json", "Settlement.json", "cap-manifest.json");
    }
}
