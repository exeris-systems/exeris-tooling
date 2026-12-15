package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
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
        for (ProjectTopology topology : ProjectTopology.values()) {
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
        for (ProjectTopology topology : ProjectTopology.values()) {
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
}
