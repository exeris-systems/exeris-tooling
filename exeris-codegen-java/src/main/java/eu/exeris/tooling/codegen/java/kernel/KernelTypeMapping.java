package eu.exeris.tooling.codegen.java.kernel;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.ParameterizedTypeName;
import com.palantir.javapoet.TypeName;
import eu.exeris.tooling.codegen.java.support.TypeNames;

import java.util.ArrayList;
import java.util.List;

/**
 * Single source of truth for mapping a metadata field-type string to a JavaPoet
 * {@link TypeName}, shared by the Java-emitting kernel generators (repository,
 * service, …). Primitives map to keyword types; common simple JDK type names are
 * pinned to their fully qualified {@link ClassName} so JavaPoet emits the matching
 * import (a bare {@code ClassName.bestGuess("BigDecimal")} would land in the default
 * package and not import); everything else falls back to {@code bestGuess} on the
 * raw type; a parameterised type keeps its type arguments, each boxed.
 *
 * <p>Extracted so the repository and service finder emitters do not carry
 * drift-prone private copies (the two must agree on the parameter type they emit
 * for the same field).
 */
final class KernelTypeMapping {

    private static final ClassName BIG_DECIMAL = ClassName.get("java.math", "BigDecimal");
    private static final ClassName INSTANT = ClassName.get("java.time", "Instant");
    private static final ClassName LOCAL_DATE = ClassName.get("java.time", "LocalDate");
    private static final ClassName LOCAL_DATE_TIME = ClassName.get("java.time", "LocalDateTime");
    private static final ClassName UUID = ClassName.get("java.util", "UUID");

    private KernelTypeMapping() {
    }

    /** Maps a field-type string to its JavaPoet parameter {@link TypeName}. */
    static TypeName typeNameOf(String type) {
        return switch (type) {
            case "boolean" -> TypeName.BOOLEAN;
            case "int" -> TypeName.INT;
            case "long" -> TypeName.LONG;
            case "short" -> TypeName.SHORT;
            case "byte" -> TypeName.BYTE;
            case "float" -> TypeName.FLOAT;
            case "double" -> TypeName.DOUBLE;
            case "BigDecimal" -> BIG_DECIMAL;
            case "Instant" -> INSTANT;
            case "LocalDate" -> LOCAL_DATE;
            case "LocalDateTime" -> LOCAL_DATE_TIME;
            // Both the short form and the FQCN — the processor pins UUID FKs to
            // java.util.UUID, but a filterable field declared as the short "UUID"
            // must still resolve to the imported type, not bestGuess's default-package
            // ClassName (which would emit an un-importable, non-compiling parameter).
            case "UUID", "java.util.UUID" -> UUID;
            default -> parameterised(type);
        };
    }

    /**
     * Maps a reference type to a {@link ClassName}, or to a {@link ParameterizedTypeName} when it
     * names type arguments, so a {@code List<String>} never reaches the output as a raw
     * {@code List}. An argument that is a wildcard leaves the type raw.
     *
     * @since 0.12
     */
    static TypeName parameterised(String type) {
        int lt = type.indexOf('<');
        if (lt < 0 || !type.endsWith(">")) {
            return ClassName.bestGuess(lt >= 0 ? type.substring(0, lt) : type);
        }
        ClassName raw = ClassName.bestGuess(type.substring(0, lt).trim());
        List<TypeName> arguments = new ArrayList<>();
        for (String argument : TypeNames.splitArguments(type.substring(lt + 1, type.length() - 1))) {
            if (argument.contains("?")) {
                return raw;
            }
            arguments.add(typeNameOf(argument.trim()).box());
        }
        return arguments.isEmpty() ? raw : ParameterizedTypeName.get(raw, arguments.toArray(new TypeName[0]));
    }
}
