package eu.exeris.tooling.codegen.core.capability;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Answers whether a type of the kernel SPI exists on the build's compile classpath.
 *
 * <p>The answer is read from class-file presence in the classpath entries (a jar entry or a file
 * under a directory). No class is loaded or initialised, so no code of the classpath runs inside
 * the build tool. A type of the kernel namespace that is not on the classpath is absent from the
 * kernel the build pins.
 *
 * <p>A catalog with no classpath to read answers {@link Presence#UNVERIFIABLE}, never
 * {@link Presence#PRESENT}. A classpath that is incomplete, because an entry could not be resolved
 * or could not be read, never yields {@link Presence#ABSENT}: a type found on the entries that were
 * read is {@link Presence#PRESENT}, any other is {@link Presence#UNVERIFIABLE}.
 *
 * @since 0.12
 */
@FunctionalInterface
public interface KernelTypeCatalog {

    /** The package whose types, and the types of whose subpackages, are the kernel SPI. */
    String NAMESPACE = "eu.exeris.kernel.spi";

    /** How many enclosing types a nested type name is tried against. */
    int MAX_NESTING = 3;

    /** The catalog of a caller that has no classpath: every kernel type is unverifiable. */
    KernelTypeCatalog UNAVAILABLE = type -> Presence.UNVERIFIABLE;

    /**
     * What the classpath says about one type.
     *
     * @since 0.12
     */
    enum Presence {
        /** The class file is on the classpath. */
        PRESENT,
        /** A classpath was read and holds no class file for the type. */
        ABSENT,
        /** There was no complete classpath to read, so absence cannot be stated. */
        UNVERIFIABLE
    }

    /**
     * Reports whether {@code service} names a type of the kernel SPI namespace.
     *
     * @param service a required service's fully-qualified name; may be {@code null}
     * @return {@code true} when it is in {@link #NAMESPACE} or a subpackage of it
     */
    static boolean isKernelType(String service) {
        return service != null && service.startsWith(NAMESPACE + ".");
    }

    /**
     * Looks the type up.
     *
     * @param type the fully-qualified canonical name of a type of the kernel namespace
     * @return the verdict; never {@code null}
     */
    Presence presence(String type);

    /**
     * A catalog over a complete classpath that is read on the first question and not before, so a
     * build with no kernel requirement never resolves it.
     *
     * <p>An empty classpath is not evidence of absence: the catalog then answers
     * {@link Presence#UNVERIFIABLE}.
     *
     * @param classpath supplies the classpath entries, jars and class directories; read at most once
     * @return the catalog
     */
    static KernelTypeCatalog ofClasspath(Supplier<List<Path>> classpath) {
        Objects.requireNonNull(classpath, "classpath");
        return ofResolution(() -> new Classpath(classpath.get(), List.of()));
    }

    /**
     * A catalog over a resolution that says whether it is complete, read on the first question
     * and not before.
     *
     * @param resolution supplies the classpath; read at most once
     * @return the catalog
     */
    static KernelTypeCatalog ofResolution(Supplier<Classpath> resolution) {
        Objects.requireNonNull(resolution, "resolution");
        return new ClasspathKernelTypeCatalog(resolution);
    }

    /**
     * The entries of a classpath and the main-scope artefacts that could not be resolved to one.
     *
     * @param entries    the resolved jars and class directories
     * @param unresolved a description of each artefact that could not be resolved to a file; the
     *                   classpath is complete exactly when this is empty
     * @since 0.12
     */
    record Classpath(List<Path> entries, List<String> unresolved) {

        /** Copies both lists. */
        public Classpath {
            entries = List.copyOf(entries);
            unresolved = List.copyOf(unresolved);
        }

        /**
         * Tells whether every artefact of the classpath resolved to an entry.
         *
         * @return {@code true} when nothing is unresolved
         */
        public boolean complete() {
            return unresolved.isEmpty();
        }
    }
}
