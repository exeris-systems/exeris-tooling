package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ProjectTree;
import eu.exeris.tooling.initializr.model.ScaffoldFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkspaceTest {

    private static final ScaffoldVersions VERSIONS = new ScaffoldVersions("9.8.7", "2.3.232", "42.7.14", "5.11.4",
            "3.27.7");

    private static final Images IMAGES = Images.bundled();

    /** The descriptor of a PostgreSQL workspace of the services {@code a} (port 8080) and {@code b} (8081). */
    private static String descriptor() {
        ProjectTree tree = ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "shop", null, "Shop",
                ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, null, List.of("a", "b"), List.of(), null, false),
                VERSIONS, IMAGES);
        return tree.find(Workspace.DESCRIPTOR).map(ScaffoldFile::contentAsString).orElseThrow();
    }

    private static void assertRefused(String text, String message) {
        assertThatThrownBy(() -> Workspace.fromJson(text)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
    }

    @Test
    @DisplayName("a descriptor the initializr wrote is read back to the bytes it wrote")
    void roundTrip() {
        String text = descriptor();
        assertThat(Workspace.fromJson(text).toJson()).isEqualTo(text);
    }

    @Test
    @DisplayName("two services with one port are refused")
    void duplicatePort() {
        assertRefused(descriptor().replace("\"port\": 8081", "\"port\": 8080"), "port 8080");
    }

    @Test
    @DisplayName("two services with one name are refused")
    void duplicateName() {
        assertRefused(descriptor().replace("\"artifactId\": \"b\"", "\"artifactId\": \"a\"")
                .replace("\"database\": \"b\"", "\"database\": \"a\""), "service listed twice: a");
    }

    @Test
    @DisplayName("a consumes entry that names no service of the descriptor is refused")
    void unknownPeer() {
        String text = descriptor();
        int consumes = text.indexOf("\"consumes\": []");
        String edited = text.substring(0, consumes) + "\"consumes\": [\"c\"]"
                + text.substring(consumes + "\"consumes\": []".length());
        assertRefused(edited, "consumes c, which is no service of the workspace");
    }

    @Test
    @DisplayName("a groupId that is not a Maven id is refused")
    void invalidGroupId() {
        assertRefused(descriptor().replace("\"groupId\": \"com.example\"", "\"groupId\": \"com example\""),
                "groupId");
    }

    @Test
    @DisplayName("a package that is not a Java package name is refused")
    void invalidPackage() {
        assertRefused(descriptor().replace("\"package\": \"com.example.a\"", "\"package\": \"com.example.1a\""),
                "package");
    }
}
