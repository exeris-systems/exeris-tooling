package eu.exeris.e2e.codegen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.MetadataLoader;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.tooling.codegen.java.kernel.KernelGeneratorStrategy;
import eu.exeris.tooling.codegen.java.openapi.TypeMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The {@code payload} of each entry of the contract's {@code events.json} held against the
 * {@code <Event>Payload} record of the generated publisher, over entities the real processor
 * extracted from annotated source (ADR-115 obligation 1). One compilation's metadata feeds both
 * {@code CodegenPipeline.writeContract} and {@code KernelEventGenerator}.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("events.json: the payload of an entry is the components of the generated publisher's record")
class EventsContractParityE2ETest {

    private static final String PACKAGE = "eu.exeris.e2e.events.domain";
    private static final String DOMAIN = PACKAGE.replace('.', '/') + "/";
    private static final Pattern COMPONENT = Pattern.compile("\\s*([\\w.]+)\\s+(\\w+)\\s*");

    @TempDir
    static Path workspace;

    private static JsonNode events;
    private static final Map<String, String> PUBLISHERS = new HashMap<>();

    @BeforeAll
    static void compileAndGenerate() throws Exception {
        Path classes = workspace.resolve("target/classes");
        ProcessorCompiler.compile(workspace.resolve("src/main/java"), classes, null, sources());
        Path metadata = classes.resolve(MetadataLoader.METADATA_DIR);

        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        Path contract = workspace.resolve("out/META-INF/exeris/contract");
        pipeline.writeContract(metadata, contract);
        events = new ObjectMapper().readTree(contract.resolve("events.json").toFile());

        KernelGeneratorStrategy strategy = new KernelGeneratorStrategy();
        for (DomainMetadata domain : pipeline.loadMetadata(metadata)) {
            for (GeneratedFile file : strategy.generate(domain)) {
                if (file.artifactType() == ArtifactType.EVENT) {
                    PUBLISHERS.put(domain.packageName() + "." + domain.entityName(), file.content());
                }
            }
        }
    }

    @Test
    @DisplayName("each entry lists the components of its publisher's record, in order, with the mapped type and format")
    void payloadIsTheRecord() {
        assertThat(events.path("events")).hasSize(4);
        int withPayload = 0;
        for (JsonNode entry : events.path("events")) {
            String publisher = PUBLISHERS.get(entry.path("entity").asText());
            assertThat(publisher).as("publisher of %s", entry.path("entity").asText()).isNotNull();
            String name = entry.path("name").asText();

            List<String[]> declared = components(publisher, name);
            List<String> expected = new ArrayList<>();
            entry.path("payload").forEach(e -> expected.add(e.path("name").asText()));
            assertThat(declared.stream().map(c -> c[1]).toList()).as("components of %s", name)
                    .containsExactlyElementsOf(expected);

            for (int i = 0; i < declared.size(); i++) {
                JsonNode element = entry.path("payload").get(i);
                assertThat(element.path("type").asText()).as("%s.%s type", name, declared.get(i)[1])
                        .isEqualTo(TypeMapper.toOpenApiType(declared.get(i)[0]));
                String format = TypeMapper.toOpenApiFormat(declared.get(i)[0]);
                assertThat(element.has("format")).as("%s.%s format", name, declared.get(i)[1])
                        .isEqualTo(format != null);
                if (format != null) {
                    assertThat(element.path("format").asText()).isEqualTo(format);
                }
            }
            withPayload += declared.isEmpty() ? 0 : 1;
        }
        assertThat(withPayload).as("entries that carry a payload record").isEqualTo(3);
    }

    @Test
    @DisplayName("each entry's name, ordinal and topic are the ones its publisher registers")
    void specIsTheRegisteredOne() {
        for (JsonNode entry : events.path("events")) {
            String publisher = PUBLISHERS.get(entry.path("entity").asText());
            String name = entry.path("name").asText();
            String declared = entry.path("topic").asText();
            String registered = declared.equals(name)
                    ? "ofPersistent(\"" + name + "\", " + entry.path("ordinal").intValue() + ")"
                    : "ofPersistent(\"" + name + "\", " + entry.path("ordinal").intValue() + ", \"" + declared + "\")";
            assertThat(publisher).as("spec of %s", name).contains(registered);
            assertThat(entry.path("persistent").asBoolean()).as("persistent of %s", name).isTrue();
            assertThat(entry.path("ordered").asBoolean()).as("ordered of %s", name).isTrue();
        }
    }

    @Test
    @DisplayName("a sensitive or excluded field is in no entry")
    void redactedFieldsAreAbsent() {
        assertThat(events.toString()).doesNotContain("cardNumber").doesNotContain("internalNote");
    }

    private static List<String[]> components(String publisher, String eventName) {
        Matcher payloadRecord = Pattern.compile("record " + eventName + "Payload\\(([^)]*)\\)").matcher(publisher);
        List<String[]> out = new ArrayList<>();
        if (!payloadRecord.find()) {
            return out;
        }
        for (String component : payloadRecord.group(1).split(",")) {
            Matcher m = COMPONENT.matcher(component);
            assertThat(m.matches()).as("component '%s'", component).isTrue();
            out.add(new String[] {m.group(1), m.group(2)});
        }
        return out;
    }

    /** A private {@code @Field} with its public accessors, which the generated application calls. */
    private static String field(String type, String name) {
        String cap = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        String get = "boolean".equals(type) ? "is" : "get";
        return "    @Field(label = \"" + cap + "\") private " + type + " " + name + ";\n"
                + "    public " + type + " " + get + cap + "() { return " + name + "; }\n"
                + "    public void set" + cap + "(" + type + " " + name + ") { this." + name + " = " + name + "; }\n";
    }

    private static Map<String, String> sources() {
        String header = """
                package eu.exeris.e2e.events.domain;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;

                import java.math.BigDecimal;
                import java.time.Instant;
                import java.util.UUID;

                """;
        String id = """
                    private UUID id;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                """;
        String order = header + """
                @ExerisDomain(module = "shop", path = "/orders")
                @DomainEvent(name = "OrderPlaced", trigger = DomainEvent.Trigger.CREATE,
                        topic = "shop.orders.placed", excludeFields = {"internalNote"})
                @DomainEvent(name = "OrderShipped", trigger = DomainEvent.Trigger.MANUAL, topic = "",
                        includeFields = {"total", "placedAt"})
                public class Order {
                """ + id + field("BigDecimal", "total") + field("Instant", "placedAt")
                + field("int", "lines") + field("String", "internalNote") + "}\n";
        String account = header + """
                @ExerisDomain(module = "bank", path = "/accounts", dataScope = ExerisDomain.DataScope.TENANT)
                @DomainEvent(name = "AccountOpened", trigger = DomainEvent.Trigger.CREATE,
                        topic = "bank.accounts.opened", sensitiveFields = {"cardNumber"})
                @DomainEvent(name = "AccountClosed", trigger = DomainEvent.Trigger.MANUAL,
                        topic = "bank.accounts.closed",
                        excludeFields = {"holder", "cardNumber", "tenantId"})
                public class Account {
                """ + id + field("String", "holder") + field("String", "cardNumber")
                + field("UUID", "tenantId") + "}\n";
        return Map.of(DOMAIN + "Order.java", order, DOMAIN + "Account.java", account);
    }
}
