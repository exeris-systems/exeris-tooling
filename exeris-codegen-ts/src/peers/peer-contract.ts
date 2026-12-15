/**
 * A peer's contract artifact — the mesh's one input shape (ADR-048 §1).
 *
 * A peer contract is **not** "a second metadata directory". It is a published artifact:
 * the peer's `cap-manifest.json` together with the full `DomainMetadata` of the entities
 * it provides. Peers in one build are the *degenerate same-build case* — the same files
 * on a local path — never a second input model, which is why the metadata here is read by
 * the same loader the local path uses.
 *
 * The manifest is what makes a directory a contract rather than a pile of JSON, and it is
 * required: it carries the `schemaVersion` floor this module enforces, and it is the input
 * the client + registry slice (T12 / T17) resolves `@Provides` against. Requiring it now,
 * while nothing reads its body, is deliberate — accepting a manifest-less directory would
 * ship exactly the input model ADR-048 rejects, and taking it back later would break every
 * consumer that had adopted it.
 */

import { existsSync, readFileSync, statSync } from 'node:fs';
import { basename, join, sep } from 'node:path';
import {
  findMetadataFiles,
  loadMetadataFamiliesFromContents,
} from '../models/metadata-files.js';
import {
  CoordinateResolutionError,
  parseCoordinate,
  resolveCoordinate,
  type CoordinateResolutionOptions,
} from './maven-coordinate.js';
import { listZipEntries, readZipEntry, ZipFormatError } from './zip-reader.js';
import type { DomainMetadata } from '../models/domain-model.js';
import type { EnumMetadataForGen } from '../generators/api/enum-module-gen.js';

/** The manifest that makes a directory a contract artifact. */
export const CAP_MANIFEST_NAME = 'cap-manifest.json';

/**
 * Where a backend publishes its contract inside its jar and its class output (ADR-048
 * Amendment 3). A directory that holds this one, and no manifest of its own, is read as the
 * contract it contains.
 */
export const CONTRACT_DIRECTORY = join('META-INF', 'exeris', 'contract');

/**
 * The lowest `cap-manifest.json` schema this pipeline reads (ADR-048 §1).
 *
 * v2 is the version that carries the ADR-024 `CompositionStamp`; a v1 manifest is
 * stampless, so there is nothing to check a peer's composition against. A v1 peer is
 * rejected with an actionable error rather than accepted in a degraded mode — a peer
 * contract whose trust fields cannot be verified is not a weaker contract, it is an
 * unverified one, and generating types from it would say otherwise.
 */
export const MIN_MANIFEST_SCHEMA_VERSION = 2;

/** The most one contract file may be; a contract file is metadata, never bulk data. */
const MAX_CONTRACT_FILE_BYTES = 16 * 1024 * 1024;

/** The `mvn:` prefix of a coordinate given on the command line. */
const COORDINATE_PREFIX = 'mvn:';

/**
 * A peer the consumer has declared: the name it will be known by in *this* app, and exactly
 * one of the path to its contract artifact (a directory or a `.jar`) or the Maven coordinate of
 * its jar (`groupId:artifactId:version`).
 *
 * The name is the consumer's (ADR-048 §2). Nothing in the emitted artefacts carries an
 * application identity to read one from — `CapabilityModuleDescriptor` names a *module*,
 * `CompositionStamp` carries a verdict, a version and a content binding — and the name
 * lands in this app's own import paths, where it has to stay stable across whatever the
 * producer later renames itself to.
 */
export interface PeerContractRef {
  name: string;
  path?: string;
  coordinate?: string;
}

/** A loaded peer contract: the entities and enums this app may generate types from. */
export interface PeerContract {
  name: string;
  domains: DomainMetadata[];
  enums: EnumMetadataForGen[];
}

/**
 * A peer name is a path segment in the emitted tree and a segment of every import that
 * reaches it, so it is constrained rather than free text: an ASCII letter, then letters,
 * digits and single hyphens. Rejecting the rest here keeps a consumer-supplied string out
 * of `join(...)` and out of emitted module specifiers.
 */
const PEER_NAME = /^[a-zA-Z][a-zA-Z0-9]*(-[a-zA-Z0-9]+)*$/;

/**
 * Code-unit ordering, deliberately not `localeCompare`.
 *
 * These comparators decide the order of emitted files and of the lines in a peer's barrel, so
 * they leak straight into emitted text. `localeCompare` is backed by ICU collation data that
 * ships with the Node build and is versioned with it (`process.versions.icu`), and it disagrees
 * with code-unit order on ordinary identifiers — `Order` vs `order`, `Zeta` vs `alpha` and
 * `A` vs `_B` all invert. Two consumers on different Node builds would emit the same contract
 * in different orders.
 *
 * Code-unit order has no such dependency, it is what `Array.prototype.sort` already gives the
 * T13 manifest (`output/manifest.ts`), and it is what `String.compareTo` gives on the Java side
 * — which the client slice's Java peer-DTO emitter will have to agree with.
 */
function byCodeUnit(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

/** Raised for every malformed reference or untrustworthy artifact; the message names the peer. */
export class PeerContractError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'PeerContractError';
  }
}

/**
 * Parses one `--peer <name>=<path>` or `--peer <name>=mvn:<groupId>:<artifactId>:<version>`
 * reference. Splits on the FIRST `=` so a Windows path or a query-ish suffix cannot swallow the
 * separator.
 */
export function parsePeerRef(spec: string): PeerContractRef {
  const eq = spec.indexOf('=');
  if (eq <= 0) {
    throw new PeerContractError(
      `peer '${spec}' is not of the form <name>=<path> or <name>=mvn:<groupId>:<artifactId>:<version> — the name is declared by you, the ` +
        `consumer, and becomes the directory and import segment the peer's types are reached by`,
    );
  }

  const name = spec.slice(0, eq).trim();
  const path = spec.slice(eq + 1).trim();

  if (!PEER_NAME.test(name)) {
    throw new PeerContractError(
      `peer name '${name}' is not usable: it becomes a directory name and part of every import ` +
        `path that reaches the peer's types, so it must start with a letter and contain only ` +
        `letters, digits and single hyphens`,
    );
  }
  if (path.length === 0) {
    throw new PeerContractError(
      `peer '${name}' has no path — expected <name>=<path> or <name>=mvn:<groupId>:<artifactId>:<version>`,
    );
  }
  if (path.startsWith(COORDINATE_PREFIX)) {
    const coordinate = path.slice(COORDINATE_PREFIX.length);
    try {
      parseCoordinate(coordinate);
    } catch (error) {
      throw new PeerContractError(`peer '${name}': ${(error as Error).message}`);
    }
    return { name, coordinate };
  }

  return { name, path };
}

/** One file of a contract: its name inside the contract directory and its text. */
interface ContractFile {
  name: string;
  content: string;
}

/**
 * Whether a contract file is read. Only `cap-manifest.json`, `enum_*.json` and entity files are:
 * `view_*` and `capability_*` are not part of a contract, `events.json` is a part no TypeScript output
 * is made from, and any other file is skipped by name, the rule the Java reader applies.
 */
function isContractFile(name: string): boolean {
  return (
    name.endsWith('.json') &&
    !name.startsWith('view_') &&
    !name.startsWith('capability_') &&
    name !== 'events.json'
  );
}

/**
 * Reads a peer's contract artifact from disk: a directory, or a `.jar` whose entries under
 * `META-INF/exeris/contract/` are read in memory.
 *
 * Entities are sorted by name. A published artifact is unpacked by different tools onto
 * different filesystems, so peer order is made explicit rather than taken from the directory
 * listing, as the local generation path's `findMetadataFiles` does too.
 *
 * @throws PeerContractError when the artifact, the manifest, or the manifest's
 *         `schemaVersion` does not hold up — always naming the peer, since a consumer with
 *         several peers otherwise has to guess which one the build is complaining about.
 */
export function loadPeerContract(declared: PeerContractRef): PeerContract {
  requireExactlyOne(declared);
  if (declared.path === undefined) {
    throw new PeerContractError(
      `peer '${declared.name}': ${declared.coordinate} is a coordinate; it is resolved with ` +
        `resolvePeerContract, which may download it`,
    );
  }
  const path = declared.path;
  if (existsSync(path) && statSync(path).isFile()) {
    if (!path.toLowerCase().endsWith('.jar')) {
      throw new PeerContractError(
        `peer '${declared.name}': ${path} is a file but not a .jar — expected a contract directory, ` +
          `a directory holding ${CONTRACT_DIRECTORY}/, or a jar`,
      );
    }
    return contractFromJar(declared.name, readFileSync(path), path);
  }
  if (!existsSync(path) || !statSync(path).isDirectory()) {
    throw new PeerContractError(
      `peer '${declared.name}': ${path} is not a directory or a .jar — expected a contract artifact ` +
        `(its ${CAP_MANIFEST_NAME} plus the metadata of the entities it provides)`,
    );
  }

  const root = contractRoot(path);
  const files: ContractFile[] = [];
  const manifestPath = join(root, CAP_MANIFEST_NAME);
  if (existsSync(manifestPath)) {
    files.push({ name: CAP_MANIFEST_NAME, content: readFileSync(manifestPath, 'utf-8') });
  }
  for (const file of findMetadataFiles(root)) {
    const name = basename(file);
    if (name !== CAP_MANIFEST_NAME && isContractFile(name)) {
      files.push({ name, content: readFileSync(file, 'utf-8') });
    }
  }
  return contractFromFiles(declared.name, root, files);
}

/**
 * Reads a peer's contract from a path or a Maven coordinate. A coordinate is looked up in the
 * local repository, then downloaded over HTTPS from the configured repositories and checked
 * against the repository's `.sha1`; see {@link resolveCoordinate}.
 */
export async function resolvePeerContract(
  declared: PeerContractRef,
  options: CoordinateResolutionOptions = {},
): Promise<PeerContract> {
  requireExactlyOne(declared);
  if (declared.coordinate === undefined) {
    return loadPeerContract(declared);
  }
  try {
    const jar = await resolveCoordinate(parseCoordinate(declared.coordinate), options);
    return contractFromJar(declared.name, jar.bytes, jar.source);
  } catch (error) {
    if (error instanceof CoordinateResolutionError) {
      throw new PeerContractError(`peer '${declared.name}': ${error.message}`);
    }
    throw error;
  }
}

/** Resolves every declared peer, sorted by declared name so emission order is deterministic. */
export async function resolvePeerContracts(
  refs: PeerContractRef[],
  options: CoordinateResolutionOptions = {},
): Promise<PeerContract[]> {
  const contracts: PeerContract[] = [];
  for (const ref of [...refs].sort((a, b) => byCodeUnit(a.name, b.name))) {
    contracts.push(await resolvePeerContract(ref, options));
  }
  return contracts;
}

function requireExactlyOne(declared: PeerContractRef): void {
  if ((declared.path === undefined) === (declared.coordinate === undefined)) {
    throw new PeerContractError(`peer '${declared.name}': declare exactly one of a path or a coordinate`);
  }
}

/**
 * Reads the contract of a jar held in memory. Only entries directly under
 * `META-INF/exeris/contract/` are read; an entry name that is absolute or climbs with `..`
 * inside the contract directory is refused rather than skipped.
 */
function contractFromJar(peer: string, jar: Buffer, source: string): PeerContract {
  const prefix = `${CONTRACT_DIRECTORY.split(sep).join('/')}/`;
  const files: ContractFile[] = [];
  try {
    for (const entry of listZipEntries(jar).sort(byCodeUnit)) {
      if (!entry.startsWith(prefix)) {
        if (entry.includes(prefix)) {
          throw new PeerContractError(
            `peer '${peer}': ${source} holds the entry ${entry}, whose path is not a plain jar path`,
          );
        }
        continue;
      }
      const name = entry.slice(prefix.length);
      if (name === '..' || name.startsWith('/') || name.includes('\\') || name.split('/').includes('..')) {
        throw new PeerContractError(
          `peer '${peer}': ${source} holds the entry ${entry}, whose path leaves the contract directory`,
        );
      }
      if (!name.includes('/') && (name === CAP_MANIFEST_NAME || isContractFile(name))) {
        files.push({
          name,
          content: readZipEntry(jar, entry, MAX_CONTRACT_FILE_BYTES).toString('utf-8'),
        });
      }
    }
  } catch (error) {
    if (error instanceof ZipFormatError) {
      throw new PeerContractError(`peer '${peer}': cannot read ${source}: ${error.message}`);
    }
    throw error;
  }
  return contractFromFiles(peer, `${source}!/${prefix}`, files);
}

/** The manifest check and the family split, shared by every source. */
function contractFromFiles(peer: string, where: string, files: ContractFile[]): PeerContract {
  const manifest = files.find((f) => f.name === CAP_MANIFEST_NAME);
  if (manifest === undefined) {
    throw new PeerContractError(
      `peer '${peer}': no ${CAP_MANIFEST_NAME} in ${where} — a peer's contract is its ` +
        `${CAP_MANIFEST_NAME} plus the metadata of the entities it provides; a directory of ` +
        `metadata alone is not a contract, and its trust fields cannot be checked`,
    );
  }

  const schemaVersion = readManifestSchemaVersion(peer, manifest.content);
  if (schemaVersion < MIN_MANIFEST_SCHEMA_VERSION) {
    throw new PeerContractError(
      `peer '${peer}': ${CAP_MANIFEST_NAME} declares schemaVersion ${schemaVersion}, below ` +
        `the floor of ${MIN_MANIFEST_SCHEMA_VERSION} — v1 manifests carry no composition stamp, ` +
        `so there is nothing to verify the peer's contract against. Rebuild the peer with a ` +
        `current exeris-tooling`,
    );
  }

  const { domains, enums } = loadMetadataFamiliesFromContents(
    files.filter((f) => f.name !== CAP_MANIFEST_NAME).sort((a, b) => byCodeUnit(a.name, b.name)),
  );
  return {
    name: peer,
    domains: [...domains].sort((a, b) => byCodeUnit(a.entityName, b.entityName)),
    enums: [...enums].sort((a, b) => byCodeUnit(a.name, b.name)),
  };
}

/**
 * The directory the contract files are read from: the path itself when it holds the manifest,
 * else the `META-INF/exeris/contract/` it holds. One reader, so a published jar's contract
 * directory and a hand-assembled one are the same input.
 */
function contractRoot(path: string): string {
  if (existsSync(join(path, CAP_MANIFEST_NAME))) {
    return path;
  }
  const published = join(path, CONTRACT_DIRECTORY);
  return existsSync(published) && statSync(published).isDirectory() ? published : path;
}

/** Loads every declared path peer, sorted by declared name so emission order is deterministic. */
export function loadPeerContracts(refs: PeerContractRef[]): PeerContract[] {
  return [...refs]
    .sort((a, b) => byCodeUnit(a.name, b.name))
    .map(loadPeerContract);
}

function readManifestSchemaVersion(peerName: string, manifest: string): number {
  let parsed: unknown;
  try {
    parsed = JSON.parse(manifest);
  } catch (error) {
    throw new PeerContractError(
      `peer '${peerName}': ${CAP_MANIFEST_NAME} is not readable JSON — ` +
        (error instanceof Error ? error.message : String(error)),
    );
  }

  const version = (parsed as Record<string, unknown> | null)?.schemaVersion;
  if (typeof version !== 'number' || !Number.isInteger(version)) {
    throw new PeerContractError(
      `peer '${peerName}': ${CAP_MANIFEST_NAME} declares no integer schemaVersion — it is not a ` +
        `capability manifest this pipeline wrote`,
    );
  }
  return version;
}
