/**
 * The TypeScript output of two entities written by the real processor, one with
 * `@ExerisDomain(restApi = false)` and one with `internalClient = true`. The metadata files are
 * `exeris-e2e-tests/src/test/resources/contract/rest-surface/`; `RestSurfaceContractE2ETest` holds
 * the Java side to the same files, so the two builds agree on which entity has an HTTP surface.
 *
 * `Ledger` has no HTTP surface: no service, store, pages, routes, sidebar entry, stream client or
 * row in the route policy. It keeps its types, schema, event handler and saga machine. `Account`
 * references it through a `MANY_TO_ONE`, which renders as plain text with no picker or link.
 */

import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { buildGeneratedFiles, type OutputFile } from '../../src/orchestrator.js';
import { DEFAULT_CONFIG } from '../../src/config.js';
import { deriveRouteRequirements } from '../../src/core/route-requirements.js';
import { CONTRACT_COVERAGE } from '../../src/models/contract-coverage.js';
import { DomainMetadataSchema, type DomainMetadata } from '../../src/models/domain-model.js';

// A missing file must fail the suite, not skip it: a check that cannot find its contract proves nothing.
const CONTRACT = new URL('../../../exeris-e2e-tests/src/test/resources/contract/rest-surface/', import.meta.url);
const read = (file: string): DomainMetadata =>
  DomainMetadataSchema.parse(JSON.parse(readFileSync(fileURLToPath(new URL(file, CONTRACT)), 'utf8')));

const ledger = read('exeris-metadata/Ledger.json');
const account = read('exeris-metadata/Account.json');
const config = { ...DEFAULT_CONFIG, generateTests: true };

const files = buildGeneratedFiles([account, ledger], [], config);
const paths = files.map((f) => f.path);
const content = (path: string): string => (files.find((f) => f.path === path) as OutputFile).content;

describe('the processor-written Ledger: restApi = false', () => {
  it('reads restApi and internalClient as the processor wrote them', () => {
    expect([ledger.restApi, ledger.internalClient]).toEqual([false, false]);
    expect([account.restApi, account.internalClient]).toEqual([true, true]);
  });

  it('has no service, store, page, stream client or spec of them', () => {
    const emitted = paths.filter((p) => /ledger/i.test(p));
    expect(emitted.some((p) => p.endsWith('ledger.service.ts'))).toBe(false);
    expect(emitted.some((p) => p.endsWith('ledger.store.ts'))).toBe(false);
    expect(emitted.some((p) => p.includes('ledger-list') || p.includes('ledger-form') || p.includes('ledger-detail'))).toBe(false);
    expect(emitted.some((p) => p.includes('.stream') || p.includes('action-streams'))).toBe(false);
    expect(emitted.some((p) => p.endsWith('.spec.ts') && !p.endsWith('ledger.schema.spec.ts'))).toBe(false);
  });

  it('keeps its types, schema and saga machine', () => {
    expect(paths).toContain('src/app/types/ledger.types.ts');
    expect(paths).toContain('src/app/schemas/ledger.schema.ts');
    expect(paths).toContain('src/app/sagas/ledger.saga.ts');
  });

  it('has no route, sidebar entry, proxy rule or barrel export of a service or store', () => {
    const routes = content('src/app/app.routes.generated.ts');
    expect(routes).not.toContain('ledger');
    expect(routes).toContain('accounts');
    expect(content('src/app/shell/app-shell.component.ts')).not.toContain('/ledgers');
    expect(content('proxy.conf.js')).toContain('/accounts');
    expect(content('proxy.conf.js')).not.toContain('/ledgers');
    const barrel = content('src/app/index.ts');
    expect(barrel).toContain("export * from './types/ledger.types';");
    expect(barrel).not.toContain('ledger.service');
    expect(barrel).not.toContain('ledger.store');
    expect(barrel).toContain("export { AccountService");
  });

  it('has no row in the route requirements', () => {
    const open = DomainMetadataSchema.parse({ ...ledger, routeAccess: 'AUTHENTICATED' });
    expect(deriveRouteRequirements([open]).filter((row) => row.entity === 'Ledger')).toEqual([]);
  });
});

describe('the processor-written Account: a MANY_TO_ONE into Ledger', () => {
  it('renders the reference with no picker and no link', () => {
    const form = content('src/app/components/account-form.component.ts');
    expect(form).not.toContain('LedgerService');
    expect(form).not.toContain('ledger.service');
    const list = content('src/app/components/account-list.component.ts');
    expect(list).not.toContain('/ledgers');
  });

  it('keeps its service and store', () => {
    expect(paths).toContain('src/app/services/account.service.ts');
    expect(paths).toContain('src/app/stores/account.store.ts');
  });
});

describe('contract coverage', () => {
  it('reads restApi, and leaves internalClient to the Java client', () => {
    expect(CONTRACT_COVERAGE.restApi).toEqual({ state: 'READ' });
    expect(CONTRACT_COVERAGE.internalClient.state).toBe('JAVA_ONLY');
  });
});

describe('generating twice', () => {
  it('gives byte-identical output', () => {
    const again = buildGeneratedFiles([account, ledger], [], config);
    expect(again.map((f) => [f.path, f.content])).toEqual(files.map((f) => [f.path, f.content]));
  });
});
