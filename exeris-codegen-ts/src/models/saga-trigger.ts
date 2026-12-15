/**
 * What a saga's trigger asks of the emitted frontend (ADR-113).
 *
 * Only an `API` trigger reaches the front: the entity's service gains `startSaga(id)` and its detail
 * view a start control. `EVENT` is a subscription inside the server, `MANUAL` and an absent trigger
 * start nothing from a request, and `SCHEDULED` is refused before any generator runs.
 */

import type { DomainMetadata } from './domain-model.js';

/** The identifier the processor and the Java pipeline refuse a `SCHEDULED` trigger under. */
export const SCHEDULED_TRIGGER_REFUSED = 'EXT-PROC-1036';

/** The path segment after `{base}/{id}` the generated application serves a saga start on. */
export const SAGA_START_SEGMENT = 'saga';

/**
 * The name the saga's definition registers under: the declared name, or the entity's name with
 * `Saga` appended. The Java flow's `DEFINITION_NAME` is derived the same way.
 */
export function sagaDefinitionName(domain: DomainMetadata): string {
  const declared = domain.sagaMetadata?.name;
  return declared && declared.trim() !== '' ? declared : `${domain.entityName}Saga`;
}

/**
 * Whether the entity serves a start route for its saga: the saga declares an `API` trigger and the
 * entity has an HTTP surface. An absent `restApi` reads as `true`, the annotation's default.
 */
export function startsSagaFromApi(domain: Pick<DomainMetadata, 'restApi' | 'sagaMetadata'>): boolean {
  return domain.restApi !== false && domain.sagaMetadata?.trigger?.type === 'API';
}

/**
 * Refuses metadata whose saga declares a `SCHEDULED` trigger, as the processor and the Java
 * pipeline do: a scheduled start runs with no principal bound, and the kernel issues no service
 * principal at 1.0 (kernel ADR-057 Amendment A1).
 *
 * @throws Error naming {@link SCHEDULED_TRIGGER_REFUSED} and the entity
 */
export function refuseScheduledSagas(domains: readonly DomainMetadata[]): void {
  for (const domain of domains) {
    if (domain.sagaMetadata?.trigger?.type === 'SCHEDULED') {
      throw new Error(
        `${SCHEDULED_TRIGGER_REFUSED}: the saga of '${domain.entityName}' declares a SCHEDULED trigger, which is refused: ` +
          'a scheduled start runs with no principal bound, and the kernel issues no service principal at 1.0 ' +
          '(kernel ADR-057 Amendment A1). Start the saga from application code (MANUAL), from an event (EVENT) ' +
          'or from a request (API).',
      );
    }
  }
}
