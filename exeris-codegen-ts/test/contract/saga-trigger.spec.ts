/**
 * The saga triggers of four entities written by the real processor, against what the emitted
 * frontend does with them (ADR-113). `exeris-e2e-tests/src/test/resources/contract/saga-trigger/`
 * holds the metadata the processor writes for an `EVENT` saga that names its event (`Order`), one
 * that names only the topic of its event (`Refund`), an `API` saga (`Shipment`) and a `MANUAL` one
 * (`Receipt`), and the start route of the `API` one; `SagaTriggerE2ETest` holds
 * the Java side to the same files.
 */

import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { createGeneratorContext } from '../../src/core/generator-registry.js';
import { deriveRouteRequirements } from '../../src/core/route-requirements.js';
import { DetailGenerator } from '../../src/generators/angular/detail-gen.js';
import { SagaGenerator } from '../../src/generators/angular/saga-gen.js';
import { ServiceGenerator } from '../../src/generators/angular/service-gen.js';
import { loadMetadataFamilies, loadMetadataFamiliesFromContents } from '../../src/models/metadata-files.js';
import { DomainMetadataSchema } from '../../src/models/domain-model.js';
import { startsSagaFromApi } from '../../src/models/saga-trigger.js';

// A missing file must fail the suite, not skip it: a check that cannot find its contract proves nothing.
const CONTRACT = new URL('../../../exeris-e2e-tests/src/test/resources/contract/saga-trigger/', import.meta.url);
const path = (file: string): string => fileURLToPath(new URL(file, CONTRACT));
const contract = JSON.parse(readFileSync(path('trigger-contract.json'), 'utf8')) as {
  start: { entity: string; method: string; path: string; required: string[] };
  withoutStart: string[];
};
const metadataFiles = readdirSync(path('exeris-metadata')).map((file) => path(`exeris-metadata/${file}`));
const domains = loadMetadataFamilies(metadataFiles).domains;
const domain = (name: string) => domains.find((d) => d.entityName === name)!;
const context = createGeneratorContext({}, domains);
const service = (name: string): string => new ServiceGenerator().generate(domain(name), context)!.content;
const detail = (name: string): string => new DetailGenerator().generate(domain(name), context)!.content;

describe('the processor-written triggers', () => {
  it('reads the trigger of each saga', () => {
    expect(domain('Order').sagaMetadata!.trigger).toEqual({ type: 'EVENT', source: 'OrderPlacedEvent' });
    expect(domain('Refund').sagaMetadata!.trigger).toEqual({ type: 'EVENT', topic: 'refunds.issued' });
    expect(domain('Shipment').sagaMetadata!.trigger).toEqual({ type: 'API' });
    expect(domain('Receipt').sagaMetadata!.trigger).toEqual({ type: 'MANUAL' });
  });
});

describe('the start route of an API-triggered saga', () => {
  const entity = contract.start.entity;
  const base = '/shipments';
  const startPath = contract.start.path.replace('{base}/{id}', '');

  it('is a method of the entity service that posts to the contract path', () => {
    expect(service(entity)).toContain('  startSaga(id: string): Observable<ShipmentSagaStart> {');
    expect(service(entity)).toContain(`this.http.post<ShipmentSagaStart>(\`\${this.baseUrl}/\${id}${startPath}\`, null);`);
    expect(contract.start.method).toBe('POST');
    expect(service(entity)).toContain(`${base}';`);
  });

  it('types the answer with the members the contract requires', () => {
    const body = /export interface ShipmentSagaStart \{([^}]*)\}/.exec(service(entity))![1]!;
    const members = [...body.matchAll(/(\w+): string;/g)].map((m) => m[1]);
    expect(members.sort()).toEqual([...contract.start.required].sort());
  });

  it('documents the parameter in TSDoc form', () => {
    expect(service(entity)).toContain('   * @param id - the id of the record the saga runs for');
  });

  it('is offered by the detail view as a start control with its result and its error', () => {
    const view = detail(entity);
    expect(view).toContain('data-testid="saga-start"');
    expect(view).toContain('>Start Shipment Dispatch</button>');
    expect(view).toContain('data-testid="saga-started"');
    expect(view).toContain('data-testid="saga-start-error"');
    expect(view).toContain('this.service.startSaga(this.id())');
  });

  it('is a route row of the entity, after its actions, under the entity requirement', () => {
    const shipment = DomainMetadataSchema.parse({ ...domain(entity), routeAccess: 'AUTHENTICATED' });
    expect(deriveRouteRequirements([shipment]).filter((row) => row.path.endsWith(startPath))).toEqual([
      { entity, method: 'POST', path: `{base}/{id}${startPath}`, requirement: { kind: 'authenticated' }, source: 'entity' },
    ]);
  });
});

describe('entities whose saga serves no start route', () => {
  it.each(contract.withoutStart)('%s: the service, the detail view and the route table carry none', (name) => {
    expect(service(name)).not.toContain('startSaga');
    expect(service(name)).not.toContain('SagaStart');
    expect(detail(name)).not.toContain('saga-start');
    expect(detail(name)).not.toContain('startSaga');
    expect(deriveRouteRequirements([DomainMetadataSchema.parse({ ...domain(name), routeAccess: 'PUBLIC' })])
      .some((row) => row.path.endsWith('/saga'))).toBe(false);
  });

  it('an API trigger on an entity with restApi = false: it has no handler to serve the start', () => {
    const unserved = DomainMetadataSchema.parse({ ...domain('Shipment'), restApi: false });

    expect(startsSagaFromApi(domain('Shipment'))).toBe(true);
    expect(startsSagaFromApi(unserved)).toBe(false);
    expect(new ServiceGenerator().generate(unserved, context)?.content ?? '').not.toContain('startSaga');
  });

  it('the state machine of every saga is unchanged by its trigger', () => {
    const emitted = (name: string) => new SagaGenerator().generate(domain(name), context)!.content;
    const without = DomainMetadataSchema.parse({
      ...domain('Shipment'),
      sagaMetadata: { ...domain('Shipment').sagaMetadata, trigger: undefined },
    });
    expect(emitted('Shipment')).toBe(new SagaGenerator().generate(without, context)!.content);
  });
});

describe('a SCHEDULED trigger is refused by the loader with EXT-PROC-1036', () => {
  it('rejects the metadata of a saga whose trigger is SCHEDULED', () => {
    const shipment = domain('Shipment');
    const scheduled = { ...shipment, sagaMetadata: { ...shipment.sagaMetadata, trigger: { type: 'SCHEDULED' } } };

    expect(() =>
      loadMetadataFamiliesFromContents([{ name: 'Shipment.json', content: JSON.stringify(scheduled) }]),
    ).toThrow(/EXT-PROC-1036: the saga of 'Shipment' declares a SCHEDULED trigger/);
  });

  it('rejects it inside a multi-domain wrapper as well', () => {
    const shipment = domain('Shipment');
    const scheduled = { ...shipment, sagaMetadata: { ...shipment.sagaMetadata, trigger: { type: 'SCHEDULED' } } };

    expect(() =>
      loadMetadataFamiliesFromContents([{ name: 'all.json', content: JSON.stringify({ domains: [scheduled] }) }]),
    ).toThrow(/EXT-PROC-1036/);
  });
});
