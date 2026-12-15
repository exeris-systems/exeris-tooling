package eu.exeris.tooling.initializr.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The JSON the initializr reads and writes: objects, arrays, strings, integers and booleans, which
 * is every value the workspace descriptor and a frontend's {@code exeris-codegen.json} hold.
 *
 * <p>The reader refuses what the writer never writes: {@code null}, a number with a fraction or an
 * exponent, an integer outside the {@code int} range, a duplicate key, text after the value, and
 * nesting deeper than {@value #MAX_DEPTH}. It is strict about the grammar and gives a position with
 * every refusal. The writer sorts every object's keys, indents with two spaces, ends every line in
 * LF and writes an array of strings on one line, so the same value gives the same bytes.
 *
 * <p>Parsed values are {@code Map<String, Object>} (in document order), {@code List<Object>},
 * {@code String}, {@code Integer} and {@code Boolean}.
 */
final class Json {

    private static final int MAX_DEPTH = 16;

    private final String text;
    private int at;

    private Json(String text) {
        this.text = text;
    }

    /**
     * Parses one JSON value.
     *
     * @param text the document
     * @return the value
     * @throws IllegalArgumentException if the text is not JSON of the subset above; the message
     *                                  names the offset
     */
    static Object parse(String text) {
        Json reader = new Json(text);
        reader.skipSpace();
        Object value = reader.value(0);
        reader.skipSpace();
        if (reader.at != text.length()) {
            throw reader.refuse("text after the value");
        }
        return value;
    }

    /**
     * Writes a value, ending in one LF.
     *
     * @param value a map with string keys, a list, a string, an integer or a boolean, nested
     * @return the document
     * @throws IllegalArgumentException if the value holds anything else
     */
    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, 0);
        return out.append('\n').toString();
    }

    private static void write(StringBuilder out, Object value, int depth) {
        switch (value) {
            case Map<?, ?> map -> writeObject(out, map, depth);
            case List<?> list -> writeArray(out, list, depth);
            case String string -> quote(out, string);
            case Integer number -> out.append(number.intValue());
            case Boolean bool -> out.append(bool.booleanValue());
            default -> throw new IllegalArgumentException("not a JSON value of this subset: " + value);
        }
    }

    private static void writeObject(StringBuilder out, Map<?, ?> map, int depth) {
        if (map.isEmpty()) {
            out.append("{}");
            return;
        }
        Map<String, Object> sorted = new TreeMap<>();
        map.forEach((key, value) -> {
            if (!(key instanceof String name)) {
                throw new IllegalArgumentException("an object key is not a string: " + key);
            }
            sorted.put(name, value);
        });
        out.append("{\n");
        boolean first = true;
        for (Map.Entry<String, Object> entry : sorted.entrySet()) {
            if (!first) {
                out.append(",\n");
            }
            first = false;
            out.append("  ".repeat(depth + 1));
            quote(out, entry.getKey());
            out.append(": ");
            write(out, entry.getValue(), depth + 1);
        }
        out.append('\n').append("  ".repeat(depth)).append('}');
    }

    private static void writeArray(StringBuilder out, List<?> list, int depth) {
        if (list.isEmpty()) {
            out.append("[]");
            return;
        }
        if (list.stream().allMatch(String.class::isInstance)) {
            out.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    out.append(", ");
                }
                quote(out, (String) list.get(i));
            }
            out.append(']');
            return;
        }
        out.append("[\n");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                out.append(",\n");
            }
            out.append("  ".repeat(depth + 1));
            write(out, list.get(i), depth + 1);
        }
        out.append('\n').append("  ".repeat(depth)).append(']');
    }

    private static void quote(StringBuilder out, String string) {
        out.append('"');
        for (int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private Object value(int depth) {
        if (depth > MAX_DEPTH) {
            throw refuse("nesting deeper than " + MAX_DEPTH);
        }
        if (at >= text.length()) {
            throw refuse("the document ends where a value is expected");
        }
        char c = text.charAt(at);
        return switch (c) {
            case '{' -> object(depth);
            case '[' -> array(depth);
            case '"' -> string();
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            default -> {
                if (c == '-' || c >= '0' && c <= '9') {
                    yield integer();
                }
                throw refuse("'" + c + "' does not start a value of this subset (null is not accepted)");
            }
        };
    }

    private Map<String, Object> object(int depth) {
        at++;
        Map<String, Object> map = new LinkedHashMap<>();
        skipSpace();
        if (peek() == '}') {
            at++;
            return map;
        }
        while (true) {
            skipSpace();
            if (peek() != '"') {
                throw refuse("an object key is expected");
            }
            int keyAt = at;
            String key = string();
            skipSpace();
            expect(':');
            skipSpace();
            Object value = value(depth + 1);
            if (map.putIfAbsent(key, value) != null) {
                throw new IllegalArgumentException("duplicate key '" + key + "' at offset " + keyAt);
            }
            skipSpace();
            if (peek() == ',') {
                at++;
            } else {
                expect('}');
                return map;
            }
        }
    }

    private List<Object> array(int depth) {
        at++;
        List<Object> list = new ArrayList<>();
        skipSpace();
        if (peek() == ']') {
            at++;
            return list;
        }
        while (true) {
            skipSpace();
            list.add(value(depth + 1));
            skipSpace();
            if (peek() == ',') {
                at++;
            } else {
                expect(']');
                return list;
            }
        }
    }

    private String string() {
        at++;
        StringBuilder out = new StringBuilder();
        while (true) {
            if (at >= text.length()) {
                throw refuse("a string is not closed");
            }
            char c = text.charAt(at);
            at++;
            if (c == '"') {
                return out.toString();
            }
            if (c < 0x20) {
                throw refuse("a control character inside a string");
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (at >= text.length()) {
                throw refuse("a string is not closed");
            }
            char escaped = text.charAt(at);
            at++;
            switch (escaped) {
                case '"', '\\', '/' -> out.append(escaped);
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> out.append(unicode());
                default -> throw refuse("'\\" + escaped + "' is not an escape");
            }
        }
    }

    private char unicode() {
        if (at + 4 > text.length()) {
            throw refuse("a \\u escape is cut short");
        }
        String hex = text.substring(at, at + 4);
        for (int i = 0; i < 4; i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) {
                throw refuse("'\\u" + hex + "' is not an escape");
            }
        }
        at += 4;
        return (char) Integer.parseInt(hex, 16);
    }

    private Integer integer() {
        int start = at;
        if (text.charAt(at) == '-') {
            at++;
        }
        int digits = at;
        while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') {
            at++;
        }
        if (at == digits) {
            throw refuse("a number has no digits");
        }
        if (text.charAt(digits) == '0' && at - digits > 1) {
            throw refuse("a number has a leading zero");
        }
        if (at < text.length() && (text.charAt(at) == '.' || text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
            throw refuse("only integers are accepted");
        }
        try {
            return Integer.valueOf(text.substring(start, at));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("an integer out of range at offset " + start, e);
        }
    }

    private Boolean literal(String word, Boolean value) {
        if (!text.startsWith(word, at)) {
            throw refuse("'" + word + "' is expected");
        }
        at += word.length();
        return value;
    }

    private char peek() {
        if (at >= text.length()) {
            throw refuse("the document ends inside a value");
        }
        return text.charAt(at);
    }

    private void expect(char c) {
        if (peek() != c) {
            throw refuse("'" + c + "' is expected");
        }
        at++;
    }

    private void skipSpace() {
        while (at < text.length()) {
            char c = text.charAt(at);
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') {
                return;
            }
            at++;
        }
    }

    private IllegalArgumentException refuse(String what) {
        return new IllegalArgumentException(what + " at offset " + at);
    }
}
