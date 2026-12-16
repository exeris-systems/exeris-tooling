package eu.exeris.tooling.processor;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Holds the committed projection of the SDK's AST schema, which the TypeScript contract spec
 * compares {@code DomainMetadataSchema} with, to the {@code ast-schema.json} of the SDK the build
 * resolves.
 *
 * <p>The vitest job has neither a Maven repository nor a JVM, so it cannot read the SDK jar. This
 * test is the half that can: it rebuilds the projection from the jar on the class path and fails
 * when the committed file differs, which is when the SDK added, renamed or retyped a record
 * component. The TypeScript spec then fails until the Zod schema follows.
 *
 * <p>The projection keeps, for every record, the kind of each property and whether the SDK declares
 * it primitive (never null), and for every enum its constants. Prose, Java type names and
 * serialisation hints are dropped: they change without changing what a reader must accept.
 */
@DisplayName("The committed SDK AST projection equals the ast-schema.json of the pinned SDK")
class SdkAstProjectionTest {

    private static final String SCHEMA_RESOURCE = "META-INF/exeris/ast-schema.json";
    private static final Path PROJECTION = Path.of("..", "exeris-codegen-ts", "test", "contract",
            "sdk-ast-projection.json");
    private static final String UPDATE_PROPERTY = "exeris.sdkAstProjection.update";
    private static final String DEFINITION_PREFIX = "#/$defs/";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("every record component and enum constant of the SDK is in the committed projection")
    void projectionMatchesTheSdkSchema() throws IOException {
        String actual = render(project(readSchema()));

        if (Boolean.getBoolean(UPDATE_PROPERTY)) {
            Files.writeString(PROJECTION, actual, StandardCharsets.UTF_8);
            return;
        }
        assertThat(PROJECTION).as("the committed projection; regenerate it with -D%s=true", UPDATE_PROPERTY)
                .exists();
        String committed = Files.readString(PROJECTION, StandardCharsets.UTF_8);
        assertThat(actual)
                .as("%s differs from the SDK's %s. The SDK changed a record component or an enum, and the"
                                + " TypeScript schema in exeris-codegen-ts/src/models/domain-model.ts must follow."
                                + " Regenerate the projection with: mvn -o test -pl exeris-processor -am"
                                + " -Dtest=SdkAstProjectionTest -Dsurefire.failIfNoSpecifiedTests=false"
                                + " -D%s=true, then run npm test in exeris-codegen-ts to see what the schema"
                                + " lacks",
                        PROJECTION, SCHEMA_RESOURCE, UPDATE_PROPERTY)
                .isEqualTo(committed);
    }

    private static JsonNode readSchema() throws IOException {
        try (InputStream in = SdkAstProjectionTest.class.getClassLoader().getResourceAsStream(SCHEMA_RESOURCE)) {
            assertThat(in).as("%s on the test classpath", SCHEMA_RESOURCE).isNotNull();
            return MAPPER.readTree(in);
        }
    }

    private static ObjectNode project(JsonNode schema) {
        assertThat(schema.path("schemaFormat").asInt())
                .as("schemaFormat of %s; the structural keys read here are defined for format 1 only",
                        SCHEMA_RESOURCE)
                .isEqualTo(1);
        JsonNode definitions = schema.path("$defs");
        TreeMap<String, ObjectNode> records = new TreeMap<>();
        TreeMap<String, ArrayNode> enums = new TreeMap<>();
        Iterator<String> names = definitions.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            JsonNode definition = definitions.get(name);
            if (definition.has("enum")) {
                enums.put(name, constants(definition.get("enum")));
            } else {
                records.put(name, properties(name, definition.path("properties"), definitions));
            }
        }
        ObjectNode root = MAPPER.createObjectNode();
        root.put("astSchemaVersion", schema.path("astSchemaVersion").asText());
        ObjectNode enumNode = root.putObject("enums");
        enums.forEach(enumNode::set);
        ObjectNode recordNode = root.putObject("records");
        records.forEach(recordNode::set);
        return root;
    }

    private static ArrayNode constants(JsonNode values) {
        ArrayNode copy = MAPPER.createArrayNode();
        values.forEach(copy::add);
        return copy;
    }

    private static ObjectNode properties(String owner, JsonNode properties, JsonNode definitions) {
        TreeMap<String, ObjectNode> sorted = new TreeMap<>();
        Iterator<String> names = properties.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            JsonNode property = properties.get(name);
            ObjectNode node = MAPPER.createObjectNode();
            node.put("kind", kind(owner + "." + name, property, definitions));
            if (property.path("x-exeris-primitive").asBoolean(false)) {
                node.put("primitive", true);
            }
            sorted.put(name, node);
        }
        ObjectNode result = MAPPER.createObjectNode();
        sorted.forEach(result::set);
        return result;
    }

    private static String kind(String where, JsonNode node, JsonNode definitions) {
        if (node.has("$ref")) {
            String ref = node.get("$ref").asText();
            assertThat(ref).as("$ref of %s", where).startsWith(DEFINITION_PREFIX);
            String target = ref.substring(DEFINITION_PREFIX.length());
            assertThat(definitions.has(target)).as("%s refers to the definition %s", where, target).isTrue();
            return (definitions.get(target).has("enum") ? "enum:" : "record:") + target;
        }
        String type = node.path("type").asText();
        if ("array".equals(type)) {
            assertThat(node.has("items")).as("array %s declares its items", where).isTrue();
            return "array<" + kind(where + "[]", node.get("items"), definitions) + ">";
        }
        assertThat(type).as("type of %s", where).isIn("string", "boolean", "integer", "number");
        return type;
    }

    private static String render(ObjectNode projection) throws IOException {
        DefaultIndenter indenter = new DefaultIndenter("  ", "\n");
        DefaultPrettyPrinter printer = new DefaultPrettyPrinter();
        printer.indentObjectsWith(indenter);
        printer.indentArraysWith(indenter);
        return MAPPER.writer(printer).writeValueAsString(projection) + "\n";
    }
}
