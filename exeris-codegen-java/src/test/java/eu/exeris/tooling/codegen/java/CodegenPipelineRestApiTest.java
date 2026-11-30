package eu.exeris.tooling.codegen.java;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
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
 * What {@code restApi} and {@code internalClient} decide about the emitted Java (ADR-112), read
 * from metadata JSON the way the build reads it.
 */
@DisplayName("CodegenPipeline — restApi and internalClient")
class CodegenPipelineRestApiTest {

    private static final String PACKAGE = "com.shop";
    private static final String DOMAIN_PACKAGE = "com.shop.domain";
    private static final String HANDLER = "handler/LedgerHandler.java";
    private static final String CLIENT = "client/LedgerClient.java";
    private static final String OPENAPI = "openapi/ledger-api.yaml";

    @TempDir
    Path metadataDir;

    @TempDir
    Path outputDir;

    @TempDir
    Path testOutputDir;

    private final CodegenPipeline pipeline = CodegenPipeline.createDefault();
    private final ObjectMapper mapper = CodegenPipeline.defaultMapper();

    private static DomainMetadata.Builder ledger() {
        return entity("Ledger", "/ledgers");
    }

    private static DomainMetadata.Builder entity(String name, String path) {
        return DomainMetadata.builder(name, DOMAIN_PACKAGE).module("books").path(path);
    }

    /** The entity as a metadata file that never wrote the two switches, as hand-written files do. */
    private void writeWithoutSwitches(DomainMetadata domain) throws IOException {
        ObjectNode tree = (ObjectNode) mapper.valueToTree(domain);
        tree.remove("restApi");
        tree.remove("internalClient");
        mapper.writeValue(metadataDir.resolve(domain.entityName() + ".json").toFile(), tree);
    }

    private void write(DomainMetadata domain) throws IOException {
        mapper.writeValue(metadataDir.resolve(domain.entityName() + ".json").toFile(), domain);
    }

    private static boolean exists(Path root, String suffix) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.anyMatch(path -> path.toString().endsWith(suffix));
        }
    }

    @Test
    @DisplayName("metadata with no restApi key reads as restApi = true and emits the handler")
    void absentKeyEmitsTheHandler() throws IOException {
        writeWithoutSwitches(ledger().build());

        List<DomainMetadata> domains = pipeline.loadMetadata(metadataDir);
        pipeline.run(metadataDir, outputDir, PACKAGE);

        assertThat(domains).singleElement().satisfies(domain -> {
            assertThat(domain.restApi()).isTrue();
            assertThat(domain.internalClient()).isFalse();
        });
        assertThat(exists(outputDir, HANDLER)).isTrue();
        assertThat(exists(outputDir, OPENAPI)).isTrue();
        assertThat(exists(outputDir, CLIENT)).isFalse();
    }

    @Test
    @DisplayName("an explicit restApi = false is kept and emits no handler, OpenAPI document or route")
    void explicitFalseEmitsNoSurface() throws IOException {
        write(ledger().restApi(false).build());

        pipeline.run(metadataDir, outputDir, PACKAGE);
        int tests = pipeline.runTests(metadataDir, testOutputDir, PACKAGE);

        assertThat(exists(outputDir, HANDLER)).isFalse();
        assertThat(exists(outputDir, OPENAPI)).isFalse();
        assertThat(exists(outputDir, CLIENT)).isFalse();
        assertThat(exists(outputDir, "service/LedgerService.java")).isTrue();
        assertThat(exists(outputDir, "repository/LedgerRepository.java")).isTrue();
        assertThat(exists(testOutputDir, "handler/LedgerHandlerTest.java")).isFalse();
        assertThat(exists(testOutputDir, "service/LedgerServiceTest.java")).isTrue();
        assertThat(tests).isPositive();
        assertThat(Files.readString(Path.of(outputDir.toString(), "com/shop/Application.java")))
                .doesNotContain("LedgerHandler", "/ledgers");
    }

    @Test
    @DisplayName("internalClient = true emits the client beside the handler")
    void internalClientEmitsTheClient() throws IOException {
        write(ledger().internalClient(true).build());

        pipeline.run(metadataDir, outputDir, PACKAGE);

        assertThat(exists(outputDir, CLIENT)).isTrue();
        assertThat(exists(outputDir, HANDLER)).isTrue();
    }

    @Test
    @DisplayName("generating twice gives byte-identical output")
    void generationIsDeterministic() throws IOException {
        writeWithoutSwitches(ledger().build());
        write(entity("Note", "/notes").restApi(false).build());
        Path second = Files.createTempDirectory(outputDir, "second");
        Path first = Files.createTempDirectory(outputDir, "first");

        pipeline.run(metadataDir, first, PACKAGE);
        pipeline.run(metadataDir, second, PACKAGE);

        try (Stream<Path> files = Files.walk(first)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path peer = second.resolve(first.relativize(file).toString());
                assertThat(peer).exists();
                assertThat(Files.readAllBytes(peer)).isEqualTo(Files.readAllBytes(file));
            }
        }
    }
}
