package eu.exeris.tooling.codegen.java;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.sdk.sourcemodel.ast.CapabilityModuleMetadata;
import eu.exeris.sdk.sourcemodel.ast.ProvidesMetadata;
import eu.exeris.sdk.sourcemodel.ast.RequiresMetadata;
import eu.exeris.tooling.codegen.core.capability.CapabilityGraphException;
import eu.exeris.tooling.codegen.core.capability.CapabilityModuleDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A requirement on a kernel SPI type, through the three entry points that resolve the capability
 * graph: they must reach the same verdict and the same manifest bytes for the same classpath.
 */
@DisplayName("Capability graph: requirement on a kernel SPI type")
class KernelRequirementCapabilityTest {

    private static final String KERNEL_TYPE = "eu.exeris.kernel.spi.persistence.TransactionalExecutor";

    @TempDir
    Path metadataDir;

    @TempDir
    Path outputDir;

    @TempDir
    Path scratch;

    private CodegenPipeline pipeline;
    private final ObjectMapper mapper = CodegenPipeline.defaultMapper();

    @BeforeEach
    void setUp() {
        pipeline = CodegenPipeline.createDefault();
    }

    private void declare(RequiresMetadata requirement) throws IOException {
        CapabilityModuleDescriptor descriptor = new CapabilityModuleDescriptor("Ledger", "com.app", "com.app.Ledger",
                CapabilityModuleMetadata.builder()
                        .provides(List.of(ProvidesMetadata.of("com.api.Ledger", "1.0")))
                        .requires(List.of(requirement)).build());
        mapper.writeValue(metadataDir.resolve("capability_Ledger.json").toFile(), descriptor);
    }

    private Path kernelSpiJar(String... classFiles) throws IOException {
        Path jar = scratch.resolve("exeris-kernel-spi.jar");
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String classFile : classFiles) {
                zip.putNextEntry(new ZipEntry(classFile));
                zip.write(new byte[] {1});
                zip.closeEntry();
            }
        }
        return jar;
    }

    private static final String EXECUTOR_CLASS = "eu/exeris/kernel/spi/persistence/TransactionalExecutor.class";

    @Test
    @DisplayName("generate and verify agree: a kernel type on the classpath is satisfied and the manifest says so")
    void presentKernelTypeResolvesEverywhere() throws IOException {
        declare(RequiresMetadata.of(KERNEL_TYPE));
        Path jar = kernelSpiJar(EXECUTOR_CLASS);
        pipeline.kernelClasspath(() -> List.of(jar));

        assertThat(pipeline.validateCapabilities(metadataDir)).isEqualTo(1);
        pipeline.run(metadataDir, outputDir, "com.app");

        JsonNode resolution = mapper.readTree(outputDir.resolve("cap-manifest.json").toFile())
                .get("resolutions").get(0);
        assertThat(resolution.get("service").asText()).isEqualTo(KERNEL_TYPE);
        assertThat(resolution.get("satisfied").asBoolean()).isTrue();
        assertThat(resolution.get("providedByKernel").asBoolean()).isTrue();
        assertThat(resolution.get("providers")).isEmpty();
    }

    @Test
    @DisplayName("generate and verify agree: a kernel type the classpath lacks fails both with EXT-PLUG-2207")
    void absentKernelTypeFailsEverywhere() throws IOException {
        declare(RequiresMetadata.of(KERNEL_TYPE));
        Path jar = kernelSpiJar("eu/exeris/kernel/spi/persistence/Other.class");
        pipeline.kernelClasspath(() -> List.of(jar));

        assertThatThrownBy(() -> pipeline.validateCapabilities(metadataDir))
                .isInstanceOf(CapabilityGraphException.class)
                .hasMessageContaining("EXT-PLUG-2207")
                .hasMessageContaining(KERNEL_TYPE)
                .hasMessageContaining("com.app.Ledger");
        assertThatThrownBy(() -> pipeline.run(metadataDir, outputDir, "com.app"))
                .isInstanceOf(CapabilityGraphException.class)
                .hasMessageContaining("EXT-PLUG-2207");
        Path contractDir = scratch.resolve("META-INF/exeris/contract");
        assertThatThrownBy(() -> pipeline.writeContract(metadataDir, contractDir))
                .isInstanceOf(CapabilityGraphException.class)
                .hasMessageContaining("EXT-PLUG-2207");
    }

    @Test
    @DisplayName("with no classpath the requirement is unverified: the build passes and the manifest does not claim it")
    void noClasspathLeavesTheRequirementUnverified() throws IOException {
        declare(RequiresMetadata.of(KERNEL_TYPE));

        pipeline.run(metadataDir, outputDir, "com.app");

        JsonNode resolution = mapper.readTree(outputDir.resolve("cap-manifest.json").toFile())
                .get("resolutions").get(0);
        assertThat(resolution.get("satisfied").asBoolean()).isFalse();
        assertThat(resolution.has("providedByKernel")).isFalse();
    }

    @Test
    @DisplayName("a manifest with no kernel requirement carries no providedByKernel member")
    void manifestWithoutKernelRequirementIsUnchanged() throws IOException {
        declare(RequiresMetadata.of("com.api.Ledger"));

        pipeline.run(metadataDir, outputDir, "com.app");

        assertThat(Files.readString(outputDir.resolve("cap-manifest.json"))).doesNotContain("providedByKernel");
    }

    @Test
    @DisplayName("the manifest is the same bytes whether it is generated or published as the contract")
    void generateAndContractWriteTheSameManifest() throws IOException {
        declare(RequiresMetadata.of(KERNEL_TYPE));
        Path jar = kernelSpiJar(EXECUTOR_CLASS);
        pipeline.kernelClasspath(() -> List.of(jar));

        pipeline.run(metadataDir, outputDir, "com.app");
        Path contract = scratch.resolve("META-INF/exeris/contract");
        pipeline.writeContract(metadataDir, contract);

        assertThat(Files.readAllBytes(contract.resolve("cap-manifest.json")))
                .isEqualTo(Files.readAllBytes(outputDir.resolve("cap-manifest.json")));
    }
}
