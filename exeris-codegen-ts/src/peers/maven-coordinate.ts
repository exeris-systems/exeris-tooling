/**
 * A peer named by Maven coordinate: where its jar is looked for and how a download is trusted
 * (ADR-048 Amendment 3, item 9).
 *
 * The jar is looked up in the local repository first, then in each configured repository in order.
 * A remote download is a release only, is verified against the repository's `.sha1` before a byte
 * of it is used, and is held in memory, never cached. A SNAPSHOT resolves from the local
 * repository only. No credential is read, so a repository that needs one is not reachable.
 */

import { createHash } from 'node:crypto';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';

/** Maven Central, the repository searched when none is configured. */
export const DEFAULT_REPOSITORIES: readonly string[] = ['https://repo.maven.apache.org/maven2'];

/** The upper bound on one downloaded jar. */
const MAX_DOWNLOAD_BYTES = 256 * 1024 * 1024;

export interface MavenCoordinate {
  groupId: string;
  artifactId: string;
  version: string;
}

/** A fetched resource: the HTTP status and the body. */
export interface FetchedResource {
  status: number;
  body: Buffer;
}

/** Fetches one URL; replaceable so resolution can be tested without a network. */
export type FetchResource = (url: string) => Promise<FetchedResource>;

export interface CoordinateResolutionOptions {
  /** The local Maven repository, a leading `~` meaning the home directory; `~/.m2/repository` when absent. */
  localRepository?: string;
  /** Remote repositories, searched in order; Maven Central when absent. */
  repositories?: readonly string[];
  fetchResource?: FetchResource;
}

/** The resolved jar and where it came from, for the message of a later refusal. */
export interface ResolvedJar {
  bytes: Buffer;
  source: string;
}

/** Raised when a coordinate cannot be resolved to a trusted jar; the caller names the peer. */
export class CoordinateResolutionError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'CoordinateResolutionError';
  }
}

const SEGMENT = /^[A-Za-z0-9_][A-Za-z0-9_.-]*$/;

/**
 * Parses `groupId:artifactId:version`. Every part becomes a path segment of a repository layout
 * or a URL, so it is restricted to the characters a coordinate is made of, and a part that could
 * climb out of the repository (`..`) is refused.
 */
export function parseCoordinate(text: string): MavenCoordinate {
  const parts = text.trim().split(':');
  if (parts.length !== 3 || parts.some((p) => p.trim().length === 0)) {
    throw new CoordinateResolutionError(
      `'${text}' is not a coordinate of the form groupId:artifactId:version`,
    );
  }
  const [groupId, artifactId, version] = parts.map((p) => p.trim()) as [string, string, string];
  for (const [label, value] of [['groupId', groupId], ['artifactId', artifactId], ['version', version]]) {
    const segments = value!.split('.');
    if (!SEGMENT.test(value!) || segments.some((s) => s === '' || s === '..')) {
      throw new CoordinateResolutionError(
        `the ${label} '${value}' of '${text}' holds characters a coordinate does not`,
      );
    }
  }
  return { groupId, artifactId, version };
}

export function formatCoordinate(c: MavenCoordinate): string {
  return `${c.groupId}:${c.artifactId}:${c.version}`;
}

/** The path of the jar below a repository root, as Maven lays it out. */
function repositoryPath(c: MavenCoordinate): string[] {
  return [...c.groupId.split('.'), c.artifactId, c.version, `${c.artifactId}-${c.version}.jar`];
}

export function defaultLocalRepository(): string {
  return join(homedir(), '.m2', 'repository');
}

/** Resolves a coordinate to the bytes of its jar, or throws naming what was tried. */
export async function resolveCoordinate(
  coordinate: MavenCoordinate,
  options: CoordinateResolutionOptions = {},
): Promise<ResolvedJar> {
  const configured = options.localRepository;
  const localRepository =
    configured === undefined
      ? defaultLocalRepository()
      : configured === '~' || configured.startsWith('~/')
        ? join(homedir(), configured.slice(1))
        : configured;
  const local = join(localRepository, ...repositoryPath(coordinate));
  if (existsSync(local) && statSync(local).isFile()) {
    return { bytes: readFileSync(local), source: local };
  }

  const text = formatCoordinate(coordinate);
  if (coordinate.version.endsWith('-SNAPSHOT')) {
    throw new CoordinateResolutionError(
      `${text} is a SNAPSHOT, which resolves from the local repository only, and ${local} does not exist. ` +
        `Install the peer into the local repository, or declare a release version`,
    );
  }

  const repositories = (options.repositories ?? DEFAULT_REPOSITORIES).map((r) => r.replace(/\/+$/, ''));
  for (const repository of repositories) {
    if (!repository.toLowerCase().startsWith('https://')) {
      throw new CoordinateResolutionError(
        `the repository ${repository} is not an https:// URL; a peer's jar is downloaded over HTTPS only`,
      );
    }
  }

  const fetchResource = options.fetchResource ?? defaultFetch;
  const tried: string[] = [];
  for (const repository of repositories) {
    const url = `${repository}/${repositoryPath(coordinate).join('/')}`;
    let jar: FetchedResource;
    try {
      jar = await fetchResource(url);
    } catch (error) {
      throw new CoordinateResolutionError(
        `cannot download ${url}: ${error instanceof Error ? error.message : String(error)}`,
      );
    }
    if (jar.status === 404) {
      tried.push(repository);
      continue;
    }
    if (jar.status !== 200) {
      throw new CoordinateResolutionError(`cannot download ${url}: HTTP ${jar.status}`);
    }
    if (jar.body.length > MAX_DOWNLOAD_BYTES) {
      throw new CoordinateResolutionError(`${url} is over the limit of ${MAX_DOWNLOAD_BYTES} bytes`);
    }
    await verifyChecksum(url, jar.body, fetchResource);
    return { bytes: jar.body, source: url };
  }

  throw new CoordinateResolutionError(
    `${text} is not in the local repository (${local}) nor in ${tried.join(', ')}`,
  );
}

async function verifyChecksum(url: string, body: Buffer, fetchResource: FetchResource): Promise<void> {
  let sidecar: FetchedResource;
  try {
    sidecar = await fetchResource(`${url}.sha1`);
  } catch (error) {
    throw new CoordinateResolutionError(
      `checksum not verified: cannot download ${url}.sha1: ${error instanceof Error ? error.message : String(error)}`,
    );
  }
  if (sidecar.status !== 200) {
    throw new CoordinateResolutionError(
      `checksum not verified: ${url}.sha1 answered HTTP ${sidecar.status}, and a download is not used without it`,
    );
  }
  const expected = sidecar.body.toString('utf8').trim().split(/\s+/)[0]?.toLowerCase() ?? '';
  const actual = createHash('sha1').update(body).digest('hex');
  if (expected !== actual) {
    throw new CoordinateResolutionError(
      `checksum not verified: ${url} hashes to ${actual}, its .sha1 says ${expected || '(empty)'}`,
    );
  }
}

/** The most redirects one download follows. */
export const MAX_REDIRECTS = 5;

/** One HTTP response as the network primitive reports it, redirects not followed. */
export interface RawResponse {
  status: number;
  /** The `Location` header, when present. */
  location?: string | null;
  /** The declared `Content-Length`, when present. */
  contentLength?: number | null;
  body: AsyncIterable<Uint8Array> | null;
}

/** Issues one request without following a redirect; replaceable so the policy runs without a network. */
export type RawFetch = (url: string) => Promise<RawResponse>;

const REDIRECT_STATUSES = new Set([301, 302, 303, 307, 308]);

/**
 * Builds a {@link FetchResource} over a network primitive. A redirect is followed only to an
 * `https://` location and at most {@link MAX_REDIRECTS} times, so a repository cannot lead a
 * download onto plain HTTP. A declared length over the limit is refused before the body is read,
 * and the body is cut off as soon as it passes the limit.
 */
export function createFetchResource(raw: RawFetch, maxBytes: number = MAX_DOWNLOAD_BYTES): FetchResource {
  return async (start: string) => {
    let url = start;
    for (let hops = 0; ; hops++) {
      const response = await raw(url);
      if (!REDIRECT_STATUSES.has(response.status)) {
        return { status: response.status, body: await readBounded(url, response, maxBytes) };
      }
      if (hops >= MAX_REDIRECTS) {
        throw new CoordinateResolutionError(`${start} redirects more than ${MAX_REDIRECTS} times`);
      }
      if (!response.location) {
        throw new CoordinateResolutionError(`${url} redirects without a Location`);
      }
      let target: URL;
      try {
        target = new URL(response.location, url);
      } catch {
        throw new CoordinateResolutionError(`${url} redirects to '${response.location}', which is not a URL`);
      }
      if (target.protocol !== 'https:') {
        throw new CoordinateResolutionError(
          `${url} redirects to ${target.href}, which is not an https:// URL; a peer's jar is downloaded over HTTPS only`,
        );
      }
      url = target.href;
    }
  };
}

async function readBounded(url: string, response: RawResponse, maxBytes: number): Promise<Buffer> {
  const over = () => new CoordinateResolutionError(`${url} is over the limit of ${maxBytes} bytes`);
  if (response.contentLength != null && response.contentLength > maxBytes) {
    throw over();
  }
  if (response.body === null) {
    return Buffer.alloc(0);
  }
  const chunks: Buffer[] = [];
  let total = 0;
  for await (const chunk of response.body) {
    total += chunk.length;
    if (total > maxBytes) {
      throw over();
    }
    chunks.push(Buffer.from(chunk));
  }
  return Buffer.concat(chunks, total);
}

const defaultFetch: FetchResource = createFetchResource(async (url) => {
  const response = await fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(60_000) });
  const length = response.headers.get('content-length');
  const declared = length === null ? NaN : Number(length);
  return {
    status: response.status,
    location: response.headers.get('location'),
    contentLength: Number.isFinite(declared) ? declared : null,
    body: response.body as AsyncIterable<Uint8Array> | null,
  };
});
