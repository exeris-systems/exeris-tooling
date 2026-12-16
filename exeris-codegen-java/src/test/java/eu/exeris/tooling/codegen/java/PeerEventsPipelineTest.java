package eu.exeris.tooling.codegen.java;

import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;
import eu.exeris.tooling.codegen.java.kernel.PeerEventCollisionException;
import eu.exeris.tooling.codegen.java.kernel.PeerFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("CodegenPipeline with peers that list events (ADR-115 obligations 6, 12, 13)")
class PeerEventsPipelineTest {

    private static final String BASE = "com.shop";
    private static final String PEERS = "com/shop/peers/shipping/";

    @TempDir
    Path metadataDir;

    @TempDir
    Path outputDir;

    private final CodegenPipeline pipeline = CodegenPipeline.createDefault();
    private ObjectMapper mapper;

    @BeforeEach
    void write() throws IOException {
        mapper = CodegenPipeline.defaultMapper();
        mapper.writeValue(metadataDir.resolve("Product.json").toFile(),
                DomainMetadata.builder("Product", "com.shop.domain").module("catalog").path("/products")
                        .events(List.of(DomainEventMetadata.builder("ProductCreated").build())).build());
    }

    private Path run(Path out, PeerContract... peers) throws IOException {
        pipeline.run(metadataDir, out, BASE, false, false, List.of(peers));
        return out;
    }

    private static String read(Path root, String relative) throws IOException {
        return Files.readString(root.resolve(relative));
    }

    @Test
    @DisplayName("a listed event gives a subscriber in the peer's package, a component, and a boot-time subscribe")
    void listedEventIsWired() throws IOException {
        Path out = run(outputDir, PeerFixtures.shipping("shipping", List.of("ShipmentHeldEvent", "ParcelLostEvent")));

        assertThat(out.resolve(PEERS + "ShipmentEventSubscriber.java")).exists();
        assertThat(out.resolve(PEERS + "ParcelEventSubscriber.java")).exists();
        String components = read(out, "com/shop/RuntimeComponents.java");
        assertThat(components)
                .contains("public ShipmentEventSubscriber shippingPeerShipmentEventSubscriber()")
                .contains("protected ShipmentEventSubscriber createShippingPeerShipmentEventSubscriber()")
                .contains("return new ShipmentEventSubscriber(KernelProviders.eventEngine(), "
                        + "eventPayloadCodecRegistry())")
                .contains("protected EventPayloadCodecRegistry eventPayloadCodecRegistry()")
                .contains("public void releasePeerSubscribers()");
        assertThat(components.indexOf("if (shippingPeerShipmentEventSubscriber != null)"))
                .as("released in reverse declaration order: Parcel is declared before Shipment")
                .isPositive()
                .isLessThan(components.indexOf("if (shippingPeerParcelEventSubscriber != null)"));
        String lifecycle = read(out, "com/shop/RuntimeLifecycle.java");
        assertThat(lifecycle)
                .contains("components.shippingPeerShipmentEventSubscriber().subscribe()")
                .doesNotContain("shippingPeerParcelEventSubscriber")
                .contains("components.releasePeerSubscribers()");
        assertThat(lifecycle.indexOf("components.productEventSubscriber().subscribe()"))
                .as("after the own subscribers")
                .isLessThan(lifecycle.indexOf("components.shippingPeerShipmentEventSubscriber().subscribe()"));
        assertThat(lifecycle.indexOf("components.releasePeerSubscribers()"))
                .isLessThan(lifecycle.indexOf("components.productEventSubscriber().unsubscribe()"));
    }

    @Test
    @DisplayName("a peer that lists nothing writes the tree a build without the list writes")
    void listingNothingChangesNothing() throws IOException {
        PeerContract silent = PeerFixtures.shipping("shipping", List.of());
        PeerContract withoutFile = new PeerContract("shipping", silent.manifest(), silent.entities(), silent.enums(),
                silent.warnings());
        Path other = Files.createTempDirectory(outputDir, "other");
        Path first = Files.createDirectories(outputDir.resolve("first"));

        run(first, silent);
        run(other, withoutFile);

        try (Stream<Path> files = Files.walk(first)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertThat(Files.readString(file)).as(first.relativize(file).toString())
                        .isEqualTo(Files.readString(other.resolve(first.relativize(file))));
            }
        }
        assertThat(read(first, "com/shop/RuntimeComponents.java"))
                .doesNotContain("releasePeerSubscribers").doesNotContain("PeerSubscriber");
        assertThat(first.resolve(PEERS + "ShipmentEventSubscriber.java")).doesNotExist();
    }

    @Test
    @DisplayName("a listed event that collides with an own event refuses the run before anything is written")
    void collisionRefusesTheRun() {
        int ordinal = eu.exeris.tooling.codegen.java.support.KernelEventSupport.ordinal("Product", "ProductCreatedEvent");
        String events = "{\"schemaVersion\":1,\"events\":[{\"entity\":\"eu.acme.shipping.domain.Shipment\","
                + "\"name\":\"HeldEvent\",\"ordinal\":" + ordinal + ",\"persistent\":true,\"ordered\":true,"
                + "\"topic\":\"held\",\"payload\":[],\"dataScope\":\"GLOBAL\"}]}";

        PeerContract colliding = PeerFixtures.shipping("shipping", List.of("HeldEvent"), events);
        assertThatThrownBy(() -> run(outputDir, colliding))
                .isInstanceOf(PeerEventCollisionException.class)
                .hasMessageContaining("EXT-PLUG-2009");
        assertThat(outputDir).isEmptyDirectory();
    }

    @Test
    @DisplayName("two subscribers that would share an accessor are refused, naming the peer")
    void accessorClashIsRefused() {
        PeerContract first = PeerFixtures.shipping("shipping", List.of("ShipmentHeldEvent"));
        PeerContract second = PeerFixtures.shipping("ship-ping", List.of("ShipmentHeldEvent"));

        assertThatThrownBy(() -> run(outputDir, first, second)).isInstanceOf(PeerContractException.class)
                .hasMessageContaining("segment 'shipping'");
    }

    @Test
    @DisplayName("a subscriber accessor that an own subscriber's accessor already holds is refused")
    void accessorClashWithOwnIsRefused() throws IOException {
        mapper.writeValue(metadataDir.resolve("ShippingPeerShipment.json").toFile(),
                DomainMetadata.builder("ShippingPeerShipment", "com.shop.domain").path("/sps")
                        .events(List.of(DomainEventMetadata.builder("Moved").build())).build());

        PeerContract shipping = PeerFixtures.shipping("shipping", List.of("ShipmentHeldEvent"));
        assertThatThrownBy(() -> run(outputDir, shipping))
                .isInstanceOf(PeerContractException.class)
                .hasMessageContaining("peer 'shipping'").hasMessageContaining("shippingPeerShipmentEventSubscriber");
        assertThat(outputDir).isEmptyDirectory();
    }
}
