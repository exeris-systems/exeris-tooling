package eu.exeris.tooling.initializr.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Objects;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * The container images a written project names: the PostgreSQL server, the Flyway runner, the Java
 * runtime of a backend, and the Node and nginx images of a frontend.
 *
 * <p>Every reference is {@code <name>:<tag>@sha256:<64 hex digits>}, so a pull resolves the digest
 * and the tag is for the reader. {@link #bundled()} reads them from {@link #RESOURCE}.
 *
 * @param postgres    the PostgreSQL image of the compose file and its one-shot database service
 * @param flyway      the Flyway image that applies a service's generated migrations
 * @param javaRuntime the Java runtime image a backend's Dockerfile starts from
 * @param node        the Node image that builds the Angular application
 * @param nginx       the nginx image that serves it
 * @since 0.12
 */
public record Images(String postgres, String flyway, String javaRuntime, String node, String nginx) {

    /**
     * The classpath resource {@link #bundled()} reads.
     *
     * @since 0.12
     */
    public static final String RESOURCE = "/META-INF/exeris/initializr/images.properties";

    private static final Pattern REFERENCE =
            Pattern.compile("[a-z0-9]++(?:[./_-][a-z0-9]++)*+:\\w[\\w.-]*+@sha256:[0-9a-f]{64}");

    /**
     * Checks that every reference carries a tag and a digest.
     *
     * @throws NullPointerException     if a reference is {@code null}
     * @throws IllegalArgumentException if a reference is not {@code <name>:<tag>@sha256:<digest>}
     */
    public Images {
        requireReference("postgres", postgres);
        requireReference("flyway", flyway);
        requireReference("java", javaRuntime);
        requireReference("node", node);
        requireReference("nginx", nginx);
    }

    /**
     * Reads the images this initializr was built with.
     *
     * @return the references in {@link #RESOURCE}
     * @throws IllegalStateException if the resource is missing or a reference in it is missing or
     *                               has no digest
     * @since 0.12
     */
    public static Images bundled() {
        Properties properties = new Properties();
        try (InputStream in = Images.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " is not on the classpath");
            }
            properties.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("reading " + RESOURCE + " failed", e);
        }
        try {
            return new Images(properties.getProperty("postgres"), properties.getProperty("flyway"),
                    properties.getProperty("java"), properties.getProperty("node"),
                    properties.getProperty("nginx"));
        } catch (NullPointerException | IllegalArgumentException e) {
            throw new IllegalStateException(RESOURCE + ": " + e.getMessage(), e);
        }
    }

    private static void requireReference(String what, String reference) {
        Objects.requireNonNull(reference, what);
        if (!REFERENCE.matcher(reference).matches()) {
            throw new IllegalArgumentException(
                    what + " image is not <name>:<tag>@sha256:<64 hex digits>: '" + reference + "'");
        }
    }
}
