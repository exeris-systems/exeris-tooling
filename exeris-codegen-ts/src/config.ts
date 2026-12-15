/**
 * Configuration module for Exeris TypeScript Code Generator.
 *
 * Loads configuration from CLI arguments, environment variables, or config file.
 */

import { existsSync, readFileSync } from 'node:fs';
import { resolve, dirname, join } from 'node:path';
import { z } from 'zod';
import { parsePeerRef } from './peers/peer-contract.js';

// ============================================================================
// Configuration Schema
// ============================================================================

export const GeneratorConfigSchema = z.object({
  /** Input path for metadata JSON files (from exeris-processor) */
  inputPath: z.string().default('target/classes/exeris-metadata'),

  /** Output directory for generated code */
  outputPath: z.string().default('src/app/generated'),

  /** Target framework. Angular is the only framework emitted; any other value is refused. */
  framework: z
    .enum(['angular'], {
      error: (issue) =>
        `framework '${String(issue.input)}' is not served: exeris-gen emits Angular only. Use 'angular' or drop the key.`,
    })
    .default('angular'),

  /** Style system. Accepted and printed; no generator reads it. */
  styling: z.enum(['tailwind', 'material', 'bootstrap', 'none']).default('tailwind'),

  /** Generate standalone components (Angular 22+) */
  standalone: z.boolean().default(true),

  /** Use Angular Signals */
  signals: z.boolean().default(true),

  /** Generate lazy-loaded routes */
  lazyRoutes: z.boolean().default(true),

  /** Generate Zod schemas for runtime validation */
  generateZod: z.boolean().default(true),

  /** Generate service layer */
  generateServices: z.boolean().default(true),

  /** Generate form components */
  generateForms: z.boolean().default(true),

  /** Generate list components */
  generateLists: z.boolean().default(true),

  /** Generate detail/view components */
  generateDetails: z.boolean().default(true),

  /** Generate Signal stores */
  generateStores: z.boolean().default(true),

  /** Generate Saga UI state machines */
  generateSagas: z.boolean().default(true),

  /** Generate Event handlers */
  generateEvents: z.boolean().default(true),

  /** The URL the emitted `EventBusService` opens its `EventSource` on, for example
   *  `/orders/events`. No generated server route serves a feed across every entity, so the
   *  consumer names the endpoint of the feed it runs. Absent, the whole event surface (the bus,
   *  every entity's event handler and their barrel exports) is not emitted, whatever
   *  `generateEvents` says. File-only; it has no CLI flag. */
  eventBusEndpoint: z.string().min(1).optional(),

  /** Prefix in front of every generated service URL.
   *
   *  Defaults to '' so the emitted client requests exactly what the emitted server serves:
   *  KernelApplicationGenerator registers routes at the entity's path and the OpenAPI document
   *  publishes the same, with no prefix. The knob exists for deployments that sit behind a
   *  gateway at /api; the default assumes no such gateway. */
  apiBasePath: z.string().default(''),

  /** Human-readable application name — drives the emitted app title,
   *  route titles, sidebar logo text, and scaffold package.json name. */
  appName: z.string().default('Exeris Foundation'),

  /** Backend strategy — kernel-target-only (single supported target) */
  backend: z.enum(['KERNEL']).default('KERNEL'),

  /** Replace existing files the generator would otherwise keep.
   *
   *  Without it, a file the previous run's manifest records is rewritten when its content differs,
   *  except a seed file written once for the consumer to edit (`package.json`, `app.routes.ts`,
   *  `environment.ts`, …), which is kept; and an existing file the manifest does not record is never
   *  replaced. With it, every differing file is written and owned from then on (output/writer.ts). */
  overwrite: z.boolean().default(false),

  /** Dry run - show what would be generated without writing files */
  dryRun: z.boolean().default(false),

  /** Verbose output */
  verbose: z.boolean().default(false),

  /** Emit specs for the generated surface, and the runner that executes them (T2, ADR-058).
   *
   *  **Opt-in, defaulting to false** — the TS counterpart of the Java half's `-Dexeris.tests=true`.
   *  It gates more than the spec files: turning it on also adds a `test` target, a
   *  `tsconfig.spec.json`, and the `vitest` + `jsdom` devDependencies the runner needs. Tooling
   *  emits no dependency the consumer did not ask for, so asking is what this flag is. With it off,
   *  emitted output is byte-identical to an app generated before the slice existed. */
  generateTests: z.boolean().default(false),

  /** Peer contracts this app imports types from (T42, ADR-048).
   *
   *  Each entry names a peer and gives exactly one of `path` (a contract directory, a directory
   *  holding `META-INF/exeris/contract/`, or a `.jar`) or `coordinate` (`groupId:artifactId:version`
   *  of the peer's main jar) — the peer's `cap-manifest.json` plus the metadata of the entities it
   *  provides. The NAME is declared here, by the consumer, not read from the artifact: nothing in the
   *  emitted artefacts carries an application identity, and the name lands in this app's own
   *  import paths, where it has to stay stable across whatever the producer later renames itself
   *  to. Peers in one build supply the same directory shape from a local path — the
   *  degenerate same-build case, not a second input model. */
  peers: z
    .array(
      z
        .object({ name: z.string(), path: z.string().optional(), coordinate: z.string().optional() })
        .refine((peer) => (peer.path === undefined) !== (peer.coordinate === undefined), {
          message: 'declare exactly one of path or coordinate',
        }),
    )
    .default([]),

  /** The local Maven repository a peer's coordinate is looked up in first. Defaults to
   *  `~/.m2/repository`. */
  mavenLocalRepository: z.string().optional(),

  /** The remote repositories a peer's coordinate is downloaded from when the local repository
   *  lacks it, tried in order. HTTPS URLs only; defaults to Maven Central. No credentials are read. */
  mavenRepositories: z.array(z.string()).optional(),

  /** The components that render `@View` CUSTOM blocks, keyed by `customType` as the IR writes it.
   *
   *  A CUSTOM block emits the element its customType names; Angular compiles it only when the
   *  page component imports the class behind it. Each entry names that class (`symbol`) and the
   *  module it is exported from (`import`), written verbatim into the page's import, so a relative
   *  specifier resolves from `src/app/pages/`. An entry wins over `customBlocksDir`. A view with a
   *  CUSTOM block that neither has an entry nor a matching component fails generation. The component receives the block's `props` JSON through an input named `props`. */
  customBlocks: z
    .record(
      z.string(),
      z.object({
        import: z.string().min(1),
        symbol: z.string().regex(/^[A-Za-z_$][A-Za-z0-9_$]*$/, 'symbol must be a TypeScript identifier'),
      }),
    )
    .default({}),

  /** The directory the CLI reads to find the component behind a CUSTOM block that `customBlocks`
   *  has no entry for, relative to the app root: `outputPath` with the scaffold on, the working
   *  directory with it off. It must stay inside the app root. The one `*.ts` file (not `*.spec.ts`)
   *  directly in it whose `selector` string literal is the block's kebab-cased customType supplies
   *  the component: the first `export class` after the literal. No match, or more than one, fails
   *  generation. Nothing is written into it. File-only; it has no CLI flag. */
  customBlocksDir: z.string().min(1).default('src/app/blocks'),

  /** What heads a `@View` page component unless `viewHeadings` has an entry for the view.
   *  `'title'` emits the view's title (else its name) as the page's `<h1>`; `'none'` emits no
   *  heading, for pages whose own blocks carry the headline.
   *  The route `title`, which sets the document title, and the navigation label read the view's
   *  title either way. */
  viewHeading: z.enum(['title', 'none']).default('title'),

  /** The heading of one view, keyed by the view's name. A view's entry wins over `viewHeading`;
   *  a view without one takes `viewHeading`. */
  viewHeadings: z.record(z.string(), z.enum(['title', 'none'])).default({}),

  /** Emit the Angular project and app shell around the generated tree.
   *
   *  On (the default), the output is a complete Angular application: `package.json`,
   *  `angular.json`, the `tsconfig` files, `src/main.ts`, `src/index.html`, the styles, the
   *  environment files and the `src/app` shell (`app.config.ts`, `app.component.ts`,
   *  `app.routes.ts`), with the generated tree under `src/app/`. `app.config.ts`, `app.component.ts`
   *  and `app.routes.ts` are seeds, written once; `app.routes.generated.ts` and
   *  `shell/app-shell.component.ts` are owned, rewritten on every run.
   *
   *  Off, the output directory is a folder inside an Angular app the consumer already owns: the
   *  generated tree is written at its root, no project or app-shell file is emitted, and the
   *  view routes are exported as one array from `view.routes.ts` for the consumer's own routes
   *  file to spread. The app barrel (`index.ts`) is kept, since it re-exports generated code
   *  rather than configuring an app. */
  scaffold: z.boolean().default(true),

  /** How the scaffolded app is rendered: `csr` (the default) or `ssg`.
   *
   *  `csr` is a browser-only application. `ssg` adds Angular's static prerender setup to the
   *  scaffold: `src/main.server.ts`, `src/app/app.config.server.ts` and
   *  `src/app/app.routes.server.ts` (a seed) and the owned `src/app/app.routes.server.generated.ts`, client hydration in `app.config.ts`, `outputMode: "static"`
   *  and the `server` entry in `angular.json`, and `@angular/ssr` + `@angular/platform-server` in
   *  `package.json`. `ng build` then writes one HTML file per param-less `@View` page that reads no
   *  entity data; every other route renders in the browser.
   *
   *  With `scaffold` off the consumer owns `angular.json` and its server configuration; under
   *  `ssg` the generator emits `view.routes.server.ts` next to `view.routes.ts` for the owning
   *  app's `app.routes.server.ts` to spread. */
  render: z.enum(['csr', 'ssg']).default('csr'),

  /** Where the site is served: an absolute `http(s)` URL, such as `https://example.com`, with an
   *  optional path prefix. The sitemap's `<loc>` entries and the `Sitemap:` line of `robots.txt` are
   *  built from it. Read only when `sitemap` is on. File-only; it has no CLI flag. */
  siteUrl: z.string().min(1).optional(),

  /** Emit `src/sitemap.xml` and `src/robots.txt` under `render: 'ssg'` with the scaffold on, and
   *  the `angular.json` asset entries that copy them to the build output. The sitemap lists the
   *  prerendered `@View` pages. A run that sets it without `siteUrl` fails. Absent, nothing is
   *  emitted. File-only; it has no CLI flag. */
  sitemap: z.boolean().optional(),

});

export type GeneratorConfig = z.infer<typeof GeneratorConfigSchema>;

// ============================================================================
// Default Configuration
// ============================================================================

/** Whether the domain-event surface (bus, handlers, barrel exports) is emitted. */
export function emitsEventSurface(config: Pick<GeneratorConfig, 'generateEvents' | 'eventBusEndpoint'>): boolean {
  return config.generateEvents && config.eventBusEndpoint !== undefined;
}

export const DEFAULT_CONFIG: GeneratorConfig = {
  inputPath: 'target/classes/exeris-metadata',
  outputPath: 'src/app/generated',
  framework: 'angular',
  styling: 'tailwind',
  standalone: true,
  signals: true,
  lazyRoutes: true,
  generateZod: true,
  generateServices: true,
  generateForms: true,
  generateLists: true,
  generateDetails: true,
  generateStores: true,
  generateSagas: true,
  generateEvents: true,
  apiBasePath: '',
  appName: 'Exeris Foundation',
  backend: 'KERNEL',
  overwrite: false,
  dryRun: false,
  verbose: false,
  peers: [],
  generateTests: false,
  customBlocks: {},
  customBlocksDir: 'src/app/blocks',
  viewHeading: 'title',
  viewHeadings: {},
  scaffold: true,
  render: 'csr',
};

/** The generators that emit per-entity output; the views-only preset turns each of them off. */
const ENTITY_GENERATOR_KEYS = [
  'generateZod',
  'generateServices',
  'generateForms',
  'generateLists',
  'generateDetails',
  'generateStores',
  'generateSagas',
  'generateEvents',
  'generateTests',
] as const;

/**
 * The configuration `exeris-gen init` writes.
 *
 * The default preset is DEFAULT_CONFIG. `viewsOnly` is the preset for `@View` pages generated into
 * an app the consumer owns: every entity generator off and the scaffold off, so a run emits the
 * pages, their routes and the view-routes aggregate. `appName` replaces the default name in
 * either preset. Keys keep DEFAULT_CONFIG's order, so the written file depends on the options only.
 */
export function initConfig(options: { viewsOnly?: boolean; appName?: string } = {}): GeneratorConfig {
  const config: GeneratorConfig = { ...DEFAULT_CONFIG };
  if (options.viewsOnly) {
    for (const key of ENTITY_GENERATOR_KEYS) config[key] = false;
    config.scaffold = false;
  }
  if (options.appName !== undefined) config.appName = options.appName;
  return config;
}

/**
 * Turns parsed CLI options into config overrides, keeping only the flags the user actually
 * **passed**.
 *
 * `loadConfig` merges overrides with a spread, so a key that is always PRESENT always wins,
 * whatever its value. Commander fills every option that declares a default — and every option
 * here does, `--no-*` booleans included, where "absent" and "explicitly true" are the same value.
 * An override object built from every option would make `exeris-codegen.json` inert for these
 * fields — whatever it declared would be overwritten by a CLI default the user never typed — so
 * only passed flags are included.
 *
 * `wasPassed` is commander's `getOptionValueSource(key) === 'cli'`, injected rather than imported
 * so this stays unit-testable without building a `Command`. Anything not passed is omitted, not
 * set to `undefined`: the spread would still overwrite the file's value, and the schema default
 * would then fill it in.
 */
export function cliOverrides(
  options: Record<string, unknown>,
  wasPassed: (optionKey: string) => boolean,
): Partial<GeneratorConfig> {
  const overrides: Partial<GeneratorConfig> = {};

  /**
   * `read` is a thunk, not a value: a flag that was not passed must not have its value even
   * *computed*. Eagerly evaluating made `cliOverrides` throw on a malformed `--peer` reference
   * the user never typed — commander cannot produce that state today, which is precisely the kind
   * of "safe by accident" this helper should not rely on.
   *
   * Generic in the config key rather than `Record<string, unknown>` + a cast at the return, so a
   * mismatched optionKey/configKey pair is a compile error instead of something only the
   * "maps every option to its config key" test would catch.
   */
  const take = <K extends keyof GeneratorConfig>(
    optionKey: string,
    configKey: K,
    read: () => GeneratorConfig[K],
  ): void => {
    if (wasPassed(optionKey)) overrides[configKey] = read();
  };

  take('input', 'inputPath', () => options.input as string);
  take('output', 'outputPath', () => options.output as string);
  take('apiBase', 'apiBasePath', () => options.apiBase as string);
  take('appName', 'appName', () => options.appName as string);
  take('framework', 'framework', () => options.framework as GeneratorConfig['framework']);
  take('styling', 'styling', () => options.styling as GeneratorConfig['styling']);
  take('backend', 'backend', () => options.backend as GeneratorConfig['backend']);

  // `--no-x` reads back as `x === false`; the option key is the positive one.
  take('zod', 'generateZod', () => options.zod !== false);
  take('services', 'generateServices', () => options.services !== false);
  take('forms', 'generateForms', () => options.forms !== false);
  take('lists', 'generateLists', () => options.lists !== false);
  take('details', 'generateDetails', () => options.details !== false);
  take('tests', 'generateTests', () => options.tests === true);
  take('scaffold', 'scaffold', () => options.scaffold !== false);
  take('render', 'render', () => options.render as GeneratorConfig['render']);
  take('stores', 'generateStores', () => options.stores !== false);
  take('sagas', 'generateSagas', () => options.sagas !== false);
  take('events', 'generateEvents', () => options.events !== false);

  take('overwrite', 'overwrite', () => options.overwrite === true);
  take('dryRun', 'dryRun', () => options.dryRun === true);
  take('verbose', 'verbose', () => options.verbose === true);

  // Peers carry a parse step, and a malformed reference must fail the run rather than be dropped
  // — but only when the flag was actually passed, which is what the thunk above guarantees.
  take('peer', 'peers', () => ((options.peer as string[] | undefined) ?? []).map(parsePeerRef));

  return overrides;
}

// ============================================================================
// Configuration Loader
// ============================================================================

const CONFIG_FILE_NAMES = [
  'exeris-codegen.json',
  'exeris-codegen.config.json',
  '.exerisrc.json',
];

export function findConfigFile(startDir: string = process.cwd()): string | null {
  let currentDir = resolve(startDir);

  while (currentDir !== dirname(currentDir)) {
    for (const configName of CONFIG_FILE_NAMES) {
      const configPath = join(currentDir, configName);
      if (existsSync(configPath)) {
        return configPath;
      }
    }
    currentDir = dirname(currentDir);
  }

  return null;
}

export function loadConfigFile(configPath: string): Partial<GeneratorConfig> {
  const content = readFileSync(configPath, 'utf-8');
  return JSON.parse(content) as Partial<GeneratorConfig>;
}

export function loadConfig(overrides: Partial<GeneratorConfig> = {}): GeneratorConfig {
  // Start with defaults
  let config: Partial<GeneratorConfig> = { ...DEFAULT_CONFIG };

  // Try to load from config file
  const configFile = findConfigFile();
  if (configFile) {
    const fileConfig = loadConfigFile(configFile);
    config = { ...config, ...fileConfig };
  }

  // Apply CLI overrides
  config = { ...config, ...overrides };

  // Validate and return
  return GeneratorConfigSchema.parse(config);
}

// ============================================================================
// Path Resolution
// ============================================================================

export function resolveInputPath(config: GeneratorConfig): string {
  return resolve(process.cwd(), config.inputPath);
}

export function resolveOutputPath(config: GeneratorConfig): string {
  return resolve(process.cwd(), config.outputPath);
}


