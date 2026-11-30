/**
 * The site shell of the `@View` emitter (ADR-111, obligations 2, 6 and 7).
 *
 * A layout is a distinct non-null `@View.layout` value among PAGE and SECTION views. Its component is
 * written to `layouts/<kebab>.layout.ts`, holds the document's `<main>` and the router outlet its PAGE
 * views render in, and places each SECTION view that declares the layout in the `header`, `nav`,
 * `aside` or `footer` slot the section's one region names. With the scaffold off, `ViewMainComponent`
 * holds the `<main>` of the PAGE views that declare no layout.
 */

import type { ViewMetadata } from '../../models/domain-model.js';
import { DslMapper } from '../../models/dsl-mapper.js';
import type { OutputFile } from '../../orchestrator.js';
import { fileHeaderLines } from '../file-header.js';
import { isPageView, viewComponentClassName, ViewGenerationError } from './view-gen.js';

/** The shell slots a SECTION view can fill, in the order the layout template places them. */
export const LAYOUT_SLOTS = ['header', 'nav', 'aside', 'footer'] as const;
export type LayoutSlot = (typeof LAYOUT_SLOTS)[number];

/** Path of the component that holds `<main>` for layout-less pages with the scaffold off. */
export const VIEW_MAIN_PATH = 'view-main.component.ts';

/** The exported name of that component. */
export const VIEW_MAIN_CLASS = 'ViewMainComponent';

function byCodeUnit(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

/** The layout a view declares, or undefined when it declares none (a blank value is none). */
export function layoutOf(view: ViewMetadata): string | undefined {
  const layout = view.layout?.trim();
  return layout ? layout : undefined;
}

/** The exported class of a layout's component. */
export function layoutClassName(layout: string): string {
  return `${DslMapper.toTypeName(layout)}Layout`;
}

/** The path of a layout's component file, relative to the directory that holds `pages/`. */
export function layoutFilePath(layout: string): string {
  return `layouts/${DslMapper.toKebabCase(layout)}.layout.ts`;
}

/** The import specifier of a layout's component, relative to the directory that holds `pages/`. */
export function layoutImportPath(layout: string): string {
  return `./${layoutFilePath(layout).replace(/\.ts$/, '')}`;
}

/** Every distinct layout of the PAGE and SECTION views, in code-unit order. */
export function layoutNames(views: readonly ViewMetadata[]): string[] {
  const names = new Set<string>();
  for (const view of views) {
    const layout = layoutOf(view);
    if (layout !== undefined && (isPageView(view) || isSectionView(view))) names.add(layout);
  }
  return [...names].sort(byCodeUnit);
}

function isSectionView(view: ViewMetadata): boolean {
  return view.kind === 'SECTION';
}

/** The PAGE views that render in a layout's outlet, in the order given. */
export function layoutPages(views: readonly ViewMetadata[], layout: string): ViewMetadata[] {
  return views.filter((v) => isPageView(v) && layoutOf(v) === layout);
}

/** The PAGE views that declare no layout, in the order given. */
export function pagesWithoutLayout(views: readonly ViewMetadata[]): ViewMetadata[] {
  return views.filter((v) => isPageView(v) && layoutOf(v) === undefined);
}

interface PlacedSection {
  readonly view: ViewMetadata;
  readonly slot: LayoutSlot;
}

/**
 * The SECTION views of a layout, each with the slot it fills. A SECTION view has one region, and its
 * slot is one of {@link LAYOUT_SLOTS}; two sections for one slot, a slot outside the four, or any other
 * number of regions fail with an error naming the views.
 */
function layoutSections(views: readonly ViewMetadata[], layout: string): PlacedSection[] {
  const placed: PlacedSection[] = [];
  const bySlot = new Map<string, ViewMetadata>();
  const sections = views.filter((v) => isSectionView(v) && layoutOf(v) === layout);
  for (const view of [...sections].sort((a, b) => byCodeUnit(a.name, b.name))) {
    if (view.regions.length !== 1) {
      throw new ViewGenerationError(
        `View ${view.name} is a SECTION of layout "${layout}" and declares ${view.regions.length} regions. ` +
          `A SECTION view fills one shell slot: declare exactly one region whose slot is one of ${LAYOUT_SLOTS.join(', ')}.`,
      );
    }
    const slot = view.regions[0].slot;
    if (slot === undefined || !(LAYOUT_SLOTS as readonly string[]).includes(slot)) {
      throw new ViewGenerationError(
        `View ${view.name} is a SECTION of layout "${layout}" whose region slot is ${slot === undefined ? 'not set' : `"${slot}"`}. ` +
          `The slot of a SECTION view is one of ${LAYOUT_SLOTS.join(', ')}.`,
      );
    }
    const taken = bySlot.get(slot);
    if (taken !== undefined) {
      throw new ViewGenerationError(
        `Views ${taken.name} and ${view.name} are both SECTION views of layout "${layout}" for the slot "${slot}". ` +
          `A slot holds one SECTION view: put both views' blocks in one view.`,
      );
    }
    bySlot.set(slot, view);
    placed.push({ view, slot: slot as LayoutSlot });
  }
  return placed;
}

/** Two layouts that share a component file or a component class would overwrite or shadow each other. */
function assertDistinctLayoutFiles(layouts: readonly string[]): void {
  const checks: ReadonlyArray<readonly [string, (layout: string) => string]> = [
    ['file', layoutFilePath],
    ['class', layoutClassName],
  ];
  for (const [what, keyOf] of checks) {
    const seen = new Map<string, string>();
    for (const layout of layouts) {
      const key = keyOf(layout);
      const other = seen.get(key);
      if (other !== undefined) {
        const [first, second] = [other, layout].sort(byCodeUnit);
        throw new ViewGenerationError(
          `Layouts "${first}" and "${second}" both emit the ${what} ${key}. Give one of them another name.`,
        );
      }
      seen.set(key, layout);
    }
  }
}

const SLOT_ELEMENT: Readonly<Record<LayoutSlot, readonly [string, string]>> = {
  header: ['<header>', '</header>'],
  nav: ['<div class="exeris-layout-nav">', '</div>'],
  aside: ['<aside>', '</aside>'],
  footer: ['<footer>', '</footer>'],
};

function generateLayout(layout: string, views: readonly ViewMetadata[]): OutputFile {
  const sections = layoutSections(views, layout);
  const bySlot = (slot: LayoutSlot): PlacedSection | undefined => sections.find((s) => s.slot === slot);
  const placement = (slot: LayoutSlot): string[] => {
    const section = bySlot(slot);
    if (section === undefined) return [];
    const [open, close] = SLOT_ELEMENT[slot];
    return [`      ${open}<${selectorOf(section.view)} />${close}`];
  };
  const imported = [...sections]
    .sort((a, b) => byCodeUnit(viewComponentClassName(a.view), viewComponentClassName(b.view)))
    .map((s) => s.view);

  const lines: string[] = [
    ...fileHeaderLines({
      title: `${layout} layout (presentation IR → Angular 22).`,
      notes: [
        'The shell of the PAGE views that declare this layout: its SECTION views in their slots and the',
        'document\'s only main element, which holds the router outlet.',
      ],
      adr: 'ADR-111',
      doNotEdit: 'on-provenance',
    }),
    '',
    "import { ChangeDetectionStrategy, Component } from '@angular/core';",
    "import { RouterOutlet } from '@angular/router';",
    ...imported.map(
      (v) => `import { ${viewComponentClassName(v)} } from '../pages/${DslMapper.toKebabCase(v.name)}.component';`,
    ),
    '',
    '@Component({',
    `  selector: 'app-${DslMapper.toKebabCase(layout)}-layout',`,
    '  standalone: true,',
    '  changeDetection: ChangeDetectionStrategy.OnPush,',
    `  imports: [RouterOutlet${imported.map((v) => `, ${viewComponentClassName(v)}`).join('')}],`,
    '  template: `',
    '    <div class="exeris-layout">',
    ...placement('header'),
    ...placement('nav'),
    ...placement('aside'),
    '      <main><router-outlet /></main>',
    ...placement('footer'),
    '    </div>',
    '  `,',
    '})',
    `export class ${layoutClassName(layout)} {}`,
    '',
  ];
  return { path: layoutFilePath(layout), content: lines.join('\n') };
}

function selectorOf(view: ViewMetadata): string {
  return `app-${DslMapper.toKebabCase(view.name)}-page`;
}

/** One component per layout of `views`, at `layouts/<kebab>.layout.ts`. Throws on an invalid SECTION. */
export function generateLayouts(views: readonly ViewMetadata[]): OutputFile[] {
  const layouts = layoutNames(views);
  assertDistinctLayoutFiles(layouts);
  return layouts.map((layout) => generateLayout(layout, views));
}

/**
 * The `Routes` elements of the layout parents: per layout with a PAGE view, an empty-path route whose
 * component is the layout and whose children are the layout's PAGE views, spread from their route
 * consts. `views` arrive in the app's route order. Also returns the layout import lines.
 */
export function layoutRouteParents(
  views: readonly ViewMetadata[],
  routeConst: (view: ViewMetadata) => string,
  indent: string,
): { imports: string[]; routes: string[] } {
  const imports: string[] = [];
  const routes: string[] = [];
  for (const layout of layoutNames(views)) {
    const pages = layoutPages(views, layout);
    if (pages.length === 0) continue;
    imports.push(`import { ${layoutClassName(layout)} } from '${layoutImportPath(layout)}';`);
    routes.push(
      `${indent}{`,
      `${indent}  path: '',`,
      `${indent}  component: ${layoutClassName(layout)},`,
      `${indent}  children: [`,
      ...pages.map((v) => `${indent}    ...${routeConst(v)},`),
      `${indent}  ],`,
      `${indent}},`,
    );
  }
  return { imports, routes };
}

/** The component that holds `<main>` for the PAGE views without a layout, with the scaffold off. */
export function generateViewMainComponent(): OutputFile {
  const lines = [
    ...fileHeaderLines({
      title: 'The main element of the @View pages that declare no layout.',
      notes: ['The empty-path parent of those pages in viewRoutes: the document\'s only main element is here.'],
      adr: 'ADR-111',
      doNotEdit: 'on-provenance',
    }),
    '',
    "import { ChangeDetectionStrategy, Component } from '@angular/core';",
    "import { RouterOutlet } from '@angular/router';",
    '',
    '@Component({',
    "  selector: 'app-view-main',",
    '  standalone: true,',
    '  changeDetection: ChangeDetectionStrategy.OnPush,',
    '  imports: [RouterOutlet],',
    '  template: `<main><router-outlet /></main>`,',
    '})',
    `export class ${VIEW_MAIN_CLASS} {}`,
    '',
  ];
  return { path: VIEW_MAIN_PATH, content: lines.join('\n') };
}
