package eu.exeris.tooling.codegen.java.openapi;

import java.util.Map;

/**
 * Maps Java types to OpenAPI types and formats.
 * @since 0.1
 */
public final class TypeMapper {

    private static final Map<String, String> TYPE_MAPPINGS = Map.ofEntries(
        Map.entry("String", "string"),
        Map.entry("java.lang.String", "string"),
        Map.entry("int", "integer"),
        Map.entry("Integer", "integer"),
        Map.entry("java.lang.Integer", "integer"),
        Map.entry("long", "integer"),
        Map.entry("Long", "integer"),
        Map.entry("java.lang.Long", "integer"),
        Map.entry("short", "integer"),
        Map.entry("Short", "integer"),
        Map.entry("java.lang.Short", "integer"),
        Map.entry("byte", "integer"),
        Map.entry("Byte", "integer"),
        Map.entry("java.lang.Byte", "integer"),
        Map.entry("double", "number"),
        Map.entry("Double", "number"),
        Map.entry("java.lang.Double", "number"),
        Map.entry("float", "number"),
        Map.entry("Float", "number"),
        Map.entry("java.lang.Float", "number"),
        Map.entry("BigDecimal", "number"),
        Map.entry("java.math.BigDecimal", "number"),
        Map.entry("boolean", "boolean"),
        Map.entry("Boolean", "boolean"),
        Map.entry("java.lang.Boolean", "boolean"),
        Map.entry("LocalDate", "string"),
        Map.entry("java.time.LocalDate", "string"),
        Map.entry("LocalDateTime", "string"),
        Map.entry("java.time.LocalDateTime", "string"),
        Map.entry("OffsetDateTime", "string"),
        Map.entry("java.time.OffsetDateTime", "string"),
        Map.entry("ZonedDateTime", "string"),
        Map.entry("java.time.ZonedDateTime", "string"),
        Map.entry("Instant", "string"),
        Map.entry("java.time.Instant", "string"),
        Map.entry("UUID", "string"),
        Map.entry("java.util.UUID", "string"),
        Map.entry("List", "array"),
        Map.entry("java.util.List", "array"),
        Map.entry("Set", "array"),
        Map.entry("java.util.Set", "array"),
        Map.entry("Collection", "array"),
        Map.entry("java.util.Collection", "array")
    );

    private static final Map<String, String> FORMAT_MAPPINGS = Map.ofEntries(
        Map.entry("long", "int64"),
        Map.entry("Long", "int64"),
        Map.entry("java.lang.Long", "int64"),
        Map.entry("int", "int32"),
        Map.entry("Integer", "int32"),
        Map.entry("java.lang.Integer", "int32"),
        Map.entry("short", "int32"),
        Map.entry("Short", "int32"),
        Map.entry("java.lang.Short", "int32"),
        Map.entry("byte", "int32"),
        Map.entry("Byte", "int32"),
        Map.entry("java.lang.Byte", "int32"),
        Map.entry("double", "double"),
        Map.entry("Double", "double"),
        Map.entry("java.lang.Double", "double"),
        Map.entry("float", "float"),
        Map.entry("Float", "float"),
        Map.entry("java.lang.Float", "float"),
        Map.entry("LocalDate", "date"),
        Map.entry("java.time.LocalDate", "date"),
        Map.entry("LocalDateTime", "date-time"),
        Map.entry("java.time.LocalDateTime", "date-time"),
        Map.entry("OffsetDateTime", "date-time"),
        Map.entry("java.time.OffsetDateTime", "date-time"),
        Map.entry("ZonedDateTime", "date-time"),
        Map.entry("java.time.ZonedDateTime", "date-time"),
        Map.entry("Instant", "date-time"),
        Map.entry("java.time.Instant", "date-time"),
        Map.entry("UUID", "uuid"),
        Map.entry("java.util.UUID", "uuid")
    );

    private TypeMapper() {}

    /**
     * Maps a Java type name to an OpenAPI schema type. Generic arguments are ignored, and a
     * qualified name outside {@code java.*} is reduced to its simple name before the lookup.
     *
     * @param javaType the Java type as recorded in the metadata, or {@code null}
     * @return the OpenAPI type; {@code string} for {@code null} or an unmapped type
     */
    public static String toOpenApiType(String javaType) {
        if (javaType == null) {
            return "string";
        }
        String simple = simplifyType(javaType);
        return TYPE_MAPPINGS.getOrDefault(simple, "string");
    }

    /**
     * Maps a Java type name to an OpenAPI {@code format}, normalised as for
     * {@link #toOpenApiType(String)}.
     *
     * @param javaType the Java type as recorded in the metadata, or {@code null}
     * @return the format, such as {@code date-time} or {@code uuid}; {@code null} when the type
     *         carries none
     */
    public static String toOpenApiFormat(String javaType) {
        if (javaType == null) {
            return null;
        }
        String simple = simplifyType(javaType);
        return FORMAT_MAPPINGS.get(simple);
    }

    /**
     * The element type of a list-like Java type: {@code java.util.UUID} for
     * {@code java.util.List<java.util.UUID>}.
     *
     * @param javaType the Java type as recorded in the metadata, or {@code null}
     * @return the element type; {@code null} when the type is not an array in OpenAPI or names no
     *         element type
     * @since 0.12
     */
    public static String elementType(String javaType) {
        if (javaType == null || !"array".equals(toOpenApiType(javaType))) {
            return null;
        }
        int lt = javaType.indexOf('<');
        if (lt < 0 || !javaType.endsWith(">")) {
            return null;
        }
        String element = javaType.substring(lt + 1, javaType.length() - 1).trim();
        return element.isEmpty() || element.contains("?") ? null : element;
    }

    private static String simplifyType(String type) {
        int genericStart = type.indexOf('<');
        if (genericStart > 0) {
            type = type.substring(0, genericStart);
        }
        int lastDot = type.lastIndexOf('.');
        if (lastDot > 0 && !type.startsWith("java.")) {
            return type.substring(lastDot + 1);
        }
        return type;
    }
}

