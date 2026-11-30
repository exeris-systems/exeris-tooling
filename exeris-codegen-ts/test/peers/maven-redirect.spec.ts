import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import {
  createFetchResource,
  MAX_REDIRECTS,
  parseCoordinate,
  resolveCoordinate,
  type RawResponse,
} from '../../src/peers/maven-coordinate.js';

const JAR = 'https://repo.example.com/m/eu/acme/billing/1.2.0/billing-1.2.0.jar';
const BYTES = Buffer.from('not really a jar');

async function* chunks(...parts: Buffer[]): AsyncGenerator<Uint8Array> {
  for (const part of parts) yield part;
}

const ok = (body: Buffer, extra: Partial<RawResponse> = {}): RawResponse => ({
  status: 200,
  body: chunks(body),
  ...extra,
});
const redirect = (location: string): RawResponse => ({ status: 302, location, body: null });

describe('createFetchResource', () => {
  it('follows a redirect to an https location, resolving a relative one against the request', async () => {
    const asked: string[] = [];
    const fetchResource = createFetchResource(async (url) => {
      asked.push(url);
      return url === JAR ? redirect('/mirror/billing.jar') : ok(BYTES);
    });
    const got = await fetchResource(JAR);
    expect(got.body.equals(BYTES)).toBe(true);
    expect(asked).toEqual([JAR, 'https://repo.example.com/mirror/billing.jar']);
  });

  it('refuses a redirect to http://', async () => {
    const fetchResource = createFetchResource(async () => redirect('http://evil.example.com/billing.jar'));
    await expect(fetchResource(JAR)).rejects.toThrow(/redirects to http:\/\/evil\.example\.com.*https/);
  });

  it('refuses a redirect without a Location', async () => {
    const fetchResource = createFetchResource(async () => ({ status: 301, body: null }));
    await expect(fetchResource(JAR)).rejects.toThrow(/without a Location/);
  });

  it(`follows ${MAX_REDIRECTS} redirects and refuses the next`, async () => {
    let calls = 0;
    const loop = createFetchResource(async () => {
      calls++;
      return redirect(`https://repo.example.com/hop${calls}`);
    });
    await expect(loop(JAR)).rejects.toThrow(/redirects more than 5 times/);
    expect(calls).toBe(MAX_REDIRECTS + 1);

    let n = 0;
    const exact = createFetchResource(async () => (n++ < MAX_REDIRECTS ? redirect('https://repo.example.com/x') : ok(BYTES)));
    expect((await exact(JAR)).status).toBe(200);
  });

  it('refuses a declared length over the limit without reading the body', async () => {
    let read = false;
    const body: AsyncIterable<Uint8Array> = {
      [Symbol.asyncIterator]() {
        read = true;
        return chunks(BYTES);
      },
    };
    const fetchResource = createFetchResource(async () => ({ status: 200, contentLength: 11, body }), 10);
    await expect(fetchResource(JAR)).rejects.toThrow(/over the limit of 10 bytes/);
    expect(read).toBe(false);
  });

  it('stops reading a body that passes the limit whatever length it declared', async () => {
    let yielded = 0;
    async function* endless(): AsyncGenerator<Uint8Array> {
      for (;;) {
        yielded++;
        yield Buffer.alloc(4);
      }
    }
    const fetchResource = createFetchResource(async () => ({ status: 200, body: endless() }), 10);
    await expect(fetchResource(JAR)).rejects.toThrow(/over the limit of 10 bytes/);
    expect(yielded).toBe(3);
  });

  it('returns a body at the limit', async () => {
    const fetchResource = createFetchResource(async () => ok(Buffer.alloc(10), { contentLength: 10 }), 10);
    expect((await fetchResource(JAR)).body.length).toBe(10);
  });
});

describe('resolveCoordinate over a redirecting repository', () => {
  let root: string;
  beforeEach(() => {
    root = mkdtempSync(join(tmpdir(), 'maven-redirect-'));
  });
  afterEach(() => {
    rmSync(root, { recursive: true, force: true });
  });

  const sha1 = createHash('sha1').update(BYTES).digest('hex');
  const options = (raw: (url: string) => Promise<RawResponse>) => ({
    localRepository: join(root, 'local'),
    repositories: ['https://repo.example.com/m'],
    fetchResource: createFetchResource(raw),
  });
  const coordinate = parseCoordinate('eu.acme:billing:1.2.0');

  it('refuses a jar that redirects to http://', async () => {
    await expect(
      resolveCoordinate(coordinate, options(async () => redirect('http://cdn.example.com/billing.jar'))),
    ).rejects.toThrow(/not an https:\/\/ URL/);
  });

  it('refuses a .sha1 that redirects to http://', async () => {
    await expect(
      resolveCoordinate(
        coordinate,
        options(async (url) =>
          url.endsWith('.sha1') ? redirect('http://cdn.example.com/billing.jar.sha1') : ok(BYTES),
        ),
      ),
    ).rejects.toThrow(/cannot download .*\.sha1: .*not an https:\/\/ URL/);
  });

  it('accepts a jar and a .sha1 that redirect to https://', async () => {
    const resolved = await resolveCoordinate(
      coordinate,
      options(async (url) =>
        url.startsWith('https://cdn.example.com/')
          ? ok(url.endsWith('.sha1') ? Buffer.from(sha1) : BYTES)
          : redirect(`https://cdn.example.com/${url.slice(url.lastIndexOf('/') + 1)}`),
      ),
    );
    expect(resolved.bytes.equals(BYTES)).toBe(true);
  });
});
