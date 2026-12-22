package eu.exeris.tooling.codegen.java;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.EnumMetadata;
import eu.exeris.tooling.codegen.core.DomainMetadataDefaults;
import eu.exeris.tooling.codegen.core.LoadedDomains;
import eu.exeris.tooling.codegen.core.OutputWriter;
import eu.exeris.tooling.codegen.core.capability.CapTierWall;
import eu.exeris.tooling.codegen.core.capability.CapTierWallException;
import eu.exeris.tooling.codegen.core.capability.CapabilityGraph;
import eu.exeris.tooling.codegen.core.capability.CapabilityGraphException;
import eu.exeris.tooling.codegen.core.capability.CapabilityModuleDescriptor;
import eu.exeris.tooling.codegen.core.capability.CompositionStamp;
import eu.exeris.tooling.codegen.core.capability.KernelTypeCatalog;
import eu.exeris.tooling.codegen.core.contract.ContractLayout;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.driver.RequiredDrivers;
import eu.exeris.tooling.codegen.core.driver.RuntimeDriverCheck;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.core.generator.GeneratorRegistry;
import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator;
import eu.exeris.tooling.codegen.java.kernel.EventsContract;
import eu.exeris.tooling.codegen.java.kernel.KernelApplicationGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelApplicationTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelCrudIntegrationTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelGeneratorStrategy;
import eu.exeris.tooling.codegen.java.kernel.KernelHandlerTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelIntegrationScope;
import eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelPeerClientGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelPeerEventSubscriberGenerator;
import eu.exeris.tooling.codegen.java.kernel.PeerEventCollisions;
import eu.exeris.tooling.codegen.java.kernel.PeerSubscriberComponent;
import eu.exeris.tooling.codegen.java.kernel.KernelPeerTypeGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelRepositoryGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelRepositoryTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelRoutePolicyIntegrationTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelRowLevelSecurityIntegrationTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelTenantIsolationIntegrationTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelSagaTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.SagaTriggers;
import eu.exeris.tooling.codegen.java.kernel.KernelServiceTestGenerator;
import eu.exeris.tooling.codegen.java.kernel.RequiredCompileArtifacts;
import eu.exeris.tooling.codegen.java.kernel.KernelTestSupportGenerator;
import eu.exeris.tooling.codegen.java.support.DomainPackages;
import eu.exeris.tooling.codegen.java.support.EnumTypes;
import eu.exeris.tooling.codegen.java.support.PeerModel;
import eu.exeris.tooling.codegen.java.support.PeerPackages;
import eu.exeris.tooling.diagnostics.DiagnosticId;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The actual code-generation pipeline — metadata loading, per-entity
 * generator dispatch, and application-bootstrap emission. Separated from
 * {@link CodegenMain} so the work is exercisable from unit tests without
 * going through {@code System.exit} / argument parsing / stderr.
 *
 * <p>Constructor takes its collaborators explicitly so tests can swap the
 * generator set or the {@link ObjectMapper}. Production callers should use
 * {@link #createDefault()}.
 *
 * @since 0.1
 */
public final class CodegenPipeline {

    /**
     * Output-root file name of the capability manifest ({@code cap-manifest.json}) —
     * emitted by {@link #run}, preserved (not re-emitted) on the T18(a) deferred
     * capability-failure path. Package-private for test visibility.
     */
    static final String CAP_MANIFEST = ContractLayout.MANIFEST;

    /**
     * The order every run sees the domains in: by fully-qualified entity name. Project-wide
     * artefacts ({@code RuntimeComponents}, {@code RuntimeLifecycle}) list the entities in this
     * order, so it comes from the metadata rather than from the directory listing, whose order
     * differs between filesystems.
     */
    static final Comparator<DomainMetadata> DOMAIN_ORDER =
            Comparator.comparing(CodegenPipeline::qualifiedName);

    private static final Logger LOG = System.getLogger(CodegenPipeline.class.getName());

    /** Orders directory entries by file name, so each file is read in the same order everywhere. */
    private static final Comparator<Path> FILE_NAME_ORDER =
            Comparator.comparing(p -> p.getFileName().toString());

    private final GeneratorRegistry registry;
    private final KernelApplicationGenerator applicationGenerator;
    private final ObjectMapper mapper;

    /**
     * What the build's compile classpath says about kernel SPI types, for the capability graph.
     * Set once by the caller that owns a classpath; without one every kernel requirement is
     * reported as unverified. Not constructor-injected for the same reason as the generators below.
     */
    private final AtomicReference<KernelTypeCatalog> kernelTypes =
            new AtomicReference<>(KernelTypeCatalog.UNAVAILABLE);

    // T2/ADR-058. Not constructor-injected: the public constructor is the seam tests use to swap
    // the registry or the mapper, and widening it for two stateless emitters that the test channel
    // alone drives would break every existing caller for no substitution anyone needs.
    private final KernelTestSupportGenerator testSupportGenerator = new KernelTestSupportGenerator();
    private final KernelHandlerTestGenerator handlerTestGenerator = new KernelHandlerTestGenerator();
    private final KernelServiceTestGenerator serviceTestGenerator = new KernelServiceTestGenerator();
    private final KernelRepositoryTestGenerator repositoryTestGenerator = new KernelRepositoryTestGenerator();
    private final KernelSagaTestGenerator sagaTestGenerator = new KernelSagaTestGenerator();
    private final KernelApplicationTestGenerator applicationTestGenerator = new KernelApplicationTestGenerator();
    private final KernelIntegrationSupportGenerator integrationSupportGenerator =
            new KernelIntegrationSupportGenerator();
    private final KernelCrudIntegrationTestGenerator crudIntegrationTestGenerator =
            new KernelCrudIntegrationTestGenerator();
    private final KernelRoutePolicyIntegrationTestGenerator routePolicyIntegrationTestGenerator =
            new KernelRoutePolicyIntegrationTestGenerator();
    private final KernelTenantIsolationIntegrationTestGenerator tenantIsolationIntegrationTestGenerator =
            new KernelTenantIsolationIntegrationTestGenerator();
    private final KernelRowLevelSecurityIntegrationTestGenerator rowLevelSecurityIntegrationTestGenerator =
            new KernelRowLevelSecurityIntegrationTestGenerator();
    private final KernelPeerTypeGenerator peerTypeGenerator = new KernelPeerTypeGenerator();
    private final KernelPeerClientGenerator peerClientGenerator = new KernelPeerClientGenerator();
    private final KernelPeerEventSubscriberGenerator peerSubscriberGenerator =
            new KernelPeerEventSubscriberGenerator();

    /**
     * The outcome of {@link #runIntegrationTests}: how many files it wrote, or why it wrote none.
     *
     * @param filesWritten   the number of files written; {@code 0} when withheld or when there is no
     *                       domain metadata
     * @param withheldReason why the build is outside what the integration tests boot, or
     *                       {@code null} when they were written or there was nothing to write
     * @since 0.11
     */
    public record IntegrationTestRun(int filesWritten, String withheldReason) {

        /**
         * Reports whether the channel was withheld from this build.
         *
         * @return {@code true} when {@link #withheldReason()} is set
         */
        public boolean withheld() {
            return withheldReason != null;
        }
    }

    /**
     * Creates a pipeline over the given generators and metadata reader.
     *
     * @param registry             the per-entity generators to dispatch to
     * @param applicationGenerator the generator of the application-bootstrap artefacts
     * @param mapper               the JSON mapper that reads processor-emitted metadata
     * @throws NullPointerException if any argument is {@code null}
     */
    public CodegenPipeline(GeneratorRegistry registry,
                           KernelApplicationGenerator applicationGenerator,
                           ObjectMapper mapper) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.applicationGenerator = Objects.requireNonNull(applicationGenerator, "applicationGenerator");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /**
     * Gives the capability graph the compile classpath of the module being built, so a
     * {@code @Requires} on a kernel SPI type is checked against the pinned kernel. The classpath is
     * read when the first kernel requirement is resolved, by class-file presence; no class is loaded.
     *
     * @param classpath supplies the classpath entries, jars and class directories
     * @return this pipeline
     * @since 0.12
     */
    public CodegenPipeline kernelClasspath(Supplier<List<Path>> classpath) {
        this.kernelTypes.set(KernelTypeCatalog.ofClasspath(classpath));
        return this;
    }

    /**
     * Gives the capability graph the compile classpath of the module being built, together with the
     * artefacts that could not be resolved. An incomplete classpath never refuses a kernel
     * requirement: one not found on the resolved entries is reported as unverified.
     *
     * @param resolution supplies the classpath; read when the first kernel requirement is resolved
     * @return this pipeline
     * @since 0.12
     */
    public CodegenPipeline kernelResolution(Supplier<KernelTypeCatalog.Classpath> resolution) {
        this.kernelTypes.set(KernelTypeCatalog.ofResolution(resolution));
        return this;
    }

    /**
     * Default wiring: the Kernel SPI-aligned strategy + the bootstrap
     * generator + a Jackson mapper configured to tolerate forward-compatible
     * metadata fields and the {@code java.time} module.
     *
     * @return a pipeline with the default kernel generator roster
     */
    public static CodegenPipeline createDefault() {
        return new CodegenPipeline(
                new KernelGeneratorStrategy().getRegistry(),
                new KernelApplicationGenerator(),
                defaultMapper()
        );
    }

    /**
     * Runs the pipeline. Returns the number of files written.
     *
     * <p>An empty or non-existent {@code metadataDir}, or a directory that
     * contains no usable domain JSON, is not an error — the pipeline logs a
     * warning and returns {@code 0}. Anything actually unable-to-read
     * surfaces as {@link IOException}.
     *
     * @param metadataDir         directory holding processor-emitted JSON
     * @param outputDir           target for generated sources (created if absent)
     * @param explicitBasePackage caller-supplied base package, or {@code null}
     *                            to auto-detect it from the first domain in qualified-name order
     * @return the number of files written
     * @throws IOException if metadata or output cannot be read/written
     * @throws eu.exeris.tooling.codegen.core.capability.CapabilityGraphException
     *         (unchecked) if the capability graph cannot be resolved — an
     *         unsatisfied non-optional {@code @Requires}, version mismatch, or
     *         dependency cycle. Callers that wrap {@code run} should catch it
     *         alongside {@link IOException}.
     */
    public int run(Path metadataDir, Path outputDir, String explicitBasePackage) throws IOException {
        // Backward-compatible entry: the T18 masked-compile-failure guard is ON
        // (allowEmpty=false) — empty metadata never silently wipes a committed tree.
        return run(metadataDir, outputDir, explicitBasePackage, false);
    }

    /**
     * Runs the pipeline with strict capability validation — a capability-graph
     * failure aborts the run. See the five-argument
     * {@link #run(Path, Path, String, boolean, boolean)} for the full contract
     * and the T18(a) deferred alternative.
     *
     * @param metadataDir         directory holding processor-emitted JSON
     * @param outputDir           target for generated sources (created if absent)
     * @param explicitBasePackage caller-supplied base package, or {@code null}
     *                            to auto-detect from the first domain
     * @param allowEmpty          when {@code true}, a run that loads zero
     *                            {@code @ExerisDomain} entities may prune a
     *                            previously-generated tree
     * @return the number of files written
     * @throws IOException if metadata or output cannot be read/written
     * @since 0.6
     */
    public int run(Path metadataDir, Path outputDir, String explicitBasePackage, boolean allowEmpty)
            throws IOException {
        return run(metadataDir, outputDir, explicitBasePackage, allowEmpty, false);
    }

    /**
     * Runs the pipeline (primary implementation). Returns the number of files written.
     *
     * <p>An empty or non-existent {@code metadataDir}, or a directory that
     * contains no usable domain JSON, is not an error — the pipeline logs a
     * warning and returns {@code 0}. Anything actually unable-to-read surfaces
     * as {@link IOException}.
     *
     * @param metadataDir         directory holding processor-emitted JSON
     * @param outputDir           target for generated sources (created if absent)
     * @param explicitBasePackage caller-supplied base package, or {@code null}
     *                            to auto-detect it from the first domain in qualified-name order
     * @param allowEmpty          when {@code true}, a run that loads zero
     *                            {@code @ExerisDomain} entities is permitted to
     *                            prune a previously-generated tree — the explicit
     *                            "I removed every entity" teardown. Default
     *                            ({@code false}) refuses that prune (T18), since
     *                            empty metadata is almost always a masked compile
     *                            failure.
     * @param deferCapabilityFailure when {@code true}, a capability-graph failure
     *                            does not abort the run: it degrades to a WARNING,
     *                            the previous {@code cap-manifest.json} (if owned)
     *                            is preserved, and generation continues (T18(a)).
     *                            Only sound when the caller guarantees an
     *                            authoritative re-validation against fresh
     *                            metadata later in the same build — see
     *                            {@link #validateCapabilities(Path)}. Default
     *                            ({@code false}) keeps the fail-fast abort.
     * @return the number of files written
     * @throws IOException if metadata or output cannot be read/written
     * @throws EmptyMetadataException if {@code allowEmpty} is {@code false} and the
     *         run loads zero domains while a previous run owns a committed tree the
     *         prune would delete (T18 guard)
     * @throws eu.exeris.tooling.codegen.core.capability.CapabilityGraphException
     *         (unchecked) if {@code deferCapabilityFailure} is {@code false} and the
     *         capability graph cannot be resolved — an unsatisfied non-optional
     *         {@code @Requires}, version mismatch, or dependency cycle. Callers
     *         that wrap {@code run} should catch it alongside {@link IOException}.
     * @throws eu.exeris.tooling.codegen.java.kernel.UnpersistableFieldTypeException
     *         (unchecked, {@code EXT-GEN-3003}) if an entity has a field whose type the generated
     *         repository cannot store and read back; nothing is written
     * @throws eu.exeris.tooling.codegen.java.kernel.EntityPackageLayoutException
     *         (unchecked, {@code EXT-PROC-1033}) if an entity's package does not end in
     *         {@code .domain}; nothing is written
     * @since 0.6
     */
    public int run(Path metadataDir, Path outputDir, String explicitBasePackage, boolean allowEmpty,
                   boolean deferCapabilityFailure) throws IOException {
        return run(metadataDir, outputDir, explicitBasePackage, allowEmpty, deferCapabilityFailure, List.of());
    }

    /**
     * Runs the pipeline for a build that declares peers: everything {@link #run(Path, Path, String,
     * boolean, boolean)} writes, and in the generated tree the peer types and peer clients of each
     * peer's contract, in {@code <basePackage>.peers.<segment>} (ADR-048 Amendment 3, section 14).
     * With no peers the run is the same run, byte for byte.
     *
     * <p>The peers are written only when the build has an {@code @ExerisDomain} entity or a standalone
     * saga, since the base package of the build is what places them. The segments of the peers are checked, and
     * the contracts bound, before the first file is written.
     *
     * @param metadataDir            directory holding processor-emitted JSON
     * @param outputDir              target for generated sources (created if absent)
     * @param explicitBasePackage    caller-supplied base package, or {@code null} to auto-detect it
     * @param allowEmpty             see {@link #run(Path, Path, String, boolean, boolean)}
     * @param deferCapabilityFailure see {@link #run(Path, Path, String, boolean, boolean)}
     * @param peers                  the contracts of the declared peers; empty writes nothing for peers
     * @return the number of files written
     * @throws IOException if metadata or output cannot be read/written
     * @throws eu.exeris.tooling.codegen.core.contract.PeerContractException
     *         (unchecked, {@code EXT-PLUG-2006}) if a peer's package segment is refused, two peers
     *         share a segment, or a peer's types cannot be written from its contract; nothing is written
     * @since 0.12
     */
    public int run(Path metadataDir, Path outputDir, String explicitBasePackage, boolean allowEmpty,
                   boolean deferCapabilityFailure, List<PeerContract> peers) throws IOException {
        Objects.requireNonNull(peers, "peers");
        PeerPackages.requireDistinctSegments(peers);
        List<PeerModel> peerModels = peers.stream().map(PeerModel::of).toList();
        Objects.requireNonNull(metadataDir, "metadataDir");
        Objects.requireNonNull(outputDir, "outputDir");

        LOG.log(Level.INFO, "metadata-dir=" + metadataDir);
        LOG.log(Level.INFO, "output-dir=" + outputDir);
        LOG.log(Level.INFO, "target=Exeris Kernel");
        LOG.log(Level.INFO, "base-package=" + (explicitBasePackage != null ? explicitBasePackage : "(auto-detect)"));

        LoadedDomains loaded = loadDomains(metadataDir);
        List<DomainMetadata> domains = loaded.entities();
        List<DomainMetadata> standaloneSagas = loaded.standaloneSagas();
        List<CapabilityModuleDescriptor> capabilities = loadCapabilities(metadataDir);

        if (loaded.isEmpty() && capabilities.isEmpty()) {
            LOG.log(Level.WARNING, DiagnosticId.NO_METADATA_FOUND.format(
                    "No domain or capability metadata found in " + metadataDir
                            + " — make sure @ExerisDomain / @CapabilityModule-annotated classes are compiled first"));
            // T18: empty metadata is overwhelmingly a masked compile failure, not
            // an intentional teardown. If a *previous* run owns a committed tree,
            // pruning here would silently wipe it (recoverable only via git
            // restore). Refuse unless the caller explicitly opts into the
            // "I removed every @ExerisDomain" teardown. A directory with no prior
            // manifest is left untouched (nothing was ever generated here).
            OutputWriter emptyWriter = new OutputWriter(outputDir);
            int wouldOrphan = emptyWriter.countOrphans();
            if (wouldOrphan == 0) {
                return 0;
            }
            if (!allowEmpty) {
                throw new EmptyMetadataException(wouldOrphan, metadataDir, outputDir);
            }
            int pruned = emptyWriter.pruneOrphansAndWriteManifest();
            if (pruned > 0) {
                LOG.log(Level.INFO, "Pruned " + pruned + " orphaned generated file(s) (allowEmpty)");
            }
            return 0;
        }

        // Refused before the first write, so a refused run leaves the generated tree as it was.
        KernelApplicationGenerator.requireDomainPackages(domains);
        KernelRepositoryGenerator.requirePersistableFields(domains);
        SagaTriggers.require(loaded.all());
        PeerEventCollisions.require(domains, peers);

        Files.createDirectories(outputDir);
        OutputWriter writer = new OutputWriter(outputDir);
        int filesGenerated = 0;

        if (!loaded.isEmpty()) {
            LOG.log(Level.INFO, "Found " + domains.size() + " domain(s)"
                    + (standaloneSagas.isEmpty()
                            ? "" : " and " + standaloneSagas.size() + " standalone saga(s)"));
            for (DomainMetadata domain : loaded.all()) {
                int fieldCount = domain.fields() != null ? domain.fields().size() : 0;
                LOG.log(Level.DEBUG, () -> "domain=" + domain.entityName()
                        + " path=" + domain.effectivePath()
                        + " package=" + domain.packageName()
                        + " fields=" + fieldCount);
            }

            String basePackage = explicitBasePackage;
            if (basePackage == null) {
                basePackage = autoDetectBasePackage(domains, standaloneSagas);
                LOG.log(Level.INFO, "Auto-detected base-package=" + basePackage);
                SortedSet<String> packages = entityBasePackages(domains);
                if (packages.size() > 1) {
                    LOG.log(Level.WARNING, DiagnosticId.BASE_PACKAGE_INFERRED.format(
                            "No base package given and the entities span " + packages.size()
                                    + " packages " + packages + "; Application, RuntimeComponents, "
                                    + "RuntimeLifecycle, GeneratedRoutePolicy, ApplicationRoutePolicyTest, "
                                    + "GeneratedRoutePolicyIT and the testsupport package are emitted in "
                                    + basePackage + ", and the peer packages under " + basePackage
                                    + ".peers"
                                    + " (set exeris.basePackage to choose the package)"));
                }
            }

            // Refused before the first write, with the other peer checks.
            List<PeerSubscriberComponent> peerSubscribers =
                    PeerSubscriberComponent.of(peerModels, basePackage, domains);

            LOG.log(Level.INFO, "Generating per-entity code");
            List<KernelArtifactGenerator> generators = registry.getGenerators();
            for (DomainMetadata domain : domains) {
                LOG.log(Level.DEBUG, () -> "generating entity=" + domain.entityName());
                for (KernelArtifactGenerator generator : generators) {
                    // generateMultiple(...) emits N files where the driver is a
                    // metadata collection (e.g. one stream handler per
                    // @Action(streaming); ADR-044 Slice 2); its default wraps the
                    // single generate(...) result for every other generator.
                    for (GeneratedFile file : generator.generateMultiple(domain, domains)) {
                        if (file != null) {
                            writeFile(writer, file);
                            LOG.log(Level.DEBUG, () -> "wrote " + file.className()
                                    + " (" + generator.artifactType() + ")");
                            filesGenerated++;
                        }
                    }
                }
            }
            // A standalone saga is not an entity: only the generator of its flow runs for it.
            for (DomainMetadata saga : standaloneSagas) {
                LOG.log(Level.DEBUG, () -> "generating standalone saga=" + saga.entityName());
                for (KernelArtifactGenerator generator : generators) {
                    if (generator.artifactType() != KernelArtifactGenerator.ArtifactType.SAGA) {
                        continue;
                    }
                    for (GeneratedFile file : generator.generateMultiple(saga, domains)) {
                        if (file != null) {
                            writeFile(writer, file);
                            filesGenerated++;
                        }
                    }
                }
            }

            for (PeerModel peer : peerModels) {
                String peerPackage = PeerPackages.packageName(basePackage, peer.peer());
                List<GeneratedFile> peerFiles = new ArrayList<>(peerTypeGenerator.generate(peer, peerPackage));
                peerFiles.addAll(peerClientGenerator.generate(peer, peerPackage));
                peerFiles.addAll(peerSubscriberGenerator.generate(peer, peerPackage));
                for (GeneratedFile file : peerFiles) {
                    writeFile(writer, file);
                    filesGenerated++;
                }
                LOG.log(Level.INFO, "Peer '" + peer.peer() + "': " + peerFiles.size() + " file(s) in "
                        + peerPackage);
            }

            // A build that carries capability metadata gets the boot-conductor call
            // site emitted into Application (ADR-024's 2026-07-21 amendment). Driven by the
            // metadata this run loaded, not by the manifest on disk — the manifest is
            // written further down (and on the deferred-failure path may be a preserved
            // older one), so reading it here would make emission depend on the previous
            // build's output.
            boolean composed = !capabilities.isEmpty();
            LOG.log(Level.INFO, "Generating application bootstrap"
                    + (composed ? " (with the " + capabilities.size() + "-cap boot conductor)" : ""));
            for (GeneratedFile file
                    : applicationGenerator.generateAll(domains, standaloneSagas, peerSubscribers, basePackage,
                            composed)) {
                writeFile(writer, file);
                LOG.log(Level.DEBUG, () -> "wrote " + file.className()
                        + " (" + applicationGenerator.artifactType() + ")");
                filesGenerated++;
            }

            // T9: one trailing Flyway migration adding every cross-table FOREIGN
            // KEY constraint, app-wide so each relationship's target table can be
            // resolved (and external targets skipped). Pinned above every
            // CREATE TABLE migration so the referenced tables already exist.
            // null when the project has no in-scope MANY_TO_ONE relationship.
            GeneratedFile foreignKeys = applicationGenerator.generateForeignKeys(domains);
            if (foreignKeys != null) {
                writeFile(writer, foreignKeys);
                LOG.log(Level.DEBUG, () -> "wrote " + foreignKeys.className()
                        + " (" + foreignKeys.artifactType() + ")");
                filesGenerated++;
            }
        }

        if (!capabilities.isEmpty()) {
            filesGenerated += emitCapabilityManifest(capabilities, writer, deferCapabilityFailure);
        }

        // T18: even with capability metadata present, zero @ExerisDomain entities
        // while a prior run owns domain-derived files is the masked-compile-failure
        // signature — the prune below would wipe that committed tree. Refuse unless
        // the teardown is explicit. (Domains present → a normal prune is correct.)
        if (loaded.isEmpty() && !allowEmpty) {
            int wouldOrphan = writer.countOrphans();
            if (wouldOrphan > 0) {
                throw new EmptyMetadataException(wouldOrphan, metadataDir, outputDir);
            }
        }

        // T13: generation owns its output tree — delete files a previous run
        // emitted that this run no longer produces (e.g. a removed/re-homed
        // entity), then persist the manifest of this run's files.
        int pruned = writer.pruneOrphansAndWriteManifest();
        if (pruned > 0) {
            LOG.log(Level.INFO, "Pruned " + pruned + " orphaned generated file(s)");
        }

        LOG.log(Level.INFO, "Code generation complete: files=" + filesGenerated
                + " pruned=" + pruned + " output=" + outputDir);
        return filesGenerated;
    }

    /**
     * Loads the domain metadata in {@code metadataDir} the way every run reads it: each
     * {@code enum_*.json} and {@code capability_*.json} sibling is skipped, and each field's
     * {@code enumType} is set to the qualified name of the emitted enum it resolves to under
     * {@link EnumTypes#resolve}, or cleared when it resolves to none. The processor writes the enums
     * beside the entities and no {@code enumType}; the TypeScript emitter reads the same two inputs
     * by the same rule, so the Java and TypeScript emitters agree on which fields are enums.
     *
     * <p>A domain with no {@code restApi} key reads as {@code restApi = true}, the annotation's
     * default, whatever the record's primitive component would bind an absent key to.
     *
     * <p>A field with no {@code inCreate} or {@code inUpdate} key reads as
     * {@link DomainMetadataDefaults#ABSENT_LIFECYCLE_FLAG} and is left out of that body, as
     * {@link eu.exeris.tooling.codegen.core.MetadataLoader} reads it.
     *
     * <p>The entities are returned in {@link #DOMAIN_ORDER}, whatever order the directory lists
     * the files in, followed by the standalone sagas in the same order (see {@link #loadDomains}).
     *
     * @param metadataDir directory holding processor-emitted JSON
     * @return the entities, then the standalone sagas, each sorted by fully-qualified name; empty
     *         when the directory does not exist
     * @throws IOException if the metadata cannot be read
     */
    public List<DomainMetadata> loadMetadata(Path metadataDir) throws IOException {
        return loadDomains(metadataDir).all();
    }

    /**
     * Loads the domain metadata as {@link #loadMetadata} reads it, split into the entities and the
     * standalone sagas. A file is a standalone saga when its tree carries
     * {@code "standaloneSaga": true}, which only the processor writes, for a {@code @Saga} type
     * with no {@code @ExerisDomain}; an absent key reads as {@code false}, so a file written by an
     * earlier processor is an entity. The key is read from the tree and travels
     * beside the bound record, which has no such component.
     *
     * @param metadataDir directory holding processor-emitted JSON
     * @return both lists, each sorted by fully-qualified name; empty when the directory does not
     *         exist
     * @throws IOException if the metadata cannot be read
     * @since 0.12
     */
    public LoadedDomains loadDomains(Path metadataDir) throws IOException {
        List<DomainMetadata> entities = new ArrayList<>();
        List<DomainMetadata> standaloneSagas = new ArrayList<>();

        if (!Files.exists(metadataDir)) {
            return new LoadedDomains(entities, standaloneSagas);
        }

        List<EnumMetadata> enums = EnumTypes.sorted(loadEnums(metadataDir));
        try (Stream<Path> files = Files.list(metadataDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> p.toString().endsWith(".json"))
                    .filter(p -> !p.getFileName().toString().startsWith("enum_"))
                    .filter(p -> !p.getFileName().toString().startsWith("capability_"))
                    .sorted(FILE_NAME_ORDER)
                    .toList();

            for (Path jsonFile : jsonFiles) {
                JsonNode tree = mapper.readTree(jsonFile.toFile());
                EnumTypes.resolveInto(tree, enums);
                DomainMetadataDefaults.applyAbsentKeyDefaults(tree);
                boolean standalone = DomainMetadataDefaults.isStandaloneSaga(tree);
                DomainMetadata metadata = mapper.treeToValue(tree, DomainMetadata.class);
                if (metadata.entityName() != null && !metadata.entityName().isBlank()) {
                    (standalone ? standaloneSagas : entities).add(metadata);
                }
            }
        }

        entities.sort(DOMAIN_ORDER);
        standaloneSagas.sort(DOMAIN_ORDER);
        return new LoadedDomains(entities, standaloneSagas);
    }

    /**
     * The package {@code Application}, {@code RuntimeComponents}, {@code RuntimeLifecycle} and
     * the generated {@code testsupport} package are emitted in when the caller names none.
     *
     * <p>It is the package of the first domain in {@link #DOMAIN_ORDER}, with its trailing
     * {@code .domain} removed (ADR-076). When every entity shares one package, that package is the
     * answer; when they span several, it is the package of the entity whose fully-qualified name
     * sorts first.
     * The answer never depends on the order of {@code domains} or of the directory listing.
     *
     * @param domains the loaded domains; must not be empty
     * @return the base package
     */
    static String autoDetectBasePackage(List<DomainMetadata> domains) {
        DomainMetadata first = domains.stream().min(DOMAIN_ORDER)
                .orElseThrow(() -> new IllegalArgumentException("no domains to detect a base package from"));
        return DomainPackages.basePackage(first);
    }

    /**
     * The base package of a build that may have standalone sagas: the entities' as
     * {@link #autoDetectBasePackage(List)} derives it, and when there is no entity, the package of
     * the first standalone saga in {@link #DOMAIN_ORDER} with its trailing {@code .domain}, if it
     * has one, removed.
     */
    static String autoDetectBasePackage(List<DomainMetadata> entities, List<DomainMetadata> standaloneSagas) {
        if (!entities.isEmpty()) {
            return autoDetectBasePackage(entities);
        }
        DomainMetadata first = standaloneSagas.stream().min(DOMAIN_ORDER)
                .orElseThrow(() -> new IllegalArgumentException("no domains to detect a base package from"));
        return DomainPackages.lenientBasePackage(first);
    }

    /** Each domain's package without its trailing {@code .domain}, sorted, without duplicates. */
    private static SortedSet<String> entityBasePackages(List<DomainMetadata> domains) {
        SortedSet<String> packages = new TreeSet<>();
        for (DomainMetadata domain : domains) {
            packages.add(DomainPackages.basePackage(domain));
        }
        return packages;
    }

    private static String qualifiedName(DomainMetadata domain) {
        String packageName = domain.packageName();
        return packageName == null || packageName.isEmpty()
                ? domain.entityName()
                : packageName + "." + domain.entityName();
    }

    private List<EnumMetadata> loadEnums(Path metadataDir) throws IOException {
        List<EnumMetadata> result = new ArrayList<>();
        try (Stream<Path> files = Files.list(metadataDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> p.toString().endsWith(".json"))
                    .filter(p -> p.getFileName().toString().startsWith("enum_"))
                    .sorted(FILE_NAME_ORDER)
                    .toList();
            for (Path jsonFile : jsonFiles) {
                result.add(mapper.readValue(jsonFile.toFile(), EnumMetadata.class));
            }
        }
        return result;
    }

    /**
     * Loads {@code capability_*.json} into capability descriptors. Capabilities are
     * app-wide (parallel to, never nested in, {@link DomainMetadata}); the load is
     * order-independent — {@link CapabilityGraph#build} sorts deterministically.
     */
    List<CapabilityModuleDescriptor> loadCapabilities(Path metadataDir) throws IOException {
        List<CapabilityModuleDescriptor> result = new ArrayList<>();

        if (!Files.exists(metadataDir)) {
            return result;
        }

        try (Stream<Path> files = Files.list(metadataDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> p.toString().endsWith(".json"))
                    .filter(p -> p.getFileName().toString().startsWith("capability_"))
                    .sorted(FILE_NAME_ORDER)
                    .toList();

            for (Path jsonFile : jsonFiles) {
                CapabilityModuleDescriptor descriptor =
                        mapper.readValue(jsonFile.toFile(), CapabilityModuleDescriptor.class);
                if (descriptor.qualifiedName() != null && !descriptor.qualifiedName().isBlank()) {
                    result.add(descriptor);
                }
            }
        }

        return result;
    }

    /**
     * Emits the generated tests for this project's generated code (T2, ADR-058) into a
     * <b>separate output root</b>, and returns how many files were written.
     *
     * <p>A separate entry point rather than a sixth parameter on {@link #run}, and a separate root
     * rather than a subtree of it, for the same reason: tests belong on the <em>test</em> compile
     * path. Emitting them under {@code src/main/generated} would compile them into the application
     * artefact and put JUnit on its runtime classpath. The test root gets its own
     * {@link OutputWriter} and therefore its own T13 manifest, so pruning a removed entity's test
     * is scoped to that tree and can never touch main sources.
     *
     * <p>Opt-in: nothing calls this unless the consumer asks for it
     * ({@code -Dexeris.tests=true}). What the emitted tests may import is a contract on the
     * consumer's build, since tooling emits no {@code pom.xml} — ADR-058 fixes it at
     * <b>JUnit 5 + AssertJ</b>, which is why the doubles are emitted rather than mocked.
     *
     * <p>Zero domains is a no-op that writes nothing and prunes nothing. That is deliberate: the
     * T18 reasoning applies here too — empty metadata is overwhelmingly a masked compile failure,
     * and pruning on it would delete a committed test tree. Tests are re-emitted by the next run
     * that does load domains.
     *
     * @param metadataDir         directory holding processor-emitted JSON
     * @param testOutputDir       target root for generated tests (created if absent); typically
     *                            {@code src/test/generated/java}
     * @param explicitBasePackage caller-supplied base package, or {@code null} to auto-detect it
     *                            as {@link #run} does (the shared {@code testsupport} package
     *                            hangs off it)
     * @return the number of test files written
     * @throws IOException if metadata or output cannot be read/written
     * @throws eu.exeris.tooling.codegen.java.kernel.EntityPackageLayoutException
     *         (unchecked, {@code EXT-PROC-1033}) if an entity's package does not end in
     *         {@code .domain}; nothing is written
     * @since 0.7
     */
    public int runTests(Path metadataDir, Path testOutputDir, String explicitBasePackage)
            throws IOException {
        Objects.requireNonNull(metadataDir, "metadataDir");
        Objects.requireNonNull(testOutputDir, "testOutputDir");

        LoadedDomains loaded = loadDomains(metadataDir);
        List<DomainMetadata> domains = loaded.entities();
        List<DomainMetadata> standaloneSagas = loaded.standaloneSagas();
        if (loaded.isEmpty()) {
            LOG.log(Level.INFO, "No domain metadata in " + metadataDir
                    + " — no tests to generate (existing generated tests left untouched)");
            return 0;
        }

        // Refused before the first write, as run(...) refuses it.
        KernelApplicationGenerator.requireDomainPackages(domains);
        SagaTriggers.require(loaded.all());

        String basePackage = explicitBasePackage;
        if (basePackage == null) {
            basePackage = autoDetectBasePackage(domains, standaloneSagas);
        }

        Files.createDirectories(testOutputDir);
        OutputWriter writer = new OutputWriter(testOutputDir);
        int filesGenerated = 0;

        // Project-wide first: the per-entity tests import their doubles from it.
        for (GeneratedFile support : testSupportGenerator.generateAll(basePackage, loaded.all())) {
            writeFile(writer, support);
            filesGenerated++;
        }
        // The application test serves the entities' routes; a build with none has nothing to test.
        if (!domains.isEmpty()) {
            writeFile(writer, applicationTestGenerator.generate(domains, basePackage));
            filesGenerated++;
        }

        for (DomainMetadata domain : domains) {
            // The handler test follows the handler: an entity with restApi = false has neither (ADR-112).
            if (domain.restApi()) {
                writeFile(writer, handlerTestGenerator.generate(domain, basePackage, domains));
                filesGenerated++;
            }
            writeFile(writer, serviceTestGenerator.generate(domain));
            writeFile(writer, repositoryTestGenerator.generate(domain, basePackage, domains));
            filesGenerated += 2;
            // Saga tests exist only where a saga does — same guard as the saga emitter itself.
            GeneratedFile sagaTest = sagaTestGenerator.generate(domain, basePackage, domains);
            if (sagaTest != null) {
                writeFile(writer, sagaTest);
                filesGenerated++;
            }
        }
        // A standalone saga has its flow's test and no entity test.
        for (DomainMetadata saga : standaloneSagas) {
            writeFile(writer, sagaTestGenerator.generate(saga, basePackage, domains));
            filesGenerated++;
        }

        int pruned = writer.pruneOrphansAndWriteManifest();
        if (pruned > 0) {
            LOG.log(Level.INFO, "Pruned " + pruned + " orphaned generated test file(s)");
        }
        LOG.log(Level.INFO, "Generated tests: files=" + filesGenerated
                + " pruned=" + pruned + " output=" + testOutputDir);
        return filesGenerated;
    }

    /**
     * Emits the generated integration tests (ADR-058 Amendment 1) into their own output root, and
     * reports how many files it wrote, or why it wrote none.
     *
     * <p>A separate entry point and a separate root for the reason {@link #runTests} has them, and
     * one more: the root has its own {@link OutputWriter} and manifest, so switching either test
     * channel on or off never prunes the other's tree.
     *
     * <p>The tests boot the generated application on an in-memory H2 database, or on PostgreSQL
     * when an entity is tenant-partitioned (ADR-058 Amendment 2), so they are emitted only for a
     * build {@link KernelIntegrationScope#withheldReason} accepts. For any other build nothing is
     * written and nothing is pruned, and the reason is logged as {@code EXT-GEN-3105} and returned.
     * Zero domains is a no-op, as in {@link #runTests}.
     *
     * @param metadataDir         directory holding processor-emitted JSON
     * @param itOutputDir         target root for the integration tests (created if absent);
     *                            typically {@code src/test/generated-it/java}
     * @param explicitBasePackage caller-supplied base package, or {@code null} to auto-detect it as
     *                            {@link #run} does
     * @return the files written, or the reason the channel was withheld
     * @throws IOException if metadata or output cannot be read/written
     * @throws eu.exeris.tooling.codegen.java.kernel.EntityPackageLayoutException
     *         (unchecked, {@code EXT-PROC-1033}) if an entity's package does not end in
     *         {@code .domain}; nothing is written
     * @since 0.11
     */
    public IntegrationTestRun runIntegrationTests(Path metadataDir, Path itOutputDir, String explicitBasePackage)
            throws IOException {
        Objects.requireNonNull(metadataDir, "metadataDir");
        Objects.requireNonNull(itOutputDir, "itOutputDir");

        List<DomainMetadata> domains = loadDomains(metadataDir).entities();
        if (domains.isEmpty()) {
            LOG.log(Level.INFO, "No entity metadata in " + metadataDir
                    + " — no integration tests to generate (existing ones left untouched)");
            return new IntegrationTestRun(0, null);
        }
        KernelApplicationGenerator.requireDomainPackages(domains);
        SagaTriggers.require(domains);

        boolean composed = !loadCapabilities(metadataDir).isEmpty();
        Optional<String> withheld = KernelIntegrationScope.withheldReason(domains, composed);
        if (withheld.isPresent()) {
            LOG.log(Level.WARNING, DiagnosticId.INTEGRATION_TESTS_WITHHELD.format(
                    "No integration tests generated: " + withheld.get() + ". " + itOutputDir
                            + " is left as it was."));
            return new IntegrationTestRun(0, withheld.get());
        }

        String basePackage = explicitBasePackage != null ? explicitBasePackage : autoDetectBasePackage(domains);
        Files.createDirectories(itOutputDir);
        OutputWriter writer = new OutputWriter(itOutputDir);
        int filesGenerated = 0;
        for (GeneratedFile support : integrationSupportGenerator.generateAll(domains, basePackage)) {
            writeFile(writer, support);
            filesGenerated++;
        }
        for (DomainMetadata domain : domains) {
            if (!domain.restApi()) {
                continue;
            }
            writeFile(writer, crudIntegrationTestGenerator.generate(domain, basePackage, domains));
            filesGenerated++;
            GeneratedFile isolation = tenantIsolationIntegrationTestGenerator.generate(domain, basePackage, domains);
            if (isolation != null) {
                writeFile(writer, isolation);
                filesGenerated++;
            }
        }
        GeneratedFile rowLevelSecurity = rowLevelSecurityIntegrationTestGenerator.generate(domains, basePackage);
        if (rowLevelSecurity != null) {
            writeFile(writer, rowLevelSecurity);
            filesGenerated++;
        }
        GeneratedFile routePolicy = routePolicyIntegrationTestGenerator.generate(domains, basePackage);
        if (routePolicy != null) {
            writeFile(writer, routePolicy);
            filesGenerated++;
        }

        int pruned = writer.pruneOrphansAndWriteManifest();
        if (pruned > 0) {
            LOG.log(Level.INFO, "Pruned " + pruned + " orphaned generated integration-test file(s)");
        }
        LOG.log(Level.INFO, "Generated integration tests: files=" + filesGenerated
                + " pruned=" + pruned + " output=" + itOutputDir);
        return new IntegrationTestRun(filesGenerated, null);
    }

    /**
     * T50 / ADR-078. Reports which kernel SPIs the emitted application needs a provider for and
     * has none registered on {@code runtimeClasspath}.
     *
     * <p>Sits here rather than in the mojo for the same reason
     * {@link #validateCapabilities(Path)} does: the metadata read is this pipeline's own input,
     * loaded through the one reader that knows which JSON files are domains and which are
     * {@code enum_} / {@code capability_} siblings. A caller that assembled its own loader would
     * be a second, drifting answer to that question.
     *
     * <p>A verdict over zero domains is {@link RuntimeDriverCheck.Result#vacuous() vacuous}, not
     * a pass: a build that emitted no application requires no driver to run one.
     *
     * @param metadataDir      directory holding processor-emitted JSON
     * @param runtimeClasspath the resolved runtime classpath elements
     * @return the verdict; never {@code null}
     * @throws IOException if the metadata cannot be read
     */
    public RuntimeDriverCheck.Result verifyRuntimeDrivers(Path metadataDir,
                                                          List<Path> runtimeClasspath)
            throws IOException {
        return verifyRuntimeDrivers(metadataDir, runtimeClasspath, List.of());
    }

    /**
     * Reports which kernel SPIs the emitted application needs a provider for when the build also
     * receives the events of declared peers, and has none registered on {@code runtimeClasspath}.
     * A peer event subscriber is built over the event engine, so a build with one requires the
     * event provider whether or not it declares an event of its own.
     *
     * @param metadataDir      directory holding processor-emitted JSON
     * @param runtimeClasspath the resolved runtime classpath elements
     * @param peers            the contracts of the declared peers, as {@code generate} reads them;
     *                         empty for a build that declares none
     * @return the verdict; never {@code null}
     * @throws IOException if the metadata cannot be read
     * @throws eu.exeris.tooling.codegen.core.contract.PeerContractException
     *         (unchecked, {@code EXT-PLUG-2006}) if a peer's contract cannot be bound
     * @since 0.12
     */
    public RuntimeDriverCheck.Result verifyRuntimeDrivers(Path metadataDir, List<Path> runtimeClasspath,
                                                          List<PeerContract> peers)
            throws IOException {
        Objects.requireNonNull(metadataDir, "metadataDir");
        Objects.requireNonNull(runtimeClasspath, "runtimeClasspath");
        Objects.requireNonNull(peers, "peers");
        LoadedDomains loaded = loadDomains(metadataDir);
        boolean receivesPeerEvents = peers.stream().map(PeerModel::of)
                .anyMatch(peer -> !peer.subscribers().isEmpty());
        Set<String> required = RequiredDrivers.forDomains(loaded.entities(), loaded.standaloneSagas(),
                receivesPeerEvents);
        if (required.isEmpty()) {
            LOG.log(Level.INFO, "No domain metadata in " + metadataDir
                    + " — no emitted application, so no runtime driver to require");
            return new RuntimeDriverCheck.Result(List.of(), List.of(), 0);
        }
        LOG.log(Level.INFO, "Checking " + required.size() + " required runtime driver SPI(s) against "
                + runtimeClasspath.size() + " classpath element(s)");
        return RuntimeDriverCheck.scan(runtimeClasspath, required);
    }

    /**
     * Returns the artefacts the code {@link #run} and {@link #runTests} emit from
     * {@code metadataDir} imports from outside the JDK, for a caller that holds a classpath to
     * check them against.
     *
     * <p>Reads the metadata through the same loaders {@link #run} does, for the reason
     * {@link #verifyRuntimeDrivers(Path, List)} gives.
     *
     * @param metadataDir    directory holding processor-emitted JSON
     * @param generatedTests whether the generated tests are emitted too, which adds their imports
     * @return main-source requirements first, then the generated tests'; empty when there is no
     *         domain metadata
     * @throws IOException if the metadata cannot be read
     * @since 0.10
     */
    public List<RequiredCompileArtifacts.Requirement> requiredCompileArtifacts(Path metadataDir,
                                                                             boolean generatedTests)
            throws IOException {
        return requiredCompileArtifacts(metadataDir, generatedTests, false);
    }

    /**
     * Returns the artefacts the code {@link #run}, {@link #runTests} and
     * {@link #runIntegrationTests} emit from {@code metadataDir} need from outside the JDK, as
     * {@link #requiredCompileArtifacts(Path, boolean)} does, with the integration tests' own when
     * they are emitted for this build.
     *
     * @param metadataDir      directory holding processor-emitted JSON
     * @param generatedTests   whether the generated tests are emitted too
     * @param integrationTests whether the generated integration tests are asked for; their needs are
     *                         added only when the build is one they are emitted for
     * @return main-source requirements first, then the tests', each listed once; empty when there
     *         is no domain metadata
     * @throws IOException if the metadata cannot be read
     * @since 0.11
     */
    public List<RequiredCompileArtifacts.Requirement> requiredCompileArtifacts(Path metadataDir,
                                                                             boolean generatedTests,
                                                                             boolean integrationTests)
            throws IOException {
        Objects.requireNonNull(metadataDir, "metadataDir");
        // A standalone saga's flow imports the same kernel artefacts an entity's code does, so the
        // main sources and the generated tests are counted over every domain; the integration
        // tests exist for entities only.
        LoadedDomains loaded = loadDomains(metadataDir);
        List<DomainMetadata> domains = loaded.all();
        boolean composed = !loadCapabilities(metadataDir).isEmpty();
        List<RequiredCompileArtifacts.Requirement> required =
                new ArrayList<>(RequiredCompileArtifacts.forMainSources(domains, composed));
        if (generatedTests) {
            required.addAll(RequiredCompileArtifacts.forGeneratedTests(domains));
        }
        domains = loaded.entities();
        if (integrationTests && !domains.isEmpty()
                && KernelIntegrationScope.withheldReason(domains, composed).isEmpty()) {
            for (RequiredCompileArtifacts.Requirement requirement
                    : RequiredCompileArtifacts.forGeneratedIntegrationTests(domains)) {
                if (required.stream().noneMatch(r -> r.coordinate().equals(requirement.coordinate()))) {
                    required.add(requirement);
                }
            }
        }
        return List.copyOf(required);
    }

    /**
     * Loads {@code capability_*.json} from {@code metadataDir} and resolves +
     * validates the capability graph <b>without writing anything</b> — the
     * authoritative T18(a) gate. Bound (via {@code exeris:verify-capabilities})
     * after the {@code compile} phase, it always sees the metadata the processor
     * emitted <em>this</em> build, so a failure here is a genuine graph problem,
     * never the stale-input deadlock the deferred generate-sources pass avoids.
     * No capability metadata is not an error — there is nothing to validate.
     *
     * @param metadataDir directory holding processor-emitted JSON
     * @return the number of capability modules validated ({@code 0} when there
     *         is no capability metadata)
     * @throws IOException if metadata cannot be read
     * @throws eu.exeris.tooling.codegen.core.capability.CapabilityGraphException
     *         (unchecked) on an unsatisfied non-optional {@code @Requires},
     *         version mismatch, or dependency cycle
     * @since 0.6
     */
    public int validateCapabilities(Path metadataDir) throws IOException {
        Objects.requireNonNull(metadataDir, "metadataDir");
        List<CapabilityModuleDescriptor> capabilities = loadCapabilities(metadataDir);
        if (capabilities.isEmpty()) {
            LOG.log(Level.INFO, "No capability metadata in " + metadataDir + " — nothing to validate");
            return 0;
        }
        LOG.log(Level.INFO, "Validating capability graph (" + capabilities.size() + " module(s))");
        // 1-arg build (UNVERSIONED) is deliberate: compositionVersion only feeds the
        // CompositionStamp computed AFTER validation succeeds — the throw path
        // (unsatisfied @Requires / version mismatch / cycle) is identical, and this
        // gate discards the graph without emitting a manifest.
        CapabilityGraph graph = CapabilityGraph.build(capabilities, CompositionStamp.UNVERSIONED, kernelTypes.get());
        reportGraph(graph);
        return capabilities.size();
    }

    /**
     * Enforces the cap-tier Wall over this module's <b>compiled</b> classes — ADR-024
     * validation predicate 4, realized per ADR-055. The companion to
     * {@link #validateCapabilities(Path)}: that method resolves predicates 1–3 from the
     * metadata, this one holds the import boundary against the bytecode.
     *
     * <p><b>Gated on the module actually being a cap.</b> The scan runs only when this
     * build emitted capability metadata. Without that gate the guard would fail every
     * ordinary generated application the moment it touched Spring — but an application is
     * a Tier 3 SKU consumer, not a Tier 2 cap, and the Wall was never its contract.
     *
     * <p>Reads bytecode rather than sources, per the founder ruling of 2026-07-29: a
     * source scan cannot see a forbidden type that arrives transitively when a dependency
     * changes. This is also why the check cannot live in the annotation processor — at
     * processing time no bytecode exists yet, and the processor is barred from loading the
     * user's classpath at all.
     *
     * @param classesDir  the module's compiled-output root ({@code target/classes}); a
     *                    missing directory is not an error
     * @param metadataDir directory holding processor-emitted {@code capability_*.json}
     * @return the number of capability modules whose classes were gated — {@code 0} when
     *         nothing was gated, i.e. either this module is not a cap or it is a cap with
     *         no compiled classes to scan. Both log which of the two happened; a caller
     *         that reports a verdict must not read {@code 0} as "clean"
     * @throws IOException if metadata cannot be read
     * @throws eu.exeris.tooling.codegen.core.capability.CapTierWallException (unchecked)
     *         when any class crosses a forbidden boundary
     * @since 0.7
     */
    public int verifyCapTierWall(Path classesDir, Path metadataDir) throws IOException {
        Objects.requireNonNull(classesDir, "classesDir");
        Objects.requireNonNull(metadataDir, "metadataDir");
        // In an exeris:verify-capabilities run this is the second read of the same
        // capability_*.json set (validateCapabilities did the first). Deliberate: each public
        // entry point stays self-contained and separately callable, and the files are one small
        // JSON per cap module. Should a composition ever grow enough for the double parse to
        // matter, the fix is an overload taking the already-loaded descriptors — not a cached
        // field, which would make the pipeline's freshness contract depend on call order.
        List<CapabilityModuleDescriptor> capabilities = loadCapabilities(metadataDir);
        if (capabilities.isEmpty()) {
            LOG.log(Level.INFO, "Not a capability module — cap-tier Wall not applicable");
            return 0;
        }
        Set<String> ownCapNames = CapTierWall.ownCapNames(capabilities);
        LOG.log(Level.INFO, "Enforcing cap-tier Wall over " + classesDir
                + (ownCapNames.isEmpty() ? "" : " (own cap(s): " + ownCapNames + ")"));
        CapTierWall.ScanResult result = CapTierWall.scan(classesDir, ownCapNames);
        if (result.classesScanned() == 0) {
            // A cap with nothing compiled under classesDir is UNVERIFIED, not clean — the two
            // are the same verdict seen from outside, so say which one this is. Inside the
            // normal Maven lifecycle `compile` always populates target/classes before
            // process-classes, which makes this overwhelmingly a relocated or mis-set
            // classesDir rather than a cap that legitimately has no code.
            // The same event VerifyCapabilitiesMojo reports through Maven's log, so the same
            // identifier: one event, one identifier, whichever layer prints it.
            LOG.log(Level.WARNING, DiagnosticId.CAP_TIER_WALL_SCANNED_NOTHING.format(
                    "Cap-tier Wall scanned nothing: no compiled classes under "
                            + classesDir + " for " + capabilities.size() + " capability module(s) — "
                            + "ADR-024 predicate 4 is unverified, not satisfied (check classesDir)"));
            return 0;
        }
        if (!result.violations().isEmpty()) {
            throw new CapTierWallException(result.violations());
        }
        LOG.log(Level.INFO, "Cap-tier Wall clean (" + capabilities.size() + " module(s), "
                + result.classesScanned() + " class(es))");
        return capabilities.size();
    }

    /**
     * Resolves + validates the capability graph (failing the build via
     * {@link eu.exeris.tooling.codegen.core.capability.CapabilityGraphException} on an
     * unsatisfied non-optional requirement, version mismatch, or cycle) and writes the
     * deterministic {@code cap-manifest.json} at the output root — the build-time,
     * platform-side capability registry (input for the mesh contract, T12).
     *
     * <p>Runs after domain emission, so a graph failure here leaves any domain files
     * from this run on disk with orphan-pruning un-run (the {@code @throws} aborts
     * before {@link OutputWriter#pruneOrphansAndWriteManifest()}). That is standard
     * fail-fast behaviour — the next successful build prunes correctly.
     *
     * <p>With {@code deferCapabilityFailure} the abort is replaced: the failure is
     * logged as a WARNING, the previous {@code cap-manifest.json} (when owned by a
     * prior run) is preserved so the trailing prune keeps it, and the run continues
     * — see the T18(a) contract on {@link #run(Path, Path, String, boolean, boolean)}.
     *
     * @return the number of files written ({@code 1}, or {@code 0} on the deferred
     *         failure path)
     */
    private int emitCapabilityManifest(List<CapabilityModuleDescriptor> capabilities,
                                       OutputWriter writer,
                                       boolean deferCapabilityFailure) throws IOException {
        LOG.log(Level.INFO, "Resolving capability graph (" + capabilities.size() + " module(s))");
        String compositionVersion = compositionVersion();
        CapabilityGraph graph;
        try {
            graph = CapabilityGraph.build(capabilities, compositionVersion, kernelTypes.get());
        } catch (CapabilityGraphException e) {
            if (!deferCapabilityFailure) {
                throw e;
            }
            // T18(a): at generate-sources the capability metadata on disk is by
            // construction LAST build's output — the processor only refreshes it
            // during the upcoming compile phase. Hard-failing here deadlocks the
            // build on its own stale input (the @Requires edit that fixes the
            // graph can never take effect). The caller signalled that the
            // authoritative gate (exeris:verify-capabilities, post-compile)
            // re-validates FRESH metadata this same build — so degrade to a
            // WARNING, keep the prior cap-manifest.json in place, and let that
            // gate deliver the fail-closed verdict.
            LOG.log(Level.WARNING, DiagnosticId.CAPABILITY_GRAPH_DEFERRED.format(
                    "Capability graph invalid on possibly-stale metadata — deferring "
                            + "to the post-compile verify-capabilities gate: " + e.getMessage()));
            if (writer.preserve(CAP_MANIFEST)) {
                LOG.log(Level.INFO, "Kept previous " + CAP_MANIFEST
                        + " (refreshed on the next successful generate)");
            }
            return 0;
        }
        reportGraph(graph);

        writer.writeResource(CAP_MANIFEST, serializeManifest(graph));
        LOG.log(Level.INFO, "Wrote " + CAP_MANIFEST + " (init order: " + graph.initOrder() + ")");
        return 1;
    }

    /**
     * Reports what a resolved graph says beyond its verdict: each unsatisfied optional requirement,
     * each requirement the kernel provides, and each kernel requirement that could not be checked.
     * One report for every entry point, so {@code exeris:generate} and
     * {@code exeris:verify-capabilities} print the same lines for the same graph.
     */
    private static void reportGraph(CapabilityGraph graph) {
        for (String warning : graph.warnings()) {
            LOG.log(Level.WARNING, DiagnosticId.OPTIONAL_REQUIREMENT_UNSATISFIED.format("capability: " + warning));
        }
        for (CapabilityGraph.Resolution r : graph.resolutions()) {
            if (r.providedByKernel()) {
                LOG.log(Level.INFO, "capability: module " + r.module() + " @Requires " + r.service()
                        + " — provided by the kernel");
            }
        }
        for (String line : graph.unverifiedKernelRequirements()) {
            LOG.log(Level.WARNING, DiagnosticId.CAP_KERNEL_REQUIRES_UNVERIFIED.format("capability: " + line));
        }
    }

    /**
     * The composition release identity the manifest is stamped with (ADR-024 obligation 7). It is a
     * build input, not derivable from the graph: the build sets
     * {@code -Dexeris.composition.version=${project.version}}; absent, it is
     * {@link CompositionStamp#UNVERSIONED}. The content binding is always graph-derived. Both
     * {@code exeris:generate} and {@code exeris:contract} read it here, so one build stamps one value.
     */
    private static String compositionVersion() {
        return System.getProperty("exeris.composition.version", CompositionStamp.UNVERSIONED);
    }

    /** The one serialization of {@code cap-manifest.json}, shared by the generated tree and the contract. */
    private String serializeManifest(CapabilityGraph graph) throws IOException {
        return serializePretty(graph);
    }

    /** The printer both contract JSON files share: two-space indent, one trailing newline. */
    private String serializePretty(Object value) throws IOException {
        DefaultPrettyPrinter printer = new DefaultPrettyPrinter();
        DefaultIndenter indenter = new DefaultIndenter("  ", "\n");
        printer.indentObjectsWith(indenter);
        printer.indentArraysWith(indenter);
        return mapper.writer(printer).writeValueAsString(value) + "\n";
    }

    /**
     * Writes the backend's contract artifact (ADR-048 Amendment 3): the resolved capability graph of
     * the build as {@code cap-manifest.json}, one file per entity and each {@code enum_*.json}, byte
     * for byte as the processor wrote them. A build with no capability module writes the graph of the
     * empty composition. A build that declares at least one {@code @DomainEvent} also gets
     * {@code events.json} (ADR-115), serialized from the same metadata the publishers are generated
     * from; a build with none writes no such file. An existing contract directory is deleted first,
     * so the result holds only what this call wrote.
     *
     * <p>The graph is resolved before anything is touched: one that does not resolve throws and
     * leaves the previous contract in place. The manifest is the one {@code exeris:generate} writes
     * for the same metadata and composition version.
     *
     * @param metadataDir  directory holding processor-emitted JSON; may be absent, which is the empty
     *                     composition with no entities
     * @param contractDir  the contract directory to replace ({@code META-INF/exeris/contract} under
     *                     the class output); a path that does not end in that is refused
     * @return the number of files written, the manifest and any {@code events.json} included
     * @throws IOException if the metadata cannot be read, the contract cannot be written, or
     *         {@code contractDir} is not a contract location
     * @throws eu.exeris.tooling.codegen.core.capability.CapabilityGraphException (unchecked) if the
     *         capability graph cannot be resolved
     * @since 0.12
     */
    public int writeContract(Path metadataDir, Path contractDir) throws IOException {
        Objects.requireNonNull(metadataDir, "metadataDir");
        Objects.requireNonNull(contractDir, "contractDir");
        // The directory is deleted before it is written, so only the one place a contract lives is
        // accepted: a misconfigured path never reaches a tree this call did not create.
        if (!contractDir.endsWith(Path.of(ContractLayout.DIRECTORY))) {
            throw new IOException("the contract directory must end in " + ContractLayout.DIRECTORY
                    + ", got " + contractDir);
        }

        CapabilityGraph graph = CapabilityGraph.build(loadCapabilities(metadataDir), compositionVersion(),
                kernelTypes.get());
        String manifest = serializeManifest(graph);

        // Name -> bytes, in file-name order: the entry set and its order are a function of the
        // metadata directory's content, not of the filesystem's listing order.
        Map<String, byte[]> files = new TreeMap<>();
        // Only the entities' events are listed. Enums are not parsed: no event payload type
        // depends on an enum's metadata.
        List<DomainMetadata> entities = new ArrayList<>();
        for (Path file : metadataFiles(metadataDir)) {
            String name = file.getFileName().toString();
            if (ContractLayout.isEnum(name)) {
                files.put(name, Files.readAllBytes(file));
            } else if (ContractLayout.isEntityCandidate(name)) {
                JsonNode tree = mapper.readTree(file.toFile());
                JsonNode entityName = tree.path("entityName");
                if (entityName.isTextual() && !entityName.asText().isBlank()) {
                    files.put(name, Files.readAllBytes(file));
                    addEntity(tree, entities);
                }
            }
        }
        entities.sort(DOMAIN_ORDER);

        Optional<ObjectNode> events = EventsContract.build(mapper, entities);
        String eventsJson = events.isPresent() ? serializePretty(events.get()) : null;

        deleteTree(contractDir);
        Files.createDirectories(contractDir);
        Files.writeString(contractDir.resolve(ContractLayout.MANIFEST), manifest, StandardCharsets.UTF_8);
        int written = files.size() + 1;
        if (eventsJson != null) {
            Files.writeString(contractDir.resolve(ContractLayout.EVENTS), eventsJson, StandardCharsets.UTF_8);
            written++;
        }
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            Files.write(contractDir.resolve(file.getKey()), file.getValue());
        }
        LOG.log(Level.INFO, "Wrote contract " + contractDir + " (" + written + " file(s))");
        return written;
    }

    /** The regular files of the metadata directory in file-name order; none when it is absent. */
    private static List<Path> metadataFiles(Path metadataDir) throws IOException {
        if (!Files.isDirectory(metadataDir)) {
            return List.of();
        }
        try (Stream<Path> listing = Files.list(metadataDir)) {
            return listing.filter(Files::isRegularFile).sorted(FILE_NAME_ORDER).toList();
        }
    }

    /** Adds the entity a metadata file holds; a standalone saga is no entity. */
    private void addEntity(JsonNode tree, List<DomainMetadata> entities) throws IOException {
        if (!DomainMetadataDefaults.isStandaloneSaga(tree)) {
            DomainMetadataDefaults.applyAbsentKeyDefaults(tree);
            entities.add(mapper.treeToValue(tree, DomainMetadata.class));
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.delete(path);
            }
        }
    }

    private static void writeFile(OutputWriter writer, GeneratedFile file) throws IOException {
        String extension = file.extension();

        if ("sql".equals(extension)) {
            writer.writeResource(file.relativePath(), file.content());
        } else if ("yaml".equals(extension) || "yml".equals(extension)) {
            String relativePath = file.packageName().replace('.', '/') + "/" + file.className() + "." + extension;
            writer.writeResource(relativePath, file.content());
        } else {
            writer.writeJavaSource(
                    file.packageName(),
                    file.className(),
                    file.content(),
                    file.className() + ".java"
            );
        }
    }

    static ObjectMapper defaultMapper() {
        ObjectMapper m = new ObjectMapper();
        m.registerModule(new JavaTimeModule());
        m.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        return m;
    }
}
