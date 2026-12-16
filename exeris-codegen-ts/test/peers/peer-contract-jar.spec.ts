/**
 * A peer's contract read from a `.jar` path or a Maven coordinate (ADR-048 Amendment 3, items 7, 9
 * and 10).
 *
 * Coordinate resolution runs against a local repository directory laid out as Maven lays it out,
 * and against a remote served from the same layout through an injected fetch, so no test opens a
 * socket.
 */

import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import {
  loadPeerContract,
  parsePeerRef,
  resolvePeerContract,
  resolvePeerContracts,
} from '../../src/peers/peer-contract.js';
import { listZipEntries, readZipEntry, ZipFormatError } from '../../src/peers/zip-reader.js';
import { parseCoordinate, resolveCoordinate, type FetchResource } from '../../src/peers/maven-coordinate.js';
import { zip, type ZipFixtureEntry } from './zip-fixture.js';

const DIR = 'META-INF/exeris/contract/';

const MANIFEST = JSON.stringify({ schemaVersion: 2, stamp: { validated: true }, modules: [], later: { a: 1 } });

function entity(name: string): string {
  return JSON.stringify({ packageName: 'com.peer', entityName: name, fields: [{ name: 'id', type: 'java.util.UUID' }] });
}

function contractEntries(extra: ZipFixtureEntry[] = []): ZipFixtureEntry[] {
  return [
    { name: `${DIR}cap-manifest.json`, data: MANIFEST, method: 'deflate' },
    { name: `${DIR}Zeta.json`, data: entity('Zeta'), method: 'deflate' },
    { name: `${DIR}Order.json`, data: entity('Order') },
    { name: `${DIR}enum_Status.json`, data: JSON.stringify({ name: 'Status', qualifiedName: 'com.peer.Status', packageName: 'com.peer', values: [] }) },
    ...extra,
  ];
}

let root: string;
beforeEach(() => {
  root = mkdtempSync(join(tmpdir(), 'peer-jar-'));
});
afterEach(() => {
  rmSync(root, { recursive: true, force: true });
});

function writeJar(path: string, entries: ZipFixtureEntry[]): string {
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, zip(entries));
  return path;
}

/** Puts a jar where a Maven repository rooted at `repo` keeps `g:a:v`. */
function install(repo: string, g: string, a: string, v: string, bytes: Buffer, sha1?: string): void {
  const dir = join(repo, ...g.split('.'), a, v);
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, `${a}-${v}.jar`), bytes);
  if (sha1 !== undefined) writeFileSync(join(dir, `${a}-${v}.jar.sha1`), `${sha1}  ${a}-${v}.jar\n`);
}

const sha1 = (bytes: Buffer): string => createHash('sha1').update(bytes).digest('hex');

/** A fetch that serves a repository directory laid out as Maven does, and records what it was asked. */
function serve(repo: string, asked: string[] = [], basePathSegments = 1): FetchResource {
  return async (url) => {
    asked.push(url);
    const path = join(repo, ...new URL(url).pathname.split('/').filter(Boolean).slice(basePathSegments));
    return existsSync(path) ? { status: 200, body: readFileSync(path) } : { status: 404, body: Buffer.alloc(0) };
  };
}

describe('parsePeerRef — the coordinate form', () => {
  it('reads --peer name=mvn:groupId:artifactId:version as a coordinate', () => {
    expect(parsePeerRef('billing=mvn:eu.acme:billing:1.2.0')).toEqual({
      name: 'billing',
      coordinate: 'eu.acme:billing:1.2.0',
    });
  });

  it.each(['mvn:eu.acme:billing', 'mvn:a:b:c:d', 'mvn:eu.acme::1.0', 'mvn:../x:billing:1.0', 'mvn:eu.acme:bill/ing:1.0'])(
    'refuses the malformed coordinate %s, naming the peer',
    (value) => {
      expect(() => parsePeerRef(`billing=${value}`)).toThrow(/peer 'billing'/);
    },
  );
});

describe('loadPeerContract — a jar path', () => {
  it('reads only the entries under META-INF/exeris/contract/, DEFLATE and STORED alike', () => {
    const jar = writeJar(
      join(root, 'billing.jar'),
      contractEntries([
        { name: 'com/peer/Foo.class', data: 'bytes' },
        { name: `${DIR}view_Home.json`, data: '{"viewName":"Home"}' },
        { name: `${DIR}events.json`, data: JSON.stringify({ entityName: 'FromEvents', packageName: 'x' }) },
        { name: `${DIR}capability_Pay.json`, data: JSON.stringify({ entityName: 'FromCapability', packageName: 'x' }) },
        { name: `${DIR}nested/Hidden.json`, data: entity('Hidden') },
        { name: `${DIR}notes.txt`, data: 'not json' },
        { name: DIR, data: '' },
      ]),
    );

    const peer = loadPeerContract({ name: 'billing', path: jar });

    expect(peer.domains.map((d) => d.entityName)).toEqual(['Order', 'Zeta']);
    expect(peer.enums.map((e) => e.name)).toEqual(['Status']);
  });

  it('skips events.json by name, whatever it holds: no event type is generated for a peer', () => {
    for (const events of [
      JSON.stringify({ schemaVersion: 1, events: [{ entity: 'com.peer.Order', name: 'OrderPlacedEvent', payload: [] }] }),
      JSON.stringify({ schemaVersion: 7 }),
      '{not json',
    ]) {
      const jar = writeJar(join(root, 'billing.jar'), contractEntries([{ name: `${DIR}events.json`, data: events }]));

      const peer = loadPeerContract({ name: 'billing', path: jar });

      expect(peer.domains.map((d) => d.entityName)).toEqual(['Order', 'Zeta']);
      expect(peer.enums.map((e) => e.name)).toEqual(['Status']);
    }
  });

  it('extracts nothing to disk', () => {
    const jar = writeJar(join(root, 'out', 'billing.jar'), contractEntries());
    loadPeerContract({ name: 'billing', path: jar });
    expect(readdirSync(join(root, 'out'))).toEqual(['billing.jar']);
  });

  it('ignores manifest members it does not know', () => {
    const jar = writeJar(join(root, 'billing.jar'), contractEntries());
    expect(loadPeerContract({ name: 'billing', path: jar }).domains).toHaveLength(2);
  });

  it('refuses a jar with no contract entries as having no manifest', () => {
    const jar = writeJar(join(root, 'plain.jar'), [{ name: 'com/peer/Foo.class', data: 'bytes' }]);
    expect(() => loadPeerContract({ name: 'billing', path: jar })).toThrow(/peer 'billing'.*no cap-manifest\.json/s);
  });

  it('refuses a manifest below the schemaVersion floor, naming the peer', () => {
    const jar = writeJar(join(root, 'v1.jar'), [{ name: `${DIR}cap-manifest.json`, data: '{"schemaVersion":1}' }]);
    expect(() => loadPeerContract({ name: 'billing', path: jar })).toThrow(/peer 'billing'.*below the floor of 2/s);
  });

  it('refuses a file that is not a jar and a jar that is not an archive', () => {
    const text = join(root, 'contract.txt');
    writeFileSync(text, 'x');
    expect(() => loadPeerContract({ name: 'billing', path: text })).toThrow(/peer 'billing'.*not a \.jar/s);

    const broken = join(root, 'broken.jar');
    writeFileSync(broken, 'this is not a zip');
    expect(() => loadPeerContract({ name: 'billing', path: broken })).toThrow(/peer 'billing'.*cannot read/s);
  });

  it.each([
    ['climbs with ..', `${DIR}../../../evil.json`],
    ['holds a backslash', `${DIR}..\\evil.json`],
    ['is absolute inside the contract directory', `/${DIR}evil.json`],
    ['climbs from a nested directory', `${DIR}a/../../evil.json`],
  ])('refuses an entry whose path %s', (_label, name) => {
    const jar = writeJar(join(root, 'evil.jar'), contractEntries([{ name, data: entity('Evil') }]));
    expect(() => loadPeerContract({ name: 'billing', path: jar })).toThrow(/peer 'billing'.*(leaves|not a plain)/s);
  });

  it('refuses an entry whose recorded CRC-32 does not match its bytes', () => {
    const jar = writeJar(join(root, 'crc.jar'), [
      { name: `${DIR}cap-manifest.json`, data: MANIFEST, crc: 1 },
    ]);
    expect(() => loadPeerContract({ name: 'billing', path: jar })).toThrow(/peer 'billing'.*CRC-32/s);
  });

  it('refuses a coordinate handed to the synchronous loader', () => {
    expect(() => loadPeerContract({ name: 'billing', coordinate: 'a:b:1' })).toThrow(/peer 'billing'.*resolvePeerContract/s);
  });

  it('refuses a reference that declares both a path and a coordinate, or neither', () => {
    expect(() => loadPeerContract({ name: 'billing', path: root, coordinate: 'a:b:1' })).toThrow(/exactly one/);
    expect(() => loadPeerContract({ name: 'billing' })).toThrow(/exactly one/);
  });
});

describe('zip-reader', () => {
  it('lists files without directory entries and reads both methods', () => {
    const archive = zip([
      { name: 'dir/', data: '' },
      { name: 'dir/a.txt', data: 'alpha', method: 'deflate' },
      { name: 'b.txt', data: 'beta' },
    ]);
    expect(listZipEntries(archive)).toEqual(['dir/a.txt', 'b.txt']);
    expect(readZipEntry(archive, 'dir/a.txt', 100).toString()).toBe('alpha');
    expect(readZipEntry(archive, 'b.txt', 100).toString()).toBe('beta');
  });

  it('refuses an entry over the size limit before inflating it', () => {
    const archive = zip([{ name: 'big.txt', data: 'x'.repeat(1000), method: 'deflate' }]);
    expect(() => readZipEntry(archive, 'big.txt', 10)).toThrow(ZipFormatError);
  });

  it('refuses an entry that is not there and a truncated archive', () => {
    const archive = zip([{ name: 'a.txt', data: 'a' }]);
    expect(() => readZipEntry(archive, 'b.txt', 10)).toThrow(/no entry b\.txt/);
    expect(() => listZipEntries(archive.subarray(0, archive.length - 10))).toThrow(ZipFormatError);
  });
});

describe('zip-reader — archives it does not read', () => {
  const base = (): Buffer => zip([{ name: 'a.txt', data: 'alpha' }]);
  /** Offset of the central directory entry, which follows the local header, name and data. */
  const central = (b: Buffer): number => b.indexOf(Buffer.from([0x50, 0x4b, 0x01, 0x02]));

  it('refuses an encrypted entry', () => {
    const b = base();
    b.writeUInt16LE(b.readUInt16LE(central(b) + 8) | 1, central(b) + 8);
    expect(() => readZipEntry(b, 'a.txt', 100)).toThrow(/encrypted/);
  });

  it('refuses a compression method other than STORED and DEFLATE', () => {
    const b = base();
    b.writeUInt16LE(12, central(b) + 10);
    expect(() => readZipEntry(b, 'a.txt', 100)).toThrow(/compression method 12/);
  });

  it('refuses ZIP64 markers', () => {
    const entry = base();
    entry.writeUInt32LE(0xffffffff, central(entry) + 20);
    expect(() => readZipEntry(entry, 'a.txt', 100)).toThrow(/ZIP64/);
    const end = base();
    end.writeUInt16LE(0xffff, end.length - 12);
    expect(() => listZipEntries(end)).toThrow(/ZIP64/);
  });

  it('refuses a damaged central directory and a damaged local header', () => {
    const directory = base();
    directory.writeUInt32LE(0, central(directory));
    expect(() => listZipEntries(directory)).toThrow(/malformed/);

    const local = base();
    local.writeUInt32LE(0, 0);
    expect(() => readZipEntry(local, 'a.txt', 100)).toThrow(/local header/);
  });

  it('refuses an entry whose recorded size is not the size it inflates to', () => {
    const b = zip([{ name: 'a.txt', data: 'alpha', method: 'deflate' }]);
    b.writeUInt32LE(3, central(b) + 24);
    expect(() => readZipEntry(b, 'a.txt', 100)).toThrow(/the archive records 3/);
  });

  it('refuses data that runs past the end and deflate data that does not inflate', () => {
    const past = base();
    past.writeUInt32LE(0x7fffffff, central(past) + 20);
    expect(() => readZipEntry(past, 'a.txt', 100)).toThrow(/runs past/);

    const garbage = zip([{ name: 'a.txt', data: 'alpha', method: 'deflate' }]);
    garbage.fill(0xff, 30 + 5, 30 + 7);
    expect(() => readZipEntry(garbage, 'a.txt', 100)).toThrow(/does not inflate/);
  });
});

describe('parseCoordinate', () => {
  it('parses groupId:artifactId:version', () => {
    expect(parseCoordinate('eu.acme:billing:1.2.0')).toEqual({ groupId: 'eu.acme', artifactId: 'billing', version: '1.2.0' });
  });

  it.each(['a:b', 'a:b:c:d', 'a::c', '..:b:1', 'a.:b:1', 'a:b/c:1', 'a:b:1 2'])('refuses %s', (text) => {
    expect(() => parseCoordinate(text)).toThrow();
  });
});

describe('resolvePeerContract — a Maven coordinate', () => {
  const noNetwork: FetchResource = async () => {
    throw new Error('the network was opened');
  };

  it('reads the jar from the local repository without any download', async () => {
    const repo = join(root, 'repo');
    install(repo, 'eu.acme', 'billing', '1.2.0', zip(contractEntries()));

    const peer = await resolvePeerContract(
      { name: 'billing', coordinate: 'eu.acme:billing:1.2.0' },
      { localRepository: repo, fetchResource: noNetwork },
    );

    expect(peer.domains.map((d) => d.entityName)).toEqual(['Order', 'Zeta']);
  });

  it('resolves a SNAPSHOT from the local repository only', async () => {
    const repo = join(root, 'repo');
    install(repo, 'eu.acme', 'billing', '1.3.0-SNAPSHOT', zip(contractEntries()));
    const found = await resolvePeerContract(
      { name: 'billing', coordinate: 'eu.acme:billing:1.3.0-SNAPSHOT' },
      { localRepository: repo, fetchResource: noNetwork },
    );
    expect(found.domains).toHaveLength(2);

    await expect(
      resolvePeerContract(
        { name: 'billing', coordinate: 'eu.acme:billing:9.9.9-SNAPSHOT' },
        { localRepository: repo, fetchResource: noNetwork },
      ),
    ).rejects.toThrow(/peer 'billing'.*SNAPSHOT.*local repository only/s);
  });

  it('expands a leading ~ in the local repository to the home directory', async () => {
    await expect(
      resolveCoordinate(parseCoordinate('eu.acme:billing:1.2.0'), {
        localRepository: '~/m7-npm-peer-contract-absent',
        repositories: ['https://repo.example.com'],
        fetchResource: serve(join(root, 'none')),
      }),
    ).rejects.toThrow(new RegExp(`${homedir().replace(/[/\\]/g, '.')}.m7-npm-peer-contract-absent`));
  });

  it('downloads a release the local repository lacks, after checking its .sha1, and caches nothing', async () => {
    const remote = join(root, 'remote');
    const bytes = zip(contractEntries());
    install(remote, 'eu.acme', 'billing', '1.2.0', bytes, sha1(bytes));
    const local = join(root, 'local');
    mkdirSync(local);
    const asked: string[] = [];

    const peer = await resolvePeerContract(
      { name: 'billing', coordinate: 'eu.acme:billing:1.2.0' },
      { localRepository: local, repositories: ['https://repo.example.com/maven2/'], fetchResource: serve(remote, asked) },
    );

    expect(peer.domains).toHaveLength(2);
    expect(asked).toEqual([
      'https://repo.example.com/maven2/eu/acme/billing/1.2.0/billing-1.2.0.jar',
      'https://repo.example.com/maven2/eu/acme/billing/1.2.0/billing-1.2.0.jar.sha1',
    ]);
    expect(readdirSync(local)).toEqual([]);
  });

  it('refuses a download whose bytes do not match its .sha1', async () => {
    const remote = join(root, 'remote');
    const bytes = zip(contractEntries());
    install(remote, 'eu.acme', 'billing', '1.2.0', bytes, sha1(Buffer.from('something else')));

    await expect(
      resolvePeerContract(
        { name: 'billing', coordinate: 'eu.acme:billing:1.2.0' },
        { localRepository: join(root, 'local'), repositories: ['https://repo.example.com/m'], fetchResource: serve(remote) },
      ),
    ).rejects.toThrow(/peer 'billing'.*checksum not verified/s);
  });

  it('refuses a download that has no .sha1', async () => {
    const remote = join(root, 'remote');
    install(remote, 'eu.acme', 'billing', '1.2.0', zip(contractEntries()));

    await expect(
      resolvePeerContract(
        { name: 'billing', coordinate: 'eu.acme:billing:1.2.0' },
        { localRepository: join(root, 'local'), repositories: ['https://repo.example.com/m'], fetchResource: serve(remote) },
      ),
    ).rejects.toThrow(/peer 'billing'.*checksum not verified.*HTTP 404/s);
  });

  it('tries the configured repositories in order and stops at the first that has the jar', async () => {
    const first = join(root, 'first');
    const second = join(root, 'second');
    mkdirSync(first);
    const bytes = zip(contractEntries());
    install(second, 'eu.acme', 'billing', '1.2.0', bytes, sha1(bytes));
    const asked: string[] = [];
    const fetchBoth: FetchResource = async (url) =>
      serve(new URL(url).host === 'one.example.com' ? first : second, asked, 0)(url);

    await resolvePeerContract(
      { name: 'billing', coordinate: 'eu.acme:billing:1.2.0' },
      { localRepository: join(root, 'local'), repositories: ['https://one.example.com', 'https://two.example.com'], fetchResource: fetchBoth },
    );

    expect(asked.map((u) => new URL(u).host)).toEqual(['one.example.com', 'two.example.com', 'two.example.com']);
  });

  it('names where it looked when no repository has the coordinate', async () => {
    mkdirSync(join(root, 'remote'));
    await expect(
      resolvePeerContract(
        { name: 'billing', coordinate: 'eu.acme:billing:1.2.0' },
        { localRepository: join(root, 'local'), repositories: ['https://repo.example.com/m'], fetchResource: serve(join(root, 'remote')) },
      ),
    ).rejects.toThrow(/peer 'billing'.*not in the local repository.*repo\.example\.com/s);
  });

  it('refuses a repository that is not https, before any request', async () => {
    await expect(
      resolveCoordinate(parseCoordinate('eu.acme:billing:1.2.0'), {
        localRepository: join(root, 'local'),
        repositories: ['http://repo.example.com/m'],
        fetchResource: noNetwork,
      }),
    ).rejects.toThrow(/not an https/);
  });

  it('refuses a transfer error and a server error rather than trying the next repository', async () => {
    const options = { localRepository: join(root, 'local'), repositories: ['https://a.example.com', 'https://b.example.com'] };
    await expect(
      resolveCoordinate(parseCoordinate('eu.acme:billing:1.2.0'), { ...options, fetchResource: noNetwork }),
    ).rejects.toThrow(/cannot download .*the network was opened/);
    await expect(
      resolveCoordinate(parseCoordinate('eu.acme:billing:1.2.0'), {
        ...options,
        fetchResource: async () => ({ status: 503, body: Buffer.alloc(0) }),
      }),
    ).rejects.toThrow(/HTTP 503/);
  });

  it('refuses a .sha1 that cannot be fetched or is empty', async () => {
    const bytes = zip(contractEntries());
    const options = { localRepository: join(root, 'local'), repositories: ['https://repo.example.com'] };
    const coordinate = parseCoordinate('eu.acme:billing:1.2.0');

    await expect(
      resolveCoordinate(coordinate, {
        ...options,
        fetchResource: async (url) => {
          if (url.endsWith('.sha1')) throw new Error('reset');
          return { status: 200, body: bytes };
        },
      }),
    ).rejects.toThrow(/checksum not verified: cannot download .*reset/);

    await expect(
      resolveCoordinate(coordinate, {
        ...options,
        fetchResource: async (url) => ({ status: 200, body: url.endsWith('.sha1') ? Buffer.alloc(0) : bytes }),
      }),
    ).rejects.toThrow(/checksum not verified.*\(empty\)/);
  });

  it('reads a coordinate and a path in one build, sorted by declared name', async () => {
    const repo = join(root, 'repo');
    install(repo, 'eu.acme', 'billing', '1.2.0', zip(contractEntries()));
    const jar = writeJar(join(root, 'shipping.jar'), contractEntries());

    const peers = await resolvePeerContracts(
      [
        { name: 'shipping', path: jar },
        { name: 'billing', coordinate: 'eu.acme:billing:1.2.0' },
      ],
      { localRepository: repo, fetchResource: noNetwork },
    );

    expect(peers.map((p) => p.name)).toEqual(['billing', 'shipping']);
  });
});
