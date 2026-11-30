/**
 * Which of the domains of a build is an entity and which is a standalone saga.
 *
 * An entity gets the whole generated surface: types, schemas, service, store, forms, lists, detail
 * pages, routes and a navigation entry. A standalone saga, a `@Saga` type declared without
 * `@ExerisDomain`, is not an entity: it gets its saga state machine and nothing else. The processor
 * decides which a metadata file describes and writes `standaloneSaga: true` for the second; the
 * Java pipeline reads the same key, so both emitters split the same files the same way.
 */

import type { DomainMetadata } from './domain-model.js';

/** The two kinds of domain, each in the order it was given. */
export interface PartitionedDomains {
  readonly entities: DomainMetadata[];
  readonly standaloneSagas: DomainMetadata[];
}

/**
 * Whether the domain is a standalone saga. An absent `standaloneSaga` key is `false`.
 *
 * @param domain - one domain of the metadata
 * @returns `true` when the domain is a saga flow and not an entity
 */
export function isStandaloneSaga(domain: DomainMetadata): boolean {
  return domain.standaloneSaga === true;
}

/**
 * Splits the domains into the entities and the standalone sagas.
 *
 * @param domains - every domain of the build, in any order
 * @returns the entities and the standalone sagas, each in the order given
 */
export function partitionDomains(domains: readonly DomainMetadata[]): PartitionedDomains {
  return {
    entities: domains.filter((domain) => !isStandaloneSaga(domain)),
    standaloneSagas: domains.filter(isStandaloneSaga),
  };
}
