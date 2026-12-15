package eu.exeris.e2e.postgres;

import eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The PostgreSQL image every test and emitted class of this repository starts is the one the
 * {@code e2e-postgres} job of {@code build.yml} serves, pinned by digest (ADR-058 Amendment 2), and
 * Testcontainers accepts it as built by the emitted support class. Needs no Docker: it
 * constructs the container object and starts nothing.
 */
@DisplayName("The PostgreSQL image of the emitted integration tests is the pinned image of build.yml")
class PostgresImageReferenceTest {

    private static final Pattern POSTGRES_IMAGE = Pattern.compile(
            "postgres:[\\w.-]+@sha256:[0-9a-f]{64}");

    @Test
    @DisplayName("every PostgreSQL image reference of the workflow and the generator is the same digest")
    void everyReferenceIsTheSameDigest() throws IOException {
        String workflow = Files.readString(workflow());
        Set<String> references = new LinkedHashSet<>();
        Matcher matcher = POSTGRES_IMAGE.matcher(workflow);
        while (matcher.find()) {
            references.add(matcher.group());
        }
        assertThat(references).as("the PostgreSQL images build.yml names, each by digest").isNotEmpty();
        assertThat(workflow).as("the e2e-postgres service image is pinned by digest")
                .containsPattern("image: " + POSTGRES_IMAGE.pattern());
        references.add(KernelIntegrationSupportGenerator.POSTGRES_IMAGE);

        assertThat(references).as("one digest across build.yml and the emitted support class").hasSize(1);
    }

    @Test
    @DisplayName("the container is built as a substitute for postgres, so the pinned reference and a mirror's name are accepted")
    void theEmittedConstructionAcceptsThePinnedReferenceAndAMirror() {
        for (String reference : new String[]{KernelIntegrationSupportGenerator.POSTGRES_IMAGE,
                "registry.example.com/mirror/postgres:16-alpine"}) {
            DockerImageName image = DockerImageName.parse(reference).asCompatibleSubstituteFor("postgres");

            assertThat(new PostgreSQLContainer(image)).as(reference).isNotNull();
            assertThat(image.asCanonicalNameString()).as(reference).contains("postgres");
        }
    }

    @Test
    @DisplayName("the container is refused the pinned reference as a plain name: the substitution is load-bearing")
    void thePinnedReferenceAsAPlainNameIsRefused() {
        assertThatThrownBy(() -> new PostgreSQLContainer(KernelIntegrationSupportGenerator.POSTGRES_IMAGE))
                .isInstanceOf(IllegalStateException.class);
    }

    private static Path workflow() {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null && !Files.isRegularFile(directory.resolve(".github/workflows/build.yml"))) {
            directory = directory.getParent();
        }
        assertThat(directory).as("a parent directory holding .github/workflows/build.yml").isNotNull();
        return directory.resolve(".github/workflows/build.yml");
    }
}
