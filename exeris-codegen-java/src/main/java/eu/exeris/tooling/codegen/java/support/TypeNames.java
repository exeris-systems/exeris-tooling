package eu.exeris.tooling.codegen.java.support;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the type names inside a metadata field-type string such as
 * {@code java.util.Map<java.lang.String, java.util.List<eu.acme.Status>>}.
 *
 * @since 0.12
 */
public final class TypeNames {

    private TypeNames() {
    }

    /**
     * Every name the type string mentions: the container, each type argument at any depth, and the
     * element of an array. Array brackets are removed from the names.
     *
     * @param type a field type as the processor wrote it; {@code null} mentions nothing
     * @return the names, in the order they occur
     */
    public static List<String> mentioned(String type) {
        List<String> names = new ArrayList<>();
        if (type == null) {
            return names;
        }
        StringBuilder current = new StringBuilder();
        for (char c : type.toCharArray()) {
            if (c == '<' || c == '>' || c == ',') {
                flush(current, names);
            } else {
                current.append(c);
            }
        }
        flush(current, names);
        return names;
    }

    /**
     * Splits the arguments of a generic at its top-level commas.
     *
     * @param arguments the text between the outermost angle brackets
     * @return the arguments, trimmed
     */
    public static List<String> splitArguments(String arguments) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < arguments.length(); i++) {
            char c = arguments.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(arguments.substring(start, i).trim());
                start = i + 1;
            }
        }
        parts.add(arguments.substring(start).trim());
        return parts;
    }

    private static void flush(StringBuilder current, List<String> names) {
        String name = current.toString().trim();
        while (name.endsWith("[]")) {
            name = name.substring(0, name.length() - 2).trim();
        }
        if (!name.isEmpty()) {
            names.add(name);
        }
        current.setLength(0);
    }
}
