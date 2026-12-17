package eu.exeris.tooling.codegen.maven;

import eu.exeris.tooling.codegen.core.driver.RequiredDrivers;
import eu.exeris.tooling.codegen.core.driver.RuntimeDriverCheck;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.tooling.diagnostics.DiagnosticId;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code exeris:verify-runtime} — fails the build when the emitted application has no kernel
 * driver to run on (ADR-078), or when {@code exeris.mainClass} names a class the build did not
 * compile (ADR-091 Amendment 8).
 *
 * <p>{@code Application.main()} boots subsystems <em>by name</em>, and every provider behind
 * those names arrives from a runtime driver artefact. Tooling emits no {@code pom.xml}, so
 * nothing in the consumer's build declares that dependency and nothing checked it — the first
 * report was a bootstrap error at start-up naming a subsystem, which is the wrong noun: the
 * missing thing is a jar.
 *
 * <p>Bound to {@code process-classes}, like {@code exeris:verify-capabilities} and for the same
 * reason: the metadata this reads is the output of the annotation processor that ran in
 * {@code compile}, so at {@code generate-sources} it would be the previous build's.
 *
 * <p>The check is a {@code META-INF/services} resource scan over the resolved runtime
 * classpath. It loads no consumer class and starts nothing; see {@link RuntimeDriverCheck} for
 * what a pass does and does not prove, and {@link RequiredDrivers} for why each required SPI
 * is derived from an emitted artefact rather than from the emitted subsystem name list.
 *
 * <p>The main-class check is a file test: {@code exeris.mainClass}, when set, must have a class
 * file under the build's output directory. The jar's manifest names that class as its
 * {@code Main-Class}, so an absent class would give a jar that {@code java -jar} cannot start.
 * An empty value is not checked and names no {@code Main-Class}.
 *
 * @since 0.8
 */
@Mojo(name = VerifyRuntimeMojo.GOAL,
        defaultPhase = LifecyclePhase.PROCESS_CLASSES,
        requiresDependencyResolution = ResolutionScope.RUNTIME,
        threadSafe = true)
public class VerifyRuntimeMojo extends AbstractMojo {

    static final String GOAL = "verify-runtime";

    /** Directory holding processor-emitted domain metadata — the same default the other goals use. */
    @Parameter(property = "exeris.metadataDir",
            defaultValue = "${project.build.outputDirectory}/exeris-metadata")
    File metadataDir;

    /** Skip the whole codegen pipeline, this gate included. */
    @Parameter(property = "exeris.codegen.skip", defaultValue = "false")
    boolean skip;

    /**
     * Opt out of this gate alone. Separate from {@code exeris.codegen.skip} because the
     * legitimate reason to want it is narrow and worth naming: a module that generates code
     * for <em>another</em> module to run, and so has no driver on its own runtime classpath by
     * design. Degrades both verdicts of this goal, the missing driver and the main class the
     * build did not compile, to a WARNING rather than removing them, so the build still says
     * what it found.
     */
    @Parameter(property = "exeris.verifyRuntime.skip", defaultValue = "false")
    boolean skipRuntimeCheck;

    /**
     * The fully qualified name of the class the application's jar starts, {@code null} or empty
     * when the build sets none. {@code exeris-app-parent} passes the same property to
     * {@code maven-jar-plugin} as the manifest's {@code Main-Class}.
     */
    @Parameter(property = "exeris.mainClass")
    String mainClass;

    /** The directory the main class must have been compiled into. */
    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true, required = true)
    File outputDirectory;

    /**
     * The resolved runtime classpath, injected by Maven because of
     * {@code requiresDependencyResolution = RUNTIME}. This is the set the application will
     * actually start with — deliberately not the compile classpath, on which a driver may be
     * {@code provided} and absent at run time, nor the test classpath, which can carry one the
     * application will not have.
     */
    @Parameter(defaultValue = "${project.runtimeClasspathElements}", readonly = true, required = true)
    List<String> runtimeClasspathElements;

    /**
     * The backends this build consumes: the same configuration as the {@code generate} goal's
     * {@code peers}, read the same way. A build that receives a peer's events needs the event
     * provider whether or not it declares an event of its own, so this goal has to know the peers
     * to name a missing one.
     */
    @Parameter
    List<PeerDeclaration> peers;

    /** The project, for the remote repositories a peer coordinate is resolved against. */
    @Parameter(defaultValue = "${project}", readonly = true)
    MavenProject project;

    /** The running build, for the modules of the current reactor. */
    @Parameter(defaultValue = "${session}", readonly = true)
    MavenSession session;

    /** The resolver session coordinates are resolved in. */
    @Parameter(defaultValue = "${repositorySystemSession}", readonly = true)
    RepositorySystemSession repositorySession;

    /** The Maven resolver. */
    @Component
    RepositorySystem repositorySystem;

    /**
     * Driver-check seam, mirroring {@code VerifyCapabilitiesMojo}'s validator and Wall seams —
     * same reason: keep the mojo's control flow (skips, message shape, failure wrapping)
     * unit-testable without writing real processor output to disk ({@code CodegenPipeline} is
     * {@code final}).
     */
    @FunctionalInterface
    interface DriverVerifier {
        RuntimeDriverCheck.Result verify(Path metadataDir, List<Path> runtimeClasspath,
                                         List<PeerContract> peers) throws IOException;
    }

    /**
     * Per-mojo, not static — same rationale as the sibling gate: {@code createDefault()} builds
     * a whole registry graph, the entry point carries no state across calls, and parallel module
     * builds keep their own instance to match {@code threadSafe = true}.
     */
    private final CodegenPipeline pipeline = CodegenPipeline.createDefault();

    DriverVerifier verifier = pipeline::verifyRuntimeDrivers;

    /**
     * Creates the mojo. Maven constructs it reflectively and injects the {@code @Parameter}
     * fields before calling {@link #execute()}.
     */
    public VerifyRuntimeMojo() {
        // parameters are injected by Maven after construction
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("exeris:verify-runtime skipped (exeris.codegen.skip=true)");
            return;
        }

        checkMainClass();

        RuntimeDriverCheck.Result result;
        try {
            List<PeerContract> peerContracts = PeerContracts.read(peers, session, project, repositorySystem,
                    repositorySession);
            result = verifier.verify(metadataDir.toPath(), classpath(), peerContracts);
        } catch (PeerContractException e) {
            throw new MojoFailureException(DiagnosticId.PEER_CONTRACT_REFUSED.format(e.getMessage()), e);
        } catch (IOException e) {
            throw new MojoExecutionException(DiagnosticId.RUNTIME_METADATA_UNREADABLE.format(
                    "Could not read domain metadata (metadataDir=" + metadataDir + "): " + e), e);
        }

        if (result.vacuous()) {
            getLog().info("No domain metadata under " + metadataDir
                    + " — no emitted application, so no runtime driver to require");
            return;
        }
        if (result.satisfied()) {
            getLog().info("Runtime drivers present for all " + result.required().size()
                    + " required SPI(s) across " + result.scanned() + " classpath element(s)");
            return;
        }

        String message = DiagnosticId.RUNTIME_DRIVER_MISSING.format(describe(result));
        if (skipRuntimeCheck) {
            getLog().warn(message);
            getLog().warn("exeris.verifyRuntime.skip=true — reported, not enforced");
            return;
        }
        throw new MojoFailureException(message);
    }

    private void checkMainClass() throws MojoFailureException {
        if (mainClass == null || mainClass.isBlank()) {
            return;
        }
        Path classFile = outputDirectory.toPath().resolve(mainClass.trim().replace('.', '/') + ".class");
        if (!Files.isRegularFile(classFile)) {
            String message = DiagnosticId.RUNTIME_MAIN_CLASS_MISSING.format(
                    "exeris.mainClass names " + mainClass.trim() + ", which is not in " + outputDirectory
                            + ". The jar's Main-Class would name a class it does not hold. Name a class the build"
                            + " compiles, or leave exeris.mainClass empty.");
            if (skipRuntimeCheck) {
                getLog().warn(message);
                getLog().warn("exeris.verifyRuntime.skip=true — reported, not enforced");
                return;
            }
            throw new MojoFailureException(message);
        }
        getLog().info("Main class " + mainClass.trim() + " is in " + outputDirectory);
    }

    private List<Path> classpath() {
        List<Path> paths = new ArrayList<>();
        for (String element : runtimeClasspathElements) {
            paths.add(Path.of(element));
        }
        return paths;
    }

    /**
     * The message is the whole point of the goal, so it names the artefact to add rather than
     * the subsystem that would not start, and it says which SPIs are missing rather than only
     * that something is.
     */
    private String describe(RuntimeDriverCheck.Result result) {
        StringBuilder message = new StringBuilder()
                .append("The generated application has no kernel driver on its runtime classpath.")
                .append(System.lineSeparator())
                .append("Missing a registered provider for ")
                .append(result.missing().size()).append(" of ").append(result.required().size())
                .append(" required SPI(s):").append(System.lineSeparator());
        for (String spi : result.missing()) {
            message.append("  - ").append(spi).append(System.lineSeparator());
        }
        return message
                .append("Add a runtime driver, e.g. ").append(RequiredDrivers.suggestedArtifact())
                .append(", to this module's dependencies.").append(System.lineSeparator())
                .append("Without one, Application.main() fails at boot with a subsystem name ")
                .append("rather than a missing dependency (T50).").append(System.lineSeparator())
                .append("Scanned ").append(result.scanned()).append(" runtime classpath element(s). ")
                .append("Set -Dexeris.verifyRuntime.skip=true if this module generates code for ")
                .append("another module to run.")
                .toString();
    }
}
