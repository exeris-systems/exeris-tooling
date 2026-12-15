package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.diagnostics.DiagnosticId;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ServiceAddition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WorkspaceAdderTest {

    private static final ScaffoldVersions VERSIONS = new ScaffoldVersions("9.8.7", "2.3.232", "42.7.14", "5.11.4",
            "3.27.7");

    private static final Images IMAGES = Images.bundled();

    private static Path write(Path directory, DatabaseType database, String frontend, String... services)
            throws IOException {
        ProjectWriter.writeDirectory(ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "shop", null,
                "Shop", ProjectTopology.WORKSPACE, database, null, List.of(services), List.of(), frontend, false),
                VERSIONS, IMAGES), directory, false);
        return directory;
    }

    private static ServiceAddition addition(String artifactId, String... consumes) {
        return new ServiceAddition(artifactId, null, null, null, List.of(consumes), false, false);
    }

    private static Map<String, String> bytes(Path root) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                files.put(root.relativize(file).toString(), Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    @Test
    @DisplayName("adding b to a workspace written with a gives the bytes of a workspace written with a and b")
    void addEqualsWritingBoth(@TempDir Path tmp) throws IOException {
        Path added = write(tmp.resolve("added"), DatabaseType.POSTGRESQL, null, "a");
        WorkspaceAdder.Result result = WorkspaceAdder.add(added, addition("b"));
        Path both = write(tmp.resolve("both"), DatabaseType.POSTGRESQL, null, "a", "b");

        assertThat(bytes(added)).isEqualTo(bytes(both));
        assertThat(result.rewritten()).containsExactly("pom.xml", "docker-compose.yml", "compose/databases.sql");
        assertThat(result.left()).isEmpty();
        assertThat(result.created()).contains("b/pom.xml", "b/README.md", "b/Dockerfile", "b/.dockerignore")
                .doesNotContain("pom.xml", "exeris-workspace.json");
    }

    @Test
    @DisplayName("the same holds on H2, with a frontend carried by the service that is added, and for a third service")
    void addEqualsWritingBothVariants(@TempDir Path tmp) throws IOException {
        Path h2 = write(tmp.resolve("h2"), DatabaseType.H2, null, "a");
        WorkspaceAdder.add(h2, addition("b"));
        assertThat(bytes(h2)).isEqualTo(bytes(write(tmp.resolve("h2both"), DatabaseType.H2, null, "a", "b")));

        Path withFrontend = write(tmp.resolve("fe"), DatabaseType.POSTGRESQL, null, "a");
        WorkspaceAdder.add(withFrontend, new ServiceAddition("b", null, null, null, List.of(), true, false));
        assertThat(bytes(withFrontend))
                .isEqualTo(bytes(write(tmp.resolve("febulk"), DatabaseType.POSTGRESQL, "b", "a", "b")));

        Path three = write(tmp.resolve("three"), DatabaseType.POSTGRESQL, "a", "a");
        WorkspaceAdder.add(three, addition("b"));
        WorkspaceAdder.add(three, addition("c"));
        assertThat(bytes(three)).isEqualTo(bytes(write(tmp.resolve("threebulk"), DatabaseType.POSTGRESQL, "a", "a",
                "b", "c")));
    }

    @Test
    @DisplayName("a file edited by hand is left as it is, the lines to add are returned, and the descriptor keeps its hash")
    void editedFileIsLeft(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.POSTGRESQL, null, "a");
        Path pom = workspace.resolve("pom.xml");
        String edited = Files.readString(pom, StandardCharsets.UTF_8).replace("<url/>", "<url>https://example.org</url>");
        Files.writeString(pom, edited, StandardCharsets.UTF_8);
        String recorded = Workspace.fromJson(Files.readString(workspace.resolve("exeris-workspace.json"),
                StandardCharsets.UTF_8)).owned().get("pom.xml");

        WorkspaceAdder.Result result = WorkspaceAdder.add(workspace, addition("b"));

        assertThat(Files.readString(pom, StandardCharsets.UTF_8)).isEqualTo(edited);
        assertThat(result.left()).containsExactly(new WorkspaceAdder.LeftFile("pom.xml", "        <module>b</module>\n"));
        assertThat(result.rewritten()).containsExactly("docker-compose.yml", "compose/databases.sql");
        assertThat(workspace.resolve("b/pom.xml")).exists();
        Workspace descriptor = Workspace.fromJson(Files.readString(workspace.resolve("exeris-workspace.json"),
                StandardCharsets.UTF_8));
        assertThat(descriptor.services()).extracting(Workspace.WorkspaceService::artifactId).containsExactly("a", "b");
        assertThat(descriptor.owned()).containsEntry("pom.xml", recorded)
                .containsEntry("docker-compose.yml", Workspace.sha256(Files.readAllBytes(
                        workspace.resolve("docker-compose.yml"))));
    }

    @Test
    @DisplayName("an edited compose file and database script come back with the services and statements to add")
    void editedComposeAndScript(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.POSTGRESQL, null, "a");
        Files.writeString(workspace.resolve("docker-compose.yml"), "# mine\n", StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);
        Files.delete(workspace.resolve("compose/databases.sql"));

        WorkspaceAdder.Result result = WorkspaceAdder.add(workspace,
                new ServiceAddition("b", null, null, null, List.of(), true, false));

        assertThat(result.rewritten()).containsExactly("pom.xml");
        assertThat(result.left()).extracting(WorkspaceAdder.LeftFile::path)
                .containsExactly("docker-compose.yml", "compose/databases.sql");
        assertThat(result.left().get(0).linesToAdd()).contains("  \"migrate-b\":", "  \"b\":", "  frontend:")
                .doesNotContain("  postgres:\n");
        assertThat(result.left().get(1).linesToAdd()).contains("rolname = 'b'", "REVOKE CONNECT ON DATABASE \"b\"");
        assertThat(workspace.resolve("compose/databases.sql")).doesNotExist();
    }

    @Test
    @DisplayName("each consumed peer is declared once as a coordinate and once as a plugin dependency, in name order")
    void peers(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.H2, null, "orders", "catalog");
        WorkspaceAdder.add(workspace, addition("storefront", "orders", "catalog"));

        String pom = Files.readString(workspace.resolve("storefront/pom.xml"), StandardCharsets.UTF_8);
        assertThat(pom).contains("<coordinate>${project.groupId}:catalog:${project.version}</coordinate>",
                "<coordinate>${project.groupId}:orders:${project.version}</coordinate>")
                .contains("""
                        <artifactId>catalog</artifactId>
                                                <version>${project.version}</version>
                                                <exclusions>""");
        assertThat(pom.indexOf("<name>catalog</name>")).isPositive().isLessThan(pom.indexOf("<name>orders</name>"));
        assertThat(pom.split("<exclusion>", -1)).hasSize(3);
        assertThat(Workspace.fromJson(Files.readString(workspace.resolve("exeris-workspace.json"),
                StandardCharsets.UTF_8)).service("storefront").consumes()).containsExactly("orders", "catalog");
        assertThat(Files.readString(workspace.resolve("storefront/README.md"), StandardCharsets.UTF_8))
                .contains("| `catalog` | `catalog:8081` | `localhost:8081` |",
                        "| `orders` | `orders:8080` | `localhost:8080` |");
    }

    @Test
    @DisplayName("a frontend that consumes peers gets exeris-codegen.json with each peer's contract directory")
    void frontendPeers(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.POSTGRESQL, null, "orders", "catalog");
        WorkspaceAdder.add(workspace, new ServiceAddition("storefront", null, null, null,
                List.of("orders", "catalog"), true, false));

        assertThat(Files.readString(workspace.resolve("frontend/exeris-codegen.json"), StandardCharsets.UTF_8))
                .isEqualTo("""
                        {
                          "peers": [
                            {
                              "name": "catalog",
                              "path": "../catalog/target/classes"
                            },
                            {
                              "name": "orders",
                              "path": "../orders/target/classes"
                            }
                          ]
                        }
                        """);
        assertThat(Files.readString(workspace.resolve("frontend/package.json"), StandardCharsets.UTF_8))
                .contains("../storefront/target/classes/exeris-metadata");
    }

    @Test
    @DisplayName("a directory with no descriptor, an unreadable one, and another format are EXT-INIT-5004")
    void unreadableWorkspace(@TempDir Path tmp) throws IOException {
        assertThatThrownBy(() -> WorkspaceAdder.add(tmp, addition("b"))).isInstanceOfSatisfying(
                WorkspaceException.class, e -> assertThat(e.diagnostic())
                        .isEqualTo(DiagnosticId.INITIALIZR_WORKSPACE_UNREADABLE))
                .hasMessageContaining("not a workspace");
        Path workspace = write(tmp.resolve("ws"), DatabaseType.H2, null, "a");
        Path descriptor = workspace.resolve("exeris-workspace.json");
        String good = Files.readString(descriptor, StandardCharsets.UTF_8);
        for (String bad : List.of("{", "[]", good.replace("\"format\": 1", "\"format\": 2"),
                good.replace("\"port\": 8080", "\"port\": 80.5"), good.replace("\"owned\"", "\"extra\": 1,\n  \"owned\""),
                good.replace("\"frontend\": false", "\"frontend\": null"))) {
            Files.writeString(descriptor, bad, StandardCharsets.UTF_8);
            assertThatThrownBy(() -> WorkspaceAdder.add(workspace, addition("b"))).isInstanceOfSatisfying(
                    WorkspaceException.class, e -> assertThat(e.diagnostic())
                            .isEqualTo(DiagnosticId.INITIALIZR_WORKSPACE_UNREADABLE));
        }
        assertThat(workspace.resolve("b")).doesNotExist();
    }

    @Test
    @DisplayName("an artifactId, package or Java peer segment of the workspace, and a second frontend, are EXT-INIT-5005")
    void conflicts(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.POSTGRESQL, "a", "a", "order-svc");
        Map<String, String> before = bytes(workspace);
        for (ServiceAddition conflicting : List.of(addition("a"), addition("order-svc"), addition("shop"),
                new ServiceAddition("b", "com.example.a", null, null, List.of(), false, false),
                addition("ordersvc"),
                new ServiceAddition("b", null, null, null, List.of(), true, false))) {
            assertThatThrownBy(() -> WorkspaceAdder.add(workspace, conflicting)).isInstanceOfSatisfying(
                    WorkspaceException.class, e -> assertThat(e.diagnostic())
                            .isEqualTo(DiagnosticId.INITIALIZR_SERVICE_CONFLICT));
        }
        assertThat(bytes(workspace)).isEqualTo(before);
    }

    @Test
    @DisplayName("a peer the workspace does not have, and the service being added, are EXT-INIT-5006")
    void unknownPeers(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.H2, null, "a");
        Map<String, String> before = bytes(workspace);
        for (String peer : List.of("zzz", "b", "Not-A-Name")) {
            assertThatThrownBy(() -> WorkspaceAdder.add(workspace, addition("b", "a", peer)))
                    .isInstanceOfSatisfying(WorkspaceException.class, e -> assertThat(e.diagnostic())
                            .isEqualTo(DiagnosticId.INITIALIZR_PEER_UNKNOWN))
                    .hasMessageContaining(peer).hasMessageContaining("the workspace has a");
        }
        assertThat(bytes(workspace)).isEqualTo(before);
    }

    @Test
    @DisplayName("an existing service directory or frontend directory is refused, and nothing is written")
    void existingTargets(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.H2, null, "a");
        Files.createDirectories(workspace.resolve("b"));
        Files.createDirectories(workspace.resolve("frontend"));
        Map<String, String> before = bytes(workspace);
        ServiceAddition existing = addition("b");
        ServiceAddition withFrontend = new ServiceAddition("c", null, null, null, List.of(), true, false);
        assertThatThrownBy(() -> WorkspaceAdder.add(workspace, existing)).isInstanceOf(TargetExistsException.class);
        assertThatThrownBy(() -> WorkspaceAdder.add(workspace, withFrontend))
                .isInstanceOf(TargetExistsException.class);
        assertThat(bytes(workspace)).isEqualTo(before);
    }

    @Test
    @DisplayName("a package, name and entity given for the service are used, and the integration tests are switched on")
    void givenValuesAreUsed(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.H2, null, "a");
        WorkspaceAdder.add(workspace, new ServiceAddition("b", "org.acme.billing", "Billing", "Invoice", List.of(),
                false, true));
        assertThat(workspace.resolve("b/src/main/java/org/acme/billing/domain/Invoice.java")).exists();
        assertThat(Files.readString(workspace.resolve("b/pom.xml"), StandardCharsets.UTF_8))
                .contains("<exeris.mainClass>org.acme.billing.Application</exeris.mainClass>",
                        "<description>Billing</description>", "<exeris.integrationTests>true<");
    }

    @Test
    @DisplayName("a write that fails leaves the descriptor as it was, and the shared files unrewritten")
    void failedWriteLeavesDescriptor(@TempDir Path tmp) throws IOException {
        Path workspace = write(tmp.resolve("ws"), DatabaseType.H2, null, "a");
        Map<String, String> before = bytes(workspace);
        assumeTrue(workspace.toFile().setWritable(false), "the file system does not take permissions");
        try {
            assumeFalse(Files.isWritable(workspace), "the tests run as a user who writes anywhere");
            assertThatThrownBy(() -> WorkspaceAdder.add(workspace, addition("b"))).isInstanceOf(IOException.class);
        } finally {
            workspace.toFile().setWritable(true);
        }
        assertThat(bytes(workspace)).isEqualTo(before);
    }
}
