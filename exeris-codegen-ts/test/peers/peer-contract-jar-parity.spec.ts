/**
 * The contract jar the Java reader is held to, read by the TypeScript reader.
 *
 * `exeris-e2e-tests/src/test/resources/contract/peer-contract/` holds `billing-contract.jar`, which
 * `PeerContractJarParityE2ETest` rebuilds from `source/` with `java.util.zip.ZipOutputStream` and
 * compares to the checked-in file, and `expected.json`, what a reader must find in it. That test
 * holds `PeerContractReader` to the file; this spec holds the TypeScript reader to it, so a rule
 * that one side changes alone fails the other.
 */

import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { loadPeerContract } from '../../src/peers/peer-contract.js';

const FIXTURE = join(
  dirname(fileURLToPath(import.meta.url)),
  '../../../exeris-e2e-tests/src/test/resources/contract/peer-contract',
);

describe('peer contract jar parity with PeerContractReader', () => {
  it('finds the entities and enums the contract file states, and ignores the rest of the jar', () => {
    const expected = JSON.parse(readFileSync(join(FIXTURE, 'expected.json'), 'utf-8')) as {
      entities: string[];
      enums: string[];
    };

    const peer = loadPeerContract({ name: 'billing', path: join(FIXTURE, 'billing-contract.jar') });

    expect(peer.domains.map((d) => d.entityName)).toEqual(expected.entities);
    expect(peer.enums.map((e) => e.name)).toEqual(expected.enums);
  });

  it('reads the same files as a directory, which unlike the jar also descends into a subdirectory', () => {
    const peer = loadPeerContract({ name: 'billing', path: join(FIXTURE, 'source') });

    expect(peer.domains.map((d) => d.entityName)).toEqual(['Hidden', 'Order', 'Zeta']);
    expect(peer.enums.map((e) => e.name)).toEqual(['Kind', 'Status']);
  });
});
