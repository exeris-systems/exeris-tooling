/**
 * A standalone saga, a `@Saga` type declared without `@ExerisDomain`, is not an entity: it gets its
 * saga state machine and nothing of an entity's surface. The Java pipeline reads the same
 * `standaloneSaga` key and splits the same files the same way; `StandaloneSagaPipelineTest` asserts
 * the matching file set on that side.
 */

import { describe, expect, it } from 'vitest';
import { buildGeneratedFiles } from '../src/orchestrator.js';
import { DomainMetadataSchema, type DomainMetadata } from '../src/models/domain-model.js';
import { isStandaloneSaga, partitionDomains } from '../src/models/standalone-saga.js';
import { DEFAULT_CONFIG } from '../src/config.js';
import { parseOffered } from './support/offered.js';

const entityWithSaga: DomainMetadata = parseOffered({
  entityName: 'Order',
  packageName: 'com.shop.domain',
  module: 'sales',
  path: '/orders',
  fields: [{ name: 'id', type: 'java.util.UUID' }],
  sagaMetadata: { name: 'OrderFulfilment', steps: [{ name: 'reserveStock', compensation: 'releaseStock' }] },
});

const standalone: DomainMetadata = parseOffered({
  entityName: 'Settlement',
  packageName: 'com.shop.billing',
  standaloneSaga: true,
  sagaMetadata: { name: 'Settlement', steps: [{ name: 'capture', compensation: 'refund' }] },
});

const pathsOf = (files: { path: string }[]): string[] => files.map((f) => f.path).sort();
const mentioning = (files: { path: string }[], kebab: string): string[] =>
  pathsOf(files.filter((f) => f.path.includes(kebab)));

describe('standaloneSaga in the domain schema', () => {
  it('reads an absent key as false', () => {
    const parsed = DomainMetadataSchema.parse({ entityName: 'Order', packageName: 'com.shop' });
    expect(parsed.standaloneSaga).toBe(false);
    expect(isStandaloneSaga(parsed)).toBe(false);
  });

  it('reads an explicit true', () => {
    expect(isStandaloneSaga(standalone)).toBe(true);
  });

  it('partitions the domains by the key and keeps the order given', () => {
    const { entities, standaloneSagas } = partitionDomains([standalone, entityWithSaga]);
    expect(entities.map((d) => d.entityName)).toEqual(['Order']);
    expect(standaloneSagas.map((d) => d.entityName)).toEqual(['Settlement']);
  });
});

describe('buildGeneratedFiles — a standalone saga', () => {
  it('emits its state machine and no entity surface', () => {
    const files = buildGeneratedFiles([entityWithSaga, standalone], [], DEFAULT_CONFIG);
    expect(mentioning(files, 'settlement')).toEqual(['src/app/sagas/settlement.saga.ts']);
  });

  it('emits the entity files and the entity saga machine for the entity beside it', () => {
    const files = buildGeneratedFiles([entityWithSaga, standalone], [], DEFAULT_CONFIG);
    const order = mentioning(files, '/order');
    expect(order).toContain('src/app/sagas/order.saga.ts');
    expect(order).toContain('src/app/services/order.service.ts');
    expect(order).toContain('src/app/types/order.types.ts');
  });

  it('adds no route, navigation entry or service for it', () => {
    const files = buildGeneratedFiles([entityWithSaga, standalone], [], DEFAULT_CONFIG);
    for (const file of files.filter((f) => /app\.routes|app-shell|sidebar/.test(f.path))) {
      expect(file.content.toLowerCase()).not.toContain('settlement');
    }
  });

  it('exports its machine from the app barrel', () => {
    const files = buildGeneratedFiles([entityWithSaga, standalone], [], DEFAULT_CONFIG);
    const barrel = files.find((f) => f.path === 'src/app/index.ts')?.content ?? '';
    expect(barrel).toContain("export { SettlementStateMachine } from './sagas/settlement.saga';");
  });

  it('emits the machine and the barrel for a build with a standalone saga and no entity', () => {
    const files = buildGeneratedFiles([standalone], [], DEFAULT_CONFIG);
    expect(pathsOf(files.filter((f) => f.path.startsWith('src/app/')))).toEqual(
      expect.arrayContaining(['src/app/sagas/settlement.saga.ts', 'src/app/index.ts', 'src/app/core/http-error.ts']),
    );
    expect(files.some((f) => f.path === 'src/app/types/enums.ts')).toBe(false);
    const barrel = files.find((f) => f.path === 'src/app/index.ts')?.content ?? '';
    expect(barrel).not.toContain('./types/enums');
  });

  it('emits no machine when generateSagas is false', () => {
    const files = buildGeneratedFiles([standalone], [], { ...DEFAULT_CONFIG, generateSagas: false });
    expect(files.some((f) => f.path.includes('/sagas/'))).toBe(false);
  });

  it("emits neither a type nor a client for one in a peer's contract", () => {
    const peer = { name: 'billing', domains: [entityWithSaga, standalone], enums: [] };
    const files = buildGeneratedFiles([entityWithSaga], [], DEFAULT_CONFIG, [], [peer])
      .filter((f) => f.path.includes('peers/billing/'));
    expect(mentioning(files, 'order')).not.toEqual([]);
    expect(files.filter((f) => /settlement/i.test(f.path + f.content))).toEqual([]);
  });

  it('treats a file without the key as an entity', () => {
    const asEntity: DomainMetadata = parseOffered({
      entityName: 'Settlement',
      packageName: 'com.shop.billing',
      sagaMetadata: { name: 'Settlement', steps: [{ name: 'capture', compensation: 'refund' }] },
    });
    const files = buildGeneratedFiles([asEntity], [], DEFAULT_CONFIG);
    expect(mentioning(files, 'settlement')).toContain('src/app/types/settlement.types.ts');
  });
});
