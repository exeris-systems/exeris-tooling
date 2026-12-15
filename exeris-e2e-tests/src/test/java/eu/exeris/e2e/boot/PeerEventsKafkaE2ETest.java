package eu.exeris.e2e.boot;

import eu.exeris.e2e.containers.ContainersTarget;
import eu.exeris.e2e.containers.KafkaTarget;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.kafka.KafkaContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One generated service publishes an event and another receives it through a broker (ADR-115
 * obligation 19).
 *
 * <p>{@code shipping} and {@code dispatch} each run in a JVM of their own, so each has its own kernel,
 * its own configuration and its own consumer group. They share the broker and the topic prefix.
 * {@code dispatch} consumes with {@code enable.auto.commit=false}. A {@code GLOBAL} event published by
 * {@code shipping}'s generated publisher reaches {@code dispatch}'s generated subscriber, decoded, under
 * the ordinal the contract records. A {@code TENANT} event reaches only the subscription of its own
 * tenant, both services having registered both tenant keys with the same ordinals.
 *
 * <p>Runs in the {@code e2e-containers} profile, which needs a reachable Docker.
 */
@Tag("e2e")
@Tag("containers")
@DisplayName("A generated service receives the events another generated service publishes through a Kafka broker")
class PeerEventsKafkaE2ETest {

    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(90);

    @TempDir
    static Path workspace;

    private static PeerEventsFixture.Services services;
    private static KafkaContainer broker;
    private static ServiceProcess shipping;
    private static ServiceProcess dispatch;

    @BeforeAll
    static void startBrokerAndServices() throws IOException {
        ContainersTarget.require();
        services = PeerEventsFixture.build(workspace);
        broker = KafkaTarget.container();
        broker.start();

        String topicPrefix = "r3-" + Long.toString(System.nanoTime(), 36) + ".";
        Path consumerProperties = workspace.resolve("dispatch-consumer.properties");
        Files.writeString(consumerProperties, "enable.auto.commit=false\n");

        dispatch = ServiceProcess.start("dispatch", PeerEventsFixture.DISPATCH_APPLICATION,
                services.dispatch().classDirectories(),
                kafka(topicPrefix, "dispatch", consumerProperties), workspace.resolve("dispatch.log"));
        shipping = ServiceProcess.start("shipping", PeerEventsFixture.SHIPPING_APPLICATION,
                services.shipping().classDirectories(),
                kafka(topicPrefix, "shipping", null), workspace.resolve("shipping.log"));
    }

    @AfterAll
    static void stop() throws IOException {
        try {
            if (shipping != null) {
                shipping.close();
            }
        } finally {
            try {
                if (dispatch != null) {
                    dispatch.close();
                }
            } finally {
                try {
                    if (broker != null) {
                        broker.stop();
                    }
                } finally {
                    if (services != null) {
                        services.close();
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("each service has its own consumer group, both share the topic prefix, and dispatch commits by hand")
    void eachServiceIsConfiguredOnItsOwn() {
        String shippingConfig = body(shipping.get("/config"));
        String dispatchConfig = body(dispatch.get("/config"));

        assertThat(shippingConfig).contains("events.kafka.group-id=shipping");
        assertThat(dispatchConfig).contains("events.kafka.group-id=dispatch")
                .contains("events.kafka.consumer-properties-file=true")
                .contains("enable.auto.commit=false");
        assertThat(prefix(dispatchConfig)).isEqualTo(prefix(shippingConfig)).startsWith("events.kafka.topic-prefix=r3-");
    }

    @Test
    @DisplayName("a GLOBAL event published by shipping reaches dispatch's subscriber, decoded, under the contract's ordinal")
    void aGlobalEventIsReceived() {
        String ordinal = ordinal(shipping, "ShipmentSentEvent");
        assertThat(ordinal(dispatch, "ShipmentSentEvent")).as("the ordinal dispatch registered from events.json")
                .isEqualTo(ordinal);

        assertThat(shipping.post("/publish/global/g1")).startsWith("HTTP/1.1 202");

        awaitReceived("\"global:g1:" + ordinal + "\"");
    }

    @Test
    @DisplayName("a TENANT event reaches only the subscription whose key carries its ordinal")
    void aTenantEventReachesOnlyItsTenant() {
        String ordinal = ordinal(shipping, "ParcelOwnedEvent");
        assertThat(ordinal(dispatch, "ParcelOwnedEvent")).as("the ordinal dispatch registered from events.json")
                .isEqualTo(ordinal);

        assertThat(shipping.post("/publish/tenant/" + PeerEventsFixture.TENANT_A + "/a1")).startsWith("HTTP/1.1 202");
        assertThat(shipping.post("/publish/tenant/" + PeerEventsFixture.TENANT_B + "/b1")).startsWith("HTTP/1.1 202");

        awaitReceived("\"tenant:" + PeerEventsFixture.TENANT_A + ":a1:" + ordinal + "\"");
        awaitReceived("\"tenant:" + PeerEventsFixture.TENANT_B + ":b1:" + ordinal + "\"");

        String received = body(dispatch.get("/received"));
        assertThat(received).as("a tenant's event is not delivered under the other tenant's key")
                .doesNotContain("tenant:" + PeerEventsFixture.TENANT_A + ":b1")
                .doesNotContain("tenant:" + PeerEventsFixture.TENANT_B + ":a1");
    }

    // ------------------------------------------------------------------ harness

    private static Map<String, String> kafka(String topicPrefix, String group, Path consumerProperties) {
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("exeris.events.kafka.bootstrap-servers", broker.getBootstrapServers());
        properties.put("exeris.events.kafka.group-id", group);
        properties.put("exeris.events.kafka.topic-prefix", topicPrefix);
        if (consumerProperties != null) {
            properties.put("exeris.events.kafka.consumer-properties-file", consumerProperties.toString());
        }
        return properties;
    }

    private static String ordinal(ServiceProcess service, String event) {
        String value = body(service.get("/ordinal/" + event));
        assertThat(value).matches("\\[\"-?\\d+\"]");
        return value.substring(2, value.length() - 2);
    }

    private static String prefix(String config) {
        int start = config.indexOf("events.kafka.topic-prefix=");
        assertThat(start).as("a topic prefix in " + config).isNotNegative();
        return config.substring(start, config.indexOf('"', start));
    }

    /** The body of an HTTP/1.1 response read to EOF. */
    private static String body(String response) {
        int split = response.indexOf("\r\n\r\n");
        assertThat(split).as("a response head in: " + response).isPositive();
        return response.substring(split + 4);
    }

    private static void awaitReceived(String entry) {
        await(() -> body(dispatch.get("/received")).contains(entry), "dispatch to receive " + entry);
    }

    private static void await(Supplier<Boolean> condition, String what) {
        long deadline = System.nanoTime() + DELIVERY_TIMEOUT.toNanos();
        while (!condition.get()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what + "\ndispatch log ends:\n"
                        + dispatch.logTail() + "\nshipping log ends:\n" + shipping.logTail());
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for " + what, e);
            }
        }
    }
}
