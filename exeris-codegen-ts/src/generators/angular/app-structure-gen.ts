/**
 * Angular App Structure Generator
 * Generates complete Angular application structure including:
 * - app.routes.generated.ts and shell/app-shell.component.ts, owned: rewritten on every run, they
 *   hold every route, navigation entry and server route derived from the metadata
 * - shell/not-found.component.ts, owned: the default not-found page, when no view claims route `404`
 * - app.routes.ts and app.component.ts, seeds that only compose them
 * - app.config.ts
 * - main.ts
 * - package.json
 * - angular.json
 * - tsconfig.json
 * - .postcssrc.json and src/styles.css (Tailwind CSS v4, CSS-first: no tailwind.config.js)
 * - under `render: 'ssg'`: main.server.ts, app.config.server.ts, app.routes.server.generated.ts (owned),
 *   app.routes.server.ts (a seed) and exeris-postbuild.mjs (owned), which writes `404.html`
 */

import type { DomainMetadata, ViewMetadata } from '../../models/domain-model.js';
import { emitsEventSurface, type GeneratorConfig } from '../../config.js';
import { DslMapper } from '../../models/dsl-mapper.js';
import { modelTypeName } from '../../models/model-naming.js';
import {
  viewRoutePath,
  viewRouteConstName,
  viewRouteImportPath,
  isPageView,
  isNotFoundView,
  notFoundView,
  notFoundViewRoute,
  NOT_FOUND_ROUTE_PATH,
  viewReadsEntityData,
} from './view-gen.js';
import { layoutClassName, layoutOf, layoutRouteParents } from './layout-gen.js';
import { testIdSegment, tsSingleQuoted, tsTemplateText } from './ts-literal.js';
import { declaredIconSpan } from './declared-icon.js';
import { sagaMachineName } from './saga-gen.js';
import { hasLiveViewClient } from './stream-client-gen.js';
import { hasActionStreamClients } from './action-stream-client-gen.js';
import { BACKEND_SCAFFOLD_NEEDS, usesMaterialSymbols, type ScaffoldNeeds } from '../../core/scaffold-needs.js';
import { entityViews, hasFormPage, servesHttp } from './entity-views.js';
import { serviceApiPath } from './service-gen.js';
import { AUTH_INTERCEPTOR_NAME, AUTH_INTERCEPTOR_PATH } from './auth-interceptor-gen.js';
import { REQUIRE_ANY_PERMISSION, REQUIRE_AUTHENTICATED, ROUTE_GUARDS_PATH } from './guard-gen.js';
import { requirementFor, type RouteRequirementRow } from '../../core/route-requirements.js';
import { emitsSitemap, generateSitemapFiles } from './sitemap-gen.js';
import { fileHeader, lineHeaderLines } from '../file-header.js';
import {
  gated,
  navScopes,
  renderSidebarLink,
  renderSubmenu,
  type SidebarLink,
} from './sidebar-link.js';

export interface GeneratedFile {
  path: string;
  content: string;
  overwritable?: boolean;
}

// User-supplied appName lands in three emitted contexts; each needs its own
// escaping so a name like `Foo "Bar"` or `A`B` can't break the generated artefact.
/** JSON string value (emits its own surrounding quotes). */
function jsonValue(s: string): string {
  return JSON.stringify(s);
}
/** HTML text content (index.html title). */
function htmlText(s: string): string {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}
/** HTML text that sits inside an emitted TS backtick template (both layers). */
function htmlInTemplate(s: string): string {
  return htmlText(s).replace(/\\/g, '\\\\').replace(/`/g, '\\`').replace(/\$\{/g, '\\${');
}
/**
 * Project slug derived from the app name — the single source of truth for the
 * package.json `name` and the angular.json project key / dist path, so the two
 * never disagree (a CI step locating the artefact by `package.json.name` then
 * always finds `dist/<slug>`).
 */
function frontendSlug(appName: string): string {
  return `${DslMapper.toKebabCase(appName.replace(/\s+/g, '-'))}-frontend`;
}

interface EnumMetadata {
  name: string;
  qualifiedName: string;
}

/**
 * The scaffold's seed files: written when absent and kept once they exist, because the consumer
 * edits them (dependencies, builder options, providers, routes, styles, the page shell, the dev
 * proxy, environments). Each is emitted with `overwritable: false`, and an orphaned one is dropped
 * from the manifest rather than deleted (output/writer.ts).
 *
 * `.postcssrc.json` is a seed too: its content never depends on the metadata, so rewriting it could
 * only undo a PostCSS plugin the consumer added. `favicon.ico` is not: nothing in it is the
 * consumer's to edit. Paths are in the scaffold's layout, as the manifest records them.
 *
 * The three server files of `render: 'ssg'` are seeds for the same reason as `app.routes.ts`: the
 * server routes are where a consumer adds `getPrerenderParams` to prerender a parameterised route.
 * Each of `app.routes.ts`, `app.routes.server.ts` and `app.component.ts` only composes an owned file
 * (`app.routes.generated.ts`, `app.routes.server.generated.ts`, `shell/app-shell.component.ts`),
 * which carries everything derived from the metadata.
 */
export const SCAFFOLD_SEED_PATHS: readonly string[] = [
  'package.json',
  'angular.json',
  'tsconfig.json',
  'tsconfig.app.json',
  'tsconfig.spec.json',
  '.postcssrc.json',
  'proxy.conf.js',
  'src/styles.css',
  'src/index.html',
  'src/main.ts',
  'src/environments/environment.ts',
  'src/environments/environment.development.ts',
  'src/app/app.config.ts',
  'src/app/app.component.ts',
  'src/app/app.routes.ts',
  'src/main.server.ts',
  'src/app/app.config.server.ts',
  'src/app/app.routes.server.ts',
];

/**
 * Paths the scaffold does not emit that an existing app may hold as an owned seed, edited
 * or not. The writer releases a seed the run does not produce and deletes any other owned orphan, so a
 * path stays here for as long as a manifest can own it: dropping one deletes the consumer's file.
 */
export const RETIRED_SCAFFOLD_SEED_PATHS: readonly string[] = ['proxy.conf.json'];

export function generateAppStructure(
  domains: DomainMetadata[],
  enums: EnumMetadata[],
  config: GeneratorConfig,
  // Presentation-IR views (RFC-2026-06-28 §5 route-assembly). Optional + defaults
  // to none so existing 3-arg callers stay valid AND so a zero-view build emits
  // app.routes.ts / app.component.ts byte-identical to before this wiring landed.
  views: ViewMetadata[] = [],
  // What the emitted tree uses (core/scaffold-needs). Defaults to an app with a backend, the
  // scaffold this function emits on its own; the orchestrator passes what it composed.
  needs: ScaffoldNeeds = BACKEND_SCAFFOLD_NEEDS,
  // The standalone sagas of the build: not entities, so they reach the barrel and nothing else.
  standaloneSagas: DomainMetadata[] = []
): GeneratedFile[] {
  const files: GeneratedFile[] = [];
  // Output roots. Project-root files carry no directory prefix: every path is in the
  // canonical relative form the generated-output manifest records.
  const srcRoot = 'src';
  const appRoot = 'src/app';
  const envRoot = 'src/environments';
  // The API environment entries exist only for code that calls the API.
  const api = needs.backend ? resolveApiSettings(config) : null;
  const appName = config.appName;
  const ssg = config.render === 'ssg';

  // Views are sorted deterministically (by effective route path, then name) so the
  // emitted route imports/spreads + nav links are order-stable regardless of the
  // directory-scan order the CLI hands them in. The sort is on a copy — the caller's
  // array is left untouched.
  const sortedViews = sortViews(views);
  const notFound = notFoundView(sortedViews);
  // The shell renders the sidebar's declared icons, which the composed tree does not contain, so
  // its own template counts towards the font the scaffold installs.
  const appShell = generateAppShellComponent(domains, appName, sortedViews);
  const materialSymbols = needs.materialSymbols === true || usesMaterialSymbols(appShell);

  // Config files at the project root
  files.push({ path: 'package.json', content: generatePackageJson(appName, config, { ...needs, materialSymbols }), overwritable: false });
  files.push({ path: 'angular.json', content: generateAngularJson(appName, config, ssg, emitsSitemap(config)), overwritable: false });
  files.push({ path: 'tsconfig.json', content: generateTsConfig(), overwritable: false });
  files.push({ path: 'tsconfig.app.json', content: generateTsConfigApp(config, ssg), overwritable: false });
  // T2 (ADR-058): the spec tsconfig only exists when specs do. It is the counterpart of the Java
  // half's second output root — specs compile under their own config, never the app's.
  if (config.generateTests) {
    files.push({ path: 'tsconfig.spec.json', content: generateTsConfigSpec(), overwritable: false });
  }
  files.push({ path: '.postcssrc.json', content: generatePostcssConfig(), overwritable: false });
  if (needs.backend) {
    files.push({ path: 'proxy.conf.js', content: generateProxyConfig(domains, config), overwritable: false });
  }

  // Static files under src/
  files.push({ path: `${srcRoot}/styles.css`, content: generateStylesCss(needs.typography, materialSymbols), overwritable: false });
  files.push({ path: `${srcRoot}/index.html`, content: generateIndexHtml(appName), overwritable: false });
  files.push({ path: `${srcRoot}/favicon.ico`, content: generateFavicon(), overwritable: true });
  files.push(...generateSitemapFiles(prerenderedViewPaths(sortedViews), config));
  // main.ts under src/
  files.push({ path: `${srcRoot}/main.ts`, content: generateMainTs(), overwritable: false });
  if (ssg) {
    files.push({ path: `${srcRoot}/main.server.ts`, content: generateMainServerTs(), overwritable: false });
  }

  // Environment files under src/environments
  files.push({ path: `${envRoot}/environment.ts`, content: generateEnvironmentFile({ production: true, api }), overwritable: false });
  files.push({ path: `${envRoot}/environment.development.ts`, content: generateEnvironmentFile({ production: false, api }), overwritable: false });

  // App shell under src/app
  files.push({
    path: `${appRoot}/app.config.ts`,
    content: generateAppConfig(needs.backend, ssg, needs.backend && needs.authInterceptor === true),
    overwritable: false,
  });
  if (ssg) {
    files.push({ path: `${appRoot}/app.config.server.ts`, content: generateAppConfigServer(), overwritable: false });
    files.push({ path: `${appRoot}/app.routes.server.generated.ts`, content: generateGeneratedServerRoutes(sortedViews, notFound === undefined), overwritable: true });
    files.push({ path: `${appRoot}/app.routes.server.ts`, content: generateServerRoutes(domains, sortedViews), overwritable: false });
  }
  files.push({ path: `${appRoot}/shell/app-shell.component.ts`, content: appShell, overwritable: true });
  if (notFound === undefined) {
    files.push({ path: `${appRoot}/${NOT_FOUND_COMPONENT_PATH}`, content: generateNotFoundComponent(), overwritable: true });
  }
  if (ssg) {
    files.push({ path: POSTBUILD_PATH, content: generatePostbuildScript(), overwritable: true });
  }
  files.push({ path: `${appRoot}/app.component.ts`, content: generateAppComponent(appName), overwritable: false });
  files.push({
    path: `${appRoot}/app.routes.generated.ts`,
    content: generateGeneratedRoutes(domains, appName, sortedViews, needs.routeRequirements ?? [], notFound),
    overwritable: true,
  });
  files.push({ path: `${appRoot}/app.routes.ts`, content: generateAppRoutes(domains, sortedViews), overwritable: false });
  const barrel = generateAppBarrel(domains, enums, config, standaloneSagas);
  if (barrel) {
    files.push({ ...barrel, path: `${appRoot}/${barrel.path}` });
  }

  // T20: per-entity components/services/types/schemas and enums are emitted by the
  // CLI orchestrator under src/app/ (the real generators), NOT here — this function
  // now emits the scaffold only, so there is exactly one src/app tree and no stub
  // shadowing the real enums/schemas. The app shell above (routes/component/barrel)
  // references those src/app files by their relative paths, which resolve.

  return files;
}

function generateMainTs(): string {
  return `${fileHeader({ title: 'Angular Application Entry Point', doNotEdit: 'omit' })}

import { bootstrapApplication } from '@angular/platform-browser';
import { appConfig } from './app/app.config';
import { AppComponent } from './app/app.component';

bootstrapApplication(AppComponent, appConfig)
  .catch((err) => console.error(err));
`;
}

function generateAppConfig(backend: boolean, ssg: boolean, authInterceptor: boolean): string {
  // provideHttpClient() is wired only when the app has an API (core/scaffold-needs); an app
  // without one has no HttpClient consumer to provide for. The bearer interceptor is registered
  // only when the tree carries it, which is when some route demands identity.
  const httpImport = !backend
    ? ''
    : authInterceptor
      ? `\nimport { provideHttpClient, withInterceptors } from '@angular/common/http';`
      : `\nimport { provideHttpClient } from '@angular/common/http';`;
  const interceptorImport = authInterceptor
    ? `\nimport { ${AUTH_INTERCEPTOR_NAME} } from './${AUTH_INTERCEPTOR_PATH.replace(/\.ts$/, '')}';`
    : '';
  const httpArgs = authInterceptor ? `withInterceptors([${AUTH_INTERCEPTOR_NAME}])` : '';
  const httpProvider = backend
    ? `\n    // v22: fetch is the default HttpClient transport (the old explicit opt-in is now redundant).\n    provideHttpClient(${httpArgs}),`
    : '';
  // A prerendered page is hydrated: the browser takes over the DOM the build wrote instead of
  // rendering it again, and replays the clicks made on it before hydration finished. A route the
  // server routes leave to the client has no such DOM and renders as in a browser-only app.
  const hydrationImport = ssg
    ? `\nimport { provideClientHydration, withEventReplay } from '@angular/platform-browser';`
    : '';
  const hydrationProvider = ssg ? `\n    provideClientHydration(withEventReplay()),` : '';
  return `${fileHeader({
    title: 'Angular Application Configuration',
    notes: ['', 'Uses Angular 22 Zoneless mode with Signals'],
    doNotEdit: 'omit',
    blank: 'spaced',
  })}

import { ApplicationConfig, provideZonelessChangeDetection } from '@angular/core';
import { provideRouter, withComponentInputBinding } from '@angular/router';${httpImport}${hydrationImport}

import { routes } from './app.routes';${interceptorImport}

export const appConfig: ApplicationConfig = {
  providers: [
    // Zoneless mode - no zone.js needed for change detection
    provideZonelessChangeDetection(),
    provideRouter(routes, withComponentInputBinding()),${httpProvider}${hydrationProvider}
    // Row enter/leave animations are native (animate.enter, Angular 22) — a
    // compiler feature, so no @angular/animations package or provider is needed.
  ],
};
`;
}

/**
 * The server entry `angular.json` names as `server`. The build calls its default export once per
 * prerendered route, with the context that route renders in.
 */
function generateMainServerTs(): string {
  return `${fileHeader({ title: 'Angular Server Entry Point (static prerender)', doNotEdit: 'omit' })}

import { BootstrapContext, bootstrapApplication } from '@angular/platform-browser';
import { AppComponent } from './app/app.component';
import { config } from './app/app.config.server';

const bootstrap = (context: BootstrapContext) => bootstrapApplication(AppComponent, config, context);

export default bootstrap;
`;
}

/** The browser configuration, plus server rendering bound to the server routes. */
function generateAppConfigServer(): string {
  return `${fileHeader({ title: 'Angular Server Configuration (static prerender)', doNotEdit: 'omit' })}

import { ApplicationConfig, mergeApplicationConfig } from '@angular/core';
import { provideServerRendering, withRoutes } from '@angular/ssr';

import { appConfig } from './app.config';
import { serverRoutes } from './app.routes.server';

const serverConfig: ApplicationConfig = {
  providers: [provideServerRendering(withRoutes(serverRoutes))],
};

export const config = mergeApplicationConfig(appConfig, serverConfig);
`;
}

/**
 * Whether a route path names one page: no `:param` segment and no wildcard. Only such a path can be
 * prerendered without `getPrerenderParams` listing the values of its parameters.
 */
function isStaticRoutePath(path: string): boolean {
  return path.split('/').every((segment) => !segment.startsWith(':') && !segment.includes('*'));
}

/**
 * The route paths of the `@View` pages a static build prerenders, once each and in the order of
 * `views`: the path of a PAGE view (a SECTION, COMPONENT or FRAGMENT view has no page) that names one
 * page, of a view that reads no entity data. The scaffold's server
 * routes and the pages-only prerender list both take it, so the two cannot select differently.
 */
export function prerenderedViewPaths(views: ViewMetadata[]): string[] {
  const pages = views.filter(isPageView);
  return pages
    .map(viewRoutePath)
    .filter((path, i) => isStaticRoutePath(path) && !viewReadsEntityData(pages[i]))
    .filter((path, i, all) => all.indexOf(path) === i);
}

/**
 * The render mode of every metadata-derived route, for `outputMode: "static"`, where a route is
 * either written to HTML at build time or rendered in the browser. Owned: rewritten on every run,
 * so a view added to the metadata is prerendered without touching the seed that composes this list.
 *
 * A `@View` page is prerendered when its path names one page and it reads no entity data: its
 * content is authored, so the HTML the build writes is the page. A page bound to an entity loads it
 * from the kernel API on init, which no build reaches, so it renders in the browser, as does a
 * parameterised page, whose parameter values the metadata does not list. The entity CRUD routes
 * read the API on every page and are left to the browser by the `**` entry of the seed, which also
 * covers every route the consumer adds; the browser routes are served from the build's
 * `index.csr.html`. Views arrive in the sorted order the app routes use. The `404` route is
 * prerendered whether a view or the default not-found page serves it, because `exeris-postbuild.mjs`
 * copies its HTML to `404.html`.
 */
function generateGeneratedServerRoutes(views: ViewMetadata[], defaultNotFound: boolean): string {
  const paths = prerenderedViewPaths(views);
  // The default not-found page is a component, not a view, so the view paths do not list it.
  if (defaultNotFound && !paths.includes(NOT_FOUND_ROUTE_PATH)) paths.push(NOT_FOUND_ROUTE_PATH);
  const prerendered = paths
    .map((path) => `\n  { path: '${tsSingleQuoted(path)}', renderMode: RenderMode.Prerender },`)
    .join('');
  return `${fileHeader({ title: 'Generated Server Routes (static prerender)', adr: 'ADR-111' })}

import { RenderMode, ServerRoute } from '@angular/ssr';

export const generatedServerRoutes: ServerRoute[] = [${prerendered}${prerendered ? '\n' : ''}];
`;
}

/**
 * The server routes seed: the generated list between the root entry and the `**` entry that leaves
 * every other route to the browser.
 *
 * The `''` redirect, when the app has one, is prerendered: the build writes it as the root
 * `index.html`, a page that sends the browser on to the redirect target, so the site root resolves
 * on a host that serves files only. The entry is part of the seed because the redirect is.
 */
function generateServerRoutes(domains: DomainMetadata[], views: ViewMetadata[]): string {
  const root = defaultRedirectPath(domains, views) !== '' && !prerenderedViewPaths(views).includes('')
    ? "\n  { path: '', renderMode: RenderMode.Prerender },"
    : '';
  return `${fileHeader({ title: 'Server Routes (static prerender)', doNotEdit: 'omit' })}

import { RenderMode, ServerRoute } from '@angular/ssr';

import { generatedServerRoutes } from './app.routes.server.generated';

export const serverRoutes: ServerRoute[] = [${root}
  ...generatedServerRoutes,
  { path: '**', renderMode: RenderMode.Client },
];
`;
}

// Two seams need plurals: display labels (sidebar text, browser-tab title) and URL paths.
// Both take DslMapper.pluralName, the SDK's rule; the display side keeps the original
// casing and the route side kebab-cases it.
function labelPlural(entityName: string): string {
  return DslMapper.pluralName(entityName);
}

/** Delegates to the single authority — see DslMapper.routePlural. */
function routePlural(entityName: string): string {
  return DslMapper.routePlural(entityName);
}

/**
 * Deterministic view ordering for the route-assembly seam: primary key is the
 * effective route path, tiebreak on the view name (locale-independent code-unit
 * comparison, never the OS locale — hard-constraint #3). Returns a new array;
 * the input is not mutated.
 */
export function sortViews(views: ViewMetadata[]): ViewMetadata[] {
  return [...views].sort((a, b) => {
    const pa = viewRoutePath(a);
    const pb = viewRoutePath(b);
    if (pa < pb) return -1;
    if (pa > pb) return 1;
    if (a.name < b.name) return -1;
    if (a.name > b.name) return 1;
    return 0;
  });
}

/** The spacing and size of a sidebar icon, on a link and on a group heading. */
const SIDEBAR_ICON_CLASSES = 'mr-3 text-xl';

/** A built-in sidebar glyph: an emoji, rendered as text. */
function glyphSpan(glyph: string): string {
  return `<span class="${SIDEBAR_ICON_CLASSES}">${glyph}</span>`;
}

interface SidebarItem extends SidebarLink {
  entityName: string;
  order: number;
  group: string;
  groupOrder: number;
  groupIcon: string;
  /** The submenu the entry sits in, within its group; empty for an entry directly under the group. */
  parent: string;
  /** The permission names that admit the entry; empty when every user sees it. */
  scopes: readonly string[];
  expanded: boolean;
}

/** One position of a sidebar section: a link, or a submenu standing in for its children. */
interface SidebarEntry {
  order: number;
  key: string;
  html: string;
  /** The names that admit a user to anything in the entry, or `null` when some part is open to everyone. */
  scopes: readonly string[] | null;
}

function linkEntry(item: SidebarItem): SidebarEntry {
  const link = renderSidebarLink(item);
  const gatedScopes = item.scopes.length > 0 ? item.scopes : null;
  return { order: item.order, key: item.entityName, html: gatedScopes ? gated(gatedScopes, link) : link, scopes: gatedScopes };
}

/** The union of the names that admit a user to a set of entries, or `null` when any entry shows to everyone. */
function admittingScopes(entries: readonly SidebarEntry[]): readonly string[] | null {
  const names = new Set<string>();
  for (const entry of entries) {
    if (entry.scopes === null) return null;
    for (const scope of entry.scopes) names.add(scope);
  }
  return names.size > 0 ? [...names] : null;
}

function sortEntries(entries: SidebarEntry[]): SidebarEntry[] {
  return [...entries].sort((a, b) => {
    if (a.order !== b.order) return a.order - b.order;
    if (a.key < b.key) return -1;
    if (a.key > b.key) return 1;
    return 0;
  });
}

/** The entries of one section: each entry without a parent, and one submenu per parent name. */
function sectionEntries(items: readonly SidebarItem[]): SidebarEntry[] {
  const entries: SidebarEntry[] = items.filter((i) => i.parent === '').map(linkEntry);
  const submenus = new Map<string, SidebarItem[]>();
  for (const item of items) {
    if (item.parent === '') continue;
    const members = submenus.get(item.parent);
    if (members) members.push(item);
    else submenus.set(item.parent, [item]);
  }
  for (const [name, members] of submenus) {
    const children = sortEntries(members.map(linkEntry));
    const scopes = admittingScopes(children);
    const html = renderSubmenu(name, children.map((c) => c.html).join('\n'), members.some((m) => m.expanded));
    entries.push({
      order: Math.min(...members.map((m) => m.order)),
      key: name,
      html: scopes ? gated(scopes, html) : html,
      scopes,
    });
  }
  return sortEntries(entries);
}

/** Whether the sidebar hides an entry behind a permission check, which is what the shell reads `AuthService` for. */
export function sidebarUsesPermissions(domains: readonly DomainMetadata[]): boolean {
  return domains.some(
    (d) => entityViews(d).list && d.navMenu?.hidden !== true && navScopes(d.navMenu?.permissions).length > 0,
  );
}

/** The PAGE views the scaffold's navigation lists: no layout (a layout's navigation is its NAV section) and not the not-found view. */
function inShellNavigation(view: ViewMetadata): boolean {
  return isPageView(view) && !isNotFoundView(view) && layoutOf(view) === undefined;
}

function generateNavItemsHtml(domains: DomainMetadata[], views: ViewMetadata[]): string {
  const hasNavMenu = domains.some((d) => d.navMenu !== undefined && d.navMenu !== null);
  if (!hasNavMenu) {
    const navItems = domains.filter((d) => entityViews(d).list).map((d) => {
      const iconHtml = glyphSpan(getEntityIcon(d.entityName));
      return { path: routePlural(d.entityName), label: labelPlural(d.entityName), iconHtml };
    });

    for (const v of views) {
      if (inShellNavigation(v)) {
        navItems.push({ path: viewRoutePath(v), label: v.title ?? v.name, iconHtml: glyphSpan('🧩') });
      }
    }

    return navItems.map(renderSidebarLink).join('\n');
  }

  const items: SidebarItem[] = [];
  for (const d of domains) {
    if (!entityViews(d).list) continue;
    if (d.navMenu?.hidden === true) continue;
    const nav = d.navMenu;
    const label = tsTemplateText((nav?.label && nav.label.trim()) || labelPlural(d.entityName));
    const declaredIcon = nav?.icon ? nav.icon.trim() : '';
    const iconHtml = declaredIcon
      ? declaredIconSpan(declaredIcon, SIDEBAR_ICON_CLASSES)
      : glyphSpan(getEntityIcon(d.entityName));
    const path = routePlural(d.entityName);
    const order = nav?.order ?? 999;
    const group = nav?.group ? nav.group.trim() : '';
    const groupOrder = nav?.groupOrder ?? 999;
    const groupIcon = nav?.groupIcon ? nav.groupIcon.trim() : '';
    const text = (value: string | undefined): string | undefined => (value && value.trim() !== '' ? value.trim() : undefined);
    items.push({
      entityName: d.entityName,
      path,
      label,
      iconHtml,
      order,
      group,
      groupOrder,
      groupIcon,
      parent: nav?.parent ? nav.parent.trim() : '',
      scopes: navScopes(nav?.permissions),
      expanded: nav?.expanded === true,
      routePath: text(nav?.routePath),
      queryParams: text(nav?.queryParams),
      badge: text(nav?.badge),
      badgeColor: text(nav?.badgeColor),
      tooltip: text(nav?.tooltip),
      openInNewTab: nav?.openInNewTab === true,
      divider: nav?.divider,
    });
  }

  const ungrouped = sectionEntries(items.filter((i) => i.group === ''));
  const pageViews = views.filter(inShellNavigation).map((v) => ({
    path: viewRoutePath(v),
    label: v.title ?? v.name,
    iconHtml: glyphSpan('🧩'),
  }));

  const groupMap = new Map<string, { groupName: string; groupOrder: number; groupIcon: string; items: SidebarItem[] }>();
  for (const item of items) {
    if (item.group === '') continue;
    let g = groupMap.get(item.group);
    if (!g) {
      g = { groupName: item.group, groupOrder: item.groupOrder, groupIcon: item.groupIcon, items: [] };
      groupMap.set(item.group, g);
    } else {
      if (item.groupOrder < g.groupOrder) g.groupOrder = item.groupOrder;
      if (!g.groupIcon && item.groupIcon) g.groupIcon = item.groupIcon;
    }
    g.items.push(item);
  }

  const sortedGroups = [...groupMap.values()].sort((a, b) => {
    if (a.groupOrder !== b.groupOrder) return a.groupOrder - b.groupOrder;
    if (a.groupName < b.groupName) return -1;
    if (a.groupName > b.groupName) return 1;
    return 0;
  });

  const sections: string[] = [];
  const ungroupedLinks = [...ungrouped.map((e) => e.html), ...pageViews.map(renderSidebarLink)];
  if (ungroupedLinks.length > 0) {
    sections.push(ungroupedLinks.join('\n'));
  }

  for (const g of sortedGroups) {
    const iconSpan = g.groupIcon ? declaredIconSpan(g.groupIcon, SIDEBAR_ICON_CLASSES) : '';
    const groupEntries = sectionEntries(g.items);
    const groupItemsHtml = groupEntries.map((e) => e.html).join('\n');
    const groupScopes = admittingScopes(groupEntries);
    const groupHtml = `
            <div data-testid="nav-group-${testIdSegment(g.groupName)}" class="pt-4 first:pt-0">
              <div class="px-2 mb-2 text-xs font-semibold uppercase tracking-wider text-gray-500 dark:text-gray-400 flex items-center">
                ${iconSpan}${tsTemplateText(g.groupName)}
              </div>
${groupItemsHtml}
            </div>`;
    sections.push(groupScopes ? gated(groupScopes, groupHtml) : groupHtml);
  }

  return sections.join('\n');
}

function generateAppShellComponent(domains: DomainMetadata[], appName: string, views: ViewMetadata[] = []): string {
  const navItemsHtml = generateNavItemsHtml(domains, views);
  const usesAuth = sidebarUsesPermissions(domains);

  return `${fileHeader({ title: 'Application Shell Component', adr: 'ADR-111' })}

import { ChangeDetectionStrategy, Component${usesAuth ? ', inject' : ''} } from '@angular/core';
import { RouterOutlet, RouterLink, RouterLinkActive } from '@angular/router';
import { CommonModule } from '@angular/common';${usesAuth ? "\nimport { AuthService } from '../core/auth.service';" : ''}

@Component({
  selector: 'app-shell',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [CommonModule, RouterOutlet, RouterLink, RouterLinkActive],
  template: \`
    <div class="min-h-screen bg-gray-100 dark:bg-gray-900">
      <!-- Header -->
      <header class="bg-white dark:bg-gray-800 shadow-sm">
        <div class="mx-auto max-w-7xl px-4 py-6 sm:px-6 lg:px-8">
          <div class="flex items-center justify-between">
            <h1 class="text-3xl font-bold tracking-tight text-gray-900 dark:text-white">
              🚀 ${htmlInTemplate(appName)}
            </h1>
          </div>
        </div>
      </header>

      <div class="flex">
        <!-- Sidebar -->
        <aside class="w-64 bg-white dark:bg-gray-800 shadow-lg min-h-screen">
          <nav class="mt-5 px-2 space-y-1">
${navItemsHtml}
          </nav>
        </aside>

        <!-- Main Content -->
        <main class="flex-1 p-6">
          <router-outlet />
        </main>
      </div>
    </div>
  \`,
})
export class AppShellComponent {
  title = '${tsSingleQuoted(appName)}';${usesAuth ? '\n  protected readonly auth = inject(AuthService);' : ''}
}
`;
}

/** The root component seed: the outlet the owned routes render into. */
function generateAppComponent(appName: string): string {
  return `${fileHeader({ title: 'Root Application Component', doNotEdit: 'omit' })}

import { ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';

@Component({
  selector: 'app-root',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterOutlet],
  template: \`<router-outlet />\`,
})
export class AppComponent {
  title = '${tsSingleQuoted(appName)}';
}
`;
}

/**
 * Where `''` redirects to. The FIRST PAGE view when any exists (a generated standalone front then
 * lands on a @View page out of the box); otherwise the first entity with a list page, and `''`
 * when neither is present, which means no redirect. Views arrive sorted.
 */
function defaultRedirectPath(domains: DomainMetadata[], views: ViewMetadata[]): string {
  const firstPageView = views.find((v) => isPageView(v) && !isNotFoundView(v));
  if (firstPageView) return viewRoutePath(firstPageView);
  const firstListed = domains.find((d) => entityViews(d).list);
  return firstListed ? routePlural(firstListed.entityName) : '';
}

/**
 * The backend route each entity page calls first, which decides the page's guard: the list loads
 * `GET {base}`, the detail `GET {base}/{id}`, the create form submits `POST {base}` and the edit
 * form saves `PUT {base}/{id}`.
 */
const PAGE_ROUTES = {
  list: ['GET', '{base}'],
  detail: ['GET', '{base}/{id}'],
  create: ['POST', '{base}'],
  edit: ['PUT', '{base}/{id}'],
} as const satisfies Record<string, readonly [RouteRequirementRow['method'], string]>;

/**
 * The `canActivate` property of a page, with its leading newline, or `''` for a page whose route
 * is public or undeclared. The guard names it uses are added to `used`.
 */
function canActivate(
  rows: readonly RouteRequirementRow[],
  entity: string,
  page: keyof typeof PAGE_ROUTES,
  used: Set<string>,
): string {
  const [method, path] = PAGE_ROUTES[page];
  const requirement = requirementFor(rows, entity, method, path);
  if (requirement?.kind === 'authenticated') {
    used.add(REQUIRE_AUTHENTICATED);
    return `,\n    canActivate: [${REQUIRE_AUTHENTICATED}]`;
  }
  if (requirement?.kind === 'anyScope') {
    used.add(REQUIRE_ANY_PERMISSION);
    const names = (requirement.scopes ?? []).map((scope) => `'${tsSingleQuoted(scope)}'`).join(', ');
    return `,\n    canActivate: [${REQUIRE_ANY_PERMISSION}(${names})]`;
  }
  return '';
}

function generateGeneratedRoutes(
  domains: DomainMetadata[],
  appName: string,
  views: ViewMetadata[] = [],
  rows: readonly RouteRequirementRow[] = [],
  notFound: ViewMetadata | undefined = undefined,
): string {
  const routes: string[] = [];
  const guards = new Set<string>();
  for (const domain of domains) {
    const guard = (page: keyof typeof PAGE_ROUTES): string => canActivate(rows, domain.entityName, page, guards);
    const kebab = DslMapper.toKebabCase(domain.entityName);
    const plural = routePlural(domain.entityName);
    // List-page browser-tab title also needs the labelPlural guard
    // — without it, `News` would render as "Newss - <appName>"
    // in the tab + history. The /new and /:id titles use the bare
    // singular and are unaffected.
    const titlePlural = labelPlural(domain.entityName);
    // Route shape is dictated by what the emitted LIST already links to, not by preference:
    // `[item.id]` is labelled "View" and `[item.id, 'edit']` is labelled "Edit" (list-gen.ts).
    // `:id` loads the detail view, `:id/edit` loads the form; this table has no wildcard route.
    // Each route exists only when the entity's @UI keeps the page it loads.
    const pages = entityViews(domain);
    if (pages.list) {
      routes.push(`\n  {\n    path: '${plural}',\n    loadComponent: () => import('./components/${kebab}-list.component')\n      .then(m => m.${domain.entityName}ListComponent),\n    title: '${titlePlural} - ${tsSingleQuoted(appName)}'${guard('list')}\n  },`);
    }
    if (pages.create) {
      routes.push(`\n  {\n    path: '${plural}/new',\n    loadComponent: () => import('./components/${kebab}-form.component')\n      .then(m => m.${domain.entityName}FormComponent),\n    title: 'New ${domain.entityName} - ${tsSingleQuoted(appName)}'${guard('create')}\n  },`);
    }
    if (pages.detail) {
      routes.push(`\n  {\n    path: '${plural}/:id',\n    loadComponent: () => import('./components/${kebab}-detail.component')\n      .then(m => m.${domain.entityName}DetailComponent),\n    title: '${domain.entityName} - ${tsSingleQuoted(appName)}'${guard('detail')}\n  },`);
    }
    if (pages.edit) {
      routes.push(`\n  {\n    path: '${plural}/:id/edit',\n    loadComponent: () => import('./components/${kebab}-form.component')\n      .then(m => m.${domain.entityName}FormComponent),\n    title: 'Edit ${domain.entityName} - ${tsSingleQuoted(appName)}'${guard('edit')}\n  },`);
    }
  }

  // Presentation-IR views: each PAGE view emits a `pages/<kebab>.route.ts` exporting a Routes array
  // const (lazy-load is internal to it, consistent with the entity routes' loadComponent style).
  // A PAGE view that declares a layout is a child of that layout's parent route; the others are
  // children of the shell, after the entity routes. A SECTION, COMPONENT or FRAGMENT view has no
  // route. Views arrive in the deterministic order the caller sorted them into.
  const pages = views.filter(isPageView);
  const layouts = layoutRouteParents(pages, viewRouteConstName, '  ');
  const shellPages = pages.filter((v) => layoutOf(v) === undefined);
  const viewImports = pages
    .map((v) => `import { ${viewRouteConstName(v)} } from '${viewRouteImportPath(v)}';`)
    .join('\n');
  const viewSpreads = shellPages.map((v) => `\n  ...${viewRouteConstName(v)},`).join('');

  // A guard import exists only beside a guarded page, so an app with no guarded page keeps the same
  // import block. Names sort by code unit, so the line does not follow page order.
  const guardNames = [...guards].sort();
  const guardImport = guardNames.length > 0
    ? `\nimport { ${guardNames.join(', ')} } from './${ROUTE_GUARDS_PATH.replace(/\.ts$/, '')}';`
    : '';
  const notFoundLayout = notFound === undefined ? undefined : layoutOf(notFound);
  const importBlock = `${guardImport}${layouts.imports.length ? `\n${layouts.imports.join('\n')}` : ''}${viewImports ? `\n${viewImports}` : ''}`;
  const children = `${routes.join('')}${viewSpreads}`.replace(/\n(?=.)/g, '\n    ');
  const layoutParents = layouts.routes.length > 0 ? `\n${layouts.routes.join('\n')}` : '';

  const notFoundParent = notFound !== undefined && notFoundLayout !== undefined
    ? [
        '  {',
        "    path: '',",
        `    component: ${layoutClassName(notFoundLayout)},`,
        '    children: [',
        notFoundChildren(notFound),
        '    ],',
        '  },',
      ].join('\n')
    : ['  {', "    path: '',", '    component: AppShellComponent,', '    children: [', notFoundChildren(notFound), '    ],', '  },'].join('\n');

  return `${fileHeader({ title: 'Generated Application Routes', adr: 'ADR-111' })}

import { Routes } from '@angular/router';

import { AppShellComponent } from './shell/app-shell.component';${importBlock}

export const generatedRoutes: Routes = [${layoutParents}
  {
    path: '',
    component: AppShellComponent,
    children: [${children}
    ],
  },
];

export const notFoundRoutes: Routes = [
${notFoundParent}
];
`;
}

/** The path of the default not-found page, relative to `src/app/`. */
const NOT_FOUND_COMPONENT_PATH = 'shell/not-found.component.ts';

/** The title of the default not-found page, in the route and in the page. */
const NOT_FOUND_TITLE = 'Page not found';

/**
 * The children of the `notFoundRoutes` shell parent. A not-found view is already routed at `404`
 * with the other views, so only the `**` route is added; the default page is routed at `404` and
 * as `**`.
 */
function notFoundChildren(view: ViewMetadata | undefined): string {
  if (view !== undefined) return notFoundViewRoute(view, '      ').join('\n');
  const route = (path: string): string =>
    [
      '      {',
      `        path: '${path}',`,
      "        loadComponent: () => import('./shell/not-found.component').then((m) => m.NotFoundComponent),",
      `        title: '${NOT_FOUND_TITLE}',`,
      '      },',
    ].join('\n');
  return `${route(NOT_FOUND_ROUTE_PATH)}\n${route('**')}`;
}

/** The default not-found page: a heading and a link back to the site root. */
function generateNotFoundComponent(): string {
  return `${fileHeader({ title: 'Default Not-Found Page', adr: 'ADR-111' })}

import { ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterLink } from '@angular/router';

@Component({
  selector: 'app-not-found',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink],
  template: \`
    <section class="mx-auto max-w-xl py-16 text-center">
      <h2 class="text-3xl font-bold text-gray-900 dark:text-white">${NOT_FOUND_TITLE}</h2>
      <p class="mt-4 text-gray-600 dark:text-gray-300">The address you followed does not lead to a page of this site.</p>
      <a routerLink="/" class="mt-6 inline-block text-indigo-600 hover:underline dark:text-indigo-400">Back to the start</a>
    </section>
  \`,
})
export class NotFoundComponent {}
`;
}

/** The path of the post-build script, at the project root. */
const POSTBUILD_PATH = 'exeris-postbuild.mjs';

/**
 * The post-build step of a static build: copies the prerendered `404` page to `404.html`, the file
 * a static host serves for an address it has no page for. The output directory is read from
 * `angular.json`, so it follows the project's `outputPath`.
 */
function generatePostbuildScript(): string {
  return `${fileHeader({
    title: 'Post-build step of the static build: writes 404.html from the prerendered 404 page.',
    adr: 'ADR-111',
  })}

import { copyFileSync, existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

const angular = JSON.parse(readFileSync('angular.json', 'utf-8'));
const [project] = Object.keys(angular.projects).sort();
const outputPath = angular.projects[project].architect.build.options.outputPath;
// \`outputPath\` is a directory, or an object naming the base directory and the browser
// sub-directory of the output.
const base = typeof outputPath === 'string' ? outputPath : outputPath.base;
const browser = typeof outputPath === 'string' ? 'browser' : (outputPath.browser ?? 'browser');
const root = join(base, browser);

const page = join(root, '404', 'index.html');
if (!existsSync(page)) {
  console.error(\`exeris-postbuild: \${page} does not exist, so 404.html cannot be written.\`);
  process.exit(1);
}
copyFileSync(page, join(root, '404.html'));
console.log(\`exeris-postbuild: wrote \${join(root, '404.html')}\`);
`;
}

/**
 * The routes seed: the landing redirect, the owned routes, the consumer's own routes, then the
 * not-found routes, which match last. The redirect is the only metadata-derived entry the seed
 * carries; it is written once, with the file.
 */
function generateAppRoutes(domains: DomainMetadata[], views: ViewMetadata[]): string {
  const defaultRedirect = defaultRedirectPath(domains, views);
  // With no destination at all, a redirect from '' to '' would only point the router at itself.
  const redirect = defaultRedirect
    ? `\n  {\n    path: '',\n    redirectTo: '${defaultRedirect}',\n    pathMatch: 'full'\n  },`
    : '';

  return `${fileHeader({ title: 'Application Routes', doNotEdit: 'omit' })}

import { Routes } from '@angular/router';

import { generatedRoutes, notFoundRoutes } from './app.routes.generated';

export const routes: Routes = [${redirect}
  ...generatedRoutes,
  // Routes of your own go here, before notFoundRoutes.
  ...notFoundRoutes,
];
`;
}

/**
 * The app barrel, at `index.ts` relative to the generated tree's root. It re-exports the
 * generated types, services, stores and components, so it is emitted with or without the
 * scaffold; with no entity and no enum there is nothing to re-export, and no barrel.
 */
export function generateAppBarrel(
  domains: DomainMetadata[],
  enums: EnumMetadata[],
  config: GeneratorConfig,
  standaloneSagas: DomainMetadata[] = [],
): GeneratedFile | null {
  const sagaMachines = sagaBarrelDomains(domains, config, standaloneSagas);
  if (domains.length === 0 && enums.length === 0 && sagaMachines.length === 0) return null;
  return { path: 'index.ts', content: generateBarrelExport(domains, enums, config, sagaMachines), overwritable: true };
}

/**
 * The app barrel — every generated symbol a consumer's own code can reach without knowing
 * internal paths.
 *
 * **Every section is gated on the flag that gates its emission.** When a flag is off,
 * no exports for that section are emitted — the barrel never references files that were not
 * generated. The `barrel-resolves.spec` asserts this invariant for every combination of flags.
 */
function generateBarrelExport(
  domains: DomainMetadata[],
  enums: EnumMetadata[],
  config: GeneratorConfig,
  sagaDomains: DomainMetadata[],
): string {
  const exports: string[] = [...lineHeaderLines('Generated barrel export')];
  // The enum module is emitted with the type surface: when the app declares an entity or an enum.
  if (domains.length > 0 || enums.length > 0) {
    exports.push("", "// Enums", "export * from './types/enums';");
  }

  // Every section below re-exports per-entity files; with no entity the enums and the saga state
  // machines are all there is, and empty section headers would advertise surfaces the app does
  // not have.
  if (domains.length === 0) {
    exports.push(...sagaBarrelSection(sagaDomains));
    return exports.join('\n') + '\n';
  }

  exports.push("", "// Types (main type definitions)");
  if (domains.some((d) => (d.fields ?? []).some((f) => f.blob !== undefined))) {
    exports.push("export type { BlobDescriptor } from './types/index';");
  }

  for (const domain of domains) {
    const kebab = DslMapper.toKebabCase(domain.entityName);
    exports.push(`export * from './types/${kebab}.types';`);
  }

  if (config.generateZod) {
    exports.push("", "// Schemas (Zod validation schemas only)");
    for (const domain of domains) {
      const kebab = DslMapper.toKebabCase(domain.entityName);
      exports.push(`export * from './schemas/${kebab}.schema';`);
    }
  }

  const served = domains.filter(servesHttp);
  if (config.generateServices && served.length > 0) {
    exports.push("", "// Services (export service classes and pagination types)");

    // Export Page and PageRequest only once from first service
    let pageTypesExported = false;
    for (const domain of served) {
      const kebab = DslMapper.toKebabCase(domain.entityName);
      const model = modelTypeName(domain.entityName);
      if (!pageTypesExported) {
        exports.push(`export { ${domain.entityName}Service, ${model}Filter, Page, PageRequest } from './services/${kebab}.service';`);
        pageTypesExported = true;
      } else {
        exports.push(`export { ${domain.entityName}Service, ${model}Filter } from './services/${kebab}.service';`);
      }
    }
  }

  // SSE stream clients, emitted beside the services for each stream route the kernel
  // application serves on a GLOBAL entity (the predicates say why no other). Each sub-barrel exists only when some entity has such a route, and
  // the per-file names (`<Entity>StreamClient`, `<Entity><Action>StreamClient`, the one
  // shared `StreamFrame`) are distinct, so starring them is unambiguous.
  if (config.generateServices) {
    const liveView = domains.some(hasLiveViewClient);
    const actionStreams = domains.some(hasActionStreamClients);
    if (liveView || actionStreams) {
      exports.push("", "// SSE stream clients");
      if (liveView) exports.push("export * from './services/streams.index';");
      if (actionStreams) exports.push("export * from './services/action-streams.index';");
    }
  }

  // Entity stores. `providedIn: 'root'` like the services, and layered ON them rather than
  // offered instead of them: the store injects `<Entity>Service` and adds the signal state
  // (entities, selected, loading, filter, pagination). Both are consumer surfaces, at different
  // levels — the emitted CRUD components inject the service, the emitted @View components inject
  // the store — so exporting both is one entry point per level, not two ways to do one thing.
  //
  // Named exports, not `export *`, for the reason the sagas section below gives: the store file
  // declares its own `<Model>Filter`, which the services section already exports, and starring
  // both would make that name ambiguous — an ambiguous star export is dropped silently rather
  // than reported. The filter type therefore keeps coming from the service alone.
  if (config.generateStores && served.length > 0) {
    exports.push("", "// Stores (signal state over the services)");
    for (const domain of served) {
      const kebab = DslMapper.toKebabCase(domain.entityName);
      exports.push(`export { ${domain.entityName}Store } from './stores/${kebab}.store';`);
      exports.push(`export type { ${domain.entityName}StoreState } from './stores/${kebab}.store';`);
    }
  }

  // A component is exported only when it is emitted: the config flag and the entity's @UI switch
  // both decide that.
  const componentExports: string[] = [];
  for (const domain of domains) {
    const kebab = DslMapper.toKebabCase(domain.entityName);
    const views = entityViews(domain);
    if (config.generateForms && hasFormPage(views)) {
      componentExports.push(`export { ${domain.entityName}FormComponent } from './components/${kebab}-form.component';`);
    }
    if (config.generateLists && views.list) {
      componentExports.push(`export { ${domain.entityName}ListComponent } from './components/${kebab}-list.component';`);
    }
    if (config.generateDetails && views.detail) {
      componentExports.push(`export { ${domain.entityName}DetailComponent } from './components/${kebab}-detail.component';`);
    }
  }
  if (componentExports.length > 0) {
    exports.push("", "// Components", ...componentExports);
  }

  // Domain events. Both emitted classes are `providedIn: 'root'`, so they need no provider —
  // but nothing in the emitted app injects them: they exist for the CONSUMER's code, exactly
  // like the generated services. The barrel is how that code reaches them without knowing
  // internal paths, so an event surface missing from it is emitted-but-unreachable.
  const eventDomains = emitsEventSurface(config)
    ? domains.filter((d) => d.events && d.events.length > 0)
    : [];
  if (eventDomains.length > 0) {
    exports.push('', '// Domain events (handlers, payload types, and the shared bus)');
    exports.push(`export { EventBusService } from './events/event-bus.service';`);
    exports.push(`export type { DomainEvent } from './events/event-bus.service';`);
    for (const domain of eventDomains) {
      exports.push(`export * from './events/${DslMapper.toKebabCase(domain.entityName)}.events';`);
    }
  }

  exports.push(...sagaBarrelSection(sagaDomains));

  return exports.join('\n') + '\n';
}

/**
 * The domains whose saga state machine the barrel exports: the entities that declare a saga, then
 * the standalone sagas.
 */
function sagaBarrelDomains(
  domains: DomainMetadata[],
  config: GeneratorConfig,
  standaloneSagas: DomainMetadata[],
): DomainMetadata[] {
  return config.generateSagas
    ? [...domains, ...standaloneSagas].filter((d) => sagaMachineName(d) !== null)
    : [];
}

/** The barrel lines of the saga state machines; none for no saga. */
function sagaBarrelSection(sagaDomains: DomainMetadata[]): string[] {
  const exports: string[] = [];
  // Saga state machines. `providedIn: 'root'` like the event classes, and injected by nothing the
  // pipeline emits — they exist for the consumer's own progress UI, which is the only code that
  // can drive them (the machine carries no transport; see saga-gen's header).
  //
  // Named exports, not `export *`: every saga file declares its own `SagaState`, `StepStatus`,
  // `SagaStep`, `SagaExecution` and `SagaStatusSnapshot`, so starring two of them would make each
  // of those names ambiguous — and an ambiguous star export is dropped silently rather than
  // reported. The shared type names therefore come from the first saga only, exactly as `Page`
  // and `PageRequest` do in the services section above.
  if (sagaDomains.length > 0) {
    exports.push('', '// Saga state machines');
    let sagaTypesExported = false;
    for (const domain of sagaDomains) {
      const kebab = DslMapper.toKebabCase(domain.entityName);
      const machine = sagaMachineName(domain);
      if (!sagaTypesExported) {
        exports.push(`export { ${machine} } from './sagas/${kebab}.saga';`);
        exports.push(`export type { SagaState, StepStatus, SagaStep, SagaExecution, SagaStatusSnapshot } from './sagas/${kebab}.saga';`);
        sagaTypesExported = true;
      } else {
        exports.push(`export { ${machine} } from './sagas/${kebab}.saga';`);
      }
    }
  }
  return exports;
}

/**
 * The runtime dependencies. The framework core — `@angular/common|compiler|core|platform-browser|
 * router`, `rxjs` (a peer dependency of `@angular/core`) and `tslib` (`importHelpers`) — and the
 * ui-kit the styles import is always present. `@angular/cdk`, `@angular/forms`
 * and `zod` are used only by some emitters: an app with a backend keeps its fixed set, and an app
 * without one lists each only when an emitted file imports it. `@angular/ssr` and
 * `@angular/platform-server` are the server rendering `render: 'ssg'` prerenders with.
 * `material-symbols` is the self-hosted icon font, listed when a template renders a declared icon
 * name (core/scaffold-needs): its stylesheet and font files ship in the built app.
 */
function runtimeDependencies(needs: ScaffoldNeeds, ssg: boolean): string {
  const used = (pkg: string): boolean => needs.backend || needs.packages.has(pkg);
  const entries: Array<[string, string, boolean]> = [
    ['@angular/cdk', '^22.0.0', used('@angular/cdk')],
    ['@angular/common', '^22.0.0', true],
    ['@angular/compiler', '^22.0.0', true],
    ['@angular/core', '^22.0.0', true],
    ['@angular/forms', '^22.0.0', used('@angular/forms')],
    ['@angular/platform-browser', '^22.0.0', true],
    ['@angular/platform-server', '^22.0.0', ssg],
    ['@angular/router', '^22.0.0', true],
    ['@angular/ssr', '^22.0.0', ssg],
    ['@exeris/ui-kit', '^0.2.1', true],
    ['material-symbols', '^0.48.0', needs.materialSymbols === true],
    ['rxjs', '~7.8.1', true],
    ['tslib', '^2.8.1', true],
    ['zod', '^4.6.6', used('zod')],
  ];
  return entries
    .filter(([, , kept]) => kept)
    .map(([name, range]) => `    "${name}": "${range}"`)
    .join(',\n');
}

/**
 * `@tailwindcss/typography`, beside `tailwindcss` in devDependencies: like Tailwind itself it is
 * consumed by the stylesheet build, never imported at runtime. Listed only when an emitted template
 * uses a `prose` class (core/scaffold-needs), so an app without rich text keeps its scaffold as is.
 */
function typographyDevDependency(needs: ScaffoldNeeds): string {
  return needs.typography ? '\n    "@tailwindcss/typography": "^0.5.20",' : '';
}

function generatePackageJson(appName: string, config: GeneratorConfig, needs: ScaffoldNeeds): string {
  const pkgName = frontendSlug(appName);
  // The dev-server proxy forwards API calls; without a backend there is no proxy config to pass.
  const start = needs.backend ? 'ng serve --proxy-config proxy.conf.js' : 'ng serve';
  const ssg = config.render === 'ssg';
  return `{
  "name": ${jsonValue(pkgName)},
  "version": "0.1.0",
  "description": ${jsonValue(`${appName} - Generated Angular Frontend`)},
  "type": "module",
  "engines": {
    "node": ">=22.0.0"
  },
  "scripts": {
    "ng": "ng",
    "start": "${start}",
    "build": "${ssg ? 'ng build && node exeris-postbuild.mjs' : 'ng build'}",
    "watch": "ng build --watch --configuration development",
    "test": "ng test",
    "lint": "ng lint"
  },
  "private": true,
  "dependencies": {
${runtimeDependencies(needs, config.render === 'ssg')}
  },
  "devDependencies": {
    "@angular/build": "^22.0.0",
    "@angular/cli": "^22.0.0",
    "@angular/compiler-cli": "^22.0.0",
    "@tailwindcss/postcss": "^4.0.0",${typographyDevDependency(needs)}
    "@types/node": "^22.0.0",
    "postcss": "^8.5.0",
    "tailwindcss": "^4.0.0",
    "typescript": "~6.0.0"${testDevDependencies(config)}
  }
}
`;
}

function generateAngularJson(appName: string, config: GeneratorConfig, ssg: boolean, sitemap: boolean): string {
  const slug = frontendSlug(appName);
  // `outputMode: "static"` writes the prerendered routes as HTML and emits no server bundle to
  // deploy; `server` is the entry the prerender bootstraps.
  const server = ssg ? `\n            "server": "src/main.server.ts",\n            "outputMode": "static",` : '';
  const sitemapAssets = sitemap
    ? `,\n              { "glob": "robots.txt", "input": "src", "output": "/" },\n              { "glob": "sitemap.xml", "input": "src", "output": "/" }`
    : '';
  return `{
  "$schema": "./node_modules/@angular/cli/lib/config/schema.json",
  "version": 1,
  "newProjectRoot": "projects",
  "projects": {
    "${slug}": {
      "projectType": "application",
      "schematics": {
        "@schematics/angular:component": {
          "style": "css",
          "standalone": true,
          "changeDetection": "OnPush"
        }
      },
      "root": "",
      "sourceRoot": "src",
      "prefix": "app",
      "architect": {
        "build": {
          "builder": "@angular/build:application",
          "options": {
            "outputPath": "dist/${slug}",
            "index": "src/index.html",
            "browser": "src/main.ts",${server}
            "polyfills": [],
            "tsConfig": "tsconfig.app.json",
            "inlineStyleLanguage": "css",
            "styles": ["src/styles.css"],
            "scripts": [],
            "assets": [
              { "glob": "favicon.ico", "input": "src", "output": "/" }${sitemapAssets}
            ]
          },
          "configurations": {
            "production": {
              "budgets": [
                { "type": "initial", "maximumWarning": "500kB", "maximumError": "1MB" },
                { "type": "anyComponentStyle", "maximumWarning": "2kB", "maximumError": "4kB" }
              ],
              "outputHashing": "all"
            },
            "development": {
              "optimization": false,
              "extractLicenses": false,
              "sourceMap": true,
              "fileReplacements": [
                { "replace": "src/environments/environment.ts", "with": "src/environments/environment.development.ts" }
              ]
            }
          },
          "defaultConfiguration": "production"
        },
        "serve": {
          "builder": "@angular/build:dev-server",
          "configurations": {
            "production": { "buildTarget": "${slug}:build:production" },
            "development": { "buildTarget": "${slug}:build:development" }
          },
          "defaultConfiguration": "development"
        }${testTarget(config)}
      }
    }
  }
}
`;
}

function generateTsConfig(): string {
  return `{
  "compileOnSave": false,
  "compilerOptions": {
    "outDir": "./dist/out-tsc",
    "strict": true,
    "noImplicitOverride": true,
    "noPropertyAccessFromIndexSignature": true,
    "noImplicitReturns": true,
    "noFallthroughCasesInSwitch": true,
    "skipLibCheck": true,
    "esModuleInterop": true,
    "sourceMap": true,
    "declaration": false,
    "experimentalDecorators": true,
    "moduleResolution": "bundler",
    "importHelpers": true,
    "target": "ES2022",
    "module": "ES2022",
    "lib": ["ES2022", "dom"],
    "paths": {
      "@generated/*": ["./src/app/generated/*"]
    }
  },
  "angularCompilerOptions": {
    "enableI18nLegacyMessageIdFormat": false,
    "strictInjectionParameters": true,
    "strictInputAccessModifiers": true,
    "strictTemplates": true
  }
}
`;
}

function generateTsConfigApp(config: GeneratorConfig, ssg: boolean): string {
  // Specs are excluded from the APP config on purpose. `include` covers `src/**/*.ts`, so without
  // this a consumer's production `ng build` would type-check the emitted specs and therefore
  // require `vitest` to be installed — a test-only dependency leaking into the build path, which
  // is the requirement class ADR-058 exists to prevent.
  const exclude = config.generateTests ? `,\n  "exclude": ["src/**/*.spec.ts"]` : '';
  return `{
  "extends": "./tsconfig.json",
  "compilerOptions": {
    "outDir": "./out-tsc/app",
    "types": []
  },
  "files": ${ssg ? '["src/main.ts", "src/main.server.ts"]' : '["src/main.ts"]'},
  "include": ["src/**/*.ts", "src/**/*.d.ts"]${exclude}
}
`;
}

/**
 * The `test` architect target — `@angular/build:unit-test` on Vitest.
 * Emitted only under `generateTests`, so an app that did not ask for tests keeps the scaffold it
 * had before this slice existed.
 */
function testTarget(config: GeneratorConfig): string {
  if (!config.generateTests) return '';
  return `,
        "test": {
          "builder": "@angular/build:unit-test",
          "options": {
            "buildTarget": "::development",
            "tsConfig": "tsconfig.spec.json",
            "runner": "vitest"
          }
        }`;
}

/**
 * The two devDependencies the runner needs, and the reason each is named rather than assumed:
 * `vitest` is an **optional** peer of `@angular/build` (so the builder is inert without it), and a
 * DOM implementation is required for non-browser tests — the builder refuses to start otherwise,
 * naming `jsdom` or `happy-dom` itself. Both are added only under `generateTests`.
 */
function testDevDependencies(config: GeneratorConfig): string {
  if (!config.generateTests) return '';
  return `,
    "jsdom": "^26.0.0",
    "vitest": "^4.0.8"`;
}

/** Specs compile under their own config — the app's excludes them. */
function generateTsConfigSpec(): string {
  return `{
  "extends": "./tsconfig.json",
  "compilerOptions": {
    "outDir": "./out-tsc/spec",
    "types": []
  },
  "include": ["src/**/*.spec.ts", "src/**/*.d.ts"]
}
`;
}

function generatePostcssConfig(): string {
  // PostCSS configuration for Tailwind CSS v4 (JSON format per Angular docs)
  return `{
  "plugins": {
    "@tailwindcss/postcss": {}
  }
}
`;
}

function generateStylesCss(typography: boolean, materialSymbols: boolean): string {
  // Tailwind CSS v4 is CSS-first: @import replaces the @tailwind directives, and no
  // tailwind.config.js is read. The ui-kit is imported here, in the global stylesheet that
  // Tailwind processes, and never listed in angular.json's `styles` array, where its CSS would
  // be compiled without Tailwind.
  //
  // Both kit entries are required, in the order the kit's README gives, after Tailwind:
  // - "theme" is the @theme token entry: it declares the `exeris-*` design-token namespace
  //   (bg-exeris-primary, text-exeris-primary-hover, font-exeris, …) and re-points the `dark`
  //   variant at the `.dark` class. It comes first so the component layer's `dark:` variants
  //   compile against that class instead of the operating system's setting.
  // - "styles" is the `.exeris-*` component layer (exeris-card, exeris-btn, …). It uses @apply
  //   and `dark:`, so it must be compiled by Tailwind in this same stylesheet. Its classes are
  //   plain CSS rules, not utilities, so they are emitted whether or not a template names them:
  //   no @source is needed for them.
  //
  // The v4 @theme entry defines brand/semantic colours + typography tokens only
  // (no neutral surface/text tokens). The body therefore takes the exeris font
  // token and relies on Tailwind's preflight neutrals rather than re-introducing
  // a hardcoded gray theme a product immediately deletes. Components opt
  // into the exeris colour tokens (bg-exeris-primary, …) directly.
  //
  // The typography plugin, when a template uses `prose`, is loaded with the v4 `@plugin`
  // directive after the imports, which CSS requires to come first. Its `prose-invert` is a plain
  // utility, so `dark:prose-invert` compiles against the kit's `.dark` class variant like every
  // other `dark:` utility.
  //
  // The Material Symbols stylesheet, when a template renders a declared icon name, is imported
  // into the `components` layer: its class sets the font's own size, and a utility on the same
  // element (`text-xl`) sizes the icon only from a later layer.
  const plugins = typography ? '@plugin "@tailwindcss/typography";\n' : '';
  const icons = materialSymbols ? '@import "material-symbols/outlined.css" layer(components);\n' : '';
  return `/* Generated Angular Frontend - Global Styles */
/* Tailwind CSS v4 */
@import "tailwindcss";
@import "@exeris/ui-kit/theme";
@import "@exeris/ui-kit/styles";
${icons}${plugins}
/* Custom base styles */
@layer base {
  html {
    @apply antialiased;
  }

  body {
    @apply font-exeris;
  }
}
`;
}

/**
 * The path prefixes the emitted clients request, one per entity: `apiBasePath` followed by the
 * entity's served path, the base `service-gen`, `stream-client-gen` and `action-stream-client-gen`
 * build every URL on. Every entity that serves HTTP counts, whether or not its client is emitted,
 * because the kernel application serves it either way (core/scaffold-needs); an entity with
 * `restApi = false` has no route and no prefix. Deduplicated and sorted, so the proxy
 * depends on the set of paths and not on the order the metadata was loaded in.
 */
export function proxyPrefixes(domains: readonly DomainMetadata[], config: GeneratorConfig): string[] {
  const prefixes = new Set(domains.filter(servesHttp).map((d) => `${config.apiBasePath}${serviceApiPath(d)}`));
  return [...prefixes].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
}

/**
 * The dev-server proxy, in JavaScript because a JSON config cannot hold a `bypass` function.
 *
 * The app is served same-origin with the kernel application, and an entity's API path is also its
 * page route: `/orders` is the list endpoint and the list page. The path cannot tell the two
 * requests apart; the `Accept` header can. A browser navigation sends `text/html`, while an
 * `HttpClient` call and an `EventSource` do not. `bypass` answers the first with `/index.html`, so a
 * deep link or a refresh loads the app, and the proxy forwards the rest to the kernel application.
 *
 * `export default`, because the scaffold's `package.json` declares `"type": "module"`.
 */
function generateProxyConfig(domains: readonly DomainMetadata[], config: GeneratorConfig): string {
  const rules = proxyPrefixes(domains, config).map(
    (prefix) => `  '${tsSingleQuoted(prefix)}': { target, secure: false, changeOrigin: true, bypass },\n`,
  );
  return `${fileHeader({
    title: 'Angular Dev-Server Proxy (ng serve --proxy-config proxy.conf.js)',
    notes: [
      '',
      "An entity's API path is also its page route, so a request is told apart by its Accept",
      "header: a page navigation asks for text/html and is answered with the app's index.html;",
      'every other request under these paths is forwarded to the kernel application.',
    ],
    doNotEdit: 'omit',
  })}

const target = 'http://localhost:8443';

/** A page navigation stays with the dev server; an API request is forwarded. */
function bypass(req) {
  return req.headers.accept?.includes('text/html') ? '/index.html' : undefined;
}

export default {
${rules.join('')}};
`;
}

function generateIndexHtml(appName: string): string {
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <title>${htmlText(appName)}</title>
  <base href="/">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <link rel="icon" type="image/svg+xml" href="favicon.ico">
</head>
<body>
  <app-root></app-root>
</body>
</html>
`;
}

function generateFavicon(): string {
  // Simple SVG favicon - rocket emoji style
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">
  <rect width="100" height="100" rx="20" fill="#4f46e5"/>
  <text x="50" y="75" font-size="60" text-anchor="middle" fill="white">🚀</text>
</svg>`;
}

function getEntityIcon(entityName: string): string {
  const icons: Record<string, string> = {
    Tenant: '🏢',
    User: '👥',
    Product: '📦',
    Order: '📋',
    Customer: '👤',
    Invoice: '📄',
    Payment: '💳',
    default: '📁',
  };
  return icons[entityName] ?? icons.default;
}

function generateEnvironmentFile(params: {
  production: boolean;
  api: { apiUrl: string } | null;
}): string {
  const { production, api } = params;
  const apiEntries = api
    ? `
  apiUrl: '${api.apiUrl}',`
    : '';
  return `${fileHeader({ title: 'Angular Environment Configuration', doNotEdit: 'omit' })}

export const environment = {
  production: ${production},${apiEntries}
} as const;
`;
}

/**
 * `environment.apiUrl` states the prefix the emitted services actually use, which is
 * `config.apiBasePath` and nothing else — `service-gen` interpolates that value directly.
 */
function resolveApiSettings(config: GeneratorConfig): { apiUrl: string } {
  return { apiUrl: config.apiBasePath };
}
