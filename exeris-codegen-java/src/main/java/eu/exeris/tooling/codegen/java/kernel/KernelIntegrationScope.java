package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.access.RouteRequirements;
import eu.exeris.tooling.codegen.core.access.RouteRequirements.Kind;
import eu.exeris.tooling.codegen.core.access.RouteRequirements.Requirement;
import eu.exeris.tooling.codegen.core.driver.RequiredSubsystems;
import eu.exeris.tooling.codegen.java.support.DataScopeSupport;

import java.util.List;
import java.util.Optional;

/**
 * Decides whether a build is one the generated integration tests boot (ADR-058 Amendments 1 and 2).
 *
 * <p>The integration tests boot the whole generated application on a database and apply every
 * generated migration to it: in-memory H2 for a build whose entities are all {@code GLOBAL}, and
 * PostgreSQL for a build with a tenant-partitioned entity. They are emitted only for a build whose
 * subsystems need nothing but HTTP, persistence and, where a route demands one, a verified
 * identity, and whose tenant-partitioned entities the booted application can serve:
 *
 * <ul>
 *   <li>every tenant-partitioned entity with HTTP routes declares access on its CRUD routes, and
 *       does not declare them public. The application as generated binds no tenant on a route
 *       that demands nothing, so such an entity answers {@code 500} to every request (ADR-105
 *       obligation 9); the remedy is {@code @RouteAccess(AUTHENTICATED)};</li>
 *   <li>no entity carries graph metadata, so the build derives no graph subsystem;</li>
 *   <li>no entity declares a {@code @Blob} field, so the build derives no storage subsystem, whose
 *       store needs a configured driver;</li>
 *   <li>the build carries no capability composition, whose boot reads a manifest no integration
 *       test provides.</li>
 * </ul>
 *
 * <p>The reason names the first violation in that order, and the first entity in build order, so
 * the message is the same on every run.
 *
 * @since 0.11
 */
public final class KernelIntegrationScope {

    private KernelIntegrationScope() {
    }

    /**
     * Returns why the generated integration tests are withheld from a build, or nothing when they
     * are emitted.
     *
     * @param domains  every entity of the build, in build order
     * @param composed whether the build carries capability metadata
     * @return the reason, naming the first violation; empty when the build is in scope
     */
    public static Optional<String> withheldReason(List<DomainMetadata> domains, boolean composed) {
        for (DomainMetadata domain : domains) {
            if (DataScopeSupport.isTenantPartitioned(domain) && domain.restApi()) {
                Requirement requirement = RouteRequirements.forEntity(domain);
                if (requirement == null || requirement.kind() == Kind.PERMIT_ALL) {
                    return Optional.of("entity " + domain.fullyQualifiedName() + " has data scope "
                            + domain.effectiveDataScope() + " and its CRUD routes "
                            + (requirement == null ? "declare no access" : "are public")
                            + ", so the generated application answers 500 to every request it receives, since"
                            + " it binds no tenant on a route that demands nothing; declare"
                            + " @RouteAccess(AUTHENTICATED) on it (ADR-105 obligation 9)");
                }
            }
        }
        if (RequiredSubsystems.usesGraph(domains)) {
            return Optional.of("an entity carries graph metadata, so the application boots the graph"
                    + " subsystem, which the integration tests do not configure");
        }
        if (RequiredSubsystems.usesStorage(domains)) {
            return Optional.of("an entity declares a @Blob field, so the application boots the storage"
                    + " subsystem, which needs a blob store driver the integration tests do not configure");
        }
        if (composed) {
            return Optional.of("the build carries a @CapabilityModule, and a composed boot reads a"
                    + " capability manifest the integration tests do not provide");
        }
        return Optional.empty();
    }
}
