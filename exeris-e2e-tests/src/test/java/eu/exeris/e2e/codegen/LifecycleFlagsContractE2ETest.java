package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.tooling.codegen.java.openapi.OpenApiComponentsBuilder;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An entity whose fields carry {@code inCreate = false} and {@code inUpdate = false}, written by the
 * real processor, held against {@code contract/lifecycle-flags/}: the metadata the processor writes
 * and the property names of the Java create and update bodies. {@code lifecycle-flags.spec.ts} in
 * {@code exeris-codegen-ts} reads the same files and holds the TypeScript {@code Create} and
 * {@code Update} types to the same property names, so the two builds agree on which fields a body
 * offers although they never run together.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("Lifecycle flags: the processor's metadata == the contract file, and the Java bodies omit the fields")
class LifecycleFlagsContractE2ETest {

    private static final String RESOURCE = "/contract/lifecycle-flags/";

    @TempDir
    static Path workspace;

    private static JsonMapper json;
    private static JsonNode written;
    private static DomainMetadata ticket;

    @BeforeAll
    static void build() throws IOException {
        json = JsonMapper.builder().build();
        Path classes = workspace.resolve("target/classes");
        ProcessorCompiler.compile(workspace.resolve("src/main/java"), classes, null, Map.of(
                "eu/exeris/e2e/lifecycle/domain/Ticket.java", """
                        package eu.exeris.e2e.lifecycle.domain;

                        import eu.exeris.sdk.annotation.Action;
                        import eu.exeris.sdk.annotation.ActionParam;
                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;

                        import java.util.UUID;

                        @ExerisDomain(module = "tickets", path = "/tickets")
                        public class Ticket {

                            private UUID id;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }

                            @Field(label = "Title")
                            private String title;
                            public String getTitle() { return title; }
                            public void setTitle(String title) { this.title = title; }

                            @Field(label = "Code", inUpdate = false)
                            private String code;
                            public String getCode() { return code; }
                            public void setCode(String code) { this.code = code; }

                            @Field(label = "Slug", inCreate = false)
                            private String slug;
                            public String getSlug() { return slug; }
                            public void setSlug(String slug) { this.slug = slug; }

                            @Field(label = "Fixed", inCreate = false, inUpdate = false)
                            private String fixed;
                            public String getFixed() { return fixed; }
                            public void setFixed(String fixed) { this.fixed = fixed; }

                            @Action(name = "escalate", label = "Escalate")
                            public void escalate(
                                    @ActionParam(label = "Reason", description = "Why the ticket is escalated") String reason,
                                    @ActionParam(label = "Level", required = false) String level,
                                    @ActionParam(label = "Approver", required = true) String approver,
                                    @ActionParam(label = "Note", description = "Free text", required = false) String note) {
                            }
                        }
                        """));
        Path metadata = classes.resolve("exeris-metadata");
        written = json.readTree(metadata.resolve("Ticket.json").toFile());
        ticket = CodegenPipeline.createDefault().loadMetadata(metadata).getFirst();
    }

    @Test
    @DisplayName("the processor writes the fields of the contract file, both flags written for every field")
    void processorWritesTheContractFields() throws IOException {
        assertThat(written.get("fields")).isEqualTo(resource("exeris-metadata/Ticket.json").get("fields"));
    }

    @Test
    @DisplayName("the processor writes both inCreate and inUpdate, as true, for a field with the @Field defaults")
    void processorWritesBothFlagsForAFieldWithDefaults() {
        JsonNode title = null;
        for (JsonNode field : written.get("fields")) {
            if ("title".equals(field.get("name").asString())) {
                title = field;
            }
        }

        assertThat(title).as("the title field").isNotNull();
        assertThat(title.has("inCreate")).as("inCreate written").isTrue();
        assertThat(title.has("inUpdate")).as("inUpdate written").isTrue();
        assertThat(title.get("inCreate").asBoolean()).isTrue();
        assertThat(title.get("inUpdate").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("the processor writes the actions of the contract file, required and description as set")
    void processorWritesTheContractActions() throws IOException {
        assertThat(written.get("actions")).isEqualTo(resource("exeris-metadata/Ticket.json").get("actions"));
    }

    @Test
    @DisplayName("the escalate request schema requires the required parameters and describes the described ones")
    void escalateRequestSchemaCarriesRequiredAndDescription() throws IOException {
        JsonNode contract = resource("java-bodies.json").get("Ticket").get("actions").get("escalate");
        Schema<?> request = OpenApiComponentsBuilder.buildComponents(ticket).getSchemas()
                .get("TicketEscalateRequest");

        assertThat(new TreeSet<>(request.getProperties().keySet())).isEqualTo(strings(contract.get("properties")));
        assertThat(new TreeSet<>(request.getRequired())).isEqualTo(strings(contract.get("required")));
        TreeMap<String, String> described = new TreeMap<>();
        request.getProperties().forEach((name, schema) -> {
            if (schema.getDescription() != null) {
                described.put(name, schema.getDescription());
            }
        });
        TreeMap<String, String> expected = new TreeMap<>();
        contract.get("described").properties().forEach(e -> expected.put(e.getKey(), e.getValue().asString()));
        assertThat(described).isEqualTo(expected);
    }

    @Test
    @DisplayName("the create body omits the inCreate = false fields and the update body the inUpdate = false ones")
    void javaBodiesOmitTheFields() throws IOException {
        JsonNode bodies = resource("java-bodies.json").get("Ticket");

        assertThat(properties("TicketCreateDto")).isEqualTo(strings(bodies.get("create")))
                .doesNotContain("slug", "fixed");
        assertThat(properties("TicketUpdateDto")).isEqualTo(strings(bodies.get("update")))
                .doesNotContain("code", "fixed");
    }

    private static TreeSet<String> properties(String schema) {
        Schema<?> body = OpenApiComponentsBuilder.buildComponents(ticket).getSchemas().get(schema);
        return new TreeSet<>(body.getProperties().keySet());
    }

    private static TreeSet<String> strings(JsonNode array) {
        TreeSet<String> names = new TreeSet<>();
        array.forEach(n -> names.add(n.asString()));
        return names;
    }

    private static JsonNode resource(String name) throws IOException {
        try (InputStream in = LifecycleFlagsContractE2ETest.class.getResourceAsStream(RESOURCE + name)) {
            assertThat(in).as("%s%s on the test classpath", RESOURCE, name).isNotNull();
            return json.readTree(in);
        }
    }
}
