package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.tooling.codegen.java.kernel.KernelGeneratorStrategy;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The payload record of each domain event the generated publisher declares, held against
 * {@code contract/event-payload.json}.
 *
 * <p>The generated TypeScript payload interface declares the contract's components;
 * {@code event-payload-parity.spec.ts} in {@code exeris-codegen-ts} holds it against the same file,
 * which is the only place the two builds meet.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("Event payload parity: generated <Event>EventPayload records == contract")
class EventPayloadParityE2ETest {

    record Field(String name, String type) {}

    record Component(String name, String javaType, String tsType) {}

    record Event(String name, String payloadRecord, List<String> payloadFields, List<String> sensitiveFields,
                 List<Component> components) {}

    record Contract(String description, String entity, List<Field> fields, List<Event> events) {}

    private static Contract contract;
    private static String publisher;

    @TempDir
    static Path workspace;

    @BeforeAll
    static void load() throws IOException {
        try (InputStream in = EventPayloadParityE2ETest.class.getResourceAsStream("/contract/event-payload.json")) {
            assertThat(in).as("contract/event-payload.json on the test classpath").isNotNull();
            contract = JsonMapper.builder().build().readValue(in, Contract.class);
        }
        DomainMetadata metadata = DomainMetadata.builder(contract.entity(), "eu.exeris.e2e.parity.domain")
                .fields(contract.fields().stream()
                        .map(f -> FieldMetadata.builder(f.name(), f.type()).build())
                        .toList())
                .events(contract.events().stream()
                        .map(e -> DomainEventMetadata.builder(e.name())
                                .payloadFields(e.payloadFields())
                                .sensitiveFields(e.sensitiveFields())
                                .build())
                        .toList())
                .build();
        publisher = publisherOf(metadata);
    }

    private static String publisherOf(DomainMetadata metadata) {
        return new KernelGeneratorStrategy().generate(metadata).stream()
                .filter(f -> f.artifactType() == ArtifactType.EVENT)
                .findFirst()
                .orElseThrow()
                .content();
    }

    @Test
    @DisplayName("each event's payload record declares exactly the contract's components")
    void payloadRecordsDeclareTheContract() {
        assertRecords(publisher);
    }

    @Test
    @DisplayName("the processor reads the contract's events from source, and its publisher declares the same records")
    void processorWritesTheContractEvents() throws IOException {
        Path classes = workspace.resolve("target/classes");
        ProcessorCompiler.compile(workspace.resolve("src/main/java"), classes, null, Map.of(
                "eu/exeris/e2e/parity/domain/Order.java", """
                        package eu.exeris.e2e.parity.domain;

                        import eu.exeris.sdk.annotation.DomainEvent;
                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;

                        import java.math.BigDecimal;
                        import java.util.UUID;

                        @ExerisDomain(module = "orders", path = "/orders")
                        @DomainEvent(name = "Created", trigger = DomainEvent.Trigger.CREATE, topic = "orders.created",
                                includeFields = {"orderId", "total", "active"})
                        @DomainEvent(name = "Placed", trigger = DomainEvent.Trigger.UPDATE, topic = "orders.placed",
                                includeFields = {"orderId", "customerEmail", "systemDerived", "total"},
                                sensitiveFields = {"customerEmail"})
                        @DomainEvent(name = "ShippedEvent", trigger = DomainEvent.Trigger.UPDATE, topic = "orders.shipped",
                                includeFields = {"orderId"})
                        @DomainEvent(name = "Cancelled", trigger = DomainEvent.Trigger.DELETE, topic = "orders.cancelled",
                                excludeFields = {"orderId", "total", "active", "customerEmail"})
                        public class Order {

                            private UUID id;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }

                            @Field(label = "Order") private UUID orderId;
                            @Field(label = "Total") private BigDecimal total;
                            @Field(label = "Active") private boolean active;
                            @Field(label = "Customer email") private String customerEmail;

                            public UUID getOrderId() { return orderId; }
                            public void setOrderId(UUID orderId) { this.orderId = orderId; }
                            public BigDecimal getTotal() { return total; }
                            public void setTotal(BigDecimal total) { this.total = total; }
                            public boolean isActive() { return active; }
                            public void setActive(boolean active) { this.active = active; }
                            public String getCustomerEmail() { return customerEmail; }
                            public void setCustomerEmail(String customerEmail) { this.customerEmail = customerEmail; }
                        }
                        """));
        DomainMetadata read = CodegenPipeline.createDefault().loadMetadata(classes.resolve("exeris-metadata")).getFirst();

        assertThat(read.events().stream()
                .map(e -> new Event(e.name(), null, e.payloadFields(), e.sensitiveFields(), List.of())).toList())
                .as("events the processor read")
                .containsExactlyElementsOf(contract.events().stream()
                        .map(e -> new Event(e.name(), null, e.payloadFields(), e.sensitiveFields(), List.of())).toList());
        assertThat(read.fields().stream().map(f -> new Field(f.name(), simpleName(f.type()))).toList())
                .as("fields the processor read, beside the identifier")
                .containsAll(contract.fields());
        assertRecords(publisherOf(read));
    }

    private static String simpleName(String type) {
        return type.substring(type.lastIndexOf('.') + 1);
    }

    private static void assertRecords(String publisher) {
        for (Event event : contract.events()) {
            Matcher m = Pattern.compile("record " + event.payloadRecord() + "\\(([^)]*)\\)").matcher(publisher);
            if (event.components().isEmpty()) {
                assertThat(m.find()).as("no payload record for %s", event.name()).isFalse();
                continue;
            }
            assertThat(m.find()).as("payload record for %s", event.name()).isTrue();
            List<String> declared = new ArrayList<>();
            for (String component : m.group(1).split(",")) {
                declared.add(component.trim().replaceAll("\\s+", " "));
            }
            List<String> expected = event.components().stream()
                    .map(c -> c.javaType() + " " + c.name())
                    .toList();
            assertThat(declared).as("components of %s", event.name()).containsExactlyElementsOf(expected);
        }
    }
}
