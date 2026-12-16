package eu.exeris.tooling.codegen.maven;

import eu.exeris.tooling.codegen.core.capability.CapabilityGraphException;
import eu.exeris.tooling.codegen.core.capability.KernelTypeCatalog;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;
import eu.exeris.tooling.codegen.core.contract.PeerReference;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.tooling.codegen.java.EmptyMetadataException;
import eu.exeris.tooling.codegen.java.kernel.RequiredCompileArtifacts;
import eu.exeris.tooling.codegen.java.kernel.RequiredCompileArtifacts.Classpath;
import eu.exeris.tooling.codegen.java.kernel.RequiredCompileArtifacts.Requirement;
import eu.exeris.tooling.codegen.java.kernel.EntityPackageLayoutException;
import eu.exeris.tooling.codegen.java.kernel.PeerEventCollisionException;
import eu.exeris.tooling.codegen.java.kernel.SagaTriggerException;
import eu.exeris.tooling.codegen.java.kernel.UnpersistableFieldTypeException;
import eu.exeris.tooling.codegen.java.support.PeerPackages;
import eu.exeris.tooling.diagnostics.DiagnosticId;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.PluginExecution;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code exeris:generate} — runs the kernel-target codegen pipeline against the
 * processor-emitted {@code DomainMetadata} and writes sources into
 * {@code src/main/generated/java} (L1).
 *
 * <p>Bound to {@code generate-sources}. The annotation processor emits
 * {@code DomainMetadata} during {@code compile}, which runs <em>after</em>
 * {@code generate-sources} — so first use is a <b>two-pass build</b>: run
 * {@code mvn compile} once so the processor writes
 * {@code target/classes/exeris-metadata/*.json}, after which every subsequent
 * {@code mvn compile} picks that metadata up and generates sources. (In the
 * steady state the generated tree is committed under {@code src/main/generated/},
 * per the L1/L2 detachment story, so the compile source root carries content
 * even on a from-scratch checkout.) A run that finds no metadata logs a warning
 * and writes nothing — it is not an error.
 *
 * <p>The same rule holds for every later build in which an entity source changed. The metadata
 * is the previous compile's, so the tree written from it would be the old shape. This goal
 * recomputes the {@code sourceDigest} each metadata file carries ({@link StaleMetadata}) and,
 * when an entity's source no longer matches, fails with {@code EXT-PLUG-2008} before writing
 * anything: run {@code mvn compile -Dexeris.codegen.skip=true}, then the build again. A build
 * with no metadata, an entity whose source cannot be found unambiguously, or a metadata file
 * without a digest is not refused.
 *
 * <p><b>Capability validation.</b> The same two-pass reality means the
 * {@code capability_*.json} this goal reads is always the <em>previous</em>
 * build's output. A capability-graph failure that hard-failed here — before the
 * processor can refresh the metadata — would stop a {@code @Requires} fix
 * (e.g. adding {@code optional=true}) from ever taking effect: the build would die
 * on the stale file it is about to replace. So when this project also binds the
 * {@code verify-capabilities} goal of this plugin (the authoritative
 * post-{@code compile} gate) at its default {@code process-classes} phase or
 * later, a graph failure here degrades to a WARNING and the fail-closed
 * verdict is delivered by that gate against the metadata the processor emits
 * <em>this</em> build. Without that gate bound — or with it explicitly rebound
 * to a phase before {@code process-classes}, where it would itself see stale
 * input — the historical hard-fail at {@code generate-sources} is kept
 * (fail-closed, deadlock and all — bind the gate to escape it).
 *
 * <p><b>Safe-build recipe</b> (L1-committed output). Bind both goals in one
 * {@code <execution>}: {@code <goal>generate</goal>}, which runs at
 * {@code generate-sources}, and {@code <goal>verify-capabilities</goal>}, which runs at
 * {@code process-classes} as the fresh-metadata gate;
 * and never {@code mvn clean compile} in one shot on a metadata-less tree —
 * seed the metadata first with {@code mvn compile -Dexeris.codegen.skip=true},
 * then build normally (the masked-compile guard refuses the wipe otherwise).
 *
 * <p><b>Compile classpath check.</b> Every import in the generated tree is a requirement on
 * this module's build that no emitted file declares. After writing, this goal holds the artefacts
 * the emitted code imports ({@link RequiredCompileArtifacts}) against the dependencies Maven
 * collected for this module, and warns with {@code EXT-PLUG-2004} naming each absent
 * {@code groupId:artifactId}. The verdict is a warning: a real absence fails the build at
 * {@code compile} regardless, and a coordinate can be absent while its packages are present under
 * another one, in a relocated or repackaged artefact. The check reads coordinates from dependency
 * collection, which downloads nothing. It covers the classpaths that compile the generated main
 * sources and tests; the runtime classpath is {@code exeris:verify-runtime}'s.
 *
 * <p>This mojo is a thin Maven shell: all emission lives in
 * {@link CodegenPipeline} (in {@code exeris-codegen-java}). The
 * processor↔generator contract is unchanged — the plugin only chooses where to
 * read metadata and where to write sources.
 *
 * @since 0.3
 */
@Mojo(name = "generate", defaultPhase = LifecyclePhase.GENERATE_SOURCES,
        requiresDependencyCollection = ResolutionScope.TEST, threadSafe = true)
public class GenerateMojo extends AbstractMojo {

    /** The artefact that declares every main-source requirement, named in the warning. */
    static final String STARTER = "eu.exeris:exeris-app-starter";

    /**
     * Default-lifecycle phases from {@code process-classes} onwards — the phases
     * at which a bound {@code verify-capabilities} execution is guaranteed to see
     * the metadata the processor (re)emits during {@code compile}. An execution
     * explicitly rebound to an earlier phase (or to an unknown/custom phase)
     * would itself validate stale input, so it does NOT count as the gate.
     */
    private static final Set<String> PHASES_AFTER_COMPILE = Set.of(
            "process-classes",
            "generate-test-sources", "process-test-sources",
            "generate-test-resources", "process-test-resources",
            "test-compile", "process-test-classes", "test",
            "prepare-package", "package",
            "pre-integration-test", "integration-test", "post-integration-test",
            "verify", "install", "deploy");

    /** Scopes that put an artefact on the classpath main sources compile against. */
    private static final Set<String> MAIN_SCOPES = Set.of(
            Artifact.SCOPE_COMPILE, Artifact.SCOPE_PROVIDED, Artifact.SCOPE_SYSTEM);

    /** Scopes that put an artefact on the classpath tests compile against: every scope. */
    private static final Set<String> TEST_SCOPES = Set.of(
            Artifact.SCOPE_COMPILE, Artifact.SCOPE_PROVIDED, Artifact.SCOPE_SYSTEM,
            Artifact.SCOPE_RUNTIME, Artifact.SCOPE_TEST);

    /** Directory holding processor-emitted {@code *.json} {@code DomainMetadata}. */
    @Parameter(property = "exeris.metadataDir",
            defaultValue = "${project.build.outputDirectory}/exeris-metadata")
    File metadataDir;

    /** Target directory for generated Java sources (L1). */
    @Parameter(property = "exeris.outputDir",
            defaultValue = "${project.basedir}/src/main/generated/java")
    File outputDir;

    /** Base package for the application-bootstrap classes; when unset, the package of the
     *  entity whose fully-qualified name sorts first, with {@code .domain} removed. */
    @Parameter(property = "exeris.basePackage")
    String basePackage;

    /** Skip code generation entirely. */
    @Parameter(property = "exeris.codegen.skip", defaultValue = "false")
    boolean skip;

    /** Permit a run that loads zero {@code @ExerisDomain} entities to prune a
     *  previously-generated tree (the explicit "I removed every entity" teardown).
     *  Default {@code false} refuses that prune (T18): empty metadata is almost
     *  always a masked compile failure, and pruning on it silently wipes the
     *  committed generated tree. */
    @Parameter(property = "exeris.codegen.allowEmpty", defaultValue = "false")
    boolean allowEmpty;

    /**
     * Emit the generated tests for the generated code (ADR-058). Opt-in, because what those
     * tests import is a contract on <em>this</em> project's build: tooling emits no {@code pom.xml},
     * so switching this on means adding <b>JUnit 5 and AssertJ</b> (test scope) — and nothing else;
     * the doubles are emitted rather than mocked precisely so no third library is imposed.
     */
    @Parameter(property = "exeris.tests", defaultValue = "false")
    boolean generateTests;

    /**
     * Target root for the generated tests. Separate from {@link #outputDir} on purpose: a test
     * under the main root would compile into the application artefact and put JUnit on its runtime
     * classpath. Each tree owns its own manifest, so pruning one tree never affects the other.
     */
    @Parameter(property = "exeris.testOutputDir",
            defaultValue = "${project.basedir}/src/test/generated/java")
    File testOutputDir;

    /**
     * Emit the generated integration tests (ADR-058 Amendments 1 and 2), which boot the generated
     * application on a database and call it over HTTP: in-memory H2 for a build whose entities are
     * all {@code GLOBAL}, PostgreSQL for a build with a tenant-partitioned entity. Opt-in, for the
     * reason {@link #generateTests} is, and because it costs more: {@code com.h2database:h2} at test
     * scope, or {@code org.testcontainers:testcontainers-postgresql} and
     * {@code org.postgresql:postgresql} with Docker or a server, a kernel driver on the test runtime
     * classpath and a {@code maven-failsafe-plugin} binding, which {@code exeris-app-parent}'s
     * {@code exeris-integration-tests} profile supplies once the default root exists. A build whose
     * tenant-partitioned entity declares no access on its routes, or that boots the graph or storage
     * subsystem or a capability composition, gets none and a warning ({@code EXT-GEN-3105}).
     */
    @Parameter(property = "exeris.integrationTests", defaultValue = "false")
    boolean generateIntegrationTests;

    /**
     * Target root for the generated integration tests. Separate from {@link #testOutputDir}: each
     * tree owns its own manifest, so turning either channel on or off never prunes the other.
     */
    @Parameter(property = "exeris.integrationTestOutputDir",
            defaultValue = "${project.basedir}/src/test/generated-it/java")
    File integrationTestOutputDir;

    /** Register {@link #outputDir} as a compile source root so generated code
     *  compiles in the same build. Disable when the output is consumed elsewhere. */
    @Parameter(property = "exeris.addCompileSourceRoot", defaultValue = "true")
    boolean addCompileSourceRoot;

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    MavenProject project;

    /**
     * The contracts of the backends this build consumes (ADR-048 Amendment 3). Each entry names the
     * peer and gives exactly one of a {@code path} (a contract directory, a directory holding
     * {@code META-INF/exeris/contract/}, or a {@code .jar}) or a {@code coordinate}
     * ({@code groupId:artifactId:version} of the backend's main jar). A coordinate is resolved
     * against the project's remote repositories and is not added to its dependencies. Within one
     * reactor, declare the peer by coordinate and list the producer under this plugin's
     * {@code <dependencies>}, which orders the reactor; a path inside the reactor is refused.
     */
    @Parameter
    List<PeerDeclaration> peers;

    /** The running build, for the modules of the current reactor. */
    @Parameter(defaultValue = "${session}", readonly = true)
    MavenSession session;

    /** The resolver session coordinates are resolved in. */
    @Parameter(defaultValue = "${repositorySystemSession}", readonly = true)
    RepositorySystemSession repositorySession;

    /** The Maven resolver. */
    @Component
    RepositorySystem repositorySystem;

    /** This plugin's own descriptor — identifies "this plugin" when scanning the
     *  project's build plugins for a bound {@code verify-capabilities} execution. */
    @Parameter(defaultValue = "${plugin}", readonly = true, required = true)
    PluginDescriptor pluginDescriptor;

    /**
     * Pipeline seam — a functional indirection over {@link CodegenPipeline} so
     * the mojo's control flow (skip / source-root / error wrapping) is
     * unit-testable without running the real generators ({@code CodegenPipeline}
     * is {@code final}). The {@code int} return of {@code run} is discarded.
     */
    @FunctionalInterface
    interface PipelineRunner {
        void run(Path metadataDir, Path outputDir, String basePackage, boolean allowEmpty,
                 boolean deferCapabilityFailure, List<PeerContract> peers) throws IOException;
    }

    /**
     * Test-emission seam, mirroring {@link PipelineRunner} — same reason: the mojo's control flow
     * stays unit-testable without running the real generators.
     */
    @FunctionalInterface
    interface TestRunner {
        void runTests(Path metadataDir, Path testOutputDir, String basePackage) throws IOException;
    }

    /**
     * Integration-test emission seam, mirroring {@link TestRunner}.
     */
    @FunctionalInterface
    interface IntegrationTestRunner {
        CodegenPipeline.IntegrationTestRun runIntegrationTests(Path metadataDir, Path itOutputDir,
                                                               String basePackage) throws IOException;
    }

    /**
     * Import-requirement seam, mirroring {@link PipelineRunner}: the classpath check's control
     * flow stays unit-testable without processor output on disk.
     */
    @FunctionalInterface
    interface ImportRequirements {
        List<Requirement> required(Path metadataDir, boolean generatedTests, boolean integrationTests)
                throws IOException;
    }

    /** One pipeline behind every seam — no entry point carries state across calls. */
    private final CodegenPipeline defaultPipeline = CodegenPipeline.createDefault();

    PipelineRunner pipeline = defaultPipeline::run;

    TestRunner testPipeline = defaultPipeline::runTests;

    IntegrationTestRunner integrationTestPipeline = defaultPipeline::runIntegrationTests;

    ImportRequirements importRequirements = defaultPipeline::requiredCompileArtifacts;

    /**
     * Creates the mojo. Maven constructs it reflectively and injects the {@code @Parameter}
     * fields before calling {@link #execute()}.
     */
    public GenerateMojo() {
        // parameters are injected by Maven after construction
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("exeris:generate skipped (exeris.codegen.skip=true)");
            // Skipping *generation* is not skipping the committed tree. Under the L1
            // model the generated sources are checked in and hand-written code compiles
            // against them, so the roots must stay on the compile path or javac cannot
            // see types that are sitting right there on disk. This matters most when
            // seeding metadata: `mvn compile -Dexeris.codegen.skip=true` prepares the
            // two-pass build, and without registering the roots javac would fail to find
            // types even though they exist on disk.
            registerSourceRoots();
            if (generateTests) {
                registerTestSourceRoot();
            }
            if (generateIntegrationTests) {
                registerIntegrationTestSourceRoot();
            }
            return;
        }

        List<PeerContract> peerContracts = readPeers();

        refuseMetadataOlderThanSources();

        defaultPipeline.kernelResolution(this::kernelClasspath);

        // Defer a capability-graph failure to the post-compile gate ONLY when that gate
        // is provably bound in this project — leniency on the stale generate-sources
        // input is sound exactly when the fresh-input hard-fail is guaranteed to run
        // later in the same build.
        boolean deferCapabilityFailure = verifyCapabilitiesBound();
        if (deferCapabilityFailure) {
            getLog().debug("verify-capabilities is bound — a capability-graph failure at "
                    + "generate-sources defers to the post-compile fresh-metadata gate");
        }

        try {
            getLog().info("Generating kernel-target sources: metadata="
                    + metadataDir + " → output=" + outputDir);
            pipeline.run(metadataDir.toPath(), outputDir.toPath(), basePackage, allowEmpty,
                    deferCapabilityFailure, peerContracts);
        } catch (CapabilityGraphException e) {
            // A user-side condition (unsatisfied @Requires / version mismatch / cycle) — not a
            // plugin bug. Surface the actionable message as a build FAILURE, not an
            // "unexpected error".
            throw new MojoFailureException(
                    DiagnosticId.CAPABILITY_GRAPH_UNRESOLVED.format(e.getMessage()), e);
        } catch (EmptyMetadataException e) {
            // Empty metadata from a masked compile failure (T18) — user-side, as above.
            throw new MojoFailureException(DiagnosticId.EMPTY_METADATA_REFUSED.format(e.getMessage()), e);
        } catch (UnpersistableFieldTypeException e) {
            // A field type the repository cannot persist — user-side. The message already carries
            // its own identifier (EXT-GEN-3003), so it is passed through, not re-labelled.
            throw new MojoFailureException(e.getMessage(), e);
        } catch (EntityPackageLayoutException | SagaTriggerException | PeerEventCollisionException e) {
            // An entity outside a .domain package, a saga trigger the application cannot serve, or
            // events the engine cannot register together — user-side; the message carries
            // EXT-PROC-1033, EXT-PROC-1036, EXT-PROC-1038 or EXT-PLUG-2009.
            throw new MojoFailureException(e.getMessage(), e);
        } catch (PeerContractException e) {
            // A peer whose contract cannot be written as types (two types of one name) — user-side.
            throw new MojoFailureException(DiagnosticId.PEER_CONTRACT_REFUSED.format(e.getMessage()), e);
        } catch (IOException e) {
            throw new MojoExecutionException(DiagnosticId.GENERATION_FAILED.format(
                    "Code generation failed (metadataDir=" + metadataDir + "): " + e), e);
        }

        registerSourceRoots();

        generateTests();

        generateIntegrationTests();

        checkCompileClasspath();
    }

    /**
     * Refuses to generate from metadata the entity sources have since outgrown. The metadata is
     * the previous {@code compile}'s output, so after an entity changes, the tree written from it
     * is the old shape and {@code javac} then fails inside generated code with no hint of why.
     * The comparison is {@link StaleMetadata}'s; an absent or ambiguous signal is no refusal, and
     * the build proceeds as it always did.
     */
    private void refuseMetadataOlderThanSources() throws MojoFailureException {
        if (project == null || project.getCompileSourceRoots() == null) {
            return;
        }
        Path generated = outputDir.toPath().toAbsolutePath().normalize();
        List<Path> roots = new ArrayList<>();
        for (String root : project.getCompileSourceRoots()) {
            Path path = Path.of(root).toAbsolutePath().normalize();
            if (!path.startsWith(generated)) {
                roots.add(path);
            }
        }
        List<String> stale;
        try {
            stale = StaleMetadata.staleEntities(metadataDir.toPath(), roots, sourceCharset());
        } catch (IOException e) {
            getLog().debug("Could not compare metadata with sources: " + e);
            return;
        }
        if (!stale.isEmpty()) {
            throw new MojoFailureException(DiagnosticId.METADATA_OLDER_THAN_SOURCES.format(
                    "the metadata in " + metadataDir + " was written before " + String.join(", ", stale)
                            + " last changed, and generating from it would write the old shape. "
                            + "Refresh it with `mvn compile -Dexeris.codegen.skip=true` (that compile "
                            + "may fail in the old generated code; the metadata is written regardless), "
                            + "then run the build again."));
        }
    }

    /** The charset the compiler reads the sources with: the build's source encoding, else UTF-8. */
    private Charset sourceCharset() {
        String name = project.getProperties() == null
                ? null : project.getProperties().getProperty("project.build.sourceEncoding");
        try {
            return name == null ? StandardCharsets.UTF_8 : Charset.forName(name);
        } catch (IllegalArgumentException e) {
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * The classpath a kernel requirement is checked against: the files of this module's
     * main-scope dependencies, the same entries {@code exeris:verify-capabilities} reads. Dependency
     * collection downloads nothing, so an artifact whose file is not yet resolved is resolved here,
     * once, and only because a capability requires a kernel type. An artifact that cannot be
     * resolved is warned about, named with its cause, and listed as unresolved: the classpath is then
     * incomplete, so a kernel requirement not found on the resolved entries stays unverified for the
     * {@code verify-capabilities} gate to decide.
     */
    KernelTypeCatalog.Classpath kernelClasspath() {
        List<Path> elements = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        if (project == null) {
            return new KernelTypeCatalog.Classpath(elements, unresolved);
        }
        for (Artifact artifact : project.getArtifacts()) {
            if (!ClasspathPaths.isMainScope(artifact)) {
                continue;
            }
            try {
                elements.add(fileOf(artifact));
            } catch (IOException e) {
                getLog().warn("Dependency " + artifact + " could not be resolved: " + e
                        + "; a kernel requirement not found on the other dependencies is unverified");
                unresolved.add(artifact.toString());
            }
        }
        return new KernelTypeCatalog.Classpath(elements, unresolved);
    }

    /**
     * The artifact's file, resolved from the project's repositories when it has none yet. A
     * coordinate names no classifier, so a classified artifact without a file is unresolved: the main
     * jar of the same coordinate is another file.
     */
    private Path fileOf(Artifact artifact) throws IOException {
        if (artifact.getFile() != null) {
            return artifact.getFile().toPath();
        }
        if (artifact.hasClassifier()) {
            throw new IOException("the classifier '" + artifact.getClassifier() + "' is not looked up");
        }
        return new AetherCoordinateResolver(repositorySystem, repositorySession,
                project.getRemoteProjectRepositories()).resolve(new PeerReference.Coordinate(
                        artifact.getGroupId(), artifact.getArtifactId(), artifact.getVersion()));
    }

    /**
     * Reads the contract of every declared peer, before anything is generated: a refused peer, or a
     * peer whose package segment is refused or shared, fails the build with {@code EXT-PLUG-2006}
     * and nothing is written.
     *
     * @return the contracts, sorted by name; empty when no peer is declared
     */
    private List<PeerContract> readPeers() throws MojoFailureException {
        if (peers == null || peers.isEmpty()) {
            return List.of();
        }
        Set<Path> reactorRoots = new HashSet<>();
        if (session != null && session.getProjects() != null) {
            for (MavenProject module : session.getProjects()) {
                if (!"pom".equals(module.getPackaging()) && module.getBasedir() != null) {
                    reactorRoots.add(module.getBasedir().toPath());
                }
            }
        }
        try {
            List<PeerContract> contracts = PeerContracts.read(peers, reactorRoots,
                    new AetherCoordinateResolver(repositorySystem, repositorySession,
                            project == null ? List.of() : project.getRemoteProjectRepositories()));
            for (PeerContract contract : contracts) {
                getLog().info("Peer '" + contract.name() + "': contract read ("
                        + contract.entities().size() + " entity file(s), " + contract.enums().size()
                        + " enum file(s))");
                contract.warnings().forEach(w -> getLog().warn(DiagnosticId.PEER_ENTITY_SCHEMA_SKEW.format(w)));
            }
            PeerPackages.requireDistinctSegments(contracts);
            return contracts;
        } catch (PeerContractException e) {
            throw new MojoFailureException(DiagnosticId.PEER_CONTRACT_REFUSED.format(e.getMessage()), e);
        }
    }

    /**
     * Puts the generated tree on the compile path.
     *
     * <p>Registered unconditionally (not gated on a generated-file count): the
     * committed generated tree from prior runs must be on the compile path even
     * when THIS run wrote nothing — no new metadata, a steady-state regen of
     * unchanged sources, or generation skipped outright. An absent or empty root
     * is harmless to Maven.
     */
    private void registerSourceRoots() {
        if (addCompileSourceRoot && project != null) {
            project.addCompileSourceRoot(outputDir.getAbsolutePath());
            getLog().debug("Registered compile source root: " + outputDir);
        }
    }

    /**
     * Puts the generated <em>test</em> tree on the test-compile path, for the same
     * reason {@link #registerSourceRoots()} does it for main sources.
     */
    private void registerTestSourceRoot() {
        if (addCompileSourceRoot && project != null) {
            project.addTestCompileSourceRoot(testOutputDir.getAbsolutePath());
            getLog().debug("Registered test compile source root: " + testOutputDir);
        }
    }

    /**
     * ADR-058 (generated tests). Runs after main emission and registers a <em>test</em> compile
     * source root — the same unconditional-registration reasoning as above: a committed
     * generated-test tree from a prior run must stay on the test-compile path even when this run
     * wrote nothing.
     */
    private void generateTests() throws MojoExecutionException, MojoFailureException {
        if (!generateTests) {
            return;
        }
        try {
            getLog().info("Generating tests for the generated surface: metadata="
                    + metadataDir + " → output=" + testOutputDir);
            testPipeline.runTests(metadataDir.toPath(), testOutputDir.toPath(), basePackage);
        } catch (EmptyMetadataException e) {
            throw new MojoFailureException(DiagnosticId.EMPTY_METADATA_REFUSED.format(e.getMessage()), e);
        } catch (EntityPackageLayoutException | SagaTriggerException e) {
            throw new MojoFailureException(e.getMessage(), e);
        } catch (IOException e) {
            throw new MojoExecutionException(DiagnosticId.TEST_GENERATION_FAILED.format(
                    "Test generation failed (testOutputDir=" + testOutputDir + "): " + e), e);
        }
        registerTestSourceRoot();
    }

    /**
     * Puts the generated integration-test tree on the test-compile path, for the reason
     * {@link #registerSourceRoots()} gives. Maven has one test compilation, so the integration
     * tests compile beside the unit tests; Failsafe tells them apart by name.
     */
    private void registerIntegrationTestSourceRoot() {
        if (addCompileSourceRoot && project != null) {
            project.addTestCompileSourceRoot(integrationTestOutputDir.getAbsolutePath());
            getLog().debug("Registered test compile source root: " + integrationTestOutputDir);
        }
    }

    /**
     * ADR-058 Amendment 1. Runs after the unit-test channel and registers its own test compile
     * source root, unconditionally for the reason {@link #generateTests()} gives — including when
     * the build is outside the channel's scope, which leaves a committed tree as it was. The pipeline
     * itself warns {@code EXT-GEN-3105} for such a build, so the warning reads the same from the CLI.
     */
    private void generateIntegrationTests() throws MojoExecutionException, MojoFailureException {
        if (!generateIntegrationTests) {
            return;
        }
        try {
            getLog().info("Generating integration tests for the generated application: metadata="
                    + metadataDir + " → output=" + integrationTestOutputDir);
            integrationTestPipeline.runIntegrationTests(
                    metadataDir.toPath(), integrationTestOutputDir.toPath(), basePackage);
        } catch (EntityPackageLayoutException | SagaTriggerException e) {
            throw new MojoFailureException(e.getMessage(), e);
        } catch (IOException e) {
            throw new MojoExecutionException(DiagnosticId.INTEGRATION_TEST_GENERATION_FAILED.format(
                    "Integration-test generation failed (integrationTestOutputDir=" + integrationTestOutputDir
                            + "): " + e), e);
        }
        registerIntegrationTestSourceRoot();
    }

    /**
     * Warns, with {@code EXT-PLUG-2004}, for each artefact the emitted code needs that this
     * module's collected dependencies do not put on its classpath: what it imports, on the classpath
     * that compiles it, and the database driver the generated integration tests load at test runtime.
     *
     * <p>Runs only where this module compiles the generated tree, which is what registering it as
     * a source root means: with {@code exeris.addCompileSourceRoot=false} another module compiles
     * it, against a classpath this goal cannot see.
     */
    private void checkCompileClasspath() throws MojoExecutionException {
        if (!addCompileSourceRoot || project == null) {
            return;
        }
        List<Requirement> required;
        try {
            required = importRequirements.required(metadataDir.toPath(), generateTests, generateIntegrationTests);
        } catch (IOException e) {
            throw new MojoExecutionException(DiagnosticId.GENERATION_FAILED.format(
                    "Could not read metadata to check the compile classpath (metadataDir="
                            + metadataDir + "): " + e), e);
        }
        if (required.isEmpty()) {
            return;
        }
        Set<String> onMain = new HashSet<>();
        Set<String> onTest = new HashSet<>();
        for (Artifact artifact : project.getArtifacts()) {
            String scope = artifact.getScope() == null ? Artifact.SCOPE_COMPILE : artifact.getScope();
            String coordinate = artifact.getGroupId() + ":" + artifact.getArtifactId();
            if (MAIN_SCOPES.contains(scope)) {
                onMain.add(coordinate);
            }
            if (TEST_SCOPES.contains(scope)) {
                onTest.add(coordinate);
            }
        }
        List<Requirement> missingMain = new ArrayList<>();
        List<Requirement> missingTest = new ArrayList<>();
        for (Requirement requirement : required) {
            if (requirement.classpath() == Classpath.MAIN && !onMain.contains(requirement.coordinate())) {
                missingMain.add(requirement);
            } else if (requirement.classpath() == Classpath.TEST
                    && !onTest.contains(requirement.coordinate())) {
                missingTest.add(requirement);
            }
        }
        if (!missingMain.isEmpty()) {
            getLog().warn(DiagnosticId.GENERATED_IMPORT_NOT_ON_CLASSPATH.format(describe(missingMain,
                    "main sources import", "compile", "javac will fail on a missing package", "imported by",
                    "Declare each at compile scope, or depend on " + STARTER + " (type pom), which "
                            + "declares every artefact the generated main sources import. A "
                            + "dependency at runtime or test scope does not reach the compile "
                            + "classpath, even through a driver that depends on it.")));
        }
        if (!missingTest.isEmpty()) {
            getLog().warn(DiagnosticId.GENERATED_IMPORT_NOT_ON_CLASSPATH.format(describe(missingTest,
                    "tests need", "test",
                    "javac will fail on a missing package, or the integration tests on a missing driver",
                    "needed by",
                    "Declare each at test scope; " + STARTER + " declares no test library "
                            + "(ADR-058), and exeris-app-bom manages the H2 and Testcontainers versions.")));
        }
        if (missingMain.isEmpty() && missingTest.isEmpty()) {
            getLog().info("Classpath carries all " + required.size()
                    + " artefact(s) the generated code imports");
        }
    }

    /** Names the jar, not the package: the package is what {@code javac} will say next. */
    private static String describe(List<Requirement> missing, String treeAndVerb, String classpath,
                                   String consequence, String itemVerb, String remedy) {
        StringBuilder message = new StringBuilder()
                .append("The generated ").append(treeAndVerb).append(' ').append(missing.size())
                .append(" artefact(s) that are not on this module's ").append(classpath)
                .append(" classpath, so ").append(consequence).append(':')
                .append(System.lineSeparator());
        for (Requirement requirement : missing) {
            message.append("  - ").append(requirement.coordinate()).append(", ").append(itemVerb).append(' ')
                    .append(requirement.importedBy()).append(System.lineSeparator());
        }
        return message.append(remedy).toString();
    }

    /**
     * Whether this project's effective build binds the
     * {@code verify-capabilities} goal of <em>this</em> plugin at a phase that
     * runs <em>after</em> the {@code compile} phase in which the processor
     * refreshes {@code capability_*.json} — i.e. whether the fresh-input
     * hard-fail is genuinely guaranteed later in this build. An execution with
     * no explicit {@code <phase>} counts (the goal's default is
     * {@code process-classes}); an execution explicitly rebound earlier than
     * {@code process-classes}, to {@code none}, or to an unknown phase does not.
     * Conservative on any missing collaborator: no detectable gate → strict
     * validation.
     */
    boolean verifyCapabilitiesBound() {
        if (project == null || pluginDescriptor == null) {
            return false;
        }
        for (Plugin plugin : project.getBuildPlugins()) {
            if (!pluginDescriptor.getGroupId().equals(plugin.getGroupId())
                    || !pluginDescriptor.getArtifactId().equals(plugin.getArtifactId())) {
                continue;
            }
            for (PluginExecution execution : plugin.getExecutions()) {
                if (!execution.getGoals().contains(VerifyCapabilitiesMojo.GOAL)) {
                    continue;
                }
                String phase = execution.getPhase();
                if (phase == null || PHASES_AFTER_COMPILE.contains(phase)) {
                    return true;
                }
            }
        }
        return false;
    }
}
