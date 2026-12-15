package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.Broker;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ServiceAddition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Holds each written compose file to {@code docker compose config}, which parses and validates it
 * and starts nothing. Skipped where the Docker CLI with the compose plugin is not installed.
 */
class ComposeConfigTest {

    private static final ScaffoldVersions VERSIONS = new ScaffoldVersions("9.8.7", "2.3.232", "42.7.14", "5.11.4",
            "3.27.7");

    private static int run(Path directory, String... command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("timed out: " + String.join(" ", command));
        }
        if (process.exitValue() != 0) {
            System.err.println(output);
        }
        return process.exitValue();
    }

    private static boolean composeAvailable(Path directory) {
        try {
            return run(directory, "docker", "compose", "version") == 0;
        } catch (IOException _) {
            return false;
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    @DisplayName("docker compose config accepts the compose file of each topology")
    void composeConfigAccepts(@TempDir Path tmp) throws IOException, InterruptedException {
        assumeTrue(composeAvailable(tmp), "the Docker CLI with the compose plugin is not installed");
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            Path project = tmp.resolve(topology.cliValue());
            ProjectWriter.writeDirectory(
                    ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "null", null, null, topology,
                            DatabaseType.POSTGRESQL, null), VERSIONS), project, false);
            assertThat(run(project, "docker", "compose", "config", "--quiet")).as(topology.cliValue()).isZero();
        }
    }

    @Test
    @DisplayName("every image name docker compose resolves is lower case, as Docker requires")
    void composeImagesAreLowerCase(@TempDir Path tmp) throws IOException, InterruptedException {
        assumeTrue(composeAvailable(tmp), "the Docker CLI with the compose plugin is not installed");
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            Path project = tmp.resolve("images-" + topology.cliValue());
            ProjectWriter.writeDirectory(
                    ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "shop-api", null, null,
                            topology, DatabaseType.POSTGRESQL, null), VERSIONS), project, false);
            Process process = new ProcessBuilder("docker", "compose", "config", "--images")
                    .directory(project.toFile()).redirectErrorStream(true).start();
            String images = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
            assertThat(images.lines().filter(line -> !line.isBlank())).isNotEmpty()
                    .allSatisfy(image -> assertThat(image).isEqualTo(image.toLowerCase(java.util.Locale.ROOT)));
        }
    }

    @Test
    @DisplayName("docker compose config accepts the compose file of a workspace, before and after a service is added")
    void composeConfigAcceptsWorkspace(@TempDir Path tmp) throws IOException, InterruptedException {
        assumeTrue(composeAvailable(tmp), "the Docker CLI with the compose plugin is not installed");
        Path workspace = tmp.resolve("workspace");
        ProjectWriter.writeDirectory(ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "Suite.X",
                null, null, ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, null,
                List.of("order-svc", "billing"), List.of(), "order-svc", false), VERSIONS), workspace, false);
        assertThat(run(workspace, "docker", "compose", "config", "--quiet")).as("written").isZero();

        WorkspaceAdder.add(workspace, new ServiceAddition("shipping", null, null, null, List.of("billing"), false,
                false));
        assertThat(run(workspace, "docker", "compose", "config", "--quiet")).as("after an addition").isZero();

        Process process = new ProcessBuilder("docker", "compose", "config", "--images").directory(workspace.toFile())
                .redirectErrorStream(true).start();
        String images = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(images.lines().filter(line -> !line.isBlank())).isNotEmpty()
                .contains("suite-x-shipping", "suite-x-billing", "suite-x-order-svc", "suite-x-frontend")
                .allSatisfy(image -> assertThat(image).isEqualTo(image.toLowerCase(java.util.Locale.ROOT)));
    }

    @Test
    @DisplayName("docker compose config accepts the compose file of each topology written with the broker, and lists kafka")
    void composeConfigAcceptsBroker(@TempDir Path tmp) throws IOException, InterruptedException {
        assumeTrue(composeAvailable(tmp), "the Docker CLI with the compose plugin is not installed");
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            Path project = tmp.resolve("broker-" + topology.cliValue());
            ProjectWriter.writeDirectory(ProjectGenerator.generate(new ProjectScaffoldRequest("com.example",
                    "shop-api", null, null, topology, DatabaseType.POSTGRESQL, null, List.of(), List.of(), null,
                    false, Broker.KAFKA), VERSIONS), project, false);
            assertThat(run(project, "docker", "compose", "config", "--quiet")).as(topology.cliValue()).isZero();
            assertThat(services(project)).contains("kafka", "shop-api");
        }
        Path workspace = tmp.resolve("broker-workspace");
        ProjectWriter.writeDirectory(ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "Suite.X",
                null, null, ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, null,
                List.of("order-svc", "billing"), List.of(), "order-svc", false, Broker.KAFKA), VERSIONS), workspace,
                false);
        assertThat(run(workspace, "docker", "compose", "config", "--quiet")).as("written").isZero();
        assertThat(services(workspace)).contains("kafka", "billing", "order-svc", "frontend");

        WorkspaceAdder.add(workspace, new ServiceAddition("shipping", null, null, null, List.of("billing"), false,
                false));
        assertThat(run(workspace, "docker", "compose", "config", "--quiet")).as("after an addition").isZero();
        assertThat(services(workspace)).contains("kafka", "shipping");
        assertThat(config(workspace)).contains("EXERIS_EVENTS_KAFKA_GROUP_ID: shipping",
                "EXERIS_EVENTS_KAFKA_TOPIC_PREFIX: suite-x.");
    }

    private static String config(Path directory) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("docker", "compose", "config").directory(directory.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        return output;
    }

    private static List<String> services(Path directory) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("docker", "compose", "config", "--services").directory(directory.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        return output.lines().filter(line -> !line.isBlank()).toList();
    }
}
