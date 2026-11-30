/**
 * The not-found page (ADR-111 obligations 9 and 10).
 *
 * Pinned: the PAGE view routed at `404` is the not-found view and two of them fail generation;
 * with the scaffold on and no such view the default page is an owned file routed at `404` and as
 * `**` inside the shell; the not-found view is left out of the navigation and of the landing
 * redirect; with the scaffold off `notFoundRoutes` routes `**` to the view, or is empty; under
 * `render: 'ssg'` `404` is prerendered and `exeris-postbuild.mjs` writes `404.html`.
 */

import { describe, expect, it } from 'vitest';
import { buildGeneratedFiles, SEED_PATHS, type OutputFile } from '../../../src/orchestrator.js';
import { DEFAULT_CONFIG, type GeneratorConfig } from '../../../src/config.js';
import { ViewMetadataSchema, type ViewMetadata } from '../../../src/models/domain-model.js';
import { ViewGenerationError } from '../../../src/generators/angular/view-gen.js';

const cfg = (overrides: Partial<GeneratorConfig> = {}): GeneratorConfig => ({ ...DEFAULT_CONFIG, ...overrides });

const authored = (title: string) => [
  { components: [{ type: 'HERO', binding: { source: 'STATIC' }, props: JSON.stringify({ title }) }] },
];
const view = (overrides: Record<string, unknown> & { name: string }): ViewMetadata =>
  ViewMetadataSchema.parse({ regions: authored(overrides.name), ...overrides });

const home = view({ name: 'Home', title: 'Welcome' });
const missing = view({ name: 'Missing', route: '/404', title: 'Not found' });

const text = (files: OutputFile[], path: string): string => {
  const file = files.find((f) => f.path === path);
  if (!file) throw new Error(`not emitted: ${path}`);
  return file.content;
};
const has = (files: OutputFile[], path: string): boolean => files.some((f) => f.path === path);

const ROUTES = 'src/app/app.routes.generated.ts';
const DEFAULT_PAGE = 'src/app/shell/not-found.component.ts';

describe('the not-found view', () => {
  it('fails generation when two PAGE views are routed at 404, naming both', () => {
    const second = view({ name: 'Gone', route: '404' });
    expect(() => buildGeneratedFiles([], [], cfg(), [home, missing, second])).toThrow(ViewGenerationError);
    expect(() => buildGeneratedFiles([], [], cfg(), [home, missing, second])).toThrow(/Gone, Missing .*"404"/);
    expect(() => buildGeneratedFiles([], [], cfg({ scaffold: false }), [missing, second])).toThrow(ViewGenerationError);
  });

  it('is not claimed by a SECTION routed at 404', () => {
    const section = view({ name: 'Banner', kind: 'SECTION', route: '404' });
    expect(() => buildGeneratedFiles([], [], cfg(), [home, missing, section])).not.toThrow();
  });
});

describe('the scaffold on, with a not-found view', () => {
  const files = buildGeneratedFiles([], [], cfg(), [home, missing]);

  it('routes ** to the view inside the shell and writes no default page', () => {
    expect(has(files, DEFAULT_PAGE)).toBe(false);
    expect(text(files, ROUTES)).toContain(`export const notFoundRoutes: Routes = [
  {
    path: '',
    component: AppShellComponent,
    children: [
      {
        path: '**',
        loadComponent: () => import('./pages/missing.component').then((m) => m.MissingPageComponent),
        title: 'Not found',
        data: { view: 'Missing' },
      },
    ],
  },
];`);
  });

  it('leaves the view out of the navigation and the landing redirect', () => {
    expect(text(files, 'src/app/shell/app-shell.component.ts')).not.toContain('Not found');
    expect(text(files, 'src/app/app.routes.ts')).toContain("redirectTo: 'home'");
  });

  it('still routes the view at 404 with the other pages', () => {
    expect(text(files, ROUTES)).toContain('...missingRoutes,');
  });
});

describe('the scaffold on, with no not-found view', () => {
  const files = buildGeneratedFiles([], [], cfg(), [home]);

  it('writes the default page as an owned file', () => {
    expect(files.find((f) => f.path === DEFAULT_PAGE)?.overwritable).toBe(true);
    expect(SEED_PATHS.has(DEFAULT_PAGE)).toBe(false);
    expect(text(files, DEFAULT_PAGE)).toContain('export class NotFoundComponent {}');
    expect(text(files, DEFAULT_PAGE)).toContain('Page not found</h2>');
  });

  it('routes it at 404 and as ** inside the shell', () => {
    const lazy = "loadComponent: () => import('./shell/not-found.component').then((m) => m.NotFoundComponent),";
    expect(text(files, ROUTES)).toContain(`export const notFoundRoutes: Routes = [
  {
    path: '',
    component: AppShellComponent,
    children: [
      {
        path: '404',
        ${lazy}
        title: 'Page not found',
      },
      {
        path: '**',
        ${lazy}
        title: 'Page not found',
      },
    ],
  },
];`);
  });

  it('is byte-identical on a second run', () => {
    expect(buildGeneratedFiles([], [], cfg(), [home])).toEqual(files);
  });
});

describe('the scaffold off', () => {
  it('routes ** to the not-found view in viewRoutes.ts', () => {
    const files = buildGeneratedFiles([], [], cfg({ scaffold: false }), [home, missing]);
    expect(has(files, 'shell/not-found.component.ts')).toBe(false);
    expect(text(files, 'view.routes.ts')).toContain(`export const notFoundRoutes: Routes = [
  {
    path: '',
    component: ViewMainComponent,
    children: [
      {
        path: '**',
        loadComponent: () => import('./pages/missing.component').then((m) => m.MissingPageComponent),
        title: 'Not found',
        data: { view: 'Missing' },
      },
    ],
  },
];`);
  });

  it('exports an empty notFoundRoutes with no not-found view, and writes no default page', () => {
    const files = buildGeneratedFiles([], [], cfg({ scaffold: false }), [home]);
    expect(text(files, 'view.routes.ts')).toContain('export const notFoundRoutes: Routes = [\n];');
    expect(files.some((f) => f.path.endsWith('not-found.component.ts'))).toBe(false);
  });
});

describe("render: 'ssg'", () => {
  const ssg = cfg({ render: 'ssg' });

  it('prerenders 404 for the default page and for a not-found view, once', () => {
    const withDefault = text(buildGeneratedFiles([], [], ssg, [home]), 'src/app/app.routes.server.generated.ts');
    expect(withDefault.match(/path: '404'/g)).toHaveLength(1);
    const withView = text(buildGeneratedFiles([], [], ssg, [home, missing]), 'src/app/app.routes.server.generated.ts');
    expect(withView.match(/path: '404'/g)).toHaveLength(1);
  });

  it('writes the owned post-build script, which copies <browser>/404/index.html to <browser>/404.html', () => {
    const files = buildGeneratedFiles([], [], ssg, [home]);
    expect(files.find((f) => f.path === 'exeris-postbuild.mjs')?.overwritable).toBe(true);
    expect(SEED_PATHS.has('exeris-postbuild.mjs')).toBe(false);
    const script = text(files, 'exeris-postbuild.mjs');
    expect(script).toContain("readFileSync('angular.json', 'utf-8')");
    expect(script).toContain("join(root, '404', 'index.html')");
    expect(script).toContain("join(root, '404.html')");
    expect(script).not.toMatch(/^import .* from '(?!node:)/m);
  });

  it('runs the post-build script after ng build, and only under ssg', () => {
    expect(text(buildGeneratedFiles([], [], ssg, [home]), 'package.json')).toContain(
      '"build": "ng build && node exeris-postbuild.mjs",',
    );
    const csr = buildGeneratedFiles([], [], cfg(), [home]);
    expect(text(csr, 'package.json')).toContain('"build": "ng build",');
    expect(has(csr, 'exeris-postbuild.mjs')).toBe(false);
  });

  it('writes no post-build script with the scaffold off', () => {
    expect(has(buildGeneratedFiles([], [], cfg({ ...ssg, scaffold: false }), [home]), 'exeris-postbuild.mjs')).toBe(false);
  });
});

describe('a view named like an exported route const', () => {
  it('is imported under a name the routes module does not export itself', () => {
    const named = view({ name: 'NotFound', route: '404' });
    const scaffolded = buildGeneratedFiles([], [], cfg(), [home, named]);
    expect(text(scaffolded, ROUTES)).toContain("import { notFoundPageRoutes } from './pages/not-found.route';");
    expect(text(scaffolded, ROUTES)).toContain('...notFoundPageRoutes,');
    expect(text(scaffolded, 'src/app/pages/not-found.route.ts')).toContain('export const notFoundPageRoutes: Routes = [');
    const bare = buildGeneratedFiles([], [], cfg({ scaffold: false }), [home, named]);
    expect(text(bare, 'view.routes.ts')).toContain('...notFoundPageRoutes,');
  });
});
