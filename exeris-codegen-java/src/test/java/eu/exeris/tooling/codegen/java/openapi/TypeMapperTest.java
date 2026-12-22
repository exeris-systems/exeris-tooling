package eu.exeris.tooling.codegen.java.openapi;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("TypeMapper (OpenAPI)")
class TypeMapperTest {

    @Test
    @DisplayName("toOpenApiType: null → \"string\"; unknown → \"string\"")
    void typeFallbacks() {
        assertThat(TypeMapper.toOpenApiType(null)).isEqualTo("string");
        assertThat(TypeMapper.toOpenApiType("CustomBean")).isEqualTo("string");
    }

    @Test
    @DisplayName("toOpenApiType: integer types map to \"integer\"; floating to \"number\"")
    void typeNumericMapping() {
        assertThat(TypeMapper.toOpenApiType("int")).isEqualTo("integer");
        assertThat(TypeMapper.toOpenApiType("Integer")).isEqualTo("integer");
        assertThat(TypeMapper.toOpenApiType("long")).isEqualTo("integer");
        assertThat(TypeMapper.toOpenApiType("Long")).isEqualTo("integer");
        assertThat(TypeMapper.toOpenApiType("double")).isEqualTo("number");
        assertThat(TypeMapper.toOpenApiType("Double")).isEqualTo("number");
        assertThat(TypeMapper.toOpenApiType("BigDecimal")).isEqualTo("number");
        for (String type : new String[] {"short", "Short", "java.lang.Short", "byte", "Byte", "java.lang.Byte"}) {
            assertThat(TypeMapper.toOpenApiType(type)).as(type).isEqualTo("integer");
            assertThat(TypeMapper.toOpenApiFormat(type)).as(type).isEqualTo("int32");
        }
        // The spelling the processor writes, javac's fully qualified one.
        assertThat(TypeMapper.toOpenApiType("java.lang.Float")).isEqualTo("number");
        assertThat(TypeMapper.toOpenApiFormat("java.lang.Float")).isEqualTo("float");
        assertThat(TypeMapper.toOpenApiType("java.lang.Double")).isEqualTo("number");
        assertThat(TypeMapper.toOpenApiFormat("java.lang.Double")).isEqualTo("double");
    }

    @Test
    @DisplayName("toOpenApiType: boolean → \"boolean\"; UUID / LocalDate / Instant → \"string\"")
    void typeNonNumericMapping() {
        assertThat(TypeMapper.toOpenApiType("boolean")).isEqualTo("boolean");
        assertThat(TypeMapper.toOpenApiType("Boolean")).isEqualTo("boolean");
        assertThat(TypeMapper.toOpenApiType("UUID")).isEqualTo("string");
        assertThat(TypeMapper.toOpenApiType("java.util.UUID")).isEqualTo("string");
        assertThat(TypeMapper.toOpenApiType("LocalDate")).isEqualTo("string");
        assertThat(TypeMapper.toOpenApiType("Instant")).isEqualTo("string");
    }

    @Test
    @DisplayName("toOpenApiType: List, Set and Collection, simple or qualified, parameterised or raw, are arrays")
    void listLikeTypesAreArrays() {
        for (String type : new String[] {"List<String>", "java.util.List<java.lang.String>", "java.util.List",
                "Set<java.util.UUID>", "java.util.Set<java.lang.Long>", "java.util.Collection<java.lang.Integer>"}) {
            assertThat(TypeMapper.toOpenApiType(type)).as(type).isEqualTo("array");
            assertThat(TypeMapper.toOpenApiFormat(type)).as(type).isNull();
        }
        assertThat(TypeMapper.toOpenApiType("java.util.Map<java.lang.String, java.lang.String>")).isEqualTo("string");
    }

    @Test
    @DisplayName("elementType: the argument of a list-like type, and nothing else")
    void elementTypeOfAList() {
        assertThat(TypeMapper.elementType("java.util.List<java.util.UUID>")).isEqualTo("java.util.UUID");
        assertThat(TypeMapper.elementType("java.util.Set<java.util.List<java.lang.String>>"))
                .isEqualTo("java.util.List<java.lang.String>");
        assertThat(TypeMapper.elementType("java.util.List")).isNull();
        assertThat(TypeMapper.elementType("java.util.List<?>")).isNull();
        assertThat(TypeMapper.elementType("java.lang.String")).isNull();
        assertThat(TypeMapper.elementType(null)).isNull();
    }

    @Test
    @DisplayName("toOpenApiFormat: null → null; unknown → null")
    void formatFallbacks() {
        assertThat(TypeMapper.toOpenApiFormat(null)).isNull();
        assertThat(TypeMapper.toOpenApiFormat("String")).isNull();
        assertThat(TypeMapper.toOpenApiFormat("CustomBean")).isNull();
    }

    @Test
    @DisplayName("toOpenApiFormat: int32 / int64 / double / float / date / date-time / uuid")
    void formatKnownTypes() {
        assertThat(TypeMapper.toOpenApiFormat("int")).isEqualTo("int32");
        assertThat(TypeMapper.toOpenApiFormat("Integer")).isEqualTo("int32");
        assertThat(TypeMapper.toOpenApiFormat("long")).isEqualTo("int64");
        assertThat(TypeMapper.toOpenApiFormat("Long")).isEqualTo("int64");
        assertThat(TypeMapper.toOpenApiFormat("double")).isEqualTo("double");
        assertThat(TypeMapper.toOpenApiFormat("Float")).isEqualTo("float");
        assertThat(TypeMapper.toOpenApiFormat("LocalDate")).isEqualTo("date");
        assertThat(TypeMapper.toOpenApiFormat("LocalDateTime")).isEqualTo("date-time");
        assertThat(TypeMapper.toOpenApiFormat("OffsetDateTime")).isEqualTo("date-time");
        assertThat(TypeMapper.toOpenApiFormat("ZonedDateTime")).isEqualTo("date-time");
        assertThat(TypeMapper.toOpenApiFormat("java.time.ZonedDateTime")).isEqualTo("date-time");
        assertThat(TypeMapper.toOpenApiType("java.time.ZonedDateTime")).isEqualTo("string");
        assertThat(TypeMapper.toOpenApiFormat("Instant")).isEqualTo("date-time");
        assertThat(TypeMapper.toOpenApiFormat("UUID")).isEqualTo("uuid");
    }

    @Test
    @DisplayName("simplifyType strips generic parameters and custom package prefixes; preserves java.* FQCNs")
    void simplifyTypeBranches() {
        // Generic-stripping branch.
        assertThat(TypeMapper.toOpenApiType("Optional<UUID>")).isEqualTo("string");
        // Custom package prefix stripped.
        assertThat(TypeMapper.toOpenApiType("com.acme.Integer")).isEqualTo("integer");
        // java.* preserved by simplifier (direct lookup).
        assertThat(TypeMapper.toOpenApiType("java.lang.String")).isEqualTo("string");
    }
}
