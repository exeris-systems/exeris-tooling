package eu.exeris.tooling.initializr.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ComposeFilesTest {

    private static final List<ServiceSpec> TWO = List.of(
            new ServiceSpec("billing", "billing", 8080), new ServiceSpec("order-svc", "order-svc", 8081));

    @Test
    @DisplayName("the compose file writes postgres, db-init, then Flyway and the service of each, in list order")
    void servicesInListOrder() {
        String compose = ComposeFiles.compose("shop", TWO, null, Images.bundled());
        List<String> order = List.of("  postgres:", "  db-init:", "  \"migrate-billing\":", "  \"billing\":",
                "  \"migrate-order-svc\":", "  \"order-svc\":", "volumes:");
        int last = -1;
        for (String key : order) {
            int at = compose.indexOf("\n" + key + "\n");
            assertThat(at).as(key).isGreaterThan(last);
            last = at;
        }
        assertThat(compose).contains("-url=jdbc:postgresql://postgres:5432/order_svc", "- \"8081:8081\"",
                "build: \"./order-svc\"", "./billing/src/main/generated/java/db/migration:/flyway/sql:ro")
                .doesNotContain("frontend:");
    }

    @Test
    @DisplayName("the database script holds one role and one database per service, in list order")
    void databasesInListOrder() {
        String script = ComposeFiles.databases(TWO);
        assertThat(script.indexOf("rolname = 'billing'")).isPositive()
                .isLessThan(script.indexOf("rolname = 'order_svc'"));
        assertThat(script).contains("REVOKE CONNECT ON DATABASE \"billing\" FROM PUBLIC;",
                "REVOKE CONNECT ON DATABASE \"order_svc\" FROM PUBLIC;");
    }

    @Test
    @DisplayName("the compose project name is lower case, of letters, digits, '_' and '-', and starts with one")
    void composeProjectName() {
        assertThat(ComposeFiles.composeProject("Order.Service")).isEqualTo("order-service");
        assertThat(ComposeFiles.composeProject("a_b-c")).isEqualTo("a_b-c");
        assertThat(ComposeFiles.composeProject("9lives")).isEqualTo("9lives");
        assertThat(ComposeFiles.composeProject("shop")).isEqualTo("shop");
    }

    private static final Pattern DOCKER_PATH_COMPONENT = Pattern.compile("[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*");
    private static final Pattern SERVICE_KEY = Pattern.compile("(?m)^  \"?([a-z0-9][a-z0-9_-]*)\"?:$");

    @ParameterizedTest
    @ValueSource(strings = {"shop", "a", "x9", "order-service", "a-b-c", "shop2-api"})
    @DisplayName("every image name <project>-<service> of the compose file is a valid Docker path component")
    void derivedImageNamesAreDockerPathComponents(String artifactId) {
        assertThat(new ProjectScaffoldRequest("com.example", artifactId, null, null,
                ProjectTopology.E2E,
                DatabaseType.POSTGRESQL, null).artifactId()).isEqualTo(artifactId);
        ServiceSpec service = new ServiceSpec(artifactId, artifactId, 8080);
        String compose = ComposeFiles.compose(artifactId, List.of(service), service, Images.bundled());
        String servicesBlock = compose.substring(compose.indexOf("\nservices:\n"), compose.indexOf("\nvolumes:\n"));
        List<String> images = new ArrayList<>();
        var keys = SERVICE_KEY.matcher(servicesBlock);
        while (keys.find()) {
            images.add(ComposeFiles.composeProject(artifactId) + "-" + keys.group(1));
        }
        assertThat(images).contains(artifactId + "-" + artifactId, artifactId + "-migrate-" + artifactId,
                artifactId + "-frontend")
                .allSatisfy(image -> assertThat(image).matches(DOCKER_PATH_COMPONENT));
    }
}
