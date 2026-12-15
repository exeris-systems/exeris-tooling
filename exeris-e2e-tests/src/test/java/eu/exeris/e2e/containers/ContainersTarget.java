package eu.exeris.e2e.containers;

import org.testcontainers.DockerClientFactory;

/**
 * The Docker a {@code @Tag("containers")} class runs against.
 *
 * <p>A class tagged {@code containers} starts containers through Testcontainers, and runs only when
 * the tag is selected ({@code -Pe2e-containers}; the default build excludes it). Once it is selected,
 * a Docker that cannot be reached fails the class instead of skipping it, because a skipped class
 * reports the same green as a passing one.
 */
public final class ContainersTarget {

    private ContainersTarget() {
    }

    /**
     * Requires a reachable Docker.
     *
     * @throws IllegalStateException when Docker is not available
     */
    public static void require() {
        if (!DockerClientFactory.instance().isDockerAvailable()) {
            throw new IllegalStateException("a @Tag(\"containers\") class was selected, but Docker is not"
                    + " available. Start Docker, then run: mvn -B -ntp -pl exeris-e2e-tests -am verify"
                    + " -Pe2e-containers  (see CONTRIBUTING.md)");
        }
    }
}
