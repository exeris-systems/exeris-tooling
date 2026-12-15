package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.Broker;

import java.util.Objects;

/**
 * What a project written with the Kafka broker adds to its compose file and to each service: the
 * broker's image, and the topic prefix every service of the project uses.
 *
 * <p>A service consumes only the topics of the event types it registers, each named by the prefix
 * and the type's own topic or name. Two services that share events therefore share one prefix, and
 * the prefix is a function of the project's name so that a service added later gets the same one.
 *
 * @param image       the broker's image reference, name, tag and digest
 * @param topicPrefix the value of {@code events.kafka.topic-prefix} for every service of the project
 */
record KafkaSpec(String image, String topicPrefix) {

    /** The listener the services reach the broker on, inside the compose network. */
    static final String BOOTSTRAP_SERVERS = "kafka:19092";

    /** The broker's address on the host: the listener the compose file publishes. */
    static final String HOST_BOOTSTRAP_SERVERS = "localhost:9092";

    /** The consumer properties file of a service, relative to the service's directory. */
    static final String CONSUMER_PROPERTIES = "kafka-consumer.properties";

    KafkaSpec {
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(topicPrefix, "topicPrefix");
    }

    /**
     * The spec of a project, or {@code null} when the project has no broker.
     *
     * @param broker      the project's broker
     * @param projectName the root artifactId, from which the compose project name and the prefix derive
     * @param images      the images the project names
     */
    static KafkaSpec of(Broker broker, String projectName, Images images) {
        if (broker != Broker.KAFKA) {
            return null;
        }
        if (images.kafka() == null) {
            throw new IllegalArgumentException("the images name no Kafka image, which the broker needs");
        }
        return new KafkaSpec(images.kafka(), ComposeFiles.composeProject(projectName) + ".");
    }
}
