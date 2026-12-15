package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ProjectTree;
import eu.exeris.tooling.initializr.model.ScaffoldFile;
import eu.exeris.tooling.initializr.model.ServiceAddition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Holds the output of every topology to a recorded digest per file: what {@code backend-only} and
 * {@code e2e} write, and the workspace tree and the workspace after a service is added.
 *
 * <p>The record is {@code topologies.sha256}, one line per file: the case, the path, whether the
 * file is executable and its SHA-256. Run with {@code -Dexeris.golden.write=<file>} to write the
 * record anew; a change to it is a change to what a project written today contains.
 */
class TopologyGoldenTest {

    private static final String RESOURCE = "topologies.sha256";

    private static final ScaffoldVersions VERSIONS = new ScaffoldVersions("9.8.7", "2.3.232", "42.7.14", "5.11.4",
            "3.27.7");

    private static final Images IMAGES = new Images(
            "postgres:16-alpine@sha256:721873c34ceb9f8d8fc265984940dc982404c105f19ad51be9fdc5970a6080ea",
            "flyway/flyway:11.19.1@sha256:7afc70d61f09d20333caaebd5d6661cd51d7ad075d415c3681d8a65722466b2a",
            "eclipse-temurin:25-jre-noble@sha256:22979b66470fe2b26bfe2716793388ddcc131cc6965772f1d0383c8154138fdd",
            "node:24-alpine@sha256:0b019592717d952c939500c73f855a8441f7b6d0b9ad4b4cdcaf086c7de477c4",
            "nginx:1.28-alpine@sha256:a8b39bd9cf0f83869a2162827a0caf6137ddf759d50a171451b335cecc87d236");

    private static List<String> currentRecord() {
        List<String> lines = new ArrayList<>();
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            for (DatabaseType database : DatabaseType.values()) {
                for (boolean integrationTests : new boolean[] {false, true}) {
                    ProjectTree tree = ProjectGenerator.generate(new ProjectScaffoldRequest("com.example",
                            "order-service", null, "Orders & Co", topology, database, "OrderLine", List.of(), List.of(), null, integrationTests), VERSIONS, IMAGES);
                    String key = topology.cliValue() + "/" + database.cliValue()
                            + (integrationTests ? "/integration-tests" : "");
                    for (ScaffoldFile file : tree.files()) {
                        lines.add(key + " " + file.path() + " " + (file.executable() ? "x" : "-") + " "
                                + sha256(file.content()));
                    }
                }
            }
        }
        lines.addAll(workspaceRecord());
        return lines;
    }

    /**
     * A two-service PostgreSQL workspace with a frontend, and the same workspace after a service that
     * consumes the first is added: the tree as generated, then every file on disk after the addition.
     */
    private static List<String> workspaceRecord() {
        List<String> lines = new ArrayList<>();
        ProjectTree tree = ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "shop", null,
                "Shop & Co", ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, "OrderLine",
                List.of("catalog", "orders"), List.of(), "orders", false), VERSIONS, IMAGES);
        for (ScaffoldFile file : tree.files()) {
            lines.add("workspace/postgresql " + file.path() + " " + (file.executable() ? "x" : "-") + " "
                    + sha256(file.content()));
        }
        Path directory = null;
        try {
            directory = Files.createTempDirectory("exeris-golden");
            ProjectWriter.writeDirectory(tree, directory, false);
            WorkspaceAdder.add(directory, new ServiceAddition("storefront", null, null, null, List.of("catalog"),
                    false, false));
            try (Stream<Path> walk = Files.walk(directory)) {
                for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                    lines.add("workspace/postgresql/added " + directory.relativize(file).toString().replace('\\', '/')
                            + " " + (Files.isExecutable(file) ? "x" : "-") + " " + sha256(Files.readAllBytes(file)));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteTree(directory);
        }
        return lines;
    }

    private static void deleteTree(Path directory) {
        if (directory == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("every topology writes the same paths, order and bytes as the recorded digests, and a workspace after an added service the same bytes")
    void topologiesMatchTheRecordedDigests() throws IOException {
        String write = System.getProperty("exeris.golden.write");
        if (write != null) {
            Files.write(Path.of(write), currentRecord(), StandardCharsets.UTF_8);
        }
        try (InputStream in = TopologyGoldenTest.class.getResourceAsStream(RESOURCE)) {
            assertThat(in).as(RESOURCE).isNotNull();
            List<String> recorded = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            assertThat(currentRecord()).isEqualTo(recorded);
        }
    }
}
