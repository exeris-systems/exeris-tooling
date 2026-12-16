package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.java.support.KernelEventSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PeerEventCollisions: events the engine cannot register together (ADR-115 obligation 6)")
class PeerEventCollisionsTest {

    private static final int ORDER_CREATED = KernelEventSupport.ordinal("Order", "OrderCreatedEvent");

    private static DomainMetadata order(String topic) {
        DomainEventMetadata.Builder event = DomainEventMetadata.builder("OrderCreated");
        if (topic != null) {
            event.topic(topic);
        }
        return DomainMetadata.builder("Order", "com.example.domain").path("/orders")
                .events(List.of(event.build())).build();
    }

    private static String entry(String entity, String name, int ordinal, String topic) {
        return "{\"entity\":\"eu.acme.shipping.domain." + entity + "\",\"name\":\"" + name + "\",\"ordinal\":" + ordinal
                + ",\"persistent\":true,\"ordered\":true,\"topic\":\"" + topic + "\",\"payload\":[],"
                + "\"dataScope\":\"GLOBAL\"}";
    }

    private static PeerContract peer(String name, List<String> listed, String... entries) {
        return PeerFixtures.shipping(name, listed,
                "{\"schemaVersion\":1,\"events\":[" + String.join(",", entries) + "]}");
    }

    @Test
    @DisplayName("a different name under one ordinal is refused, naming both events, both origins and the ordinal")
    void differentNameOneOrdinal() {
        PeerContract shipping = peer("shipping", List.of("OtherEvent"),
                entry("Shipment", "OtherEvent", ORDER_CREATED, "other"));

        List<DomainMetadata> own = List.of(order(null));
        List<PeerContract> peers = List.of(shipping);
        assertThatThrownBy(() -> PeerEventCollisions.require(own, peers))
                .isInstanceOf(PeerEventCollisionException.class)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2009: ")
                .hasMessageContaining("event 'OrderCreatedEvent' of this build")
                .hasMessageContaining("event 'OtherEvent' of peer 'shipping'")
                .hasMessageContaining("share the ordinal " + ORDER_CREATED)
                .hasMessageContaining("rename the entity or the event on one side");
    }

    @Test
    @DisplayName("one name with a different topic is refused")
    void oneNameDifferentTopic() {
        PeerContract shipping = peer("shipping", List.of("MovedEvent"),
                entry("Parcel", "MovedEvent", 1, "a"), entry("Shipment", "MovedEvent", 2, "b"));

        List<DomainMetadata> own = List.of();
        List<PeerContract> peers = List.of(shipping);
        assertThatThrownBy(() -> PeerEventCollisions.require(own, peers))
                .isInstanceOf(PeerEventCollisionException.class)
                .hasMessageContaining("register one name with different specifications")
                .hasMessageContaining("entity eu.acme.shipping.domain.Parcel")
                .hasMessageContaining("entity eu.acme.shipping.domain.Shipment");
    }

    @Test
    @DisplayName("one name and one spec from two origins is refused, since the ordinal is shared by two origins")
    void equalSpecFromTwoOrigins() {
        PeerContract shipping = peer("shipping", List.of("OrderCreatedEvent"),
                entry("Order", "OrderCreatedEvent", ORDER_CREATED, "orders"));

        List<DomainMetadata> own = List.of(order("orders"));
        List<PeerContract> peers = List.of(shipping);
        assertThatThrownBy(() -> PeerEventCollisions.require(own, peers))
                .isInstanceOf(PeerEventCollisionException.class)
                .hasMessageContaining("share the ordinal " + ORDER_CREATED);
    }

    @Test
    @DisplayName("one name and one ordinal in one peer with a different topic is refused on the topic alone")
    void sameOriginOrdinalDifferentTopic() {
        PeerContract shipping = peer("shipping", List.of("MovedEvent"),
                entry("Parcel", "MovedEvent", 7, "a"), entry("Shipment", "MovedEvent", 7, "b"));

        List<DomainMetadata> own = List.of();
        List<PeerContract> peers = List.of(shipping);
        assertThatThrownBy(() -> PeerEventCollisions.require(own, peers))
                .isInstanceOf(PeerEventCollisionException.class)
                .hasMessageContaining("register one name with different specifications")
                .hasMessageContaining("topic 'a'")
                .hasMessageContaining("topic 'b'")
                .hasMessageNotContaining("share the ordinal");
    }

    @Test
    @DisplayName("one name from two origins with different ordinals is refused, whatever the topic")
    void oneNameTwoOriginsDifferentOrdinal() {
        PeerContract shipping = peer("shipping", List.of("OrderCreatedEvent"),
                entry("Order", "OrderCreatedEvent", ORDER_CREATED + 1, "orders"));

        List<DomainMetadata> own = List.of(order("orders"));
        List<PeerContract> peers = List.of(shipping);
        assertThatThrownBy(() -> PeerEventCollisions.require(own, peers))
                .isInstanceOf(PeerEventCollisionException.class)
                .hasMessageContaining("register one name with different specifications")
                .hasMessageContaining("event 'OrderCreatedEvent' of this build")
                .hasMessageContaining("event 'OrderCreatedEvent' of peer 'shipping'");
    }

    @Test
    @DisplayName("an event of a listed peer that shares a topic with a listed one is checked, one that does not is not")
    void sharedTopicIsChecked() {
        PeerContract sharing = peer("shipping", List.of("HeldEvent"),
                entry("Shipment", "HeldEvent", 5, "shared"), entry("Shipment", "ClashEvent", ORDER_CREATED, "shared"));
        PeerContract apart = peer("shipping", List.of("HeldEvent"),
                entry("Shipment", "HeldEvent", 5, "shared"), entry("Shipment", "ClashEvent", ORDER_CREATED, "apart"));

        List<DomainMetadata> own = List.of(order(null));
        List<PeerContract> peers = List.of(sharing);
        assertThatThrownBy(() -> PeerEventCollisions.require(own, peers))
                .isInstanceOf(PeerEventCollisionException.class).hasMessageContaining("'ClashEvent'");
        assertThatCode(() -> PeerEventCollisions.require(List.of(order(null)), List.of(apart))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a build that lists no peer event is not checked, whatever the peers carry")
    void nothingListedNothingChecked() {
        PeerContract shipping = peer("shipping", List.of(), entry("Shipment", "OtherEvent", ORDER_CREATED, "x"));

        assertThatCode(() -> PeerEventCollisions.require(List.of(order(null)), List.of(shipping)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("distinct ordinals and names pass")
    void distinctPass() {
        PeerContract shipping = peer("shipping", List.of("HeldEvent"), entry("Shipment", "HeldEvent", 5, "held"));

        assertThatCode(() -> PeerEventCollisions.require(List.of(order(null)), List.of(shipping)))
                .doesNotThrowAnyException();
    }
}
