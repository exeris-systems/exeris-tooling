/**
 * The contract directory the Java peer client generator is held to, read by the TypeScript emitter.
 *
 * `exeris-e2e-tests/src/test/resources/contract/peer-client/` holds a producer's contract and
 * `expected.json`: which entities have a peer client, the path each requests and the verb each
 * operation sends. `PeerClientParityE2ETest` holds the Java client to it; this spec holds the
 * TypeScript client to it, so a route rule that one side changes alone fails the other.
 */

import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DEFAULT_CONFIG } from '../../../src/config.js';
import { generatePeerTypes } from '../../../src/generators/api/peer-type-gen.js';
import { loadPeerContract } from '../../../src/peers/peer-contract.js';

const FIXTURE = join(
  dirname(fileURLToPath(import.meta.url)),
  '../../../../exeris-e2e-tests/src/test/resources/contract/peer-client',
);

interface Expected {
  peer: string;
  clients: Record<string, string>;
  withoutClient: string[];
  verbs: Record<string, string>;
}

const expected = JSON.parse(readFileSync(join(FIXTURE, 'expected.json'), 'utf-8')) as Expected;
const files = generatePeerTypes(loadPeerContract({ name: expected.peer, path: FIXTURE }), DEFAULT_CONFIG, {
  client: true,
});
const clientFiles = files.filter((f) => f.path.includes('/client/') && f.path.endsWith('.client.ts'));

describe('peer client parity with the Java peer client', () => {
  it('has a client for each entity that serves an HTTP API and for no other', () => {
    expect(clientFiles.map((f) => f.path)).toEqual(
      Object.keys(expected.clients).map((entity) => `peers/${expected.peer}/client/${entity.toLowerCase()}.client.ts`),
    );
    for (const entity of expected.withoutClient) {
      expect(files.map((f) => f.path)).not.toContain(`peers/${expected.peer}/client/${entity.toLowerCase()}.client.ts`);
      expect(files.map((f) => f.path)).toContain(`peers/${expected.peer}/types/${entity.toLowerCase()}.types.ts`);
    }
  });

  it('requests the stated path and sends the stated verb for each operation', () => {
    for (const [entity, path] of Object.entries(expected.clients)) {
      const content = clientFiles.find((f) => f.path.endsWith(`/${entity.toLowerCase()}.client.ts`))?.content ?? '';
      expect(content).toContain(`}${path}\``);
      for (const verb of Object.values(expected.verbs)) {
        expect(content).toContain(`this.http.${verb}<`);
      }
    }
  });
});
