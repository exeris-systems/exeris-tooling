package eu.exeris.e2e.boot;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the two-service delivery test ({@link PeerEventsKafkaE2ETest}) relies on, checked without a
 * broker or Docker: both services build and their hand-written classes compile, no emitted main
 * source names a broker, and the Kafka binding is on the services' class path and off this JVM's.
 */
@Tag("e2e")
@Tag("boot")
@DisplayName("The two services of the delivery test compile, name no broker, and the binding reaches only their processes")
class PeerEventsBrokerFreeE2ETest {

    @TempDir
    static Path workspace;

    private static PeerEventsFixture.Services services;

    @BeforeAll
    static void build() throws IOException {
        services = PeerEventsFixture.build(workspace);
    }

    @AfterAll
    static void close() throws IOException {
        if (services != null) {
            services.close();
        }
    }

    @Test
    @DisplayName("no emitted main source of either service names a broker type, package or setting in code; "
            + "only Javadoc says which binding runs no outbox")
    void emittedMainNamesNoBroker() throws IOException {
        for (var tree : List.of(services.shipping(), services.dispatch())) {
            List<Path> sources = tree.javaSources();
            assertThat(sources).as("the emitted tree is not empty").isNotEmpty();
            for (Path source : sources) {
                assertThat(withoutComments(Files.readString(source))).as(source.toString())
                        .doesNotContainIgnoringCase("kafka")
                        .doesNotContain("org.apache");
            }
        }
    }

    /** The source with its block comments, Javadoc included, and line comments removed. */
    private static String withoutComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\n]*", "");
    }

    @Test
    @DisplayName("the consumer's tree holds the generated subscribers the delivery test drives")
    void theConsumerHasTheSubscribers() throws IOException {
        try (Stream<Path> files = Files.walk(services.dispatch().generatedRoot())) {
            List<String> names = files.map(path -> path.getFileName().toString()).toList();
            assertThat(names).contains("ShipmentEventSubscriber.java", "ParcelEventSubscriber.java");
        }
    }

    @Test
    @DisplayName("the Kafka provider is not loadable here, so the other boot tests keep the in-memory provider, "
            + "and the services' class path file names it")
    void theBindingReachesOnlyTheServiceProcesses() throws IOException {
        assertThatThrownBy(() -> Class.forName("eu.exeris.kernel.community.kafka.KafkaEventProvider"))
                .isInstanceOf(ClassNotFoundException.class);

        String file = System.getProperty(ServiceProcess.CLASSPATH_FILE_PROPERTY);
        assertThat(file).as(ServiceProcess.CLASSPATH_FILE_PROPERTY).isNotNull();
        assertThat(Files.readString(Path.of(file))).contains("exeris-kernel-community-kafka").contains("kafka-clients");
    }
}
