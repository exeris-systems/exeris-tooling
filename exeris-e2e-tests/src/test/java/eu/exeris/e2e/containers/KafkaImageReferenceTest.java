package eu.exeris.e2e.containers;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The broker image of the two-service delivery test is pinned by digest and is one Testcontainers'
 * Kafka module accepts. Needs no Docker: it constructs the container object and starts nothing.
 */
@DisplayName("The Kafka image of the two-service delivery test is pinned by digest")
class KafkaImageReferenceTest {

    @Test
    @DisplayName("the reference names apache/kafka with a tag and a sha256 digest")
    void theReferenceIsPinned() {
        assertThat(KafkaTarget.IMAGE).matches("apache/kafka:[\\w.-]+@sha256:[0-9a-f]{64}");
    }

    @Test
    @DisplayName("Testcontainers' Kafka module accepts the pinned reference")
    void theModuleAcceptsTheReference() {
        assertThat(KafkaTarget.container()).isNotNull();
    }
}
