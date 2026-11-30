/**
 * Codegen orchestrator — the pure "metadata → OutputFile[]" step.
 *
 * The composition is separate from filesystem I/O so it is unit-testable (the TS analog
 * of the Java `CodegenPipeline` seam). The CLI loads metadata + writes files; this module
 * decides *what* gets emitted *where*.
 *
 * T20 invariant enforced here: the per-entity artefacts and the enum module are the
 * canonical app source and are emitted by the REAL generators under the Angular
 * sourceRoot `src/app/` — exactly one tree. `generateAppStructure` contributes the
 * scaffold only; it must not re-emit per-entity files or a stub enum module.
 */

import type { DomainMetadata, ViewMetadata } from './models/domain-model.js';
import { emitsEventSurface, type GeneratorConfig } from './config.js';
import { createGeneratorContext } from './core/generator-registry.js';
import { generateTypes, TypeGenerator } from './generators/api/type-gen.js';
import { generateEnumTypes, type EnumMetadataForGen } from './generators/api/enum-module-gen.js';
import { generateService } from './generators/angular/service-gen.js';
import { StreamClientGenerator } from './generators/angular/stream-client-gen.js';
import { ActionStreamClientGenerator } from './generators/angular/action-stream-client-gen.js';
import { generateForm } from './generators/angular/form-gen.js';
import { generateList } from './generators/angular/list-gen.js';
import { generateDetail } from './generators/angular/detail-gen.js';
import { EventHandlerGenerator } from './generators/angular/event-gen.js';
import {
  generateAuthInterceptorSpec,
  generateFormSpec,
  generateRouteGuardsSpec,
  generateSchemaSpec,
  generateServiceSpec,
  generateStoreSpec,
} from './generators/angular/spec-gen.js';
import { generateSaga } from './generators/angular/saga-gen.js';
import { generateStore } from './generators/angular/store-gen.js';
import { generateAppBarrel, generateAppStructure, RETIRED_SCAFFOLD_SEED_PATHS, SCAFFOLD_SEED_PATHS, sidebarUsesPermissions } from './generators/angular/app-structure-gen.js';
import { AUTH_SERVICE_PATH, GuardGenerator, generateRouteGuards } from './generators/angular/guard-gen.js';
import { generateAuthInterceptor } from './generators/angular/auth-interceptor-gen.js';
import { generateViewMain, generateViewRoutesAggregate, generateViewServerRoutesAggregate } from './generators/angular/view-routes-gen.js';
import { generateView, generateViewRoute, isPageView } from './generators/angular/view-gen.js';
import { generateLayouts } from './generators/angular/layout-gen.js';
import { servesHttp } from './generators/angular/entity-views.js';
import { partitionDomains } from './models/standalone-saga.js';
import { generateHttpErrorHelper, needsHttpErrorHelper } from './generators/angular/http-error-gen.js';
import { generatePeerTypes } from './generators/api/peer-type-gen.js';
import type { PeerContract } from './peers/peer-contract.js';
import { deriveScaffoldNeeds } from './core/scaffold-needs.js';
import { withPrimaryKey } from './core/primary-key.js';
import { demandsIdentity, deriveRouteRequirements, type RouteRequirementRow } from './core/route-requirements.js';

/** The output-file shape the writer consumes. The per-shape generators return richer objects
 *  (artifactType and the rest); those are structurally assignable here, and composition copies
 *  each file whole, so `overwritable` reaches the writer. */
export interface OutputFile {
  path: string;
  content: string;
  /** `false` marks a seed file the consumer is expected to edit: the writer creates it when
   *  absent and replaces it only under `--overwrite` (output/writer.ts). */
  overwritable?: boolean;
}

/**
 * Every path a generator emits as a seed file (`overwritable: false`), in canonical manifest form:
 * the scaffold's, the scaffold's retired seeds an existing app may still own, and the auth service
 * template at the root of a tree with or without the scaffold. The writer releases an orphaned seed instead of deleting it, which it can only do by
 * path, because an orphan is by definition no longer among the run's files.
 */
export const SEED_PATHS: ReadonlySet<string> = new Set([
  ...SCAFFOLD_SEED_PATHS,
  ...RETIRED_SCAFFOLD_SEED_PATHS,
  AUTH_SERVICE_PATH,
  `src/app/${AUTH_SERVICE_PATH}`,
]);

// The enum module is emitted by `generators/api/enum-module-gen.ts` — the peer-types
// slice (T42) needed the same emitter, and a generator importing the orchestrator that
// composes it is a cycle. Re-exported here so existing importers keep their path.
export { generateEnumTypes, type EnumMetadataForGen } from './generators/api/enum-module-gen.js';


/**
 * Compose the full set of files to write from parsed metadata. Per-entity output
 * (types + Zod schemas + services and SSE stream clients + form/list components), the enum module, and
 * the per-view page components / routes are re-rooted under `src/app/` (the
 * Angular sourceRoot); the scaffold is appended as-is. With `config.scaffold` off there is no
 * scaffold and no re-rooting: the tree, its barrel and the view-routes aggregate are written at
 * the output root.
 *
 * `views` is the presentation-IR family (RFC-2026-06-28): each parsed
 * `view_*.json` ViewMetadata emits one standalone, signal-first page component
 * (`pages/<kebab>.component.ts`) + its paired lazy route (`pages/<kebab>.route.ts`).
 * It is optional (defaults to none) so existing 3-arg callers stay valid.
 *
 * `peers` is the mesh's peer-contract set (T42, ADR-048): each loaded peer contributes its
 * own DTO tree under `peers/<name>/`, with its own enum module and its own barrel. It is
 * deliberately NOT threaded into `generateAppStructure` — the app barrel and the app's own
 * `types/index.ts` must not re-export a peer's types, or two peers' `Order` would meet in
 * one namespace, which is the T40 break at mesh scale.
 *
 * `routeRequirements` is the access each generated route demands (ADR-105), in the row shape of
 * `contract/route-policy.json`; it defaults to the rows the metadata declares. When some row
 * demands identity the tree carries the bearer interceptor, the route guards and the auth service
 * both read, `app.config.ts` registers the interceptor and `app.routes.ts` guards each page by the
 * row of the route it calls first; otherwise none of the three files is emitted. The same rows pick
 * the transport of each live-view stream client.
 */
export function buildGeneratedFiles(
  declaredDomains: DomainMetadata[],
  enums: EnumMetadataForGen[],
  config: GeneratorConfig,
  views: ViewMetadata[] = [],
  declaredPeers: PeerContract[] = [],
  routeRequirements?: readonly RouteRequirementRow[]
): OutputFile[] {
  const generatedFiles: OutputFile[] = [];

  // Every row the server returns carries the entity's key, so every generator sees it among the
  // entity's fields, also where the metadata leaves out a key the entity inherits.
  // A standalone saga is not an entity: it keeps its state machine and none of the entity surface,
  // here or in a peer's contract.
  const { entities, standaloneSagas } = partitionDomains(declaredDomains);
  const domains = entities.map(withPrimaryKey);
  const peers = declaredPeers.map((peer) => ({
    ...peer,
    domains: partitionDomains(peer.domains).entities.map(withPrimaryKey),
  }));

  // Hoisted above the per-entity loop: the event generator needs a context for BOTH its
  // per-entity handler and its app-wide bus, and building one per entity would be wasteful
  // and would give the two halves different views of the domain set.
  // `enums` is every enum the emitted enum module declares, so a field type none of them names is
  // not resolved to an enum (`TypeScope`).
  const rows = routeRequirements ?? deriveRouteRequirements(domains);
  const ctx = { ...createGeneratorContext(config, domains, enums), enumsComplete: true, routeRequirements: rows };
  const typeScope = { domains, enums };
  const eventGenerator = new EventHandlerGenerator();
  const streamClientGenerator = new StreamClientGenerator();
  const actionStreamClientGenerator = new ActionStreamClientGenerator();

  // The per-entity tree — emitted by the real generators, then re-rooted to src/app.
  const appTree: OutputFile[] = [];

  // The type surface — the enum module, and the type/schema barrels that re-export it — exists
  // when the app declares an entity or an enum. With either, the enum module is emitted even
  // empty, so the barrels' re-export of './enums' resolves; with neither, nothing would import it.
  const hasTypeSurface = enums.length > 0 || domains.length > 0;
  if (hasTypeSurface) {
    appTree.push({ path: 'types/enums.ts', content: generateEnumTypes(enums, config.generateZod) });
  }

  for (const domain of domains) {
    appTree.push(...generateTypes(domain, config, typeScope));
    // An entity with restApi = false has no route for a service, store or stream client to call
    // and no page to show; it keeps its types, schemas, event handler and saga machine (ADR-112).
    const http = servesHttp(domain);
    if (http && config.generateServices) {
      const service = generateService(domain, config, typeScope);
      if (service) appTree.push(service);
      // SSE clients, one per stream route the kernel application serves: the live view at
      // GET {base}/stream for a realTimeApi entity, and POST {base}/{id}/actions/{kebab} for each
      // streaming action. Each generator returns null for an entity with no such route; the live
      // view is also withheld from a tenant-partitioned entity, whose events carry no isolation key.
      const streamClient = streamClientGenerator.generate(domain, ctx);
      if (streamClient) appTree.push(streamClient);
      const actionStreamClient = actionStreamClientGenerator.generate(domain, ctx);
      if (actionStreamClient) appTree.push(actionStreamClient);
    }
    if (config.generateForms) {
      const form = generateForm(domain, config, enums, domains);
      if (form) appTree.push(form);
    }
    if (config.generateLists) {
      const list = generateList(domain, config, domains, enums);
      if (list) appTree.push(list);
    }
    // Detail view component: read/edit for a single entity instance.
    if (config.generateDetails) {
      const detail = generateDetail(domain, config, domains, enums);
      if (detail) appTree.push(detail);
    }
    // Signal store: reactive entity state (signal-first).
    if (http && config.generateStores) {
      appTree.push(generateStore(domain, config));
    }

    // Saga UI state machine: multi-step transactional workflow. Emitted only when an entity
    // declares `@Saga`.
    if (config.generateSagas) {
      const saga = generateSaga(domain, config);
      if (saga) appTree.push(saga);
    }

    // Domain-event handler: listen to and react to domain events published by this entity.
    // (The shared event bus is emitted separately below for entities that declare events.)
    if (emitsEventSurface(config)) {
      const handler = eventGenerator.generate(domain, ctx);
      if (handler) appTree.push(handler);
    }

    // Generated specs (T2, ADR-058). Opt-in: `generateTests` defaults to false, because turning it
    // on also puts a runner and two devDependencies into the consumer's package.json. Each spec is
    // gated on the surface it exercises actually being emitted — a schema spec for an app built
    // with --no-zod would import a file that does not exist.
    if (config.generateTests) {
      if (config.generateZod) appTree.push(generateSchemaSpec(domain, config, enums));
      if (http && config.generateServices) appTree.push(generateServiceSpec(domain, config));
      if (http && config.generateStores && config.generateServices) appTree.push(generateStoreSpec(domain, config));
      if (http && config.generateForms && config.generateServices) {
        const formSpec = generateFormSpec(domain, config, enums, domains);
        if (formSpec) appTree.push(formSpec);
      }
    }
  }

  // A standalone saga has its state machine and nothing of an entity's surface.
  if (config.generateSagas) {
    for (const standalone of standaloneSagas) {
      const saga = generateSaga(standalone, config);
      if (saga) appTree.push(saga);
    }
  }

  // Real per-entity Zod schemas + type/schema barrels (gated by config.generateZod).
  // These were a stub before (T20); the schemas reference the real enum module above.
  if (hasTypeSurface) {
    appTree.push(...new TypeGenerator().generateAggregate(domains, ctx));
  }

  // The status-to-message helper is app-wide: one file the per-entity components, stores and
  // sagas import. An app with no entity has nothing that imports it and gets none.
  if (needsHttpErrorHelper(domains, config, standaloneSagas)) {
    appTree.push(generateHttpErrorHelper());
  }

  // The bearer interceptor and the route guards exist exactly when the kernel application refuses
  // some route to a caller without a credential. Both read the auth service seed, emitted with them.
  const authInterceptor = demandsIdentity(rows);
  // The sidebar's permission checks read the same service, so a menu that declares permissions has
  // it even when no route demands identity.
  if (authInterceptor || sidebarUsesPermissions(domains)) {
    const authService = new GuardGenerator().generateAggregate(domains, ctx).find((f) => f.path === AUTH_SERVICE_PATH);
    if (authService) appTree.push(authService);
  }
  if (authInterceptor) {
    appTree.push(generateAuthInterceptor(config));
    appTree.push(generateRouteGuards());
    if (config.generateTests) {
      appTree.push(generateAuthInterceptorSpec(config));
      appTree.push(generateRouteGuardsSpec());
    }
  }

  // The stream-client barrels, and the StreamFrame module the action stream clients share.
  // Both generators return nothing when no entity has a stream route.
  if (config.generateServices) {
    appTree.push(...streamClientGenerator.generateAggregate(domains, ctx));
    appTree.push(...actionStreamClientGenerator.generateAggregate(domains, ctx));
  }

  // The event bus is app-wide: one service every entity's handler imports, emitted only when
  // some entity declares an event and the consumer names the endpoint it connects to.
  if (emitsEventSurface(config)) {
    appTree.push(...eventGenerator.generateAggregate(domains, ctx));
  }

  // Presentation IR (@View): one page component + paired route per view, in
  // declaration order (deterministic — the views arrive in directory-scan order
  // from index.ts; the per-view output itself is order-stable).
  for (const view of views) {
    appTree.push(generateView(view, config, domains));
    // Only a PAGE view is routed (ADR-111); the other kinds are components a layout or a page places.
    if (isPageView(view)) appTree.push(generateViewRoute(view, config));
  }
  // The layouts holding the document's `<main>`, from every layout the views declare.
  appTree.push(...generateLayouts(views));

  // A run with peers and no local entity, enum or view emits contracts only (ADR-048, T42 types
  // slice): its consumer need not be an Angular app, so the tree is written at the output root
  // (`peers/<name>/…`) and no app scaffold is emitted. A local enum is part of the app's own type
  // surface (`types/`), which lives under `src/app/` beside the scaffold, so it keeps the app layout.
  const contractsOnly = peers.length > 0 && domains.length === 0 && enums.length === 0 && views.length === 0
    && standaloneSagas.length === 0;

  // Peer DTOs (T42) and the client of each peer entity that serves an HTTP API (ADR-048 §14).
  // Peers arrive sorted by their consumer-declared name; each tree is self-contained — its own
  // enum module, its own barrel, no edge to the app's own types. The clients bind Angular's
  // `HttpClient`, so a contracts-only run, whose consumer need not be an Angular app, has none.
  for (const peer of peers) {
    appTree.push(...generatePeerTypes(peer, config, { client: !contractsOnly }));
  }

  // With the scaffold off (`config.scaffold`) the output directory sits inside an app the consumer
  // owns, so the tree is written at its root and nothing configures a project or an app shell. What
  // the shell would have provided for the generated code itself is emitted in its place: the
  // barrel, the view routes as one array for the consumer's routes file, and under `render: 'ssg'`,
  // the view routes' prerender list for the consumer's server routes file.
  if (!contractsOnly && !config.scaffold) {
    const barrel = generateAppBarrel(domains, enums, config, standaloneSagas);
    if (barrel) appTree.push(barrel);
    const viewRoutes = generateViewRoutesAggregate(views);
    if (viewRoutes) appTree.push(viewRoutes);
    const viewMain = generateViewMain(views);
    if (viewMain) appTree.push(viewMain);
    if (config.render === 'ssg') {
      const viewServerRoutes = generateViewServerRoutesAggregate(views);
      if (viewServerRoutes) appTree.push(viewServerRoutes);
    }
  }

  const treeRoot = contractsOnly || !config.scaffold ? '' : 'src/app/';

  for (const file of appTree) {
    generatedFiles.push({ ...file, path: `${treeRoot}${file.path}` });
  }

  // Scaffold only — no per-entity files, no enum module (those live in appTree above).
  // `views` is threaded through so the app shell's app.routes.ts imports + spreads
  // each per-view route export (RFC-2026-06-28 §5 route-assembly). What the scaffold wires
  // (HTTP client, dev proxy, API environment, optional dependencies) is read off the composed
  // tree, so it never carries a backend piece no emitted file uses.
  if (!contractsOnly && config.scaffold) {
    const needs = { ...deriveScaffoldNeeds(domains, appTree), authInterceptor, routeRequirements: rows };
    generatedFiles.push(...generateAppStructure(domains, enums, config, views, needs, standaloneSagas));
  }

  return generatedFiles;
}
