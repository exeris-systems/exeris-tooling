/**
 * Coverage for src/generators/angular/view-gen.ts — the presentation-IR
 * (@View) emitter (RFC-2026-06-28 §3). Emits ONE standalone, signal-first
 * Angular 22 page component per ViewMetadata, plus its paired lazy route.
 *
 * The fixture is a PAGE view with two regions and a recursive CARD-in-GRID,
 * exercising ENTITY + STATIC + ACTION bindings (honoured in slice 1) and a
 * PROJECTION/expression binding (the OUT path → TODO passthrough). Asserts:
 *   - standalone component, region <section data-region="…"> in order
 *   - recursive children rendered (CARD inside GRID)
 *   - inject(<Ref>Service) for ENTITY + a signal read referencing it
 *   - a click handler stub for ACTION
 *   - TODO(@View G#) markers for the OUT bindings (never faked)
 *   - the paired route → component
 *   - determinism: same input → byte-identical output
 */

import { describe, expect, it } from 'vitest';
import ts from 'typescript';
import { generateView, generateViewRoute, ViewGenerationError } from '../../../src/generators/angular/view-gen.js';
import { DomainMetadataSchema, ViewMetadataSchema, type ViewMetadata } from '../../../src/models/domain-model.js';
import { DEFAULT_CONFIG } from '../../../src/config.js';

/**
 * ProductLanding (PAGE /products)
 *   ├─ header → region
 *   │     └─ HERO  @Bind(STATIC) props="Welcome"
 *   └─ body   → region
 *         ├─ GRID
 *         │     └─ CARD  @Bind(ENTITY ref=Product path=name)   (recursion)
 *         ├─ LIST  @Bind(ACTION ref=refresh-list)
 *         └─ RICH_TEXT @Bind(PROJECTION ref=Summary path=blurb) (OUT → TODO)
 */
function productLanding(): ViewMetadata {
  return ViewMetadataSchema.parse({
    name: 'ProductLanding',
    kind: 'PAGE',
    route: '/products',
    title: 'Products',
    regions: [
      {
        slot: 'header',
        components: [
          { type: 'HERO', binding: { source: 'STATIC' }, props: '{"title":"Welcome"}' },
        ],
      },
      {
        slot: 'body',
        components: [
          {
            type: 'GRID',
            children: [
              {
                type: 'CARD',
                binding: { source: 'ENTITY', ref: 'Product', path: 'name' },
              },
            ],
          },
          { type: 'LIST', binding: { source: 'ACTION', ref: 'refresh-list' } },
          {
            type: 'RICH_TEXT',
            binding: { source: 'PROJECTION', ref: 'Summary', path: 'blurb' },
          },
        ],
      },
    ],
  });
}

describe('generateView — component shape', () => {
  const file = generateView(productLanding(), DEFAULT_CONFIG);

  it('emits at pages/<kebab>.component.ts', () => {
    expect(file.path).toBe('pages/product-landing.component.ts');
  });

  it('is a standalone, OnPush, signal-first component with the view title', () => {
    expect(file.content).toContain('@Component({');
    expect(file.content).toContain('standalone: true,');
    expect(file.content).toContain('changeDetection: ChangeDetectionStrategy.OnPush,');
    expect(file.content).toContain("selector: 'app-product-landing-page',");
    expect(file.content).toContain('export class ProductLandingPageComponent implements OnInit {');
    expect(file.content).toContain('>Products</h1>');
  });

  it('renders region <section data-region="…"> in declaration order', () => {
    const headerIdx = file.content.indexOf('<section data-region="header">');
    const bodyIdx = file.content.indexOf('<section data-region="body">');
    expect(headerIdx).toBeGreaterThan(-1);
    expect(bodyIdx).toBeGreaterThan(-1);
    expect(headerIdx).toBeLessThan(bodyIdx);
  });

  it('maps BlockType to its element (HERO/GRID/LIST/CARD/RICH_TEXT)', () => {
    expect(file.content).toContain('data-block="HERO"');
    expect(file.content).toContain('data-block="GRID"');
    expect(file.content).toContain('data-block="LIST"');
    expect(file.content).toContain('data-block="CARD"');
    expect(file.content).toContain('data-block="RICH_TEXT"');
    // ui-kit token utility consistent with U1.
    expect(file.content).toContain('bg-exeris-primary');
  });

  it('a CARD carries the kit\'s .exeris-card component class, not a utility stack that repeats it', () => {
    expect(file.content).toContain('<article class="exeris-card p-4" data-block="CARD"');
    // The kit class owns the surface, border, radius and shadow.
    const card = file.content.split('\n').find((l) => l.includes('data-block="CARD"'))!;
    expect(card).not.toMatch(/\b(border|rounded-md|shadow-sm|shadow-xs)\b/);
  });

  it('renders recursive children — the CARD lives inside the GRID', () => {
    const gridIdx = file.content.indexOf('data-block="GRID"');
    const cardIdx = file.content.indexOf('data-block="CARD"');
    expect(gridIdx).toBeGreaterThan(-1);
    expect(cardIdx).toBeGreaterThan(gridIdx);
  });

  it('STATIC binding renders the authored props text', () => {
    expect(file.content).toContain('Welcome');
  });

  it('ENTITY binding injects the signal STORE and reads it', () => {
    // Was the RxJS service + a `current()` call that no generator produces: service-gen emits
    // findAll/findById/create/update/delete returning Observables, with no signal at all. store-gen is
    // the signal-first surface — `entities` (collection) and `selected` (single). Two generators in one
    // package had disagreed, and tsc could not see it because the call lives in a template string.
    expect(file.content).toContain(
      "import { ProductStore } from '../stores/product.store';",
    );
    expect(file.content).toContain('protected readonly productStore = inject(ProductStore);');
    // A store starts empty, so the page asks for its data — without this the emitted screen renders
    // correctly and permanently blank.
    expect(file.content).toContain('void this.productStore.loadAll();');
  });

  it('an UNBOUND collection block does not iterate — its bound child reads the selected row', () => {
    // The rule: the *collection block itself* carries the collection binding. This fixture's GRID
    // binds nothing and its CARD binds ENTITY, which says "one card showing the selected product",
    // not "a card per product" — and the emitter must not guess otherwise.
    expect(file.content).toContain('{{ productStore.selected()?.name }}');
    expect(file.content).not.toContain('current()');
  });

  it('ACTION binding emits a click handler + a handler stub method', () => {
    // kebab ref normalised to a valid camelCase method name.
    expect(file.content).toContain('(click)="refreshList()"');
    expect(file.content).toContain('protected refreshList(): void {');
    expect(file.content).toContain("// TODO(@View): wire the 'refresh-list' action");
  });

  it('PROJECTION binding (OUT) is a clearly-commented TODO passthrough, never faked', () => {
    expect(file.content).toContain('TODO(@View G1): PROJECTION binding');
    expect(file.content).toContain('ref="Summary"');
    expect(file.content).toContain('path="blurb"');
  });

  it('is deterministic — same input yields byte-identical output', () => {
    const again = generateView(productLanding(), DEFAULT_CONFIG);
    expect(again.content).toBe(file.content);
    // no timestamp / random leakage
    expect(file.content).not.toMatch(/\d{4}-\d{2}-\d{2}T/);
  });
});

describe('generateView — OUT binding markers (G1/G6), classified by source', () => {
  it('an expression on a data source (ENTITY) → TODO(@View G1)', () => {
    const view = ViewMetadataSchema.parse({
      name: 'ExprView',
      regions: [{ slot: 'main', components: [
        { type: 'LIST', binding: { source: 'ENTITY', ref: 'Order', expression: 'lines of currentOrder' } },
      ] }],
    });
    const f = generateView(view, DEFAULT_CONFIG);
    expect(f.content).toContain('TODO(@View G1): parameterised/relational binding via expression');
  });

  it('the G1 marker carries the expression language; a language is never read as a STREAM (G2)', () => {
    // BindSource has no STREAM constant, so no metadata can ask for G2; a language only tags the
    // expression it rides with.
    const view = ViewMetadataSchema.parse({
      name: 'LangView',
      regions: [{ slot: 'main', components: [
        { type: 'LIST', binding: { source: 'ENTITY', ref: 'Order', expression: 'lines.sum(l -> l.qty)', language: 'spel' } },
        { type: 'LIST', binding: { source: 'ENTITY', ref: 'Tick', language: 'sse' } },
      ] }],
    });
    const f = generateView(view, DEFAULT_CONFIG);
    expect(f.content).toContain('expression="lines.sum(l -&gt; l.qty)" language="spel" is out of slice 1');
    expect(f.content).not.toContain('G2');
    expect(f.content).not.toContain('STREAM');
  });

  it('SLOT binding → ng-content host slot + TODO(@View G6)', () => {
    const view = ViewMetadataSchema.parse({
      name: 'SlotView',
      regions: [{ slot: 'main', components: [
        { type: 'SLOT', binding: { source: 'SLOT', ref: 'aside' } },
      ] }],
    });
    const f = generateView(view, DEFAULT_CONFIG);
    expect(f.content).toContain('<ng-content select="[slot=aside]"></ng-content>');
    expect(f.content).toContain('TODO(@View G6)');
  });
});

describe('generateView — STATIC / NONE with data attributes (wrong-attribute diagnosis)', () => {
  const render = (component: Record<string, unknown>) =>
    generateView(ViewMetadataSchema.parse({
      name: 'WrongAttr',
      regions: [{ slot: 'main', components: [component] }],
    }), DEFAULT_CONFIG).content;

  it('STATIC + expression: names the ignored attribute, points at @Block(props), blames no gap', () => {
    const content = render({ type: 'HERO', binding: { source: 'STATIC', expression: 'greeting of user' }, props: '{"title":"Welcome"}' });
    expect(content).toContain('<!-- @View: wrong attribute — @Bind(source = STATIC) draws from nothing, so expression="greeting of user" is ignored; authored content belongs in @Block(props) -->');
    expect(content).not.toContain('TODO(@View G1)');
    // The authored props still render — the wrong attribute does not blank the node.
    expect(content).toContain('Welcome');
  });

  it('STATIC + language alone is a wrong attribute, not a stream', () => {
    const content = render({ type: 'CARD', binding: { source: 'STATIC', language: 'spel' } });
    expect(content).toContain('so language="spel" is ignored');
    expect(content).not.toContain('G2');
  });

  it('NONE (the default source) + ref + path: both named, in a fixed order', () => {
    const content = render({ type: 'CARD', binding: { ref: 'Order', path: 'total' } });
    expect(content).toContain('@Bind(source = NONE) draws from nothing, so ref="Order" path="total" are ignored');
    // Not mistaken for an ENTITY read.
    expect(content).not.toContain('Store');
  });

  it('a SLOT block keeps its ref — there it names the slot, whatever the source', () => {
    const content = render({ type: 'SLOT', binding: { ref: 'aside' } });
    expect(content).toContain('<ng-content select="[slot=aside]"></ng-content>');
    expect(content).not.toContain('wrong attribute');
  });

  it('a plain STATIC binding emits no diagnosis at all', () => {
    const content = render({ type: 'HERO', binding: { source: 'STATIC' }, props: '{"title":"Welcome"}' });
    expect(content).not.toContain('<!--');
  });
});

describe('generateView — CUSTOM + FORM blocks', () => {
  it('CUSTOM renders the named customType selector element', () => {
    const view = ViewMetadataSchema.parse({
      name: 'CustomView',
      regions: [{ slot: 'main', components: [
        { type: 'CUSTOM', customType: 'StarRating' },
      ] }],
    });
    const config = {
      ...DEFAULT_CONFIG,
      customBlocks: { StarRating: { import: '../blocks/star-rating.component', symbol: 'StarRatingComponent' } },
    };
    const f = generateView(view, config);
    expect(f.content).toContain('<star-rating></star-rating>');
  });

  it('FORM is a placeholder block (leaf-field form emission is slice 2)', () => {
    const view = ViewMetadataSchema.parse({
      name: 'FormView',
      regions: [{ slot: 'main', components: [{ type: 'FORM' }] }],
    });
    const f = generateView(view, DEFAULT_CONFIG);
    expect(f.content).toContain('exeris-form-placeholder');
    expect(f.content).toContain('FORM block — leaf-field form emission defers');
  });
});

describe('generateView — no ENTITY bindings omits inject import', () => {
  it('does not import inject when no ENTITY ref exists', () => {
    const view = ViewMetadataSchema.parse({
      name: 'StaticOnly',
      regions: [{ slot: 'main', components: [{ type: 'HERO', binding: { source: 'STATIC' }, props: '{"title":"Hi"}' }] }],
    });
    const f = generateView(view, DEFAULT_CONFIG);
    expect(f.content).toContain("import { Component, ChangeDetectionStrategy } from '@angular/core';");
    expect(f.content).not.toContain('inject(');
  });
});

describe('generateViewRoute — paired lazy route', () => {
  it('emits pages/<kebab>.route.ts → the component, route from @View.route', () => {
    const f = generateViewRoute(productLanding(), DEFAULT_CONFIG);
    expect(f.path).toBe('pages/product-landing.route.ts');
    expect(f.content).toContain("import { Routes } from '@angular/router';");
    expect(f.content).toContain('export const productLandingRoutes: Routes = [');
    // Leading slash stripped — Angular child route paths are relative.
    expect(f.content).toContain("path: 'products',");
    expect(f.content).toContain(
      "loadComponent: () => import('./product-landing.component').then((m) => m.ProductLandingPageComponent),",
    );
    expect(f.content).toContain("title: 'Products',");
    expect(f.content).toContain("data: { view: 'ProductLanding' },");
  });

  it('falls back to the kebab name when no route is declared', () => {
    const view = ViewMetadataSchema.parse({ name: 'NoRoute' });
    const f = generateViewRoute(view, DEFAULT_CONFIG);
    expect(f.content).toContain("path: 'no-route',");
    expect(f.content).toContain("data: { view: 'NoRoute' },");
  });

  it('escapes the title as a TS string literal, not HTML', () => {
    const view = ViewMetadataSchema.parse({ name: 'Shop', route: '/shop', title: "Tom's Books & More" });
    const f = generateViewRoute(view, DEFAULT_CONFIG);
    // The route is a TypeScript file — the title is a single-quoted string literal,
    // so & stays literal (NOT &amp;) and the apostrophe is backslash-escaped.
    expect(f.content).toContain("title: 'Tom\\'s Books & More',");
    expect(f.content).not.toContain('&amp;');
    expect(f.content).toContain("data: { view: 'Shop' },");
  });

  it('escapes the view name in route data as a TS string literal', () => {
    const view = ViewMetadataSchema.parse({ name: "Tom's Books & More", route: '/shop', title: 'Shop' });
    const f = generateViewRoute(view, DEFAULT_CONFIG);
    expect(f.content).toContain("data: { view: 'Tom\\'s Books & More' },");
  });
});

describe('generateView — a kebab-case @View.name emits VALID TypeScript identifiers', () => {
  /**
   * The regression guard for the bug Stellar's first real @View hit: `@View.name` was interpolated
   * raw into the class and route-const names, so the natural kebab name (it doubles as the file name
   * and the `data-view` value) emitted `export class commander-rosterPageComponent` — TS1005, the file
   * did not parse. Exactly the bug `DslMapper.toMethodName` was introduced to prevent for @Action
   * names, one identifier kind later.
   *
   * The existing fixture above cannot catch it: `ProductLanding` is already PascalCase, so the raw
   * interpolation happened to produce a legal identifier.
   */
  const kebabView: ViewMetadata = ViewMetadataSchema.parse({
    name: 'commander-roster',
    kind: 'PAGE',
    route: '/roster',
    title: 'Commander Roster',
    regions: [],
  });

  it('the component class name is PascalCase, not the raw kebab name', () => {
    const file = generateView(kebabView, DEFAULT_CONFIG);
    expect(file.content).toContain('export class CommanderRosterPageComponent');
    expect(file.content).not.toContain('commander-rosterPageComponent');
    // The kebab form still names the file and the markup — only the identifier is normalised.
    expect(file.path).toBe('pages/commander-roster.component.ts');
    expect(file.content).toContain('data-view="commander-roster"');
    expect(file.content).toContain("selector: 'app-commander-roster-page',");
  });

  it('the route const is camelCase and loads the class the component actually exports', () => {
    const route = generateViewRoute(kebabView, DEFAULT_CONFIG);
    expect(route.content).toContain('export const commanderRosterRoutes: Routes = [');
    expect(route.content).not.toContain('commander-rosterRoutes');
    // The two files must agree on the class name or loadComponent resolves to undefined at runtime.
    expect(route.content).toContain('.then((m) => m.CommanderRosterPageComponent)');
    expect(route.content).toContain("data: { view: 'commander-roster' },");
  });
});

describe('generateView — a collection block BOUND to an entity iterates its store signal', () => {
  /**
   * The other half of the `current()` fix. A LIST/GRID that carries the ENTITY binding is a
   * collection: it must emit `@for` over the store's `entities()` signal, and its children must read
   * the loop variable. Emitting the read without the iteration was the original shape — a `<ul>` whose
   * children rendered once, so a roster showed one row.
   */
  const roster: ViewMetadata = ViewMetadataSchema.parse({
    name: 'commander-roster',
    kind: 'PAGE',
    route: '/roster',
    title: 'Commander Roster',
    regions: [
      {
        slot: 'content',
        components: [
          {
            type: 'LIST',
            binding: { source: 'ENTITY', ref: 'Commander' },
            children: [
              {
                type: 'CARD',
                binding: { source: 'ENTITY', ref: 'Commander', path: 'name' },
                children: [],
              },
            ],
          },
        ],
      },
    ],
  });

  const file = generateView(roster, DEFAULT_CONFIG);

  it('emits @for over the store collection with a stable track key', () => {
    expect(file.content).toContain('@for (commander of commanderStore.entities(); track commander.id) {');
  });

  it('tracks by the key the bound entity names', () => {
    const commander = DomainMetadataSchema.parse({
      packageName: 'com.fleet',
      entityName: 'Commander',
      fields: [{ name: 'serviceNo', type: 'java.util.UUID' }, { name: 'name', type: 'String' }],
      systemFields: { primaryKeyField: 'serviceNo' },
    });
    const keyed = generateView(roster, DEFAULT_CONFIG, [commander]);
    expect(keyed.content).toContain('@for (commander of commanderStore.entities(); track commander.serviceNo) {');
  });

  it('the row reads the loop variable, not the selected row', () => {
    expect(file.content).toContain('{{ commander.name }}');
    expect(file.content).not.toContain('commanderStore.selected()');
  });

  it('is deterministic — same input yields byte-identical output', () => {
    expect(generateView(roster, DEFAULT_CONFIG).content).toBe(file.content);
  });
});

describe('generateView — CUSTOM blocks import their component from customBlocks', () => {
  const customBlocks = {
    StarRating: { import: '../blocks/star-rating.component', symbol: 'StarRatingComponent' },
    'com.shop.PriceTag': { import: '@shop/blocks', symbol: 'PriceTagComponent' },
  };
  const config = { ...DEFAULT_CONFIG, customBlocks };

  const view = (components: Array<Record<string, unknown>>, name = 'CustomView'): ViewMetadata =>
    ViewMetadataSchema.parse({ name, regions: [{ slot: 'main', components }] });

  it('imports the mapped component and lists it in the component imports', () => {
    const f = generateView(view([{ type: 'CUSTOM', customType: 'StarRating' }]), config);
    expect(f.content).toContain("import { StarRatingComponent } from '../blocks/star-rating.component';");
    expect(f.content).toContain('  imports: [CommonModule, StarRatingComponent],');
  });

  it('a view with no CUSTOM block imports CommonModule only, whatever customBlocks maps', () => {
    const f = generateView(view([{ type: 'HERO', props: '{"title":"Hi"}' }]), config);
    expect(f.content).toContain('  imports: [CommonModule],');
    expect(f.content).not.toContain('StarRatingComponent');
  });

  it('two blocks are imported once each, ordered by symbol, whatever the template order', () => {
    const f = generateView(view([
      { type: 'CUSTOM', customType: 'StarRating' },
      { type: 'CUSTOM', customType: 'com.shop.PriceTag' },
      { type: 'CUSTOM', customType: 'StarRating' },
    ]), config);
    const price = f.content.indexOf("import { PriceTagComponent } from '@shop/blocks';");
    const star = f.content.indexOf("import { StarRatingComponent } from '../blocks/star-rating.component';");
    expect(price).toBeGreaterThan(-1);
    expect(star).toBeGreaterThan(price);
    expect(f.content.split('import { StarRatingComponent }').length).toBe(2);
    expect(f.content).toContain('  imports: [CommonModule, PriceTagComponent, StarRatingComponent],');
    // The selector is the kebab-cased simple name of the customType.
    expect(f.content).toContain('<price-tag></price-tag>');
  });

  it('is deterministic — the same view and config yield byte-identical output', () => {
    const v = view([
      { type: 'CUSTOM', customType: 'StarRating', props: '{"max":5}' },
      { type: 'CUSTOM', customType: 'com.shop.PriceTag', props: '{"currency":"EUR"}' },
    ]);
    expect(generateView(v, config).content).toBe(generateView(v, config).content);
  });

  it('a customType with no entry fails generation, naming the view, the customType and customBlocks', () => {
    const v = view([{ type: 'GRID', children: [{ type: 'CUSTOM', customType: 'Carousel' }] }], 'Gallery');
    expect(() => generateView(v, config)).toThrow(ViewGenerationError);
    expect(() => generateView(v, config)).toThrow(
      /view 'Gallery': the CUSTOM block at regions\[0\]\.components\[0\]\.children\[0\] has customType 'Carousel', and customBlocks has no entry for it/,
    );
  });

  it('a CUSTOM block with no customType fails generation', () => {
    expect(() => generateView(view([{ type: 'CUSTOM' }], 'Bare'), config)).toThrow(
      /view 'Bare': the CUSTOM block at regions\[0\]\.components\[0\] declares no customType/,
    );
  });

  it('one symbol imported from two modules fails generation', () => {
    const clashing = {
      ...DEFAULT_CONFIG,
      customBlocks: {
        A: { import: './a', symbol: 'BlockComponent' },
        B: { import: './b', symbol: 'BlockComponent' },
      },
    };
    const v = view([{ type: 'CUSTOM', customType: 'A' }, { type: 'CUSTOM', customType: 'B' }]);
    expect(() => generateView(v, clashing)).toThrow(/imports 'BlockComponent' from both '\.\/a' and '\.\/b'/);
  });
});

describe('generateView — CUSTOM block props are a field bound as [props]', () => {
  const config = {
    ...DEFAULT_CONFIG,
    customBlocks: { StatTile: { import: '../blocks/stat-tile.component', symbol: 'StatTileComponent' } },
  };
  const view = (components: Array<Record<string, unknown>>): ViewMetadata =>
    ViewMetadataSchema.parse({ name: 'Stats', regions: [{ slot: 'main', components }] });

  it('emits each props JSON as a numbered field, in template order, and binds it', () => {
    const f = generateView(view([
      { type: 'CUSTOM', customType: 'StatTile', props: '{ "label": "Users", "value": 42, "tags": ["a", "b"] }' },
      { type: 'CUSTOM', customType: 'StatTile', props: '{"label":"Teams"}' },
    ]), config);
    expect(f.content).toContain('<stat-tile [props]="blockProps1"></stat-tile>');
    expect(f.content).toContain('<stat-tile [props]="blockProps2"></stat-tile>');
    expect(f.content).toContain('  protected readonly blockProps1 = {"label":"Users","value":42,"tags":["a","b"]} as const;');
    expect(f.content).toContain('  protected readonly blockProps2 = {"label":"Teams"} as const;');
  });

  it('keeps the source key order of the props JSON', () => {
    const f = generateView(view([{ type: 'CUSTOM', customType: 'StatTile', props: '{"z":1,"a":2}' }]), config);
    expect(f.content).toContain('protected readonly blockProps1 = {"z":1,"a":2} as const;');
  });

  it('compiles a CUSTOM block whose component declares a union-typed prop', () => {
    const customConfig = {
      ...DEFAULT_CONFIG,
      customBlocks: {
        Badge: { import: '../blocks/badge.component', symbol: 'BadgeComponent' },
      },
    };
    const v = ViewMetadataSchema.parse({
      name: 'Dashboard',
      regions: [
        {
          slot: 'main',
          components: [
            {
              type: 'CUSTOM',
              customType: 'Badge',
              props: '{"label":"Active","variant":"success"}',
            },
          ],
        },
      ],
    });
    const emitted = generateView(v, customConfig);
    expect(emitted.content).toContain('protected readonly blockProps1 = {"label":"Active","variant":"success"} as const;');

    const compilerOptions: ts.CompilerOptions = {
      strict: true,
      noEmit: true,
      target: ts.ScriptTarget.ES2022,
      module: ts.ModuleKind.ESNext,
      moduleResolution: ts.ModuleResolutionKind.Bundler,
      types: [],
      lib: ['lib.es2022.d.ts'],
    };
    const files: Record<string, string> = {
      '/angular-core.d.ts': [
        'declare module "@angular/core" {',
        '  export function Component(options: any): ClassDecorator;',
        '  export enum ChangeDetectionStrategy { OnPush = 0, Default = 1 }',
        '}',
      ].join('\n'),
      '/angular-common.d.ts': [
        'declare module "@angular/common" {',
        '  export class CommonModule {}',
        '}',
      ].join('\n'),
      '/blocks/badge.component.ts': [
        'export interface BadgeProps {',
        '  readonly label: string;',
        '  readonly variant: "primary" | "secondary" | "success";',
        '}',
        'export class BadgeComponent {',
        '  props!: BadgeProps;',
        '}',
      ].join('\n'),
      '/pages/dashboard.component.ts': emitted.content,
      '/usage.ts': [
        'import { DashboardPageComponent } from "./pages/dashboard.component";',
        'import { BadgeComponent } from "./blocks/badge.component";',
        '',
        'class TestDashboard extends DashboardPageComponent {',
        '  bind(badge: BadgeComponent) {',
        '    badge.props = this.blockProps1;',
        '  }',
        '}',
      ].join('\n'),
    };

    const host = ts.createCompilerHost(compilerOptions);
    const origReadFile = host.readFile.bind(host);
    const origFileExists = host.fileExists.bind(host);
    const origGetSourceFile = host.getSourceFile.bind(host);

    host.directoryExists = () => true;
    host.readFile = (name) => files[name] ?? origReadFile(name);
    host.fileExists = (name) => name in files || origFileExists(name);
    host.getSourceFile = (name, version) =>
      name in files
        ? ts.createSourceFile(name, files[name], ts.ScriptTarget.ES2022)
        : origGetSourceFile(name, version);

    const program = ts.createProgram(['/usage.ts', '/angular-core.d.ts', '/angular-common.d.ts'], compilerOptions, host);
    const diags = ts.getPreEmitDiagnostics(program)
      .filter((d) => d.file && d.file.fileName in files)
      .map((d) => ts.flattenDiagnosticMessageText(d.messageText, '\n'));

    expect(diags).toEqual([]);
  });

  it('a block with no props gets no binding and no field', () => {
    const f = generateView(view([{ type: 'CUSTOM', customType: 'StatTile' }]), config);
    expect(f.content).toContain('<stat-tile></stat-tile>');
    expect(f.content).not.toContain('[props]');
    expect(f.content).not.toContain('blockProps');
  });

  it('a block with children binds its props on the opening tag', () => {
    const f = generateView(view([
      { type: 'CUSTOM', customType: 'StatTile', props: '{"label":"Users"}', children: [{ type: 'CARD', props: '{"title":"Inside"}' }] },
    ]), config);
    expect(f.content).toContain('<stat-tile [props]="blockProps1">');
    expect(f.content).toContain('</stat-tile>');
  });

  it('props that are not JSON fail generation, naming the view and the block', () => {
    const v = view([{ type: 'CUSTOM', customType: 'StatTile', props: 'Users: 42' }]);
    expect(() => generateView(v, config)).toThrow(ViewGenerationError);
    expect(() => generateView(v, config)).toThrow(
      /view 'Stats': the CUSTOM block at regions\[0\]\.components\[0\] \(customType 'StatTile'\) has props that are not valid JSON/,
    );
  });

  it('only CUSTOM blocks bind props — the built-in blocks write theirs into the template', () => {
    const f = generateView(view([{ type: 'CARD', binding: { source: 'STATIC' }, props: '{"title":"Users"}' }]), config);
    expect(f.content).not.toContain('[props]');
    expect(f.content).not.toContain('blockProps');
    expect(f.content).toContain('>Users</h3>');
  });
});

describe('generateView — a LIST renders its items as <li>', () => {
  it('wraps each child of an unbound LIST in its own <li>', () => {
    const f = generateView(ViewMetadataSchema.parse({
      name: 'Links',
      regions: [{ slot: 'main', components: [
        { type: 'LIST', children: [
          { type: 'CARD', props: '{"title":"First"}' },
          { type: 'CARD', props: '{"title":"Second"}' },
        ] },
      ] }],
    }), DEFAULT_CONFIG);
    const ul = f.content.slice(f.content.indexOf('data-block="LIST"'), f.content.indexOf('</ul>'));
    expect(ul.match(/<li>/g)).toHaveLength(2);
    expect(ul.match(/<\/li>/g)).toHaveLength(2);
    expect(ul).toMatch(/<li>\s*<article class="exeris-card p-4" data-block="CARD">\s*<h3 class="exeris-card-title text-lg font-semibold">First<\/h3>\s*<\/article>\s*<\/li>/);
  });

  it('a LIST bound to an entity emits one <li> per row inside the @for', () => {
    const f = generateView(ViewMetadataSchema.parse({
      name: 'Roster',
      regions: [{ slot: 'main', components: [
        { type: 'LIST', binding: { source: 'ENTITY', ref: 'Commander' }, children: [
          { type: 'CARD', binding: { source: 'ENTITY', ref: 'Commander', path: 'name' } },
          { type: 'CARD', binding: { source: 'ENTITY', ref: 'Commander', path: 'rank' } },
        ] },
      ] }],
    }), DEFAULT_CONFIG);
    expect(f.content).toMatch(
      /@for \(commander of commanderStore\.entities\(\); track commander\.id\) \{\n\s*<li>\n[\s\S]*\{\{ commander\.name \}\}[\s\S]*\{\{ commander\.rank \}\}[\s\S]*<\/li>\n\s*\}/,
    );
    expect(f.content.match(/<li>/g)).toHaveLength(1);
  });

  it('a childless LIST bound to an entity iterates the store and shows the bound field per row', () => {
    const f = generateView(ViewMetadataSchema.parse({
      name: 'Directory',
      regions: [{ slot: 'main', components: [
        { type: 'LIST', binding: { source: 'ENTITY', ref: 'Commander', path: 'name' } },
      ] }],
    }), DEFAULT_CONFIG);
    expect(f.content).toMatch(
      /<ul class="exeris-list space-y-2" data-block="LIST">\n\s*@for \(commander of commanderStore\.entities\(\); track commander\.id\) \{\n\s*<li>\n\s*\{\{ commander\.name \}\}\n\s*<\/li>\n\s*\}\n\s*<\/ul>/,
    );
  });

  it('a childless LIST bound to an entity without a path still iterates the store', () => {
    const f = generateView(ViewMetadataSchema.parse({
      name: 'Directory',
      regions: [{ slot: 'main', components: [
        { type: 'LIST', binding: { source: 'ENTITY', ref: 'Commander' } },
      ] }],
    }), DEFAULT_CONFIG);
    expect(f.content).toMatch(/@for \(commander of commanderStore\.entities\(\); track commander\.id\) \{\n\s*<li>\n\s*<\/li>\n\s*\}/);
  });

  it('a childless GRID bound to an entity stays an empty element', () => {
    const f = generateView(ViewMetadataSchema.parse({
      name: 'Directory',
      regions: [{ slot: 'main', components: [
        { type: 'GRID', binding: { source: 'ENTITY', ref: 'Commander', path: 'name' } },
      ] }],
    }), DEFAULT_CONFIG);
    expect(f.content).not.toContain('@for');
    expect(f.content).toMatch(/data-block="GRID"><\/div>/);
  });

  it('authored text on a LIST is an item too', () => {
    const f = generateView(ViewMetadataSchema.parse({
      name: 'Nav',
      regions: [{ slot: 'main', components: [{ type: 'LIST', binding: { source: 'STATIC' }, props: 'Links' }] }],
    }), DEFAULT_CONFIG);
    expect(f.content).toContain('<li>Links</li>');
  });

  it('a GRID keeps its children unwrapped', () => {
    const f = generateView(ViewMetadataSchema.parse({
      name: 'Tiles',
      regions: [{ slot: 'main', components: [{ type: 'GRID', children: [{ type: 'CARD', props: '{"title":"One"}' }] }] }],
    }), DEFAULT_CONFIG);
    expect(f.content).not.toContain('<li>');
  });
});

describe('generateView — viewHeading', () => {
  const heading = '      <h1 class="text-2xl font-bold font-exeris mb-6">Products</h1>\n';

  it("'title' heads the page with the view title as its h1", () => {
    const file = generateView(productLanding(), { ...DEFAULT_CONFIG, viewHeading: 'title' });
    expect(file.content).toContain(`<div class="exeris-page" data-view="ProductLanding">\n${heading}`);
  });

  it('the default config emits the title heading', () => {
    expect(generateView(productLanding(), DEFAULT_CONFIG).content).toBe(
      generateView(productLanding(), { ...DEFAULT_CONFIG, viewHeading: 'title' }).content,
    );
  });

  it("'none' emits no h1 and the rest of the component as 'title' emits it", () => {
    const titled = generateView(productLanding(), DEFAULT_CONFIG).content;
    const bare = generateView(productLanding(), { ...DEFAULT_CONFIG, viewHeading: 'none' }).content;
    expect(bare).not.toContain('<h1');
    expect(bare).toBe(titled.replace(heading, ''));
  });

  it('viewHeadings sets the heading of the views it names and leaves the others on viewHeading', () => {
    const shop = ViewMetadataSchema.parse({ name: 'Shop', route: '/shop', title: 'Shop' });
    const config = { ...DEFAULT_CONFIG, viewHeadings: { ProductLanding: 'none' as const } };
    expect(generateView(productLanding(), config).content).not.toContain('<h1');
    expect(generateView(shop, config).content).toContain('<h1 class="text-2xl font-bold font-exeris mb-6">Shop</h1>');

    const bareRun = { ...DEFAULT_CONFIG, viewHeading: 'none' as const, viewHeadings: { Shop: 'title' as const } };
    expect(generateView(productLanding(), bareRun).content).not.toContain('<h1');
    expect(generateView(shop, bareRun).content).toContain('<h1 class="text-2xl font-bold font-exeris mb-6">Shop</h1>');
  });

  it('a view named like an Object.prototype member takes viewHeading', () => {
    const view = ViewMetadataSchema.parse({ name: 'constructor', route: '/c', title: 'C' });
    const config = { ...DEFAULT_CONFIG, viewHeading: 'none' as const, viewHeadings: {} };
    expect(generateView(view, config).content).not.toContain('<h1');
  });

  it("'none' keeps the route title, which sets the document title", () => {
    const route = generateViewRoute(productLanding(), { ...DEFAULT_CONFIG, viewHeading: 'none' });
    expect(route.content).toContain("title: 'Products',");
    expect(route.content).toBe(generateViewRoute(productLanding(), DEFAULT_CONFIG).content);
  });
});

describe('generateView — an ENTITY binding to an entity with restApi = false', () => {
  const internal = DomainMetadataSchema.parse({
    packageName: 'com.shop',
    entityName: 'Product',
    restApi: false,
    fields: [{ name: 'id', type: 'java.util.UUID' }, { name: 'name', type: 'String' }],
  });

  it('fails generation naming the view, the block and the entity', () => {
    expect(() => generateView(productLanding(), DEFAULT_CONFIG, [internal])).toThrow(ViewGenerationError);
    expect(() => generateView(productLanding(), DEFAULT_CONFIG, [internal])).toThrow(
      /^view 'ProductLanding': the CARD block at .* binds ENTITY 'Product', which declares @ExerisDomain\(restApi = false\) and has no generated store\. Remove the binding, or set restApi = true on Product\.$/,
    );
  });

  it('emits the page when the entity serves HTTP', () => {
    const served = DomainMetadataSchema.parse({ ...internal, restApi: true });
    expect(generateView(productLanding(), DEFAULT_CONFIG, [served]).content).toContain('ProductStore');
  });
});
