package eu.exeris.tooling.initializr.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One service to add to a workspace that exists: the values of {@link ProjectScaffoldRequest} that
 * belong to a single service, and the peers it consumes. The groupId and the database are the
 * workspace's, so they are not here.
 *
 * <p>Every value is validated on construction, with the rules a service of a new workspace has. Whether
 * the name, package or Java peer segment is free in the workspace, and whether the peers exist, is
 * decided against the workspace when the service is added.
 *
 * @param artifactId       the service's artifactId; a valid
 *                         {@linkplain ProjectScaffoldRequest#requireServiceName(String) service name}
 * @param packageName      the service's base package, or {@code null} to derive it from the workspace's
 *                         groupId and the artifactId
 * @param name             the display name, or {@code null} to use the artifactId
 * @param entityName       the starting entity's name, or {@code null} for
 *                         {@value ProjectScaffoldRequest#DEFAULT_ENTITY}, or
 *                         {@value ProjectScaffoldRequest#DEFAULT_DURABLE_ENTITY} with {@code durableSaga}
 * @param consumes         the services of the workspace this one consumes, each once; the list is
 *                         kept in the order given
 * @param frontend         whether this service carries the workspace's frontend
 * @param integrationTests whether the service emits the generated integration tests
 * @param durableSaga      whether the service is written with the example saga that survives the death of
 *                         its process; the workspace must be on PostgreSQL, which is decided when the
 *                         service is added
 * @since 0.12
 */
public record ServiceAddition(String artifactId, String packageName, String name, String entityName,
                              List<String> consumes, boolean frontend, boolean integrationTests,
                              boolean durableSaga) {

    /**
     * Creates a service that is not written with the example saga.
     *
     * @param artifactId       the service's artifactId
     * @param packageName      the base package, or {@code null} to derive it
     * @param name             the display name, or {@code null} to use the artifactId
     * @param entityName       the starting entity's name, or {@code null} for the default
     * @param consumes         the services of the workspace this one consumes
     * @param frontend         whether this service carries the workspace's frontend
     * @param integrationTests whether the service emits the generated integration tests
     * @throws NullPointerException     if {@code artifactId} is {@code null}
     * @throws IllegalArgumentException if a value is not valid for its use
     * @since 0.12
     */
    public ServiceAddition(String artifactId, String packageName, String name, String entityName,
                           List<String> consumes, boolean frontend, boolean integrationTests) {
        this(artifactId, packageName, name, entityName, consumes, frontend, integrationTests, false);
    }

    /**
     * Validates every value and derives the ones passed as {@code null}, except the package, which
     * derives from the workspace's groupId.
     *
     * @throws NullPointerException     if {@code artifactId} is {@code null}
     * @throws IllegalArgumentException if a value is not valid for its use; the message names it
     */
    public ServiceAddition {
        Objects.requireNonNull(artifactId, "artifactId");
        ProjectScaffoldRequest.requireServiceName(artifactId);
        ProjectScaffoldRequest.requireDatabaseNameFree(artifactId);
        if (packageName != null) {
            ProjectScaffoldRequest.requirePackage(packageName);
        }
        name = ProjectScaffoldRequest.requireName(name, artifactId);
        entityName = ProjectScaffoldRequest.requireEntity(entityName, durableSaga);
        if (durableSaga) {
            ProjectScaffoldRequest.requireNotApplicationClass(entityName, artifactId);
        }
        List<String> peers = new ArrayList<>(consumes == null ? List.of() : consumes);
        Set<String> seen = new HashSet<>();
        for (String peer : peers) {
            Objects.requireNonNull(peer, "consumes");
            if (!seen.add(peer)) {
                throw new IllegalArgumentException("a service is consumed once: " + peer);
            }
        }
        consumes = Collections.unmodifiableList(peers);
    }
}
