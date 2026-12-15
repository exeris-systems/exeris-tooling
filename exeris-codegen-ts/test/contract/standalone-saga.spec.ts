/**
 * The TypeScript output of an entity with a saga and a standalone saga, both written by the real
 * processor. The files are `exeris-e2e-tests/src/test/resources/contract/standalone-saga/`;
 * `StandaloneSagaE2ETest` holds the Java side to the same metadata and to the Java half of
 * `file-sets.json`, so the two builds agree on what a standalone saga gets: its flow or state
 * machine, and nothing of an entity's surface.
 */

import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { buildGeneratedFiles } from '../../src/orchestrator.js';
import { DEFAULT_CONFIG } from '../../src/config.js';
import { DomainMetadataSchema, type DomainMetadata } from '../../src/models/domain-model.js';
import { isStandaloneSaga } from '../../src/models/standalone-saga.js';

// A missing file must fail the suite, not skip it: a check that cannot find its contract proves nothing.
const CONTRACT = new URL('../../../exeris-e2e-tests/src/test/resources/contract/standalone-saga/', import.meta.url);
const read = (file: string): unknown => JSON.parse(readFileSync(fileURLToPath(new URL(file, CONTRACT)), 'utf8'));
const metadata = (file: string): DomainMetadata => DomainMetadataSchema.parse(read(file));

const order = metadata('exeris-metadata/Order.json');
const settlement = metadata('exeris-metadata/Settlement.json');
const sets = read('file-sets.json') as { settlement: { ts: string[] }; order: { ts: string[] } };

const files = buildGeneratedFiles([order, settlement], [], DEFAULT_CONFIG);
const paths = files.map((f) => f.path).sort();

describe('the processor-written standalone saga', () => {
  it('reads standaloneSaga from the saga file and not from the entity file', () => {
    expect(isStandaloneSaga(settlement)).toBe(true);
    expect(isStandaloneSaga(order)).toBe(false);
  });

  it('emits only its state machine, the file set of the contract', () => {
    expect(paths.filter((p) => p.includes('settlement'))).toEqual(sets.settlement.ts);
  });

  it('emits the entity surface of the contract for the entity beside it', () => {
    expect(paths.length).toBeGreaterThan(0);
    for (const expected of sets.order.ts) {
      expect(paths).toContain(expected);
    }
  });
});
