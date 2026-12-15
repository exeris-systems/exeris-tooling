package eu.exeris.tooling.codegen.core;

import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;

import java.util.ArrayList;
import java.util.List;

/**
 * The domains of one build, split by what each is emitted as.
 *
 * <p>An entity gets the whole generated surface: repository, service, handler, routes, migration,
 * client and their tests. A standalone saga, a {@code @Saga} type declared without
 * {@code @ExerisDomain}, is not an entity: it gets its saga flow and that flow's test, and takes
 * part in the application wiring only through the flow it registers. Which a file describes is
 * decided by the one key {@link DomainMetadataDefaults#STANDALONE_SAGA}, read when the metadata is
 * loaded; every emitter takes the list that is its own from here.
 *
 * @param entities        the domains that are entities, in the order they were loaded
 * @param standaloneSagas the domains that are standalone sagas, in the order they were loaded
 * @since 0.12
 */
public record LoadedDomains(List<DomainMetadata> entities, List<DomainMetadata> standaloneSagas) {

    /** Copies both lists, so the record is immutable. */
    public LoadedDomains {
        entities = List.copyOf(entities);
        standaloneSagas = List.copyOf(standaloneSagas);
    }

    /**
     * Returns every domain of the build, the entities first.
     *
     * @return the entities followed by the standalone sagas
     */
    public List<DomainMetadata> all() {
        List<DomainMetadata> all = new ArrayList<>(entities);
        all.addAll(standaloneSagas);
        return all;
    }

    /**
     * Reports whether the build has no domain of either kind.
     *
     * @return {@code true} when there is neither an entity nor a standalone saga
     */
    public boolean isEmpty() {
        return entities.isEmpty() && standaloneSagas.isEmpty();
    }
}
