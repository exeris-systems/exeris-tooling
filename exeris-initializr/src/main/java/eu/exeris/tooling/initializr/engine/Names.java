package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;

import java.util.Locale;
import java.util.regex.Pattern;

/** The names a generated project derives from the request: paths, identifiers and escaped text. */
final class Names {

    private static final Pattern CAMEL_BOUNDARY = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");

    private Names() {
    }

    /** {@code OrderLine} to {@code order-line}. */
    static String kebab(String camel) {
        return CAMEL_BOUNDARY.matcher(camel).replaceAll("-").toLowerCase(Locale.ROOT);
    }

    /** The English plural of a lower-case word: {@code item} to {@code items}, {@code city} to {@code cities}. */
    static String plural(String word) {
        if (word.endsWith("y") && word.length() > 1 && "aeiou".indexOf(word.charAt(word.length() - 2)) < 0) {
            return word.substring(0, word.length() - 1) + "ies";
        }
        if (word.endsWith("s") || word.endsWith("x") || word.endsWith("z")
                || word.endsWith("ch") || word.endsWith("sh")) {
            return word + "es";
        }
        return word + "s";
    }

    /** A database name from an artifactId; the rule is {@link ProjectScaffoldRequest#databaseName(String)}. */
    static String databaseName(String artifactId) {
        return ProjectScaffoldRequest.databaseName(artifactId);
    }

    /** An npm package name from an artifactId, which holds only {@code [A-Za-z0-9_.-]}. */
    static String npmName(String artifactId) {
        return artifactId.toLowerCase(Locale.ROOT);
    }

    /** Text escaped for an XML element. */
    static String xml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
