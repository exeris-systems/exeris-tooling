/**
 * Coverage for src/orchestrator.ts — buildGeneratedFiles + generateEnumTypes.
 *
 * This is the T20 regression guard: the emitted Angular app must be ONE real tree
 * under the sourceRoot `src/app/`. Before the collapse, two paths ran — a correct
 * top-level tree AND a stub-tainted `src/app` duplicate (empty enum module) — and the
 * build resolved enums to the stub. These tests pin: real enum module, per-entity
 * artefacts under src/app, and NO duplicate top-level tree. The full type-check that
 * the generated app compiles is the FE build gate (ng build / tsc) in CI.
 */

import { describe, expect, it } from 'vitest';
import { buildGeneratedFiles, generateEnumTypes, type EnumMetadataForGen } from '../src/orchestrator.js';
import {
  ViewMetadataSchema,
  type DomainMetadata,
} from '../src/models/domain-model.js';
import { DEFAULT_CONFIG } from '../src/config.js';
import { canonicalManifestPath } from '../src/output/manifest.js';
import { parseOffered } from './support/offered.js';

function domain(overrides: Partial<DomainMetadata> & { entityName: string }): DomainMetadata {
  return parseOffered({ packageName: 'com.shop', ...overrides });
}

const BATTLE_STATUS: EnumMetadataForGen = {
  name: 'BattleStatus',
  qualifiedName: 'com.shop.BattleStatus',
  packageName: 'com.shop',
  values: [
    { name: 'ACTIVE', displayName: 'Active', ordinal: 0 },
    { name: 'RESOLVED', displayName: 'Resolved', ordinal: 1 },
  ],
};

describe('generateEnumTypes', () => {
  it('emits real members — const value + literal-union type + DisplayNames + Zod (never the empty-enum stub)', () => {
    const c = generateEnumTypes([BATTLE_STATUS], true);
    expect(c).toContain("import { z } from 'zod';");
    expect(c).toContain('export const BattleStatus = {');
    expect(c).toContain("ACTIVE: 'ACTIVE',");
    expect(c).toContain("RESOLVED: 'RESOLVED',");
    expect(c).toContain('export type BattleStatus = typeof BattleStatus[keyof typeof BattleStatus];');
    expect(c).toContain('export const BattleStatusDisplayNames');
    expect(c).toContain('export const BattleStatusSchema = z.enum([');
    // The T20 stub forms must never reappear.
    expect(c).not.toContain('// TODO');
    expect(c).not.toContain('export enum BattleStatus');
  });

  it('zero enums → a valid empty module (export {};) with NO dangling zod import — barrels re-exporting ./enums must still resolve', () => {
    const c = generateEnumTypes([], true);
    expect(c).toContain('export {};');
    expect(c).not.toContain("import { z } from 'zod';");
    expect(c).not.toContain('export const');
  });

  it('includeZod=false suppresses the Zod schema + import (a --no-zod build)', () => {
    const c = generateEnumTypes([BATTLE_STATUS], false);
    expect(c).toContain('export const BattleStatus = {');
    expect(c).not.toContain("import { z } from 'zod';");
    expect(c).not.toContain('BattleStatusSchema');
  });
});

describe('buildGeneratedFiles — the key an entity inherits', () => {
  // The processor records an entity's own fields, so a key inherited from a superclass is not
  // among them; every row the server returns carries it, and so does every emitted artefact.
  const at = (files: { path: string; content: string }[], path: string): string =>
    files.find((f) => f.path === path)!.content;

  it('the entity type and schema carry the default key the fields leave out', () => {
    const files = buildGeneratedFiles(
      [domain({ entityName: 'Workspace', fields: [{ name: 'name', type: 'String', required: true }] })],
      [],
      DEFAULT_CONFIG,
    );
    expect(at(files, 'src/app/types/workspace.types.ts')).toContain('export interface Workspace {\n  id?: string;\n  name: string;\n}');
    const schema = at(files, 'src/app/schemas/workspace.schema.ts');
    expect(schema).toContain('export const WorkspaceSchema = z.object({\n  id: z.string().uuid().optional(),');
    expect(schema).toContain('export const WorkspaceUpdateSchema = WorkspaceSchema.omit({ id: true });');
    expect(at(files, 'src/app/components/workspace-list.component.ts')).toContain('track item.id;');
  });

  it('a renamed key the fields leave out is emitted as that key, the same as when they list it', () => {
    const inherited = domain({
      entityName: 'Invoice',
      fields: [{ name: 'amount', type: 'java.math.BigDecimal' }],
      systemFields: { primaryKeyField: 'invoiceNo' },
    });
    const declared = domain({
      entityName: 'Invoice',
      fields: [{ name: 'invoiceNo', type: 'java.util.UUID' }, { name: 'amount', type: 'java.math.BigDecimal' }],
      systemFields: { primaryKeyField: 'invoiceNo' },
    });
    const fromInherited = buildGeneratedFiles([inherited], [], DEFAULT_CONFIG);
    expect(at(fromInherited, 'src/app/types/invoice.types.ts')).toContain('export interface Invoice {\n  invoiceNo?: string;');
    expect(at(fromInherited, 'src/app/components/invoice-detail.component.ts')).toContain('{{ entity()?.invoiceNo }}');
    expect(fromInherited).toEqual(buildGeneratedFiles([declared], [], DEFAULT_CONFIG));
  });
});

describe('buildGeneratedFiles — T20: one real tree under src/app', () => {
  const files = buildGeneratedFiles(
    [domain({ entityName: 'Order' }), domain({ entityName: 'Battle' })],
    [BATTLE_STATUS],
    DEFAULT_CONFIG,
  );
  const at = (p: string) => files.find((f) => f.path === p);

  it('emits the REAL enum module under the Angular sourceRoot', () => {
    const e = at('src/app/types/enums.ts');
    expect(e, 'src/app/types/enums.ts missing').toBeDefined();
    expect(e!.content).toContain('export const BattleStatus = {');
    expect(e!.content).toContain('export const BattleStatusSchema = z.enum([');
    expect(e!.content).not.toContain('// TODO');
  });

  it('emits per-entity artefacts under src/app (types, service, form, list, schema)', () => {
    expect(at('src/app/types/order.types.ts')).toBeDefined();
    expect(at('src/app/services/order.service.ts')).toBeDefined();
    expect(at('src/app/components/order-form.component.ts')).toBeDefined();
    expect(at('src/app/components/order-list.component.ts')).toBeDefined();
    expect(at('src/app/schemas/order.schema.ts')).toBeDefined();
    expect(at('src/app/types/battle.types.ts')).toBeDefined();
  });

  it('emits NO duplicate top-level tree — every per-entity/enum/schema file is under src/app', () => {
    const stray = files
      .map((f) => f.path)
      .filter((p) => /^(types|services|components|schemas)\//.test(p));
    expect(stray).toEqual([]);
  });

  it('includes the scaffold (package.json, main.ts, app.config) alongside the one tree', () => {
    expect(at('package.json')).toBeDefined();
    expect(at('src/main.ts')).toBeDefined();
    expect(at('src/app/app.config.ts')).toBeDefined();
  });

  it('names every file by its canonical manifest path (no ./ prefix, no . or .. segment)', () => {
    const noncanonical = files.map((f) => f.path).filter((p) => canonicalManifestPath(p) !== p);
    expect(noncanonical).toEqual([]);
  });

});

describe('buildGeneratedFiles — presentation IR (@View) flows to src/app/pages', () => {
  const view = ViewMetadataSchema.parse({
    name: 'Dashboard',
    kind: 'PAGE',
    route: '/dashboard',
    title: 'Dashboard',
    regions: [{ slot: 'main', components: [{ type: 'HERO', binding: { source: 'STATIC' }, props: '{"title":"Hi"}' }] }],
  });

  const files = buildGeneratedFiles([domain({ entityName: 'Order' })], [], DEFAULT_CONFIG, [view]);
  const at = (p: string) => files.find((f) => f.path === p);

  it('emits the view page component under src/app/pages', () => {
    const c = at('src/app/pages/dashboard.component.ts');
    expect(c, 'src/app/pages/dashboard.component.ts missing').toBeDefined();
    expect(c!.content).toContain('export class DashboardPageComponent {');
    expect(c!.content).toContain('<section data-region="main">');
  });

  it('emits the paired route under src/app/pages', () => {
    const r = at('src/app/pages/dashboard.route.ts');
    expect(r, 'src/app/pages/dashboard.route.ts missing').toBeDefined();
    expect(r!.content).toContain('export const dashboardRoutes: Routes = [');
    expect(r!.content).toContain("data: { view: 'Dashboard' },");
  });

  it('omits the pages tree entirely when no views are supplied (default arg)', () => {
    const noViews = buildGeneratedFiles([domain({ entityName: 'Order' })], [], DEFAULT_CONFIG);
    expect(noViews.some((f) => f.path.startsWith('src/app/pages/'))).toBe(false);
  });

  it('wires the view route into the app shell — app.routes.generated.ts imports + spreads the page route (RFC §5 route assembly)', () => {
    const routes = at('src/app/app.routes.generated.ts')!;
    expect(routes, 'src/app/app.routes.generated.ts missing').toBeDefined();
    // The per-view route const is imported from ./pages/<kebab>.route and spread
    // into the routes array — the standalone front can now navigate to the @View page.
    expect(routes.content).toContain("import { dashboardRoutes } from './pages/dashboard.route';");
    expect(routes.content).toContain('...dashboardRoutes,');
    // A PAGE view also wins the default redirect over the first entity, in the seed.
    expect(at('src/app/app.routes.ts')!.content).toContain("redirectTo: 'dashboard'");
  });

  it('leaves app.routes.generated.ts free of any pages import when no views are supplied (additive)', () => {
    const noViews = buildGeneratedFiles([domain({ entityName: 'Order' })], [], DEFAULT_CONFIG);
    const routes = noViews.find((f) => f.path === 'src/app/app.routes.generated.ts')!;
    expect(routes.content).not.toContain('./pages/');
    expect(noViews.find((f) => f.path === 'src/app/app.routes.ts')!.content).toContain("redirectTo: 'orders'");
  });
});

// ---------------------------------------------------------------------------
// Peer contracts (T42, ADR-048) — composition, and the invariant that keeps the
// three-Order sample compiling.
// ---------------------------------------------------------------------------

describe('buildGeneratedFiles — peer contracts', () => {
  const peerOrder = (pkg: string, extra: Record<string, string>) =>
    parseOffered({
      packageName: pkg,
      entityName: 'Order',
      fields: [{ name: 'id', type: 'java.util.UUID' }, extra],
    });

  const peers = [
    { name: 'billing', domains: [peerOrder('com.billing', { name: 'invoiceNo', type: 'String' })], enums: [] },
    { name: 'shipping', domains: [peerOrder('com.shipping', { name: 'trackingCode', type: 'String' })], enums: [] },
  ];

  const localOrder = parseOffered({
    packageName: 'com.shop',
    entityName: 'Order',
    fields: [{ name: 'id', type: 'java.util.UUID' }, { name: 'total', type: 'java.math.BigDecimal' }],
  });

  it('emits nothing under peers/ when no peer is declared', () => {
    const files = buildGeneratedFiles([localOrder], [], DEFAULT_CONFIG);
    expect(files.some((f) => f.path.includes('/peers/'))).toBe(false);
  });

  it('roots each peer tree under src/app/peers/<name>', () => {
    const files = buildGeneratedFiles([localOrder], [], DEFAULT_CONFIG, [], peers);
    expect(files.some((f) => f.path === 'src/app/peers/billing/index.ts')).toBe(true);
    expect(files.some((f) => f.path === 'src/app/peers/shipping/index.ts')).toBe(true);
  });

  // ADR-048 §3. Two peers and the app may all declare `Order`; that compiles only because
  // no barrel outside a peer's own directory re-exports it. `export *` of two modules that
  // both export `Order` does not merge them — it makes `Order` unexported (TS2308/TS2305),
  // which is the mesh-scale form of the T40 break.
  it('never re-exports a peer from the app barrel or the app\'s own types barrel', () => {
    const files = buildGeneratedFiles([localOrder], [], DEFAULT_CONFIG, [], peers);
    const appBarrel = files.find((f) => f.path === 'src/app/index.ts')?.content ?? '';
    const typesBarrel = files.find((f) => f.path === 'src/app/types/index.ts')?.content ?? '';

    expect(appBarrel).not.toContain('peers/');
    expect(typesBarrel).not.toContain('peers/');
    expect(appBarrel.length).toBeGreaterThan(0);
    expect(typesBarrel).toContain("export * from './order.types';");
  });

  // The reverse edge is the same invariant read the other way: a peer file must not reach
  // into the app's tree either, or the app's `Order` would leak into the peer's namespace.
  it('emits no peer file that imports outside its own peer directory', () => {
    const files = buildGeneratedFiles([localOrder], [], DEFAULT_CONFIG, [], peers);
    const peerFiles = files.filter((f) => f.path.includes('/peers/'));
    expect(peerFiles.length).toBeGreaterThan(0);
    for (const file of peerFiles) {
      for (const [, spec] of file.content.matchAll(/from '([^']+)'/g)) {
        // Framework packages are no edge into the app's tree; the clients bind the HTTP client.
        const framework = spec === 'zod' || spec === 'rxjs' || spec === '@angular/common/http';
        expect(framework || spec.startsWith('./') || spec.startsWith('../types')).toBe(true);
      }
    }
  });

  it('keeps each peer\'s own field set — the trees are separate, not deduplicated', () => {
    const files = buildGeneratedFiles([localOrder], [], DEFAULT_CONFIG, [], peers);
    const at = (p: string) => files.find((f) => f.path === p)?.content ?? '';
    expect(at('src/app/peers/billing/types/order.types.ts')).toContain('invoiceNo');
    expect(at('src/app/peers/shipping/types/order.types.ts')).toContain('trackingCode');
    expect(at('src/app/types/order.types.ts')).toContain('total');
  });

  it('emits peers in the order given, which the loader has already sorted by name', () => {
    const paths = buildGeneratedFiles([localOrder], [], DEFAULT_CONFIG, [], peers)
      .filter((f) => f.path.includes('/peers/'))
      .map((f) => f.path);
    expect(paths.findIndex((p) => p.includes('/billing/'))).toBeLessThan(
      paths.findIndex((p) => p.includes('/shipping/')),
    );
  });

  it('a contracts-only run (peers, no local entity, enum or view) writes the peer trees at the output root and no app scaffold', () => {
    const files = buildGeneratedFiles([], [], DEFAULT_CONFIG, [], peers);
    const paths = files.map((f) => f.path);
    expect(paths).toContain('peers/billing/index.ts');
    expect(paths).toContain('peers/shipping/index.ts');
    expect(paths.every((p) => p.startsWith('peers/'))).toBe(true);
    expect(paths.some((p) => p.startsWith('src/'))).toBe(false);
    expect(paths).not.toContain('package.json');
    expect(paths).not.toContain('angular.json');
  });

  it('writes the peer clients in an app run and none in a contracts-only run', () => {
    const app = buildGeneratedFiles([localOrder], [], DEFAULT_CONFIG, [], peers).map((f) => f.path);
    expect(app).toContain('src/app/peers/billing/client/order.client.ts');
    expect(app).toContain('src/app/peers/shipping/client/order.client.ts');

    const contractsOnly = buildGeneratedFiles([], [], DEFAULT_CONFIG, [], peers).map((f) => f.path);
    expect(contractsOnly.some((p) => p.includes('/client/'))).toBe(false);
    expect(contractsOnly).toContain('peers/billing/types/order.types.ts');
  });

  it('a run with a local enum and no entity keeps the app layout: its type surface stays under src/app', () => {
    const status = {
      name: 'Status',
      qualifiedName: 'com.local.Status',
      packageName: 'com.local',
      values: [{ name: 'OPEN', displayName: 'Open', ordinal: 0 }],
    };
    const paths = buildGeneratedFiles([], [status], DEFAULT_CONFIG, [], peers).map((f) => f.path);
    expect(paths).toContain('src/app/types/enums.ts');
    expect(paths).toContain('src/app/peers/billing/index.ts');
    expect(paths).toContain('package.json');
    expect(paths.some((p) => p.startsWith('types/') || p.startsWith('peers/'))).toBe(false);
  });

  it('a run with a local entity keeps the peer trees under src/app and emits the scaffold', () => {
    const paths = buildGeneratedFiles([localOrder], [], DEFAULT_CONFIG, [], peers).map((f) => f.path);
    expect(paths).toContain('src/app/peers/billing/index.ts');
    expect(paths).toContain('package.json');
  });
});

// ---------------------------------------------------------------------------
// generateDetails wiring (0.8.0). The flag defaulted to true and was read by nobody,
// so DetailGenerator emitted nothing — while the emitted LIST already linked to the
// routes a detail component owns.
// ---------------------------------------------------------------------------

describe('buildGeneratedFiles — detail components', () => {
  const order = domain({ entityName: 'Order', fields: [{ name: 'id', type: 'java.util.UUID' }] });
  const at = (files: { path: string; content: string }[], p: string) =>
    files.find((f) => f.path === p)?.content ?? '';

  it('emits a detail component per entity', () => {
    const files = buildGeneratedFiles([order], [], DEFAULT_CONFIG);
    expect(files.some((f) => f.path === 'src/app/components/order-detail.component.ts')).toBe(true);
  });

  // Named for what it actually does. The earlier title said "honours --no-details" while
  // testing only the config object — and the CLI flag did not exist at all, so the name was
  // the thing hiding the gap. The flag itself is covered in config.spec.ts (cliOverrides).
  it('emits no detail component when generateDetails is false', () => {
    const files = buildGeneratedFiles([order], [], { ...DEFAULT_CONFIG, generateDetails: false });
    expect(files.some((f) => f.path.includes('-detail.component'))).toBe(false);
  });

  it('exports the detail component from the app barrel, like form and list', () => {
    const barrel = at(buildGeneratedFiles([order], [], DEFAULT_CONFIG), 'src/app/index.ts');
    expect(barrel).toContain("export { OrderDetailComponent } from './components/order-detail.component';");
  });

  // The route shape is not a preference: list-gen emits `[routerLink]="[item.id]"` labelled
  // "View" and `[routerLink]="[item.id, 'edit']"` labelled "Edit". Before this wiring, `:id`
  // loaded the FORM — so "View" opened an editor — and `:id/edit` matched no route at all,
  // because the emitted table carries no wildcard.
  it('routes :id to the detail view and :id/edit to the form', () => {
    const routes = at(buildGeneratedFiles([order], [], DEFAULT_CONFIG), 'src/app/app.routes.generated.ts');
    expect(routes).toContain("path: 'orders/:id'");
    expect(routes).toContain('m.OrderDetailComponent');
    expect(routes).toContain("path: 'orders/:id/edit'");
    expect(routes).toContain('m.OrderFormComponent');
  });

  // The processor never writes enumType, so a loaded enum the field's type names is the only way
  // the detail view learns a field is an enum.
  it('shows a field whose type names a loaded enum through the enum module', () => {
    const battle = domain({ entityName: 'Battle', fields: [{ name: 'status', type: 'com.shop.BattleStatus' }] });
    const detail = at(buildGeneratedFiles([battle], [BATTLE_STATUS], DEFAULT_CONFIG), 'src/app/components/battle-detail.component.ts');
    expect(detail).toContain("import { BattleStatus, BattleStatusDisplayNames } from '../types/enums';");
    expect(detail).toContain("type: 'enum', enumType: 'BattleStatus'");
  });

  it('offers a field whose type names a loaded enum as a select over that enum in the form', () => {
    const battle = domain({ entityName: 'Battle', fields: [{ name: 'status', type: 'com.shop.BattleStatus' }] });
    const form = at(buildGeneratedFiles([battle], [BATTLE_STATUS], DEFAULT_CONFIG), 'src/app/components/battle-form.component.ts');
    expect(form).toContain("import { BattleStatus, BattleStatusDisplayNames } from '../types/enums';");
    expect(form).toContain('<select id="status"');
    // Without the loaded enum the type names nothing the enum module exports: the DTO carries the
    // value as `unknown`, which no control holds, so the form offers none.
    const plainFiles = buildGeneratedFiles([battle], [], DEFAULT_CONFIG);
    const plain = at(plainFiles, 'src/app/components/battle-form.component.ts');
    expect(plain).not.toContain('<select');
    expect(plain).not.toContain('form.status');
    expect(at(plainFiles, 'src/app/types/battle.types.ts')).toContain('  status?: unknown;');
  });

  it('links a ONE_TO_MANY to a route the table declares', () => {
    const line = domain({ entityName: 'OrderLine', fields: [{ name: 'id', type: 'java.util.UUID' }] });
    const parent = domain({
      entityName: 'Order',
      fields: [{ name: 'id', type: 'java.util.UUID' }],
      relationships: [{ name: 'lines', targetEntity: 'OrderLine', type: 'ONE_TO_MANY' }] as never,
    });
    const files = buildGeneratedFiles([parent, line], [], DEFAULT_CONFIG);
    expect(at(files, 'src/app/components/order-detail.component.ts')).toContain('<a routerLink="/order-lines"');
    expect(at(files, 'src/app/app.routes.generated.ts')).toContain("path: 'order-lines'");
  });

  it('gives every link the emitted list renders a matching route', () => {
    const files = buildGeneratedFiles([order], [], DEFAULT_CONFIG);
    const list = at(files, 'src/app/components/order-list.component.ts');
    const routes = at(files, 'src/app/app.routes.generated.ts');

    expect(list).toContain('[routerLink]="[item.id]"');
    expect(list).toContain(`[routerLink]="[item.id, 'edit']"`);
    // ...and both targets now exist.
    expect(routes).toContain("path: 'orders/:id'");
    expect(routes).toContain("path: 'orders/:id/edit'");
  });
});

// ---------------------------------------------------------------------------
// generateEvents wiring (0.8.0). Unlike its siblings this generator has TWO call
// sites: a per-entity handler and one app-wide bus that every handler imports.
// Wiring only the first would emit handlers importing a file that does not exist.
// ---------------------------------------------------------------------------

describe('buildGeneratedFiles — domain events', () => {
  const withEvents = domain({
    entityName: 'Order',
    fields: [{ name: 'id', type: 'java.util.UUID' }, { name: 'total', type: 'java.math.BigDecimal' }],
    events: [{ name: 'OrderPlaced', payloadFields: ['id', 'total'] }],
  });
  const WITH_BUS = { ...DEFAULT_CONFIG, eventBusEndpoint: '/orders/events' };
  const noEvents = domain({ entityName: 'Product', fields: [{ name: 'id', type: 'java.util.UUID' }] });
  const at = (files: { path: string; content: string }[], p: string) =>
    files.find((f) => f.path === p)?.content ?? '';

  it('emits both the per-entity handler and the shared bus', () => {
    const files = buildGeneratedFiles([withEvents], [], WITH_BUS);
    expect(files.some((f) => f.path === 'src/app/events/order.events.ts')).toBe(true);
    expect(files.some((f) => f.path === 'src/app/events/event-bus.service.ts')).toBe(true);
  });

  // The handler imports './event-bus.service'. Emitting one without the other is a dangling
  // import — TS2307 — which is why both call sites had to be wired in the same change.
  it('emits the bus the handler imports', () => {
    const files = buildGeneratedFiles([withEvents], [], WITH_BUS);
    expect(at(files, 'src/app/events/order.events.ts')).toContain("from './event-bus.service'");
    expect(files.some((f) => f.path === 'src/app/events/event-bus.service.ts')).toBe(true);
  });

  it('emits one bus for many entities, not one per entity', () => {
    const second = domain({
      entityName: 'Invoice',
      fields: [{ name: 'id', type: 'java.util.UUID' }],
      events: [{ name: 'InvoiceIssued', payloadFields: ['id'] }],
    });
    const buses = buildGeneratedFiles([withEvents, second], [], WITH_BUS)
      .filter((f) => f.path.endsWith('event-bus.service.ts'));
    expect(buses).toHaveLength(1);
  });

  it('emits nothing under events/ when no entity declares one', () => {
    const files = buildGeneratedFiles([noEvents], [], WITH_BUS);
    expect(files.some((f) => f.path.includes('/events/'))).toBe(false);
  });

  it('emits no event code when generateEvents is false', () => {
    const files = buildGeneratedFiles([withEvents], [], { ...WITH_BUS, generateEvents: false });
    expect(files.some((f) => f.path.includes('/events/'))).toBe(false);
  });

  // Both emitted classes are providedIn:'root' and nothing in the emitted app injects them —
  // they exist for the consumer's own code, like the generated services. The barrel is how that
  // code reaches them, so an event surface missing from it is emitted-but-unreachable.
  it('exports the event surface from the app barrel', () => {
    const barrel = at(buildGeneratedFiles([withEvents], [], WITH_BUS), 'src/app/index.ts');
    expect(barrel).toContain("export { EventBusService } from './events/event-bus.service';");
    expect(barrel).toContain("export * from './events/order.events';");
  });

  it('adds no event exports to the barrel for an app with no events', () => {
    const barrel = at(buildGeneratedFiles([noEvents], [], WITH_BUS), 'src/app/index.ts');
    expect(barrel).not.toContain('events/');
  });

  it('emits no event surface without eventBusEndpoint, and no file imports the bus', () => {
    const files = buildGeneratedFiles([withEvents], [], DEFAULT_CONFIG);
    expect(files.some((f) => f.path.includes('/events/'))).toBe(false);
    expect(files.filter((f) => f.content.includes('event-bus.service'))).toEqual([]);
    expect(at(files, 'src/app/index.ts')).not.toContain('events/');
  });

  it('writes no /api/v1/events/stream literal anywhere', () => {
    const files = buildGeneratedFiles([withEvents], [], WITH_BUS);
    expect(files.filter((f) => f.content.includes('/api/v1/events/stream'))).toEqual([]);
    expect(at(files, 'src/app/events/event-bus.service.ts')).toContain("endpoint: '/orders/events'");
  });
});

// ---------------------------------------------------------------------------
// SSE stream clients: one per stream route the kernel application serves —
// GET {base}/stream for a realTimeApi entity, POST {base}/{id}/actions/{kebab} for
// a streaming action — emitted beside the services.
// ---------------------------------------------------------------------------

describe('buildGeneratedFiles — SSE stream clients', () => {
  const plain = domain({
    entityName: 'Order',
    fields: [{ name: 'id', type: 'java.util.UUID' }],
    events: [{ name: 'OrderPlaced', payloadFields: ['id'] }],
    actions: [{ name: 'cancel' }],
  });
  const live = domain({ ...plain, realTimeApi: true });
  const streaming = domain({ ...plain, actions: [{ name: 'cancel' }, { name: 'track', streaming: true }] });
  const at = (files: { path: string; content: string }[], p: string) =>
    files.find((f) => f.path === p)?.content ?? '';
  const STREAM_FILES = [
    'src/app/services/order.stream.ts',
    'src/app/services/streams.index.ts',
    'src/app/services/order.action-streams.ts',
    'src/app/services/stream-types.ts',
    'src/app/services/action-streams.index.ts',
  ];

  it('emits the live-view client and its barrel for a realTimeApi entity', () => {
    const paths = buildGeneratedFiles([live], [], DEFAULT_CONFIG).map((f) => f.path);
    expect(paths).toContain('src/app/services/order.stream.ts');
    expect(paths).toContain('src/app/services/streams.index.ts');
    expect(paths).not.toContain('src/app/services/order.action-streams.ts');
  });

  it('emits the action stream client, its shared frame type and its barrel for a streaming action', () => {
    const paths = buildGeneratedFiles([streaming], [], DEFAULT_CONFIG).map((f) => f.path);
    expect(paths).toContain('src/app/services/order.action-streams.ts');
    expect(paths).toContain('src/app/services/stream-types.ts');
    expect(paths).toContain('src/app/services/action-streams.index.ts');
    expect(paths).not.toContain('src/app/services/order.stream.ts');
  });

  it('emits no stream client for an entity with no stream route', () => {
    const paths = buildGeneratedFiles([plain], [], DEFAULT_CONFIG).map((f) => f.path);
    expect(paths.filter((p) => STREAM_FILES.includes(p))).toEqual([]);
  });

  it('emits no stream client when generateServices is false', () => {
    const paths = buildGeneratedFiles([live, domain({ ...streaming, entityName: 'Shipment' })], [], {
      ...DEFAULT_CONFIG,
      generateServices: false,
    }).map((f) => f.path);
    expect(paths.some((p) => p.includes('stream'))).toBe(false);
  });

  it('leaves every other file byte-identical: realTimeApi adds its client and one barrel section', () => {
    const before = buildGeneratedFiles([plain], [], DEFAULT_CONFIG);
    const after = buildGeneratedFiles([live], [], DEFAULT_CONFIG);
    const changed = after
      .filter((f) => before.find((b) => b.path === f.path)?.content !== f.content)
      .map((f) => f.path);
    expect(changed).toEqual(['src/app/services/order.stream.ts', 'src/app/services/streams.index.ts', 'src/app/index.ts']);
    expect(before.every((b) => after.some((f) => f.path === b.path))).toBe(true);
  });

  it('exports the stream clients from the app barrel only when they exist', () => {
    expect(at(buildGeneratedFiles([live], [], DEFAULT_CONFIG), 'src/app/index.ts'))
      .toContain("export * from './services/streams.index';");
    expect(at(buildGeneratedFiles([streaming], [], DEFAULT_CONFIG), 'src/app/index.ts'))
      .toContain("export * from './services/action-streams.index';");
    expect(at(buildGeneratedFiles([plain], [], DEFAULT_CONFIG), 'src/app/index.ts')).not.toContain('stream');
  });

  // The per-action driver is isolated by the tenant guard, the row-level-security load and the
  // stream-id filter; the entity-level live view has no isolation key, so it stays GLOBAL-only.
  it.each([
    ['TENANT', { dataScope: 'TENANT' }],
    ['UNIVERSE', { dataScope: 'UNIVERSE' }],
    ['legacy tenantScoped', { tenantScoped: true }],
  ] as const)('emits the action stream client and no live view for a %s entity', (_label, scope) => {
    const partitioned = domain({ ...plain, ...scope, realTimeApi: true, actions: [{ name: 'track', streaming: true }] });
    const files = buildGeneratedFiles([partitioned], [], DEFAULT_CONFIG);
    expect(files.filter((f) => f.path.includes('stream')).map((f) => f.path).sort()).toEqual([
      'src/app/services/action-streams.index.ts',
      'src/app/services/order.action-streams.ts',
      'src/app/services/stream-types.ts',
    ]);
    const barrel = at(files, 'src/app/index.ts');
    expect(barrel).toContain("export * from './services/action-streams.index';");
    expect(barrel).not.toContain('services/streams.index');
    // Still served as a stream only, so no respond-once service method either.
    expect(at(files, 'src/app/services/order.service.ts')).not.toContain('/actions/track`');
  });

  it('keeps the live view of a GLOBAL entity beside a tenant-partitioned one that has none', () => {
    const tenant = domain({ ...live, entityName: 'Invoice', dataScope: 'TENANT' });
    const paths = buildGeneratedFiles([live, tenant], [], DEFAULT_CONFIG).map((f) => f.path);
    expect(paths).toContain('src/app/services/order.stream.ts');
    expect(paths).not.toContain('src/app/services/invoice.stream.ts');
  });

  // The kernel serves a streaming action as a stream only (no respond-once route), so the
  // service must not call that path expecting a JSON body.
  it('gives a streaming action no respond-once service method', () => {
    const service = at(buildGeneratedFiles([streaming], [], DEFAULT_CONFIG), 'src/app/services/order.service.ts');
    expect(service).toContain('/actions/cancel`');
    expect(service).not.toContain('/actions/track`');
  });
});

// ---------------------------------------------------------------------------
// T2 FE spec slice (0.8.0, ADR-058). Opt-in: `generateTests` defaults to false,
// because turning it on also puts a runner and two devDependencies into the
// consumer's package.json.
// ---------------------------------------------------------------------------

describe('buildGeneratedFiles — generated specs', () => {
  const order = domain({
    entityName: 'Order',
    fields: [{ name: 'id', type: 'java.util.UUID' }, { name: 'total', type: 'java.math.BigDecimal' }],
  });
  const withTests = { ...DEFAULT_CONFIG, generateTests: true };
  const at = (files: { path: string; content: string }[], p: string) =>
    files.find((f) => f.path === p)?.content ?? '';

  it('emits no spec and no runner by default', () => {
    const files = buildGeneratedFiles([order], [], DEFAULT_CONFIG);
    expect(files.some((f) => f.path.endsWith('.spec.ts'))).toBe(false);
    expect(files.some((f) => f.path.endsWith('tsconfig.spec.json'))).toBe(false);
    expect(at(files, 'package.json')).not.toContain('vitest');
    expect(at(files, 'angular.json')).not.toContain('unit-test');
  });

  it('emits both specs and the whole runner when asked', () => {
    const files = buildGeneratedFiles([order], [], withTests);
    expect(files.some((f) => f.path === 'src/app/schemas/order.schema.spec.ts')).toBe(true);
    expect(files.some((f) => f.path === 'src/app/services/order.service.spec.ts')).toBe(true);
    expect(files.some((f) => f.path === 'tsconfig.spec.json')).toBe(true);
    expect(at(files, 'angular.json')).toContain('"builder": "@angular/build:unit-test"');
  });

  // Both are consumer-build requirements the runner cannot start without: vitest is an OPTIONAL
  // peer of @angular/build, and the builder refuses to run without a DOM implementation, naming
  // jsdom or happy-dom itself.
  it('declares the two dependencies the runner needs, and only under the flag', () => {
    const on = at(buildGeneratedFiles([order], [], withTests), 'package.json');
    expect(on).toContain('"vitest"');
    expect(on).toContain('"jsdom"');
  });

  // Otherwise a consumer's production `ng build` type-checks the specs and therefore needs vitest
  // installed — a test-only dependency leaking into the build path.
  it('excludes specs from the app tsconfig so a production build never needs the runner', () => {
    expect(at(buildGeneratedFiles([order], [], withTests), 'tsconfig.app.json'))
      .toContain('"exclude": ["src/**/*.spec.ts"]');
    expect(at(buildGeneratedFiles([order], [], DEFAULT_CONFIG), 'tsconfig.app.json'))
      .not.toContain('exclude');
  });

  // A spec must never import a file the same run did not emit.
  it('emits a spec only for a surface that was itself emitted', () => {
    const noZod = buildGeneratedFiles([order], [], { ...withTests, generateZod: false });
    expect(noZod.some((f) => f.path.endsWith('.schema.spec.ts'))).toBe(false);
    expect(noZod.some((f) => f.path.endsWith('.service.spec.ts'))).toBe(true);

    const noServices = buildGeneratedFiles([order], [], { ...withTests, generateServices: false });
    expect(noServices.some((f) => f.path.endsWith('.service.spec.ts'))).toBe(false);
  });
});

// ---------------------------------------------------------------------------
// generateSagas wiring (0.8.0). The last flag that was declared, defaulted to
// true, and read by nothing. Wiring it is what first put the saga file into a
// generated app — which is why the fabricated `/api/v1/sagas/...` transport it
// carried had to go in the same change rather than ship to consumers.
// ---------------------------------------------------------------------------

describe('buildGeneratedFiles — saga state machines', () => {
  const withSaga = domain({
    entityName: 'Order',
    fields: [{ name: 'id', type: 'java.util.UUID' }],
    sagaMetadata: {
      name: 'OrderFulfilment',
      steps: [{ name: 'reserveStock', compensation: 'releaseStock' }],
    },
  });
  const noSaga = domain({ entityName: 'Product', fields: [{ name: 'id', type: 'java.util.UUID' }] });
  const at = (files: { path: string; content: string }[], p: string) =>
    files.find((f) => f.path === p)?.content ?? '';

  it('emits the state machine for an entity that declares a saga', () => {
    const files = buildGeneratedFiles([withSaga], [], DEFAULT_CONFIG);
    expect(files.some((f) => f.path === 'src/app/sagas/order.saga.ts')).toBe(true);
  });

  it('emits nothing under sagas/ for an entity that declares none', () => {
    const files = buildGeneratedFiles([noSaga], [], DEFAULT_CONFIG);
    expect(files.some((f) => f.path.includes('/sagas/'))).toBe(false);
  });

  it('emits no saga code when generateSagas is false', () => {
    const files = buildGeneratedFiles([withSaga], [], { ...DEFAULT_CONFIG, generateSagas: false });
    expect(files.some((f) => f.path.includes('/sagas/'))).toBe(false);
  });

  // The machine is providedIn:'root' and injected by nothing the pipeline emits — the consumer's
  // progress UI is the only thing that can drive it, so the barrel is the whole point.
  it('exports the machine and the shared saga types from the app barrel', () => {
    const barrel = at(buildGeneratedFiles([withSaga], [], DEFAULT_CONFIG), 'src/app/index.ts');
    expect(barrel).toContain("export { OrderFulfilmentStateMachine } from './sagas/order.saga';");
    expect(barrel).toContain('SagaStatusSnapshot');
  });

  // Measured before wiring: KernelApplicationGenerator registers no saga route, the emitted
  // OpenAPI names no saga path, and the kernel flow SPI exposes no per-execution handle. The
  // emitted machine must therefore ask its caller for status rather than fetch it.
  it('emits a machine with no transport of its own', () => {
    const saga = at(buildGeneratedFiles([withSaga], [], DEFAULT_CONFIG), 'src/app/sagas/order.saga.ts');
    expect(saga).toContain('applyStatus(status: SagaStatusSnapshot): void {');
    expect(saga).not.toContain('/api/v1/sagas');
    expect(saga).not.toContain('HttpClient');
  });
});

describe('buildGeneratedFiles — types resolved against the app\'s entities and enum module', () => {
  const at = (files: { path: string; content: string }[], p: string) =>
    files.find((f) => f.path === p)?.content ?? '';

  // The processor writes no enumType, so the enum module is what tells an enum field: the list
  // already filters and sorts on it, and the service and the entity's filter type must too.
  it('filters and sorts on an enum the module declares in the service and the types, as the list does', () => {
    const battle = domain({ entityName: 'Battle', fields: [
      { name: 'id', type: 'java.util.UUID' },
      { name: 'status', type: 'com.shop.BattleStatus', filterable: true, sortable: true },
    ] });
    const files = buildGeneratedFiles([battle], [BATTLE_STATUS], DEFAULT_CONFIG);
    const service = at(files, 'src/app/services/battle.service.ts');
    expect(service).toContain("export type BattleSortField = 'status';");
    expect(service).toContain('  status?: BattleStatus;');
    expect(at(files, 'src/app/types/battle.types.ts')).toContain('export interface BattleFilter {\n  status?: BattleStatus;\n}');
    expect(at(files, 'src/app/components/battle-list.component.ts')).toContain("onSort('status')");
  });

  it('types a field of another entity with that entity\'s type in every module that names it', () => {
    const order = domain({ entityName: 'Order', fields: [
      { name: 'id', type: 'java.util.UUID' },
      { name: 'customer', type: 'com.shop.Customer' },
    ], actions: [{ name: 'reassign', params: [{ name: 'to', type: 'com.shop.Customer', required: true }] }] });
    const customer = domain({ entityName: 'Customer', fields: [{ name: 'id', type: 'java.util.UUID' }] });
    const files = buildGeneratedFiles([order, customer], [], DEFAULT_CONFIG);
    expect(at(files, 'src/app/types/order.types.ts')).toContain("import type { Customer } from './customer.types';");
    expect(at(files, 'src/app/schemas/order.schema.ts')).toContain("import { CustomerSchema } from './customer.schema';");
    expect(at(files, 'src/app/services/order.service.ts')).toContain('reassign(id: string, to: Customer): Observable<Order> {');
    expect(at(files, 'src/app/components/order-form.component.ts')).not.toContain('form.customer');
  });
});

describe('buildGeneratedFiles — declared route access guards pages and live views (ADR-105)', () => {
  const GUARDS = 'src/app/core/route-guards.ts';
  const ROUTES = 'src/app/app.routes.generated.ts';
  const contentAt = (files: { path: string; content: string }[], path: string): string => {
    const file = files.find((f) => f.path === path);
    expect(file, path).toBeDefined();
    return file!.content;
  };
  const shop = (access: { order?: Partial<DomainMetadata>; invoice?: Partial<DomainMetadata> } = {}): DomainMetadata[] => [
    domain({
      entityName: 'Order',
      realTimeApi: true,
      fields: [{ name: 'id', type: 'java.util.UUID' }],
      actions: [{ name: 'track', methodName: 'track', streaming: true }],
      ...access.order,
    }),
    domain({ entityName: 'Invoice', realTimeApi: true, fields: [{ name: 'id', type: 'java.util.UUID' }], ...access.invoice }),
  ];
  const undeclared = buildGeneratedFiles(shop(), [], { ...DEFAULT_CONFIG, generateTests: true });

  it('emits the route guards beside the interceptor, guards the pages and streams the live view with the token', () => {
    const files = buildGeneratedFiles(shop({ order: { permissions: ['order:read'] }, invoice: { routeAccess: 'AUTHENTICATED' } }), [], DEFAULT_CONFIG);
    const guards = files.find((f) => f.path === GUARDS);
    expect(guards?.overwritable).toBe(true);
    expect(contentAt(files, ROUTES)).toContain("canActivate: [requireAnyPermission('order:read')]");
    expect(contentAt(files, ROUTES)).toContain('canActivate: [requireAuthenticated]');
    expect(contentAt(files, 'src/app/services/order.stream.ts')).toContain('private readonly auth = inject(AuthService);');
    expect(contentAt(files, 'src/app/services/invoice.stream.ts')).toContain('private readonly auth = inject(AuthService);');
    expect(contentAt(files, 'src/app/services/order.action-streams.ts')).toContain('private readonly auth = inject(AuthService);');
    expect(files.map((f) => f.path)).toEqual(expect.arrayContaining(['src/app/core/auth.service.ts', 'src/app/core/auth.interceptor.ts']));
  });

  it('streams only the live view whose entity demands identity with fetch', () => {
    const files = buildGeneratedFiles(shop({ invoice: { routeAccess: 'AUTHENTICATED' } }), [], DEFAULT_CONFIG);
    expect(contentAt(files, 'src/app/services/invoice.stream.ts')).not.toContain('EventSource(');
    expect(contentAt(files, 'src/app/services/order.stream.ts')).toBe(contentAt(undeclared, 'src/app/services/order.stream.ts'));
  });

  it('emits every file byte-identically when no access is declared, or only PUBLIC access', () => {
    expect(undeclared.map((f) => f.path)).not.toContain(GUARDS);
    for (const file of undeclared) {
      expect(file.content, file.path).not.toContain('canActivate');
      expect(file.content, file.path).not.toContain('route-guards');
      expect(file.content, file.path).not.toContain('inject(AuthService)');
    }
    const config = { ...DEFAULT_CONFIG, generateTests: true };
    expect(buildGeneratedFiles(shop(), [], config, [], [], [])).toEqual(undeclared);
    const open = shop({ order: { routeAccess: 'PUBLIC' }, invoice: { routeAccess: 'PUBLIC' } });
    expect(buildGeneratedFiles(open, [], config)).toEqual(undeclared);
  });

  it('emits the guards and interceptor specs exactly when the guards and the interceptor are emitted and tests are on', () => {
    const SPECS = ['src/app/core/route-guards.spec.ts', 'src/app/core/auth.interceptor.spec.ts'];
    const declared = shop({ invoice: { routeAccess: 'AUTHENTICATED' } });
    const withTests = buildGeneratedFiles(declared, [], { ...DEFAULT_CONFIG, generateTests: true }).map((f) => f.path);
    expect(withTests).toEqual(expect.arrayContaining(SPECS));
    const withoutTests = buildGeneratedFiles(declared, [], DEFAULT_CONFIG).map((f) => f.path);
    for (const spec of SPECS) {
      expect(withoutTests).not.toContain(spec);
      expect(undeclared.map((f) => f.path)).not.toContain(spec);
    }
  });

  it('with the scaffold off, writes the guards at the tree root and no app.routes.ts', () => {
    const files = buildGeneratedFiles(shop({ invoice: { routeAccess: 'AUTHENTICATED' } }), [], { ...DEFAULT_CONFIG, scaffold: false });
    expect(files.map((f) => f.path)).toContain('core/route-guards.ts');
    expect(files.map((f) => f.path)).not.toContain(ROUTES);
  });
});
