package eu.exeris.tooling.codegen.java;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.java.kernel.KernelPeerEventSubscriberGenerator;
import eu.exeris.tooling.codegen.java.kernel.PeerFixtures;
import eu.exeris.tooling.codegen.java.support.PeerEventSubscriber;
import eu.exeris.tooling.codegen.java.support.PeerModel;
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

@DisplayName("CodegenPipeline.writeContract — events.json (ADR-115 obligations 1 and 2)")
class EventsContractTest {

    @TempDir
    Path metadataDir;

    @TempDir
    Path contractDir;

    private CodegenPipeline pipeline;
    private final ObjectMapper mapper = CodegenPipeline.defaultMapper();

    @BeforeEach
    void setUp() {
        pipeline = CodegenPipeline.createDefault();
    }

    private Path contract() {
        return contractDir.resolve("META-INF/exeris/contract");
    }

    private void write(DomainMetadata metadata) throws IOException {
        mapper.writeValue(metadataDir.resolve(metadata.entityName() + ".json").toFile(), metadata);
    }

    private static DomainMetadata plain(String name) {
        return DomainMetadata.builder(name, "com.shop.domain").build();
    }

    /** Two entities, written in an order that differs from the order the file must list them in. */
    private void twoEntities() throws IOException {
        write(DomainMetadata.builder("Order", "com.shop.domain")
                .fields(List.of(
                        FieldMetadata.builder("total", "BigDecimal").build(),
                        FieldMetadata.builder("placedAt", "Instant").build(),
                        FieldMetadata.builder("count", "int").build(),
                        FieldMetadata.builder("secret", "String").build()))
                .events(List.of(
                        DomainEventMetadata.builder("OrderShipped").topic("shop.orders.shipped").build(),
                        DomainEventMetadata.builder("OrderPlaced")
                                .payloadFields(List.of("total", "placedAt", "count", "secret", "absent"))
                                .sensitiveFields(List.of("secret"))
                                .build()))
                .build());
        write(DomainMetadata.builder("Account", "com.bank.domain")
                .dataScope(DataScope.TENANT)
                .fields(List.of(FieldMetadata.builder("balance", "long").build()))
                .events(List.of(DomainEventMetadata.builder("Opened")
                        .topic("  ")
                        .payloadFields(List.of("balance"))
                        .build()))
                .build());
        write(plain("Plain"));
    }

    @Test
    @DisplayName("lists every event, sorted by entity then name, with each member of the entry")
    void listsEveryEvent() throws IOException {
        twoEntities();

        int written = pipeline.writeContract(metadataDir, contract());

        assertThat(written).isEqualTo(5);
        JsonNode file = mapper.readTree(contract().resolve("events.json").toFile());
        assertThat(file.path("schemaVersion").intValue()).isEqualTo(1);
        JsonNode events = file.path("events");
        assertThat(events).hasSize(3);

        JsonNode opened = events.get(0);
        assertThat(opened.path("entity").asText()).isEqualTo("com.bank.domain.Account");
        assertThat(opened.path("name").asText()).isEqualTo("OpenedEvent");
        assertThat(opened.path("ordinal").intValue()).isEqualTo(("Account.OpenedEvent").hashCode() & 0x7FFFFFFF);
        assertThat(opened.path("persistent").booleanValue()).isTrue();
        assertThat(opened.path("ordered").booleanValue()).isTrue();
        assertThat(opened.path("topic").asText()).as("a blank topic is no topic").isEqualTo("OpenedEvent");
        assertThat(opened.path("contentType").asText()).isEqualTo("application/json");
        assertThat(opened.path("dataScope").asText()).isEqualTo("TENANT");
        assertThat(opened.path("ownerField").asText()).isEqualTo("tenantId");
        assertThat(opened.path("payload")).hasSize(1);
        assertThat(opened.path("payload").get(0))
                .hasToString("{\"name\":\"balance\",\"type\":\"integer\",\"format\":\"int64\"}");

        JsonNode placed = events.get(1);
        assertThat(placed.path("entity").asText()).isEqualTo("com.shop.domain.Order");
        assertThat(placed.path("name").asText()).isEqualTo("OrderPlacedEvent");
        assertThat(placed.path("topic").asText()).isEqualTo("OrderPlacedEvent");
        assertThat(placed.path("dataScope").asText()).isEqualTo("GLOBAL");
        assertThat(placed.has("ownerField")).as("a GLOBAL entry has no owner").isFalse();
        List<String> elements = new java.util.ArrayList<>();
        placed.path("payload").forEach(e -> elements.add(e.toString()));
        assertThat(elements).containsExactly(
                "{\"name\":\"total\",\"type\":\"number\"}",
                "{\"name\":\"placedAt\",\"type\":\"string\",\"format\":\"date-time\"}",
                "{\"name\":\"count\",\"type\":\"integer\",\"format\":\"int32\"}");
        assertThat(file.toString()).as("a sensitive field is never listed").doesNotContain("secret");

        JsonNode shipped = events.get(2);
        assertThat(shipped.path("name").asText()).isEqualTo("OrderShippedEvent");
        assertThat(shipped.path("topic").asText()).isEqualTo("shop.orders.shipped");
        assertThat(shipped.path("payload")).as("an event without a payload has an empty array").isEmpty();
        assertThat(shipped.path("payload").isArray()).isTrue();
    }

    @Test
    @DisplayName("a list field is an element of type array with no format and no other member")
    void listFieldIsAnArray() throws IOException {
        write(DomainMetadata.builder("Parcel", "com.shop.domain")
                .fields(List.of(
                        FieldMetadata.builder("tags", "java.util.List<java.lang.String>").build(),
                        FieldMetadata.builder("refs", "java.util.List<java.util.UUID>").build()))
                .events(List.of(DomainEventMetadata.builder("Tagged").payloadFields(List.of("tags", "refs")).build()))
                .build());

        pipeline.writeContract(metadataDir, contract());

        JsonNode payload = mapper.readTree(contract().resolve("events.json").toFile()).path("events").get(0)
                .path("payload");
        assertThat(payload.get(0)).hasToString("{\"name\":\"tags\",\"type\":\"array\"}");
        assertThat(payload.get(1)).hasToString("{\"name\":\"refs\",\"type\":\"array\"}");
    }

    @Test
    @DisplayName("a list field of the producer's events.json is a component of the consumer's payload record")
    void listFieldHoldsFromProducerToConsumer() throws IOException {
        write(DomainMetadata.builder("Invoice", PeerFixtures.BILLING_PACKAGE)
                .fields(List.of(FieldMetadata.builder("tags", "java.util.List<java.lang.String>").build()))
                .events(List.of(DomainEventMetadata.builder("Tagged").payloadFields(List.of("tags")).build()))
                .build());
        pipeline.writeContract(metadataDir, contract());
        JsonNode events = mapper.readTree(contract().resolve("events.json").toFile());
        PeerContract base = PeerFixtures.billing("billing");
        PeerContract consumer = new PeerContract("billing", base.manifest(), base.entities(), base.enums(),
                base.warnings(), events, List.of("TaggedEvent"));

        PeerEventSubscriber.Event event = PeerModel.of(consumer).subscribers().getFirst().events().getFirst();

        assertThat(event.leftOut()).isEmpty();
        assertThat(event.components()).extracting(c -> c.element().name()).containsExactly("tags");
        String source = new KernelPeerEventSubscriberGenerator().generate(PeerModel.of(consumer), "eu.acme.app.peers")
                .stream().map(GeneratedFile::content).reduce("", String::concat);
        assertThat(source).contains("List<String> tags");
    }

    @Test
    @DisplayName("writing the contract twice gives identical bytes")
    void deterministic() throws IOException {
        twoEntities();

        pipeline.writeContract(metadataDir, contract());
        byte[] first = Files.readAllBytes(contract().resolve("events.json"));
        pipeline.writeContract(metadataDir, contract());

        assertThat(Files.readAllBytes(contract().resolve("events.json"))).isEqualTo(first);
        assertThat(new String(first, java.nio.charset.StandardCharsets.UTF_8)).endsWith("}\n");
    }

    @Test
    @DisplayName("a build without events writes no events.json")
    void noEventsNoFile() throws IOException {
        write(plain("Plain"));

        int written = pipeline.writeContract(metadataDir, contract());

        assertThat(written).isEqualTo(2);
        try (Stream<Path> files = Files.list(contract())) {
            assertThat(files.map(p -> p.getFileName().toString()).sorted().toList())
                    .containsExactly("Plain.json", "cap-manifest.json");
        }
    }
}
