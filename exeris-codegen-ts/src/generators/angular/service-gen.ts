/**
 * Angular Service Generator
 * Generates Angular 22+ services from domain metadata.
 */

import { outPath } from '../../core/paths.js';
import type { DomainMetadata } from '../../models/index.js';
import { DslMapper, modelTypeName } from '../../models/index.js';
import { SAGA_START_SEGMENT, sagaDefinitionName, startsSagaFromApi } from '../../models/saga-trigger.js';
import type { GeneratorConfig } from '../../config.js';
 import type { CodeGenerator, GeneratedFile, GeneratorContext } from '../../core/generator-registry.js';
import type { BackendType } from '../../core/backend-strategy.js';
import { enumTypeOf } from './field-render.js';
import { filterProperties, searchableProperties, sortableProperties, type ListQueryProperty } from './list-query.js';
import { fileHeaderLines } from '../file-header.js';
import { tsSingleQuoted } from './ts-literal.js';
import {
  entityTypeImport,
  fieldEnumImports,
  mapScopedType,
  typeImports,
  typeScopeOf,
  type AppTypes,
  type TypeScope,
} from '../../core/type-references.js';



export { GeneratedFile };

/**
 * The API path an emitted service calls, and the single authority on it.
 *
 * Exported because the generated **service spec** must assert the URL the service actually builds.
 * ADR-058's rule for the Java half — the emitted double and its subject come from one source of
 * truth — has the same trap here: a spec that re-derives the path agrees with the service only
 * until one of them changes, and then it asserts a fiction.
 *
 * Mirrors the SDK's `DomainMetadata.effectivePath()`, which is what the emitted kernel router
 * registers, so client and server agree by construction.
 */
export function serviceApiPath(metadata: DomainMetadata): string {
  return metadata.apiPath ?? metadata.path ?? `/${DslMapper.routePlural(metadata.entityName)}`;
}

export class ServiceGenerator implements CodeGenerator {
  readonly name = 'ServiceGenerator';
  readonly artifactType = 'SERVICE' as const;
  readonly supportedBackends: BackendType[] = [];
  readonly priority = 5;

  generate(domain: DomainMetadata, context: GeneratorContext): GeneratedFile | null {
    const content = this.generateServiceContent(domain, context);
    const fileName = `${DslMapper.toKebabCase(domain.entityName)}.service.ts`;
    const filePath = outPath('services', fileName);

    return {
      path: filePath,
      content,
      artifactType: 'SERVICE',
      overwritable: true,
    };
  }

  generateAggregate(domains: DomainMetadata[], _context: GeneratorContext): GeneratedFile[] {
    return [
      {
        path: 'services/index.ts',
        content: this.generateServicesBarrel(domains),
        artifactType: 'SERVICE',
        overwritable: true,
      },
    ];
  }

  private generateServicesBarrel(domains: DomainMetadata[]): string {
    const lines: string[] = [
      ...fileHeaderLines({ title: 'Services - Barrel Export', doNotEdit: 'omit' }),
      ``,
    ];

    for (const domain of domains) {
      const kebab = DslMapper.toKebabCase(domain.entityName);
      lines.push(`export * from './${kebab}.service';`);
    }

    return lines.join('\n');
  }

  private generateServiceContent(domain: DomainMetadata, context: GeneratorContext): string {
    const metadata = domain;
    const entityName = metadata.entityName;

    // The emitted service must request what the emitted server serves. The router registers the
    // entity's path with no version segment and the OpenAPI document publishes the same, so
    // apiVersion is deliberately NOT folded into the URL here. Without a declared path the
    // fallback is the kebab-cased plural, the segment effectivePath() derives.
    const apiPath = serviceApiPath(metadata);

    // Collect enum types for imports (fields + action params — T20a)
    const scope = typeScopeOf(context);
    const enumTypes = this.collectEnumTypes(metadata, scope);

    // The list route's equality filters and sort keys (ADR-096): exactly what the server reads.
    const filterableFields = filterProperties(metadata, (field) => enumTypeOf(field, context.enums ?? []) !== undefined)
      .map((property) => ({ name: property.name, filterType: this.filterType(property, enumTypes, context) }));
    const sortFields = sortableProperties(metadata, (field) => enumTypeOf(field, context.enums ?? []) !== undefined).map((property) => property.name);
    // The route refuses a non-blank search on an entity with nothing searchable, so the request type
    // offers `search` only where the server reads it.
    const searchFields = searchableProperties(metadata).map((property) => property.name);

    // T1: actions are served at POST {base}/{id}/actions/{kebab(name)} (matches the
    // OpenAPI path + the kernel route), and the server responds with the updated
    // aggregate — so the client method takes the entity id and returns the entity.
    // A streaming action has no respond-once route: the kernel serves that path as a
    // stream only, and its client is the action stream client.
    const servedActions = (metadata.actions ?? []).filter((action) => !action.streaming);
    // The entities an action parameter is typed by, which the method signatures name; the entity's
    // own type is imported already.
    const entityImports = typeImports(servedActions.flatMap((action) => (action.params ?? []).map((p) => p.type)), scope)
      .entities.filter((entity) => entity.entityName !== entityName)
      .map((entity) => entityTypeImport(entity, '../types'));
    const actions = servedActions.map((action) => ({
      name: action.name,
      description: action.description ?? `Execute ${action.name} action`,
      // methodName: valid camelCase JS identifier (kebab/snake action names would
      // otherwise emit invalid syntax); kebabName: the URL segment, matching the kernel route.
      methodName: DslMapper.toMethodName(action.name),
      kebabName: DslMapper.toKebabCase(action.name),
      hasParams: action.params && action.params.length > 0,
      params: (action.params ?? []).map((p) => ({
        name: p.name,
        tsType: p.required ? withoutNull(mapScopedType(p.type, scope).tsType) : mapScopedType(p.type, scope).tsType,
        required: p.required,
        description: p.description,
        bindingSource: (p.bindingSource ?? 'BODY') as 'BODY' | 'QUERY',
        queryKey: (p.queryKey && p.queryKey.trim().length > 0) ? p.queryKey : p.name,
      })),
    }));

    const blobFields = (metadata.fields ?? []).filter((f) => f.blob !== undefined);

    // Generate service content inline (without template file for reliability)
    return this.renderService({
      entityName,
      apiPath,
      apiBasePath: context.config.apiBasePath,
      generateZod: context.config.generateZod,
      softDelete: metadata.softDelete,
      filterableFields,
      sortFields,
      searchFields,
      actions,
      enumTypes,
      entityImports,
      blobFields,
      sagaStart: startsSagaFromApi(metadata) ? { definitionName: sagaDefinitionName(metadata) } : null,
    });
  }

  private renderService(data: Record<string, unknown>): string {
    const { entityName, apiBasePath, apiPath, softDelete, filterableFields, sortFields, searchFields, actions, enumTypes, entityImports, blobFields, sagaStart } = data as {
      entityName: string;
      apiBasePath: string;
      apiPath: string;
      generateZod: boolean;
      softDelete: boolean;
      filterableFields: Array<{ name: string; filterType: string }>;
      sortFields: string[];
      searchFields: string[];
      actions: Array<{
        name: string;
        description: string;
        methodName: string;
        kebabName: string;
        hasParams: boolean;
        params: Array<{ name: string; tsType: string; required: boolean; description?: string; bindingSource: 'BODY' | 'QUERY'; queryKey: string }>;
      }>;
      enumTypes: string[];
      entityImports: string[];
      blobFields: Array<{ name: string }>;
      sagaStart: { definitionName: string } | null;
    };

    const modelName = modelTypeName(entityName);
    const kebabName = entityName.replace(/([a-z])([A-Z])/g, '$1-$2').toLowerCase();
    const hasBlobs = blobFields && blobFields.length > 0;
    const lines: string[] = [];

    // Header
    lines.push(...fileHeaderLines({ title: `${entityName} API Service` }));
    lines.push(``);
    lines.push(`import { Injectable, inject } from '@angular/core';`);
    lines.push(`import { HttpClient, HttpParams } from '@angular/common/http';`);
    if (hasBlobs) {
      lines.push(`import { Observable, of } from 'rxjs';`);
      lines.push(`import { catchError, map } from 'rxjs';`);
    } else {
      lines.push(`import { Observable } from 'rxjs';`);
    }
    lines.push(``);

    // Import types from types file
    lines.push(`import type { ${modelName}, ${modelName}Create, ${modelName}Update } from '../types/${kebabName}.types';`);
    if (hasBlobs) {
      lines.push(`import type { BlobDescriptor } from '../types';`);
    }

    // Add enum imports if needed
    if (enumTypes && enumTypes.length > 0) {
      lines.push(`import type { ${enumTypes.join(', ')} } from '../types/enums';`);
    }
    lines.push(...entityImports);
    lines.push(``);

    // Re-export types for convenience
    lines.push(`// Re-export types for convenience`);
    lines.push(`export type { ${modelName}, ${modelName}Create, ${modelName}Update } from '../types/${kebabName}.types';`);
    if (hasBlobs) {
      lines.push(`export type { BlobDescriptor } from '../types';`);
    }
    lines.push(``);

    // Page and PageRequest interfaces (only define once, not duplicated)
    lines.push(`// ============================================================================`);
    lines.push(`// Pagination Types`);
    lines.push(`// ============================================================================`);
    lines.push(``);

    // Page interface
    lines.push(`export interface Page<T> {`);
    lines.push(`  content: T[];`);
    lines.push(`  totalElements: number;`);
    lines.push(`  totalPages: number;`);
    lines.push(`  size: number;`);
    lines.push(`  number: number;`);
    lines.push(`  first: boolean;`);
    lines.push(`  last: boolean;`);
    lines.push(`}`);
    lines.push(``);

    lines.push(`/**`);
    lines.push(` * A page of the list route: \`page\` is zero-based, \`size\` lies within 1..100 (the route serves`);
    lines.push(` * 20 when it is absent), and \`sort\` names one property the route sorts on, ascending unless`);
    lines.push(` * \`direction\` says otherwise. Without \`sort\` the rows come in id order.`);
    lines.push(` */`);
    lines.push(`export interface PageRequest {`);
    lines.push(`  page?: number;`);
    lines.push(`  size?: number;`);
    lines.push(`  sort?: string;`);
    lines.push(`  direction?: 'asc' | 'desc';`);
    lines.push(`}`);
    lines.push(``);

    lines.push(`/** The properties the list route sorts ${entityName} rows on. */`);
    lines.push(`export type ${modelName}SortField = ${sortFields.length > 0 ? sortFields.map((f) => `'${f}'`).join(' | ') : 'never'};`);
    lines.push(``);

    // Filter interface
    lines.push(`/** The list route's equality filters: a row matches when each given property equals its value. */`);
    lines.push(`export interface ${modelName}Filter {`);
    for (const ff of filterableFields) {
      lines.push(`  ${ff.name}?: ${ff.filterType};`);
    }
    lines.push(`}`);
    lines.push(``);

    if (sagaStart) {
      lines.push(`/** What a saga start answers: the instance it started and the ${entityName} the instance belongs to. */`);
      lines.push(`export interface ${entityName}SagaStart {`);
      lines.push(`  instanceId: string;`);
      lines.push(`  correlationId: string;`);
      lines.push(`}`);
      lines.push(``);
    }

    // Service
    lines.push(`// ============================================================================`);
    lines.push(`// Service`);
    lines.push(`// ============================================================================`);
    lines.push(``);
    lines.push(`@Injectable({ providedIn: 'root' })`);
    lines.push(`export class ${entityName}Service {`);
    lines.push(`  private readonly http = inject(HttpClient);`);
    lines.push(`  private readonly baseUrl = '${apiBasePath}${apiPath}';`);
    lines.push(``);
    if (searchFields.length > 0) {
      lines.push(`  /**`);
      lines.push(`   * One page of rows: the route pages, sorts and filters them, and answers the page envelope.`);
      lines.push(`   * \`search\` matches a row when any of ${searchFields.join(', ')} contains it, ignoring case; a`);
      lines.push(`   * blank term is not sent.`);
      lines.push(`   */`);
      lines.push(`  findAll(pageRequest: PageRequest & { sort?: ${modelName}SortField; search?: string } = {}, filter: ${modelName}Filter = {}): Observable<Page<${modelName}>> {`);
    } else {
      lines.push(`  /** One page of rows: the route pages, sorts and filters them, and answers the page envelope. */`);
      lines.push(`  findAll(pageRequest: PageRequest & { sort?: ${modelName}SortField } = {}, filter: ${modelName}Filter = {}): Observable<Page<${modelName}>> {`);
    }
    lines.push(`    let params = new HttpParams();`);
    lines.push(`    if (pageRequest.page !== undefined) params = params.set('page', String(pageRequest.page));`);
    lines.push(`    if (pageRequest.size !== undefined) params = params.set('size', String(pageRequest.size));`);
    lines.push(`    if (pageRequest.sort) params = params.set('sort', \`\${pageRequest.sort},\${pageRequest.direction ?? 'asc'}\`);`);
    if (searchFields.length > 0) {
      lines.push(`    const search = pageRequest.search?.trim();`);
      lines.push(`    if (search) params = params.set('search', search);`);
    }
    lines.push(`    for (const [key, value] of Object.entries(filter)) {`);
    lines.push(`      if (value !== undefined && value !== null && value !== '') {`);
    lines.push(`        params = params.set(key, String(value));`);
    lines.push(`      }`);
    lines.push(`    }`);
    lines.push(`    return this.http.get<Page<${modelName}>>(this.baseUrl, { params });`);
    lines.push(`  }`);
    lines.push(``);
    lines.push(`  findById(id: string): Observable<${modelName}> {`);
    lines.push(`    return this.http.get<${modelName}>(\`\${this.baseUrl}/\${id}\`);`);
    lines.push(`  }`);
    lines.push(``);
    lines.push(`  create(data: ${modelName}Create): Observable<${modelName}> {`);
    lines.push(`    return this.http.post<${modelName}>(this.baseUrl, data);`);
    lines.push(`  }`);
    lines.push(``);
    // PUT, because that is the verb the generated kernel router serves update on and the one
    // the OpenAPI document publishes; the kernel router matches methods exactly, so any other
    // verb would never reach a generated server. Pinned against the router by
    // crud-route-parity.spec.ts (shared contract: exeris-e2e-tests contract/crud-routes.json).
    lines.push(`  update(id: string, data: ${modelName}Update): Observable<${modelName}> {`);
    lines.push(`    return this.http.put<${modelName}>(\`\${this.baseUrl}/\${id}\`, data);`);
    lines.push(`  }`);
    lines.push(``);
    lines.push(`  delete(id: string): Observable<void> {`);
    lines.push(`    return this.http.delete<void>(\`\${this.baseUrl}/\${id}\`);`);
    lines.push(`  }`);

    // The generated server has no archive and no restore route. On a @SoftDelete entity its
    // DELETE is the archive — the emitted repository sets the flag instead of removing the row —
    // so softDelete calls that. No route, handler or repository method un-sets the flag, so the
    // service emits no restore.
    if (softDelete) {
      lines.push(``);
      lines.push(`  /** Archives the row: on this entity the server's DELETE sets the soft-delete flag. */`);
      lines.push(`  softDelete(id: string): Observable<void> {`);
      lines.push(`    return this.http.delete<void>(\`\${this.baseUrl}/\${id}\`);`);
      lines.push(`  }`);
    }

    for (const f of blobFields) {
      const pascal = f.name.charAt(0).toUpperCase() + f.name.slice(1);
      lines.push(``);
      lines.push(`  upload${pascal}(id: string, file: Blob): Observable<void> {`);
      lines.push(`    return this.http.put<void>(\`\${this.baseUrl}/\${id}/blobs/${f.name}\`, file, {`);
      lines.push(`      headers: { 'Content-Type': file.type || 'application/octet-stream' },`);
      lines.push(`    });`);
      lines.push(`  }`);
      lines.push(``);
      lines.push(`  download${pascal}(id: string): Observable<Blob> {`);
      lines.push(`    return this.http.get(\`\${this.baseUrl}/\${id}/blobs/${f.name}\`, { responseType: 'blob' });`);
      lines.push(`  }`);
      lines.push(``);
      lines.push(`  delete${pascal}(id: string): Observable<void> {`);
      lines.push(`    return this.http.delete<void>(\`\${this.baseUrl}/\${id}/blobs/${f.name}\`);`);
      lines.push(`  }`);
      lines.push(``);
      lines.push(`  stat${pascal}(id: string): Observable<BlobDescriptor | null> {`);
      lines.push(`    return this.http.head(\`\${this.baseUrl}/\${id}/blobs/${f.name}\`, { observe: 'response' }).pipe(`);
      lines.push(`      map((res) => ({`);
      lines.push(`        contentType: res.headers.get('Content-Type') ?? 'application/octet-stream',`);
      lines.push(`        sizeBytes: Number(res.headers.get('Content-Length') ?? 0),`);
      lines.push(`      })),`);
      lines.push(`      catchError((err: { status?: number }) => {`);
      lines.push(`        if (err?.status === 404) return of(null);`);
      lines.push(`        throw err;`);
      lines.push(`      }),`);
      lines.push(`    );`);
      lines.push(`  }`);
    }

    // Custom actions (T1) — POST {baseUrl}/{id}/actions/{kebab(name)}, returns the
    // updated aggregate (the server responds with the persisted entity).
    for (const action of actions) {
      lines.push(``);
      const paramDocs = action.params
        .filter((p) => p.description !== undefined && p.description.trim().length > 0)
        .map((p) => `   * @param ${p.name} - ${docText(p.description as string)}`);
      if (paramDocs.length > 0) {
        lines.push(`  /**`, `   * ${action.description}`, `   *`, ...paramDocs, `   */`);
      } else {
        lines.push(`  /** ${action.description} */`);
      }
      const paramsStr = action.hasParams
        ? ', ' + action.params.map((p, i) => `${p.name}${actionParamMark(action.params, i)}: ${p.tsType}${actionParamUnion(action.params, i)}`).join(', ')
        : '';
      const queryParams = action.params.filter(p => p.bindingSource === 'QUERY');
      const bodyParams = action.params.filter(p => p.bindingSource !== 'QUERY');
      const bodyParamsStr = bodyParams.length > 0
        ? `{ ${bodyParams.map(p => p.name).join(', ')} }`
        : '{}';
      // The path id and the HttpParams local take names no action parameter has, so an action
      // parameter named `id` or `params` cannot redeclare them.
      const taken = new Set(action.params.map((p) => p.name));
      const pathIdSignature = action.params.some((p) => /^id$/.test(p.name))
        ? `${freeName('entityId', taken)}: string`
        : `id: string`;
      const pathIdName = pathIdSignature.slice(0, pathIdSignature.indexOf(':'));
      const paramsName = freeName('httpParams', taken);
      lines.push(`  ${action.methodName}(${pathIdSignature}${paramsStr}): Observable<${modelName}> {`);
      if (queryParams.length > 0) {
        lines.push(`    let ${paramsName} = new HttpParams();`);
        for (const qp of queryParams) {
          lines.push(`    if (${qp.name} !== undefined && ${qp.name} !== null) ${paramsName} = ${paramsName}.set('${tsSingleQuoted(qp.queryKey)}', String(${qp.name}));`);
        }
        lines.push(`    return this.http.post<${modelName}>(\`\${this.baseUrl}/\${${pathIdName}}/actions/${action.kebabName}\`, ${bodyParamsStr}, { params: ${paramsName} });`);
      } else {
        lines.push(`    return this.http.post<${modelName}>(\`\${this.baseUrl}/\${${pathIdName}}/actions/${action.kebabName}\`, ${bodyParamsStr});`);
      }
      lines.push(`  }`);
    }

    // ADR-113: POST {baseUrl}/{id}/saga starts the saga for the record and answers 202 with the
    // instance and the record's ids; a repeated start names the same instance.
    if (sagaStart) {
      lines.push(``);
      lines.push(`  /**`);
      lines.push(`   * Starts the ${docText(sagaStart.definitionName)} saga for a record. A repeated start names the same instance.`);
      lines.push(`   *`);
      lines.push(`   * @param id - the id of the record the saga runs for`);
      lines.push(`   */`);
      lines.push(`  startSaga(id: string): Observable<${entityName}SagaStart> {`);
      lines.push(`    return this.http.post<${entityName}SagaStart>(\`\${this.baseUrl}/\${id}/${SAGA_START_SEGMENT}\`, null);`);
      lines.push(`  }`);
    }

    lines.push(`}`);

    return lines.join('\n');
  }

  /**
   * The TypeScript type of one filter value: the DTO type of a scalar, the enum's type when the
   * service imports it (else its constant's name as a string), and a string for a foreign key.
   */
  private filterType(property: ListQueryProperty, enumTypes: readonly string[], context: GeneratorContext): string {
    if (property.enumeration && property.field) {
      const name = enumTypeOf(property.field, context.enums ?? []);
      return name !== undefined && enumTypes.includes(name) ? name : 'string';
    }
    if (!property.field) return 'string';
    const ts = DslMapper.mapType(property.type).tsType.replace(/ \| null$/, '');
    return ts === 'boolean' || ts === 'number' ? ts : 'string';
  }

  /**
   * The enums the service imports: those of the fields (`fieldEnumImports`), then those of the
   * served actions' parameters. A parameter carries no `enumType`, so its type alone decides.
   */
  private collectEnumTypes(metadata: DomainMetadata, scope: TypeScope): string[] {
    const enumTypes = new Set(fieldEnumImports(metadata.fields, scope));
    for (const action of metadata.actions ?? []) {
      if (action.streaming) {
        continue;
      }
      for (const name of typeImports((action.params ?? []).map((p) => p.type), scope).enums) {
        enumTypes.add(name);
      }
    }
    return [...enumTypes];
  }
}

/**
 * The entity's service. `scope` is what its types resolve against, as for `generateTypes`.
 */
export function generateService(
  metadata: DomainMetadata,
  config: GeneratorConfig,
  scope?: AppTypes,
): GeneratedFile | null {
  const generator = new ServiceGenerator();
  const context: GeneratorContext = scope
    ? { config, backend: config.backend ?? 'KERNEL', allDomains: scope.domains, enums: scope.enums, enumsComplete: true }
    : { config, backend: config.backend ?? 'KERNEL', allDomains: [metadata], enums: [] };
  return generator.generate(metadata, context);
}

/** `base`, or `base` followed by the first counter that no name in `taken` uses. */
function freeName(base: string, taken: ReadonlySet<string>): string {
  if (!taken.has(base)) return base;
  let n = 2;
  while (taken.has(`${base}${n}`)) n++;
  return `${base}${n}`;
}

/** A description as one JSDoc line: whitespace collapsed, and no comment terminator inside it. */
function docText(text: string): string {
  return text.replace(/\s+/g, ' ').trim().replace(/\*\//g, '* /');
}

/** A required parameter's type has no `null`: the handler answers 400 to one. */
function withoutNull(tsType: string): string {
  return tsType.replace(/ \| null$/, '');
}

/** Whether the parameter at `index` may carry `?`: it is optional and nothing after it is required. */
function trailingOptional(params: ReadonlyArray<{ required: boolean }>, index: number): boolean {
  return params.slice(index).every((p) => !p.required);
}

/** The `?` of an optional parameter that no required parameter follows, else nothing. */
function actionParamMark(params: ReadonlyArray<{ required: boolean }>, index: number): string {
  return trailingOptional(params, index) ? '?' : '';
}

/**
 * An optional parameter a required one follows keeps its position, which a `?` cannot: TypeScript
 * refuses a required parameter after an optional one, so the caller passes `undefined` instead.
 */
function actionParamUnion(params: ReadonlyArray<{ required: boolean }>, index: number): string {
  return !params[index]!.required && !trailingOptional(params, index) ? ' | undefined' : '';
}
