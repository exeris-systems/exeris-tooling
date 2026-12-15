package eu.exeris.tooling.codegen.core.capability;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.zip.ZipFile;

/**
 * A {@link KernelTypeCatalog} that reads class-file presence from classpath entries.
 *
 * <p>An entry that is missing or cannot be read is named once in a warning and makes the catalog
 * incomplete, as does an unresolved artefact of the resolution.
 */
final class ClasspathKernelTypeCatalog implements KernelTypeCatalog {

    private static final Logger LOG = System.getLogger(ClasspathKernelTypeCatalog.class.getName());

    private final Supplier<Classpath> resolution;
    private Classpath classpath;
    private final Set<Path> unreadable = new LinkedHashSet<>();

    ClasspathKernelTypeCatalog(Supplier<Classpath> resolution) {
        this.resolution = resolution;
    }

    @Override
    public synchronized Presence presence(String type) {
        if (classpath == null) {
            classpath = resolution.get();
        }
        if (classpath.entries().isEmpty()) {
            return Presence.UNVERIFIABLE;
        }
        if (anyEntryHolds(type)) {
            return Presence.PRESENT;
        }
        return classpath.complete() && unreadable.isEmpty() ? Presence.ABSENT : Presence.UNVERIFIABLE;
    }

    private boolean anyEntryHolds(String type) {
        for (String resource : classFileNames(type)) {
            for (Path entry : classpath.entries()) {
                if (holds(entry, resource)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The class-file names a canonical name can be: {@code a.b.C.D} is the top-level {@code D} in
     * package {@code a.b.C}, or the member {@code D} of {@code a.b.C} ({@code a/b/C$D}), and so on
     * for each enclosing level, up to {@link KernelTypeCatalog#MAX_NESTING}.
     */
    private static List<String> classFileNames(String type) {
        List<String> names = new ArrayList<>();
        String binary = type;
        names.add(binary.replace('.', '/') + ".class");
        for (int level = 0; level < MAX_NESTING; level++) {
            int dot = binary.lastIndexOf('.');
            if (dot < 0) {
                break;
            }
            binary = binary.substring(0, dot) + '$' + binary.substring(dot + 1);
            names.add(binary.replace('.', '/') + ".class");
        }
        return names;
    }

    private boolean holds(Path entry, String resource) {
        if (unreadable.contains(entry)) {
            return false;
        }
        if (!Files.exists(entry)) {
            markUnreadable(entry, "it does not exist");
            return false;
        }
        try {
            if (Files.isDirectory(entry)) {
                return Files.isRegularFile(entry.resolve(resource));
            }
            try (ZipFile zip = new ZipFile(entry.toFile())) {
                return zip.getEntry(resource) != null;
            }
        } catch (IOException | UncheckedIOException e) {
            markUnreadable(entry, e.toString());
            return false;
        }
    }

    /** Records the entry as unreadable, so no later lookup answers {@code ABSENT}, and warns once. */
    private void markUnreadable(Path entry, String cause) {
        unreadable.add(entry);
        LOG.log(Level.WARNING, "kernel type lookup: classpath entry " + entry + " cannot be read ("
                + cause + "); a kernel type not found elsewhere is unverified, not absent");
    }
}
