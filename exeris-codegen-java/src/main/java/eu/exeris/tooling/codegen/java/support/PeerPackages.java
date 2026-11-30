package eu.exeris.tooling.codegen.java.support;

import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The package a peer's generated types and client live in (ADR-048 Amendment 3, section 14):
 * {@code <basePackage>.peers.<segment>}, where the segment is the consumer-declared peer name
 * lowercased with {@link Locale#ROOT} and its hyphens removed.
 *
 * <p>A segment that is not a Java identifier, or is a keyword or one of the literals
 * {@code true}, {@code false} and {@code null}, is refused, and so are two peers whose segments are
 * equal. Both refusals are {@link PeerContractException}s, raised before anything is written. What
 * is refused is what {@code javax.lang.model.SourceVersion.isName} refuses for a single name; the
 * generators read no part of the language model (the domain-metadata policy), so the keyword list
 * is held here and a test holds it to {@code SourceVersion}.
 *
 * @since 0.12
 */
public final class PeerPackages {

    /** The package segment every peer package hangs off. */
    public static final String PEERS = "peers";

    /** The reserved words of the Java language, its literals and the unnamed variable {@code _}. */
    static final Set<String> RESERVED = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
            "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
            "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
            "volatile", "while", "_", "true", "false", "null");

    private PeerPackages() {
    }

    /**
     * Whether a name can be one segment of a package name.
     *
     * @param name a candidate segment
     * @return {@code true} for a Java identifier that is not a keyword or literal
     */
    static boolean isPackageSegment(String name) {
        if (name.isEmpty() || RESERVED.contains(name) || !Character.isJavaIdentifierStart(name.codePointAt(0))) {
            return false;
        }
        return name.codePoints().skip(1).allMatch(Character::isJavaIdentifierPart);
    }

    /**
     * The package segment of a peer.
     *
     * @param peer the consumer-declared peer name
     * @return the name lowercased, hyphens removed
     * @throws PeerContractException when the result is not usable as a package segment
     */
    public static String segment(String peer) {
        String segment = peer.toLowerCase(Locale.ROOT).replace("-", "");
        if (!isPackageSegment(segment)) {
            throw new PeerContractException(peer, "the package segment '" + segment + "' derived from its name "
                    + "is not a Java package name (a keyword, true, false, null, or not an identifier); "
                    + "declare the peer under another name");
        }
        return segment;
    }

    /**
     * The package of a peer's generated types and client.
     *
     * @param basePackage the consumer's base package
     * @param peer        the consumer-declared peer name
     * @return {@code basePackage.peers.segment}
     * @throws PeerContractException when the peer's segment is refused
     */
    public static String packageName(String basePackage, String peer) {
        return basePackage + "." + PEERS + "." + segment(peer);
    }

    /**
     * Refuses a set of peers that cannot each have a package of their own.
     *
     * @param peers the contracts of the declared peers
     * @throws PeerContractException naming the peer, when a segment is refused or two peers share one
     */
    public static void requireDistinctSegments(List<PeerContract> peers) {
        Map<String, String> seen = new HashMap<>();
        for (PeerContract peer : peers) {
            String segment = segment(peer.name());
            String first = seen.putIfAbsent(segment, peer.name());
            if (first != null) {
                throw new PeerContractException(peer.name(), "its package segment '" + segment
                        + "' is also the segment of peer '" + first + "'; the two would share one package");
            }
        }
    }
}
