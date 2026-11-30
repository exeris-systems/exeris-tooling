package eu.exeris.tooling.codegen.maven;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import eu.exeris.tooling.codegen.core.capability.KernelTypeCatalog;
import org.apache.maven.artifact.Artifact;

/** Maven's classpath elements, as paths. */
final class ClasspathPaths {

    /** Scopes that put an artefact on the classpath main sources compile against. */
    private static final Set<String> MAIN_SCOPES = Set.of(
            Artifact.SCOPE_COMPILE, Artifact.SCOPE_PROVIDED, Artifact.SCOPE_SYSTEM);

    private ClasspathPaths() {
    }

    /**
     * Tells whether an artefact is on the classpath main sources compile against.
     *
     * @param artifact the artefact
     * @return {@code true} for compile, provided and system scope; an absent scope counts as compile
     */
    static boolean isMainScope(Artifact artifact) {
        return MAIN_SCOPES.contains(artifact.getScope() == null ? Artifact.SCOPE_COMPILE : artifact.getScope());
    }

    /**
     * The classpath a kernel requirement is checked against: the resolved files of the main-scope
     * artefacts, never the module's own classes. A main-scope artefact without a file is listed as
     * unresolved, which makes the classpath incomplete.
     *
     * @param artifacts the module's artefacts; may be {@code null}
     * @return the files of the main-scope artefacts that are resolved, in iteration order, and the
     *         artefacts that are not
     */
    static KernelTypeCatalog.Classpath mainScopeClasspath(Collection<Artifact> artifacts) {
        List<Path> paths = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        if (artifacts != null) {
            for (Artifact artifact : artifacts) {
                if (!isMainScope(artifact)) {
                    continue;
                }
                if (artifact.getFile() == null) {
                    unresolved.add(artifact.toString());
                } else {
                    paths.add(artifact.getFile().toPath());
                }
            }
        }
        return new KernelTypeCatalog.Classpath(paths, unresolved);
    }
}
