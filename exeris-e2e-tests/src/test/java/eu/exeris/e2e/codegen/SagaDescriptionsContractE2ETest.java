package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.tooling.codegen.java.kernel.KernelSagaGenerator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A saga whose {@code @Saga.description} and {@code @SagaStep.description} carry text that needs
 * escaping, written by the real processor, held against {@code contract/saga-descriptions/}: the
 * metadata the processor writes and the Javadoc lines of the emitted flow class and step method.
 * {@code saga-descriptions.spec.ts} in {@code exeris-codegen-ts} reads the same files and holds the
 * TSDoc of the emitted state machine to the same descriptions.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("Saga descriptions: the processor's metadata == the contract file, and the flow Javadoc carries them escaped")
class SagaDescriptionsContractE2ETest {

    private static final String RESOURCE = "/contract/saga-descriptions/";

    @TempDir
    static Path workspace;

    private static JsonMapper json;
    private static JsonNode written;
    private static DomainMetadata order;

    @BeforeAll
    static void build() throws IOException {
        json = JsonMapper.builder().build();
        Path classes = workspace.resolve("target/classes");
        ProcessorCompiler.compile(workspace.resolve("src/main/java"), classes, null, Map.of(
                "eu/exeris/e2e/sagadesc/domain/Order.java", """
                        package eu.exeris.e2e.sagadesc.domain;

                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;
                        import eu.exeris.sdk.annotation.Saga;
                        import eu.exeris.sdk.annotation.SagaStep;

                        import java.util.UUID;

                        @ExerisDomain(module = "orders", path = "/orders")
                        @Saga(name = "OrderFulfilment", description = "Fulfils an order */ end {@link Hack} <b>bold</b> & @deprecated")
                        public class Order {

                            private UUID id;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }

                            @Field(label = "Title")
                            private String title;
                            public String getTitle() { return title; }
                            public void setTitle(String title) { this.title = title; }

                            @SagaStep(order = 1, name = "reserve", service = "inventory", command = "Reserve",
                                    description = "Holds stock */ for the order {@code x} @author nobody")
                            public void reserve() {}

                            @SagaStep(order = 2, name = "charge", service = "payments", command = "Charge")
                            public void charge() {}
                        }
                        """));
        Path metadata = classes.resolve("exeris-metadata");
        written = json.readTree(metadata.resolve("Order.json").toFile());
        order = CodegenPipeline.createDefault().loadMetadata(metadata).getFirst();
    }

    @Test
    @DisplayName("the processor writes the saga of the contract file, both descriptions as set")
    void processorWritesTheContractSaga() throws IOException {
        assertThat(written.get("sagaMetadata")).isEqualTo(resource("exeris-metadata/Order.json").get("sagaMetadata"));
    }

    @Test
    @DisplayName("the flow class and the step method carry the escaped descriptions of the contract")
    void flowJavadocCarriesTheEscapedDescriptions() throws IOException {
        JsonNode expected = resource("java-javadoc.json");
        GeneratedFile flow = new KernelSagaGenerator().generate(order);

        assertThat(flow.content())
                .contains(" * <p>" + expected.get("flow").asString() + "\n")
                .contains("     * <p>" + expected.get("steps").get("reserve").asString() + "\n");
        assertThat(flow.content()).doesNotContain("Fulfils an order */").doesNotContain("Holds stock */");
    }

    @Test
    @DisplayName("a step without a description keeps the Javadoc it had")
    void undescribedStepKeepsItsJavadoc() {
        assertThat(new KernelSagaGenerator().generate(order).content())
                .contains("     * Action for saga step {@code charge}.\n     * <p>Default implementation");
    }

    private static JsonNode resource(String name) throws IOException {
        try (InputStream in = SagaDescriptionsContractE2ETest.class.getResourceAsStream(RESOURCE + name)) {
            assertThat(in).as("%s%s on the test classpath", RESOURCE, name).isNotNull();
            return json.readTree(in);
        }
    }
}
