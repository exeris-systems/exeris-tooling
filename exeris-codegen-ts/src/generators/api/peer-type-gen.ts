/**
 * Peer DTOs and the peer client — what is generated from a peer's contract (ADR-048).
 *
 * A mesh consumer retypes a peer's vocabulary by hand, across a language boundary, with no
 * compiler in between; the first symptom of drift is a field that silently stopped
 * arriving. These types put a compiler there.
 *
 * Three shape decisions, all from ADR-048:
 *
 * - **Per peer, never merged** (§3). Each peer gets its own directory, its own enum module
 *   and its own barrel. Two peers may both call an entity `Order`, and T40 is this
 *   repository's own record of what happens when two identifiers meet in one namespace: an
 *   emitted app that does not compile, found by `ng build` and by no unit test. A merged
 *   barrel would reproduce that at mesh scale.
 * - **A copy per consumer** (§4). Publishing a shared package on a producer's behalf is a
 *   distribution decision; this pipeline generates into one app's tree.
 * - **DTOs.** The entity interface, its `Create`/`Update` shapes and (under
 *   `generateZod`) its schemas. Deliberately *not* the `Filter` and `ListResponse` shapes
 *   the local emitter also writes: those describe this app's own list and query surface,
 *   which the peer client does not offer.
 * - **A client per entity that serves an HTTP API** (§14): `restApi` alone gates it, so a
 *   `restApi = false` entity keeps its types and has no client. It takes the peer's origin,
 *   requests the path the local service requests for the same entity, and defines no
 *   resolver (§5). It is written under `generateServices`, and not in a contracts-only run,
 *   whose consumer need not be an Angular app: the client binds `HttpClient`.
 *
 * Field mapping, the create-DTO field selection, enum detection and the Zod expressions are
 * imported from `type-gen.ts` rather than re-implemented, so a peer's types and this app's
 * own cannot drift apart.
 */

import { outPath } from '../../core/paths.js';
import { storedMember } from '../../core/relationships.js';
import type { DomainMetadata } from '../../models/domain-model.js';
import { DslMapper } from '../../models/dsl-mapper.js';
import { modelTypeName } from '../../models/model-naming.js';
import type { GeneratorConfig } from '../../config.js';
import type { PeerContract } from '../../peers/peer-contract.js';
import { serviceApiPath } from '../angular/service-gen.js';
import { generateEnumTypes } from './enum-module-gen.js';
import { fileHeaderLines } from '../file-header.js';
import {
  buildZodType,
  collectEnumTypes,
  createDtoFields,
  createSchemaDeclaration,
  undeclaredReadInterfaceMembers,
  undeclaredReadSchemaMembers,
  updateDtoDeclaration,
  updateSchemaDeclaration,
} from './type-gen.js';

/** An emitted file, in the same (path, content) shape the orchestrator composes. */
export interface PeerOutputFile {
  path: string;
  content: string;
}

/** The app-relative root of one peer's tree. Peer names are validated at load. */
export function peerRoot(peerName: string): string {
  return outPath('peers', peerName);
}

/** What a peer's tree holds beyond its types. */
export interface PeerEmitOptions {
  /**
   * Whether the client of each entity that serves an HTTP API is written. It binds Angular's
   * `HttpClient`, so a run whose consumer need not be an Angular app turns it off.
   */
  client: boolean;
}

/** The entities of a peer that serve an HTTP API: the ones that have a client. */
export function servedEntities(peer: PeerContract): DomainMetadata[] {
  return peer.domains.filter((domain) => domain.restApi);
}

/**
 * Everything emitted for one peer, in a stable order: the enum module, one file per entity
 * (entities arrive sorted by the loader), the Zod schemas when enabled, the clients when
 * enabled and at least one entity serves an HTTP API, then the barrel.
 */
export function generatePeerTypes(
  peer: PeerContract,
  config: GeneratorConfig,
  options: PeerEmitOptions = { client: config.generateServices },
): PeerOutputFile[] {
  const root = peerRoot(peer.name);
  const files: PeerOutputFile[] = [
    { path: outPath(root, 'types', 'enums.ts'), content: generateEnumTypes(peer.enums, config.generateZod) },
  ];

  for (const domain of peer.domains) {
    files.push({
      path: outPath(root, 'types', `${DslMapper.toKebabCase(domain.entityName)}.types.ts`),
      content: peerInterface(peer.name, domain),
    });
  }

  if (config.generateZod) {
    for (const domain of peer.domains) {
      files.push({
        path: outPath(root, 'schemas', `${DslMapper.toKebabCase(domain.entityName)}.schema.ts`),
        content: peerZodSchema(peer.name, domain),
      });
    }
  }

  const clients = options.client && config.generateServices ? servedEntities(peer) : [];
  if (clients.length > 0) {
    files.push({ path: outPath(root, 'client', 'page.ts'), content: peerPageModule(peer.name) });
    for (const domain of clients) {
      files.push({
        path: outPath(root, 'client', `${DslMapper.toKebabCase(domain.entityName)}.client.ts`),
        content: peerClient(peer.name, domain),
      });
    }
  }

  files.push({
    path: outPath(root, 'index.ts'),
    content: peerBarrel(peer.name, peer.domains, config.generateZod, clients),
  });
  return files;
}

/** The header every peer file carries: whose vocabulary this is, and that it is a copy. */
function header(peerName: string, what: string): string[] {
  return [
    ...fileHeaderLines({
      title: what,
      lead: [`Peer contract: '${peerName}' — generated from that peer's published contract artifact.`],
    }),
    '',
  ];
}

function peerInterface(peerName: string, metadata: DomainMetadata): string {
  const typeName = modelTypeName(metadata.entityName);
  const enumTypes = collectEnumTypes(metadata.fields);

  const lines = header(peerName, `${metadata.displayName ?? metadata.entityName} — peer DTO`);

  if (enumTypes.length > 0) {
    lines.push(`import { ${enumTypes.join(', ')} } from './enums';`, '');
  }

  lines.push(`export interface ${typeName} {`);
  for (const field of metadata.fields) {
    if (!storedMember(field, metadata)) continue;
    const optional = field.required ? '' : '?';
    const comment = field.description ? ` // ${field.description}` : '';
    lines.push(`  ${field.name}${optional}: ${DslMapper.mapType(field.type).tsType};${comment}`);
  }
  lines.push(...undeclaredReadInterfaceMembers(metadata));
  lines.push('}', '');

  lines.push(`export interface ${typeName}Create {`);
  for (const field of createDtoFields(metadata)) {
    const optional = field.required ? '' : '?';
    lines.push(`  ${field.name}${optional}: ${DslMapper.mapType(field.type).tsType};`);
  }
  lines.push('}', '');

  lines.push(...updateDtoDeclaration(typeName, metadata));

  return lines.join('\n');
}

function peerZodSchema(peerName: string, metadata: DomainMetadata): string {
  const typeName = modelTypeName(metadata.entityName);
  const enumSchemas = collectEnumTypes(metadata.fields).map((e) => `${e}Schema`);

  const lines = header(peerName, `${metadata.displayName ?? metadata.entityName} — peer DTO schemas`);
  lines.push("import { z } from 'zod';");
  if (enumSchemas.length > 0) {
    lines.push(`import { ${enumSchemas.join(', ')} } from '../types/enums';`);
  }
  lines.push('');

  lines.push(`export const ${typeName}Schema = z.object({`);
  for (const field of metadata.fields) {
    if (!storedMember(field, metadata)) continue;
    lines.push(`  ${field.name}: ${buildZodType(field)},`);
  }
  lines.push(...undeclaredReadSchemaMembers(metadata));
  lines.push('});', '');

  lines.push(createSchemaDeclaration(typeName, metadata), '');

  lines.push(updateSchemaDeclaration(typeName, metadata));

  return lines.join('\n');
}

/**
 * One barrel per peer, and only per peer — the clients are exported from it and from nowhere
 * else. It is never re-exported from the app's own
 * `types/index.ts` or from `src/app/index.ts`: a consumer reaches a peer's `Order` through
 * `./peers/<peer>`, which is what keeps it distinct from its own `Order` and from the next
 * peer's.
 */
function peerBarrel(
  peerName: string,
  domains: DomainMetadata[],
  includeZod: boolean,
  clients: DomainMetadata[],
): string {
  const lines = header(peerName, 'Barrel export');
  lines.push("export * from './types/enums';");
  for (const domain of domains) {
    lines.push(`export * from './types/${DslMapper.toKebabCase(domain.entityName)}.types';`);
  }
  if (includeZod) {
    for (const domain of domains) {
      lines.push(`export * from './schemas/${DslMapper.toKebabCase(domain.entityName)}.schema';`);
    }
  }
  if (clients.length > 0) {
    lines.push("export * from './client/page';");
    for (const domain of clients) {
      lines.push(`export * from './client/${DslMapper.toKebabCase(domain.entityName)}.client';`);
    }
  }
  return lines.join('\n') + '\n';
}

/**
 * The page envelope the list route answers with, and the request that asks for one. One module
 * per peer, so that the per-entity clients share the two types and the barrel exports each once.
 * The `Peer` prefix keeps them apart from the app's own `Page` and `PageRequest`, which a
 * consumer may import in the same module.
 */
function peerPageModule(peerName: string): string {
  const lines = header(peerName, 'Page envelope');
  lines.push(
    '/** One page of rows, as the peer\'s list route answers it. */',
    'export interface PeerPage<T> {',
    '  content: T[];',
    '  totalElements: number;',
    '  totalPages: number;',
    '  size: number;',
    '  number: number;',
    '  first: boolean;',
    '  last: boolean;',
    '}',
    '',
    '/** A page of the list route: `page` is zero-based, `size` lies within 1..100 (the route serves 20 when absent). */',
    'export interface PeerPageRequest {',
    '  page?: number;',
    '  size?: number;',
    '}',
    '',
  );
  return lines.join('\n');
}

/**
 * The client of one peer entity that serves an HTTP API. It requests the path the local service
 * requests for the same entity ({@link serviceApiPath}), with the verbs the local service sends,
 * against the origin it is constructed with. It names no resolver and does no discovery: the
 * origin is the scheme and authority the caller already holds.
 */
function peerClient(peerName: string, metadata: DomainMetadata): string {
  const typeName = modelTypeName(metadata.entityName);
  const kebab = DslMapper.toKebabCase(metadata.entityName);
  const lines = header(peerName, `${metadata.displayName ?? metadata.entityName} — peer client`);
  lines.push(
    "import { HttpParams, type HttpClient } from '@angular/common/http';",
    "import type { Observable } from 'rxjs';",
    `import type { ${typeName}, ${typeName}Create, ${typeName}Update } from '../types/${kebab}.types';`,
    "import type { PeerPage, PeerPageRequest } from './page';",
    '',
    '/**',
    ` * Client of the ${metadata.entityName} API of peer '${peerName}'.`,
    ' *',
    ' * Every request goes to the origin given at construction, over the `HttpClient` given, so the',
    ' * app\'s interceptors apply as they do to its own calls.',
    ' */',
    `export class ${metadata.entityName}Client {`,
    '  private readonly http: HttpClient;',
    '  private readonly baseUrl: string;',
    '',
    '  /**',
    '   * @param http - the app\'s `HttpClient`',
    "   * @param origin - the peer's scheme and authority, such as `https://billing.example.com:8443`",
    '   */',
    '  constructor(http: HttpClient, origin: string) {',
    '    this.http = http;',
    `    this.baseUrl = \`\${origin.replace(/\\/+$/, '')}${serviceApiPath(metadata)}\`;`,
    '  }',
    '',
    '  /** One page of rows, unsorted and unfiltered. */',
    `  findAll(pageRequest: PeerPageRequest = {}): Observable<PeerPage<${typeName}>> {`,
    '    let params = new HttpParams();',
    "    if (pageRequest.page !== undefined) params = params.set('page', String(pageRequest.page));",
    "    if (pageRequest.size !== undefined) params = params.set('size', String(pageRequest.size));",
    `    return this.http.get<PeerPage<${typeName}>>(this.baseUrl, { params });`,
    '  }',
    '',
    `  findById(id: string): Observable<${typeName}> {`,
    `    return this.http.get<${typeName}>(\`\${this.baseUrl}/\${id}\`);`,
    '  }',
    '',
    `  create(data: ${typeName}Create): Observable<${typeName}> {`,
    `    return this.http.post<${typeName}>(this.baseUrl, data);`,
    '  }',
    '',
    `  update(id: string, data: ${typeName}Update): Observable<${typeName}> {`,
    `    return this.http.put<${typeName}>(\`\${this.baseUrl}/\${id}\`, data);`,
    '  }',
    '',
    '  delete(id: string): Observable<void> {',
    '    return this.http.delete<void>(`${this.baseUrl}/${id}`);',
    '  }',
    '}',
    '',
  );
  return lines.join('\n');
}
