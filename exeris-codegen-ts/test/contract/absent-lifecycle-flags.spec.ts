/**
 * An absent `inCreate` or `inUpdate` key reads as `false`. `exeris-e2e-tests/src/test/resources/contract/absent-flags/`
 * holds a metadata file that omits both keys, one that names both `true` and one that names each
 * `false`, and `offered-fields.json`, the fields each body offers; `AbsentLifecycleFlagsContractE2ETest`
 * holds both Java loaders to the same files.
 */

import { readFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { ABSENT_LIFECYCLE_FLAG, DomainMetadataSchema } from '../../src/models/domain-model.js';

// A missing directory must fail the suite, not skip it: a check that cannot find its contract proves nothing.
const CONTRACT = new URL('../../../exeris-e2e-tests/src/test/resources/contract/absent-flags/', import.meta.url);
const read = (file: string): unknown => JSON.parse(readFileSync(fileURLToPath(new URL(file, CONTRACT)), 'utf8'));
const expected = read('offered-fields.json') as Record<string, { create: string[]; update: string[] }>;
const files = readdirSync(fileURLToPath(new URL('exeris-metadata/', CONTRACT))).filter((f) => f.endsWith('.json'));
const domains = files.map((f) => DomainMetadataSchema.parse(read(`exeris-metadata/${f}`)));

const names = (fields: { name: string }[]): string[] => fields.map((f) => f.name).sort();

describe('an absent inCreate / inUpdate key', () => {
  it('reads as false', () => {
    expect(ABSENT_LIFECYCLE_FLAG).toBe(false);
  });

  it('is held by the contract to the three metadata shapes', () => {
    expect(domains.map((d) => d.entityName).sort()).toEqual(Object.keys(expected).sort());
    expect(domains.length).toBeGreaterThan(0);
  });

  it.each(Object.keys(expected))('%s offers the create and update fields the contract lists', (entity) => {
    const domain = domains.find((d) => d.entityName === entity)!;
    expect(names(domain.fields.filter((f) => f.inCreate))).toEqual(expected[entity]!.create);
    expect(names(domain.fields.filter((f) => f.inUpdate))).toEqual(expected[entity]!.update);
  });
});
