package eu.exeris.tooling.initializr.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImagesTest {

    private static final String DIGEST = "@sha256:" + "0".repeat(64);
    private static final Path INITIALIZR_DOC = Path.of("..", "docs", "modules", "08-initializr.md");
    private static final Path MIGRATION_FRAGMENT = Path.of("..", "docs", "migration", "0.12.0",
            "java-09-a-project-written-by-exeris-initializr-runs-with-one-command.md");
    private static final Path README_TEMPLATE = Path.of("src", "main", "resources", "eu", "exeris", "tooling",
            "initializr", "templates", "readme", "run.md.tmpl");
    private static final Path BUILD_WORKFLOW = Path.of("..", ".github", "workflows", "build.yml");

    @Test
    @DisplayName("every bundled image is a name, a tag and a digest")
    void everyBundledImageHasADigest() {
        Images images = Images.bundled();
        assertThat(java.util.List.of(images.postgres(), images.flyway(), images.javaRuntime(), images.node(),
                images.nginx(), images.kafka())).allSatisfy(image -> assertThat(image).matches(".+:[^@:]+@sha256:[0-9a-f]{64}"));
    }

    @Test
    @DisplayName("refuses a reference with no digest, no tag or a short digest")
    void refusesAReferenceWithoutADigest() {
        assertThatThrownBy(() -> new Images("postgres:16-alpine", "f:1" + DIGEST, "j:1" + DIGEST, "n:1" + DIGEST,
                "x:1" + DIGEST)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("postgres image");
        assertThatThrownBy(() -> new Images("p:1" + DIGEST, "flyway/flyway" + DIGEST, "j:1" + DIGEST, "n:1" + DIGEST,
                "x:1" + DIGEST)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("flyway image");
        assertThatThrownBy(() -> new Images("p:1" + DIGEST, "f:1" + DIGEST, "j:1@sha256:abc", "n:1" + DIGEST,
                "x:1" + DIGEST)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("java image");
        assertThatThrownBy(() -> new Images("p:1" + DIGEST, "f:1" + DIGEST, "j:1" + DIGEST, null, "x:1" + DIGEST))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("the Kafka image is optional, and a reference it carries is checked like the others")
    void kafkaImageIsCheckedWhenPresent() {
        assertThat(new Images("p:1" + DIGEST, "f:1" + DIGEST, "j:1" + DIGEST, "n:1" + DIGEST, "x:1" + DIGEST).kafka())
                .isNull();
        assertThatThrownBy(() -> new Images("p:1" + DIGEST, "f:1" + DIGEST, "j:1" + DIGEST, "n:1" + DIGEST,
                "x:1" + DIGEST, "apache/kafka:3.9.1")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("kafka image");
    }

    @Test
    @DisplayName("the Kafka image is the 3.9 line, the one the broker configuration was tried on")
    void kafkaIsOnTheTriedLine() {
        assertThat(Images.bundled().kafka()).startsWith("apache/kafka:3.9.");
    }

    @Test
    @DisplayName("the Flyway image is on the 11.19 line, the one its behaviour was read on")
    void flywayIsOnTheReadLine() {
        assertThat(Images.bundled().flyway()).startsWith("flyway/flyway:11.19.");
    }

    @Test
    @DisplayName("the PostgreSQL image is the one build.yml runs its PostgreSQL job on")
    void postgresIsTheOneCiRuns() throws IOException {
        String workflow = Files.readString(BUILD_WORKFLOW, StandardCharsets.UTF_8);
        Matcher image = Pattern.compile("image: (postgres:\\S+@sha256:[0-9a-f]{64})").matcher(workflow);
        assertThat(image.find()).as("a pinned postgres image in " + BUILD_WORKFLOW).isTrue();
        assertThat(Images.bundled().postgres()).isEqualTo(image.group(1));
    }

    @Test
    @DisplayName("the PostgreSQL version the README template and the docs state is the major of the pinned tag")
    void postgresVersionInTextIsTheMajorOfTheTag() throws IOException {
        Matcher tag = Pattern.compile("^postgres:(\\d+)").matcher(Images.bundled().postgres());
        assertThat(tag.find()).as("a numeric major in " + Images.bundled().postgres()).isTrue();
        Pattern stated = Pattern.compile("PostgreSQL (\\d+)\\b");
        for (Path file : java.util.List.of(README_TEMPLATE, INITIALIZR_DOC, MIGRATION_FRAGMENT)) {
            Matcher found = stated.matcher(Files.readString(file, StandardCharsets.UTF_8));
            assertThat(found.find()).as("a PostgreSQL version in " + file).isTrue();
            do {
                assertThat(found.group(1)).as("PostgreSQL version stated in " + file).isEqualTo(tag.group(1));
            } while (found.find());
        }
    }
}
