package eu.exeris.tooling.codegen.maven;

import eu.exeris.sdk.sourcemodel.mutation.SchemaVersion;
import eu.exeris.sdk.sourcemodel.mutation.SourceDigest;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("StaleMetadata — metadata older than the entity sources")
class StaleMetadataTest {

    private static final String SOURCE = "package com.shop.domain;\npublic class Order {\n    String id;\n}\n";

    private static final String CHANGED = "package com.shop.domain;\npublic class Order {\n    Long id;\n}\n";

    private static Path writeSource(Path root, String text) throws IOException {
        Path file = root.resolve("com/shop/domain/Order.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        return file;
    }

    private static void writeMetadata(Path dir, String digest, String schemaVersion) throws IOException {
        Files.createDirectories(dir);
        StringBuilder json = new StringBuilder("{\"packageName\":\"com.shop.domain\",\"entityName\":\"Order\"");
        if (digest != null) {
            json.append(",\"sourceDigest\":\"").append(digest).append('"');
        }
        if (schemaVersion != null) {
            json.append(",\"schemaVersion\":\"").append(schemaVersion).append('"');
        }
        Files.writeString(dir.resolve("Order.json"), json.append('}').toString());
    }

    private static List<String> stale(Path tmp) throws IOException {
        return StaleMetadata.staleEntities(tmp.resolve("meta"), List.of(tmp.resolve("src")), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("a source that still matches its digest is not stale")
    void matchingSourceIsCurrent(@TempDir Path tmp) throws IOException {
        writeSource(tmp.resolve("src"), SOURCE);
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);

        assertThat(stale(tmp)).isEmpty();
    }

    @Test
    @DisplayName("line endings and trailing whitespace do not change the digest")
    void normalisedDifferencesAreCurrent(@TempDir Path tmp) throws IOException {
        writeSource(tmp.resolve("src"), SOURCE.replace("\n", "  \r\n"));
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);

        assertThat(stale(tmp)).isEmpty();
    }

    @Test
    @DisplayName("a changed source is named by its qualified entity name")
    void changedSourceIsStale(@TempDir Path tmp) throws IOException {
        writeSource(tmp.resolve("src"), CHANGED);
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);

        assertThat(stale(tmp)).containsExactly("com.shop.domain.Order");
    }

    @Test
    @DisplayName("no metadata directory is no verdict")
    void noMetadataDirectory(@TempDir Path tmp) throws IOException {
        writeSource(tmp.resolve("src"), CHANGED);

        assertThat(stale(tmp)).isEmpty();
    }

    @Test
    @DisplayName("metadata without a digest is no verdict")
    void noDigest(@TempDir Path tmp) throws IOException {
        writeSource(tmp.resolve("src"), CHANGED);
        writeMetadata(tmp.resolve("meta"), null, SchemaVersion.CURRENT);

        assertThat(stale(tmp)).isEmpty();
    }

    @Test
    @DisplayName("metadata of another schema version is no verdict")
    void otherSchemaVersion(@TempDir Path tmp) throws IOException {
        writeSource(tmp.resolve("src"), CHANGED);
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), "0.0.0-other");
        assertThat(stale(tmp)).isEmpty();

        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), null);
        assertThat(stale(tmp)).isEmpty();
    }

    @Test
    @DisplayName("an entity whose source file is not found is no verdict")
    void sourceNotFound(@TempDir Path tmp) throws IOException {
        Files.createDirectories(tmp.resolve("src"));
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);

        assertThat(stale(tmp)).isEmpty();
    }

    @Test
    @DisplayName("an entity found under two source roots is no verdict")
    void sourceInTwoRoots(@TempDir Path tmp) throws IOException {
        writeSource(tmp.resolve("src"), CHANGED);
        writeSource(tmp.resolve("other"), CHANGED);
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);

        assertThat(StaleMetadata.staleEntities(tmp.resolve("meta"),
                List.of(tmp.resolve("src"), tmp.resolve("other")), StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    @DisplayName("a source that does not decode in the build's encoding is no verdict")
    void undecodableSource(@TempDir Path tmp) throws IOException {
        Path file = writeSource(tmp.resolve("src"), SOURCE);
        Files.write(file, new byte[] {(byte) 0xC3, (byte) 0x28});
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);

        assertThat(stale(tmp)).isEmpty();
    }

    @Test
    @DisplayName("a metadata file that is not JSON is no verdict")
    void notJson(@TempDir Path tmp) throws IOException {
        writeSource(tmp.resolve("src"), CHANGED);
        Files.createDirectories(tmp.resolve("meta"));
        Files.writeString(tmp.resolve("meta/Order.json"), "{not json");

        assertThat(stale(tmp)).isEmpty();
    }

    private static GenerateMojo mojo(Path tmp, List<Path> calls) {
        GenerateMojo mojo = new GenerateMojo();
        mojo.metadataDir = tmp.resolve("meta").toFile();
        mojo.outputDir = tmp.resolve("generated/java").toFile();
        mojo.basePackage = "com.shop";
        mojo.addCompileSourceRoot = true;
        mojo.project = new MavenProject();
        mojo.project.addCompileSourceRoot(tmp.resolve("src").toString());
        mojo.pipeline = (m, o, b, ae, defer, peers) -> calls.add(o);
        mojo.importRequirements = (m, tests, integrationTests) -> List.of();
        mojo.testOutputDir = tmp.resolve("test/generated/java").toFile();
        mojo.testPipeline = (m, o, b) -> { };
        mojo.integrationTestOutputDir = tmp.resolve("test/generated-it/java").toFile();
        mojo.integrationTestPipeline = (m, o, b) -> new CodegenPipeline.IntegrationTestRun(0, null);
        return mojo;
    }

    @Test
    @DisplayName("generate refuses with EXT-PLUG-2008 and writes nothing when a source changed")
    void generateRefusesStaleMetadata(@TempDir Path tmp) throws Exception {
        writeSource(tmp.resolve("src"), CHANGED);
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);
        List<Path> calls = new ArrayList<>();

        assertThatThrownBy(mojo(tmp, calls)::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2008: ")
                .hasMessageContaining("com.shop.domain.Order")
                .hasMessageContaining("mvn compile -Dexeris.codegen.skip=true");
        assertThat(calls).isEmpty();
    }

    @Test
    @DisplayName("generate runs when the sources match the metadata")
    void generateRunsOnCurrentMetadata(@TempDir Path tmp) throws Exception {
        writeSource(tmp.resolve("src"), SOURCE);
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);
        List<Path> calls = new ArrayList<>();

        mojo(tmp, calls).execute();

        assertThat(calls).hasSize(1);
    }

    @Test
    @DisplayName("generate does not look for entity sources in its own generated tree")
    void generatedTreeIsNotASourceRoot(@TempDir Path tmp) throws Exception {
        Path generated = tmp.resolve("generated/java");
        writeSource(generated, CHANGED);
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);
        List<Path> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        mojo.project.addCompileSourceRoot(generated.toString());

        mojo.execute();

        assertThat(calls).hasSize(1);
    }

    @Test
    @DisplayName("a skipped generate refuses nothing")
    void skipRefusesNothing(@TempDir Path tmp) throws Exception {
        writeSource(tmp.resolve("src"), CHANGED);
        writeMetadata(tmp.resolve("meta"), SourceDigest.of(SOURCE), SchemaVersion.CURRENT);
        List<Path> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        mojo.skip = true;

        mojo.execute();

        assertThat(calls).isEmpty();
    }
}
