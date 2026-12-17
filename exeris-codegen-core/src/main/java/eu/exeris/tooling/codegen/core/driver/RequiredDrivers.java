package eu.exeris.tooling.codegen.core.driver;

import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Derives the kernel SPIs an emitted application needs a provider for (ADR-078).
 *
 * <h2>Driven by what was emitted, not by the subsystem name list</h2>
 * The emitted {@code Application.subsystems()} returns a comma-separated string, and a consumer is
 * invited by its own javadoc to override it. Deriving the requirement from that string would
 * therefore check something the running application may not ask for, and would fail builds that
 * are correct. Every entry below is instead justified by an artefact the pipeline <em>emitted into
 * this project</em>. The four conditional entries read the predicates of
 * {@link RequiredSubsystems}, which derives the default string, so the default asks for exactly the
 * subsystems whose providers this class requires, plus {@code crypto}:
 *
 * <ul>
 *   <li>{@code SubsystemProvider} — always. {@code Application.main()} hands
 *       {@code BootstrapSelector.forNames(subsystems())} to the kernel, and the orchestrator
 *       resolves those names through {@code ServiceLoader<SubsystemProvider>}. With none
 *       registered, no name resolves, whichever names the consumer chose.</li>
 *   <li>{@code PersistenceProvider} — always. A repository is emitted per entity and the
 *       composition root builds its {@code TransactionalExecutor} over
 *       {@code KernelProviders.persistenceEngine()}.</li>
 *   <li>{@code HttpProvider} — always. Handlers are emitted per entity and routed by
 *       {@code Application}.</li>
 *   <li>{@code EventProvider} — when some entity declares a {@code @DomainEvent}, which is
 *       what makes an {@code <Entity>EventPublisher} exist, or the build has a peer event
 *       subscriber, which is built over the same engine.</li>
 *   <li>{@code GraphProvider} — when some entity carries graph metadata.</li>
 *   <li>{@code FlowProvider} — when some entity or standalone saga declares a saga.</li>
 *   <li>{@code BlobStorageProvider} — when some entity declares a {@code @Blob} field, which is
 *       what makes a handler take the bound {@code BlobStore}.</li>
 * </ul>
 *
 * <p>Crypto is deliberately absent even though the default {@code subsystems()} names it: no
 * emitted artefact uses it, so requiring it would be a claim about the consumer's subsystem
 * list rather than about this pipeline's output — the very reasoning this class avoids. The
 * kernel's crypto subsystem also boots without a provider: it is left not running.
 *
 * @since 0.8
 */
public final class RequiredDrivers {

    /** Kernel bootstrap SPI; required by every build that emits an application. */
    public static final String SUBSYSTEM_PROVIDER =
            "eu.exeris.kernel.spi.bootstrap.SubsystemProvider";
    /** Kernel persistence SPI; required by every build that emits an application. */
    public static final String PERSISTENCE_PROVIDER =
            "eu.exeris.kernel.spi.persistence.PersistenceProvider";
    /** Kernel HTTP SPI; required by every build that emits an application. */
    public static final String HTTP_PROVIDER =
            "eu.exeris.kernel.spi.http.HttpProvider";
    /**
     * Kernel events SPI; required when some entity declares a {@code @DomainEvent} or the build has a
     * peer event subscriber.
     */
    public static final String EVENT_PROVIDER =
            "eu.exeris.kernel.spi.events.EventProvider";
    /** Kernel graph SPI; required when some entity carries graph metadata. */
    public static final String GRAPH_PROVIDER =
            "eu.exeris.kernel.spi.graph.GraphProvider";
    /** Kernel flow SPI; required when some entity declares a saga. */
    public static final String FLOW_PROVIDER =
            "eu.exeris.kernel.spi.flow.FlowProvider";

    /** Kernel blob-storage SPI; required when some entity declares a {@code @Blob} field. */
    public static final String BLOB_STORAGE_PROVIDER =
            "eu.exeris.kernel.spi.storage.blob.BlobStorageProvider";

    private RequiredDrivers() {
    }

    /**
     * Returns the fully qualified names of the kernel SPIs the emitted code needs a provider for.
     *
     * @param domains every entity this build emitted code for
     * @return the SPIs a provider must be registered for, in a stable order (the always-on
     *         three first, so the message a failing build prints reads the same way twice);
     *         empty when {@code domains} is empty, because a build that emitted no
     *         application requires no driver to run one
     */
    public static Set<String> forDomains(List<DomainMetadata> domains) {
        return forDomains(domains, List.of());
    }

    /**
     * Returns the SPIs the emitted code needs a provider for when the build also has standalone
     * sagas, each of which emits a flow and so needs {@link #FLOW_PROVIDER}.
     *
     * @param domains         every entity this build emitted code for
     * @param standaloneSagas every standalone saga of this build
     * @return the SPIs a provider must be registered for; empty when the build has neither an
     *         entity nor a standalone saga
     */
    public static Set<String> forDomains(List<DomainMetadata> domains, List<DomainMetadata> standaloneSagas) {
        return forDomains(domains, standaloneSagas, false);
    }

    /**
     * Returns the SPIs the emitted code needs a provider for when the build may also receive a
     * peer's events, each subscriber of which is built over the event engine and so needs
     * {@link #EVENT_PROVIDER}.
     *
     * @param domains            every entity this build emitted code for
     * @param standaloneSagas    every standalone saga of this build
     * @param receivesPeerEvents whether the build has at least one peer event subscriber
     * @return the SPIs a provider must be registered for; empty when the build has neither an
     *         entity nor a standalone saga
     * @since 0.12
     */
    public static Set<String> forDomains(List<DomainMetadata> domains, List<DomainMetadata> standaloneSagas,
                                         boolean receivesPeerEvents) {
        Set<String> required = new LinkedHashSet<>();
        boolean noEntities = domains == null || domains.isEmpty();
        if (noEntities && standaloneSagas.isEmpty()) {
            return required;
        }
        List<DomainMetadata> entities = noEntities ? List.of() : domains;
        required.add(SUBSYSTEM_PROVIDER);
        required.add(PERSISTENCE_PROVIDER);
        required.add(HTTP_PROVIDER);
        if (receivesPeerEvents || RequiredSubsystems.usesEvents(entities)) {
            required.add(EVENT_PROVIDER);
        }
        if (RequiredSubsystems.usesGraph(entities)) {
            required.add(GRAPH_PROVIDER);
        }
        if (RequiredSubsystems.usesFlow(entities, standaloneSagas)) {
            required.add(FLOW_PROVIDER);
        }
        if (RequiredSubsystems.usesStorage(entities)) {
            required.add(BLOB_STORAGE_PROVIDER);
        }
        return required;
    }

    /**
     * The artefact that supplies every SPI above in the open-core tree — named in the failure
     * message so the build reports a dependency to add rather than a subsystem that would not
     * start. Enterprise and third-party drivers register the same SPIs and satisfy the check
     * equally; this is the answer for the consumer who has none.
     *
     * @return the {@code groupId:artifactId} of the open-core driver artefact
     */
    public static String suggestedArtifact() {
        return "eu.exeris:exeris-kernel-community";
    }
}
