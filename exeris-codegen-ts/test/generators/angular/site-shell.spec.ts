/**
 * The site shell (ADR-111 obligations 1, 2 and 6 to 9).
 *
 * Pinned: only a PAGE view is routed, prerendered and listed in the sitemap; a SECTION view of a
 * layout is rendered in that layout's header, nav, aside or footer slot; a page declaring a layout
 * renders in the layout's `<main>`; a page declaring none renders in `AppShellComponent`, or with the
 * scaffold off in `ViewMainComponent`; the composed shell and page templates hold one `<main>` in
 * every shape; an invalid SECTION fails generation naming the views.
 */

import { describe, expect, it } from 'vitest';
import { buildGeneratedFiles, type OutputFile } from '../../../src/orchestrator.js';
import { DEFAULT_CONFIG, type GeneratorConfig } from '../../../src/config.js';
import { DomainMetadataSchema, ViewMetadataSchema, type ViewMetadata } from '../../../src/models/domain-model.js';
import { ViewGenerationError, generateView } from '../../../src/generators/angular/view-gen.js';
import { prerenderedViewPaths } from '../../../src/generators/angular/app-structure-gen.js';

const cfg = (overrides: Partial<GeneratorConfig> = {}): GeneratorConfig => ({ ...DEFAULT_CONFIG, ...overrides });

const nav = (label: string) => ({
  type: 'NAV',
  binding: { source: 'NONE' },
  props: JSON.stringify({ label, links: [{ label: 'Home', href: '/home' }] }),
});
const hero = (title: string) => ({ type: 'HERO', binding: { source: 'STATIC' }, props: JSON.stringify({ title }) });
const page = (name: string, extra: Record<string, unknown> = {}): ViewMetadata =>
  ViewMetadataSchema.parse({ name, regions: [{ components: [hero(name)] }], ...extra });
const section = (name: string, slot: string | undefined, layout: string | null = 'Site'): ViewMetadata =>
  ViewMetadataSchema.parse({ name, kind: 'SECTION', ...(layout === null ? {} : { layout }), regions: [{ slot, components: [nav(name)] }] });

const home = page('Home', { layout: 'Site' });
const about = page('About', { route: 'about-us', layout: 'Site' });
const pricing = page('Pricing');
const notFound = page('Missing', { route: '404', title: 'Not found' });
const header = section('SiteHeader', 'header');
const menu = section('SiteNav', 'nav');
const footer = section('SiteFooter', 'footer');
const views = [home, about, pricing, notFound, header, menu, footer];

const order = DomainMetadataSchema.parse({
  entityName: 'Order',
  packageName: 'com.shop',
  fields: [{ name: 'id', type: 'java.util.UUID' }, { name: 'name', type: 'String' }],
});

const text = (files: OutputFile[], path: string): string => {
  const file = files.find((f) => f.path === path);
  if (!file) throw new Error(`not emitted: ${path}`);
  return file.content;
};
const paths = (files: OutputFile[]): string[] => files.map((f) => f.path);
const LAYOUT = 'src/app/layouts/site.layout.ts';

/** Every `<main` in the template literals of the shell and page components of a generated tree. */
const mainsIn = (files: OutputFile[], pick: (path: string) => boolean): number =>
  files
    .filter((f) => pick(f.path))
    .reduce((n, f) => n + [...f.content.matchAll(/<main/g)].length, 0);

describe('only a PAGE view is routed', () => {
  const files = buildGeneratedFiles([], [], cfg(), views);

  it('writes a route file for each PAGE view and none for a SECTION view', () => {
    expect(paths(files).filter((p) => p.endsWith('.route.ts')).sort()).toEqual([
      'src/app/pages/about.route.ts',
      'src/app/pages/home.route.ts',
      'src/app/pages/missing.route.ts',
      'src/app/pages/pricing.route.ts',
    ]);
    expect(paths(files)).toContain('src/app/pages/site-header.component.ts');
    expect(paths(files)).toContain('src/app/pages/site-footer.component.ts');
  });

  it('names no SECTION view in the routes', () => {
    const routes = text(files, 'src/app/app.routes.generated.ts');
    for (const name of ['site-header', 'site-nav', 'site-footer', 'siteHeader', 'siteFooter']) {
      expect(routes).not.toContain(name);
    }
  });

  it('prerenders no SECTION view and lists none in the sitemap', () => {
    expect([...prerenderedViewPaths(views)].sort()).toEqual(['404', 'about-us', 'home', 'pricing']);
    expect(prerenderedViewPaths(views)).not.toContain('site-footer');
    const ssg = buildGeneratedFiles([], [], cfg({ render: 'ssg', sitemap: true, siteUrl: 'https://example.com' }), views);
    const generated = text(ssg, 'src/app/app.routes.server.generated.ts');
    expect(generated).not.toMatch(/site-(header|nav|footer)/);
    expect(text(ssg, 'src/sitemap.xml')).not.toMatch(/site-(header|nav|footer)/);
  });

  it('gives a SECTION view of no layout a component and no placement', () => {
    const lone = section('Lone', 'footer', null);
    const out = buildGeneratedFiles([], [], cfg(), [home, lone]);
    expect(paths(out)).toContain('src/app/pages/lone.component.ts');
    expect(paths(out).some((p) => p.startsWith('src/app/layouts/'))).toBe(true);
    expect(text(out, LAYOUT)).not.toContain('app-lone-page');
  });
});

describe('a layout', () => {
  const files = buildGeneratedFiles([], [], cfg(), views);

  it('places each SECTION in its slot around the one <main>', () => {
    const layout = text(files, LAYOUT);
    const at = (s: string): number => layout.indexOf(s);
    expect(layout).toContain("import { SiteHeaderPageComponent } from '../pages/site-header.component';");
    expect(layout).toContain('export class SiteLayout {}');
    expect(layout).toContain('<header><app-site-header-page /></header>');
    expect(layout).toContain('<div class="exeris-layout-nav"><app-site-nav-page /></div>');
    expect(layout).toContain('<footer><app-site-footer-page /></footer>');
    expect(layout).toContain('<main><router-outlet /></main>');
    expect(at('<header>')).toBeLessThan(at('exeris-layout-nav'));
    expect(at('exeris-layout-nav')).toBeLessThan(at('<main>'));
    expect(at('<main>')).toBeLessThan(at('<footer>'));
  });

  it('is an empty-path parent of the PAGE views declaring it, before the shell parent', () => {
    const routes = text(files, 'src/app/app.routes.generated.ts');
    expect(routes).toContain("import { SiteLayout } from './layouts/site.layout';");
    expect(routes).toContain(`export const generatedRoutes: Routes = [
  {
    path: '',
    component: SiteLayout,
    children: [
      ...aboutRoutes,
      ...homeRoutes,
    ],
  },
  {
    path: '',
    component: AppShellComponent,
    children: [`);
    const shell = routes.slice(routes.indexOf('component: AppShellComponent'));
    expect(shell).toContain('...pricingRoutes,');
    expect(shell).not.toContain('...homeRoutes,');
  });

  it('is left out of the shell navigation, which lists the other PAGE views', () => {
    const shell = text(files, 'src/app/shell/app-shell.component.ts');
    expect(shell).toContain('routerLink="/pricing"');
    expect(shell).not.toContain('routerLink="/home"');
    expect(shell).not.toContain('routerLink="/about-us"');
  });

  it('routes ** inside the layout of the not-found view', () => {
    const withLayout = [...views.filter((v) => v.name !== 'Missing'), page('Missing', { route: '404', layout: 'Site' })];
    const routes = text(buildGeneratedFiles([], [], cfg(), withLayout), 'src/app/app.routes.generated.ts');
    expect(routes).toContain(`export const notFoundRoutes: Routes = [
  {
    path: '',
    component: SiteLayout,
    children: [
      {
        path: '**',`);
  });

  it('gives a SECTION view no title heading', () => {
    expect(generateView(header, cfg()).content).not.toContain('<h1');
    expect(generateView(home, cfg()).content).toContain('<h1');
  });

  it('is byte-identical on a second run and whatever order the views arrive in', () => {
    const again = buildGeneratedFiles([], [], cfg(), [...views].reverse());
    expect(again.map((f) => f.path).sort()).toEqual(paths(files).sort());
    expect(text(again, LAYOUT)).toBe(text(files, LAYOUT));
    expect(text(again, 'src/app/app.routes.generated.ts')).toBe(text(files, 'src/app/app.routes.generated.ts'));
  });
});

describe('an invalid SECTION view fails generation', () => {
  it('names both views when two fill one slot', () => {
    const second = section('OtherFooter', 'footer');
    expect(() => buildGeneratedFiles([], [], cfg(), [home, footer, second])).toThrow(ViewGenerationError);
    expect(() => buildGeneratedFiles([], [], cfg(), [home, footer, second])).toThrow(/OtherFooter and SiteFooter .*"footer"/);
  });

  it('names the view when the slot is outside header, nav, aside and footer', () => {
    expect(() => buildGeneratedFiles([], [], cfg(), [home, section('Side', 'sidebar')])).toThrow(/Side .*"sidebar"/);
    expect(() => buildGeneratedFiles([], [], cfg(), [home, section('Bare', undefined)])).toThrow(/Bare .*not set/);
  });

  it('names the view when it declares more than one region', () => {
    const two = ViewMetadataSchema.parse({
      name: 'Two',
      kind: 'SECTION',
      layout: 'Site',
      regions: [{ slot: 'header', components: [nav('a')] }, { slot: 'footer', components: [nav('b')] }],
    });
    expect(() => buildGeneratedFiles([], [], cfg(), [home, two])).toThrow(/Two .*2 regions/);
  });
});

describe('two layouts', () => {
  const inLayout = (name: string): ViewMetadata => page(`In${name.replace(/\W/g, '')}`, { layout: name });

  it('that share a file name but not a class name collide on the file and are named in sorted order', () => {
    expect(() => buildGeneratedFiles([], [], cfg(), [inLayout('Site'), inLayout('SITE')])).toThrow(
      /Layouts "SITE" and "Site" both emit the file layouts\/site\.layout\.ts/,
    );
  });

  it('that differ in file name but share a class name collide on the class', () => {
    expect(() => buildGeneratedFiles([], [], cfg(), [inLayout('my_site'), inLayout('MySite')])).toThrow(
      /Layouts "MySite" and "my_site" both emit the class MySiteLayout/,
    );
  });

  it('with distinct file and class names are both emitted', () => {
    const files = buildGeneratedFiles([], [], cfg(), [inLayout('Shop'), inLayout('Blog')]);
    expect(paths(files)).toEqual(expect.arrayContaining(['src/app/layouts/shop.layout.ts', 'src/app/layouts/blog.layout.ts']));
  });
});

describe('the document has one <main>', () => {
  const isShellOrPage = (p: string): boolean =>
    /(^|\/)(layouts\/[^/]+\.layout|shell\/app-shell\.component|view-main\.component|pages\/[^/]+\.component)\.ts$/.test(p);

  it('in the page components, which root in a <div>', () => {
    const files = buildGeneratedFiles([order], [], cfg(), views);
    expect(mainsIn(files, (p) => p.startsWith('src/app/pages/'))).toBe(0);
    expect(text(files, 'src/app/pages/home.component.ts')).toContain('<div class="exeris-page" data-view="Home">');
  });

  it('with the scaffold on and an entity: one in each shell a page can render in', () => {
    const files = buildGeneratedFiles([order], [], cfg(), views);
    expect(mainsIn(files, (p) => p === LAYOUT)).toBe(1);
    expect(mainsIn(files, (p) => p === 'src/app/shell/app-shell.component.ts')).toBe(1);
    expect(mainsIn(files, isShellOrPage)).toBe(2);
  });

  it('with the scaffold on and views only', () => {
    const files = buildGeneratedFiles([], [], cfg(), views);
    expect(mainsIn(files, isShellOrPage)).toBe(2);
  });

  it('with the scaffold on and only layout-less pages: the app shell holds it', () => {
    const files = buildGeneratedFiles([], [], cfg(), [pricing]);
    expect(mainsIn(files, isShellOrPage)).toBe(1);
  });

  it('with the scaffold off: ViewMainComponent and each layout hold one', () => {
    const files = buildGeneratedFiles([], [], cfg({ scaffold: false }), views);
    expect(paths(files)).toContain('view-main.component.ts');
    expect(text(files, 'view-main.component.ts')).toContain('template: `<main><router-outlet /></main>`');
    expect(mainsIn(files, (p) => p === 'view-main.component.ts')).toBe(1);
    expect(mainsIn(files, (p) => p === 'layouts/site.layout.ts')).toBe(1);
    expect(mainsIn(files, isShellOrPage)).toBe(2);
  });

  it('with the scaffold off: pages in a layout, and the not-found view inside its parent', () => {
    const files = buildGeneratedFiles([], [], cfg({ scaffold: false }), views);
    const routes = text(files, 'view.routes.ts');
    expect(routes).toContain("import { SiteLayout } from './layouts/site.layout';");
    expect(routes).toContain("import { ViewMainComponent } from './view-main.component';");
    expect(routes).toContain(`export const viewRoutes: Routes = [
  {
    path: '',
    component: SiteLayout,
    children: [
      ...aboutRoutes,
      ...homeRoutes,
    ],
  },
  {
    path: '',
    component: ViewMainComponent,
    children: [
      ...missingRoutes,
      ...pricingRoutes,
    ],
  },
];`);
    expect(routes).toContain(`export const notFoundRoutes: Routes = [
  {
    path: '',
    component: ViewMainComponent,
    children: [
      {
        path: '**',`);
    expect(routes).not.toMatch(/site-(header|nav|footer)/);
  });

  it('with the scaffold off and every page in a layout: no ViewMainComponent', () => {
    const files = buildGeneratedFiles([], [], cfg({ scaffold: false }), [home, about, header]);
    expect(paths(files)).not.toContain('view-main.component.ts');
    expect(text(files, 'view.routes.ts')).not.toContain('component: ViewMainComponent');
  });
});
