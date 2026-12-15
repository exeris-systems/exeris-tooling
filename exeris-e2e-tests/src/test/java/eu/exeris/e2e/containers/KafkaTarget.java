package eu.exeris.e2e.containers;

import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The broker a {@code @Tag("containers")} class starts: Apache Kafka, pinned by digest.
 *
 * <p>The digest is that of the multi-platform image index, so every runner pulls the same bytes for
 * its own architecture. The container is built as a substitute for {@code apache/kafka}, because
 * Testcontainers does not accept a reference that carries a digest as the plain name.
 */
public final class KafkaTarget {

    /** The image reference, pinned by digest. */
    public static final String IMAGE =
            "apache/kafka:3.9.1@sha256:4ceccc577f03f51f6af8dbfda55194d0d892f4fa7913ffbded567ce3895622ed";

    private KafkaTarget() {
    }

    /**
     * A broker container for {@link #IMAGE}, not yet started.
     *
     * @return the container
     */
    public static KafkaContainer container() {
        return new KafkaContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("apache/kafka"));
    }
}
