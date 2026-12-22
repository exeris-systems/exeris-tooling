#!/usr/bin/env node

/**
 * Exeris TypeScript Code Generator CLI
 *
 * Generates Angular 22+ frontend code from Exeris domain metadata.
 *
 * Usage:
 *   exeris-gen generate --input <path> --output <path>
 *   exeris-gen init [--views-only] [--app-name <name>]
 *   exeris-gen --help
 */

import { Command } from 'commander';
import pc from 'picocolors';
import { ZodError } from 'zod';
import { writeFileSync, existsSync, readFileSync } from 'node:fs';
import { basename, join, resolve } from 'node:path';
import { planOrphans, planWrites, writeGeneratedFiles, type WriteAction } from './output/writer.js';
import { loadConfig, cliOverrides, initConfig, type GeneratorConfig } from './config.js';
import { findMetadataFiles, loadMetadataFamilies } from './models/metadata-files.js';
import { resolvePeerContracts, type PeerContract } from './peers/peer-contract.js';
import { buildGeneratedFiles, SEED_PATHS } from './orchestrator.js';

import { resolveCustomBlocks } from './custom-blocks.js';
import { notFoundView, viewReadsEntityData } from './generators/angular/view-gen.js';
import type { ViewMetadata } from './models/domain-model.js';
import { getStrategy } from './core/backend-strategy.js';

// The package's own manifest is the single source of the CLI version. It sits one directory above
// both src/ (tsx) and dist/ (built), and npm always ships it, so the relative URL resolves in each.
const VERSION: string = (
  JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')) as { version: string }
).version;

// ============================================================================
// CLI Setup
// ============================================================================

/** A refused config is reported as its issue messages, each naming its key, not as the raw ZodError JSON. */
function errorText(error: unknown): string {
  if (error instanceof ZodError) {
    return error.issues
      .map((issue) => {
        const key = issue.path.join('.');
        return key === '' || issue.message.startsWith(key) ? issue.message : `${key}: ${issue.message}`;
      })
      .join('\n');
  }
  return error instanceof Error ? error.message : String(error);
}

const program = new Command();

program
  .name('exeris-gen')
  .description('Exeris Frontend Code Generator for Angular 22+')
  .version(VERSION);

// ============================================================================
// Generate Command
// ============================================================================

program
  .command('generate')
  .alias('gen')
  .description('Generate frontend code from domain metadata')
  .option('-i, --input <path>', 'Input path for metadata JSON files', 'target/classes/exeris-metadata')
  .option('-o, --output <path>', 'Output directory for generated code', 'src/app/generated')
  .option(
    '--api-base <path>',
    'Prefix in front of every generated service URL. Default empty: the emitted client '
      + 'requests exactly what the emitted kernel router serves.',
  )
  .option('--app-name <name>', 'Application name (app title, route titles, package name)', 'Exeris Foundation')
  .option('--framework <name>', 'Target framework (angular — the only one emitted; any other value is refused)', 'angular')
  .option('--styling <name>', 'Style system (tailwind, material, bootstrap, none) — accepted and printed, no generator reads it', 'tailwind')
  .option('--backend <name>', 'Backend target (KERNEL — the only supported target)', 'KERNEL')
  .option('--no-zod', 'Skip Zod schema generation')
  .option('--no-services', 'Skip service generation')
  .option('--no-forms', 'Skip form component generation')
  .option('--no-lists', 'Skip list component generation')
  .option('--no-details', 'Skip detail component generation')
  .option(
    '--tests',
    'Emit specs for the generated surface plus the Vitest runner that executes them '
      + '(adds a test target, tsconfig.spec.json and the vitest + jsdom devDependencies)',
  )
  .option(
    '--no-scaffold',
    'Emit no Angular project or app-shell file: the generated tree is written at the output root, '
      + 'for an app that owns its own package.json, angular.json, app.config.ts and app.routes.ts',
  )
  .option(
    '--render <mode>',
    'How the scaffolded app renders: csr (browser only) or ssg (static prerender of the param-less '
      + '@View pages; adds the Angular server entry, server routes and @angular/ssr)',
    'csr',
  )
  .option('--no-stores', 'Skip Signal store generation')
  .option('--no-sagas', 'Skip Saga UI generation')
  .option('--no-events', 'Skip Event handler generation')
  .option(
    '--peer <name=path|mvn:coordinate>',
    'Import a peer\'s DTOs: <name> is the name YOU give the peer (it becomes the import path), '
      + 'the value its contract directory, its .jar, or mvn:<groupId>:<artifactId>:<version>. Repeatable.',
    (value: string, previous: string[] = []) => [...previous, value],
    [] as string[],
  )
  .option(
    '--overwrite',
    'Also replace existing files no previous run generated, and the files written once for you to edit',
  )
  .option('--dry-run', 'Show what would be generated without writing files')
  .option('-v, --verbose', 'Verbose output')
  .action(async (options: Record<string, unknown>, command: Command) => {
    try {
      // Only the flags actually typed become overrides — see cliOverrides. A CLI default that
      // always wins silently disables exeris-codegen.json, and once disabled it took the
      // deliberate apiBasePath='' fix with it.
      const config = loadConfig(
        cliOverrides(options, (key) => command.getOptionValueSource(key) === 'cli'),
      );

      await runGenerate(config);
    } catch (error) {
      console.error(pc.red('Error:'), errorText(error));
      process.exit(1);
    }
  });

// ============================================================================
// Init Command
// ============================================================================

program
  .command('init')
  .description('Initialize configuration file')
  .option('-f, --force', 'Overwrite existing config file')
  .option(
    '--views-only',
    'Preset for @View pages generated into an app you own: entity generators off, scaffold off',
  )
  .option('--app-name <name>', 'Application name to write into the config (either preset)')
  .action((options: Record<string, unknown>) => {
    const configPath = 'exeris-codegen.json';

    if (existsSync(configPath) && !options.force) {
      console.error(pc.yellow('Config file already exists. Use --force to overwrite.'));
      process.exit(1);
    }

    const config = initConfig({
      viewsOnly: options.viewsOnly === true,
      appName: typeof options.appName === 'string' ? options.appName : undefined,
    });
    writeFileSync(configPath, JSON.stringify(config, null, 2));
    console.log(pc.green('✓'), `Created ${configPath}`);
  });

// ============================================================================
// Generate Logic
// ============================================================================

const DRY_RUN_LABEL: Record<WriteAction, string> = {
  create: 'Would create:',
  rewrite: 'Would rewrite:',
  unchanged: 'Unchanged:',
  'keep-seed': 'Would keep (yours to edit):',
  'skip-unowned': 'Would skip (not generated here):',
};

/**
 * Under `render: 'ssg'`, a run that keeps an existing `angular.json` keeps the browser-only form of
 * the four seeds the static setup changes. With `@angular/ssr` installed the build then succeeds and
 * prerenders nothing, so the run says so. The server routes, the server config and the server entry
 * are written regardless; `angular.json` stands for the four because it is the one that names the
 * server entry. Under any other render mode it names a kept `package.json` whose build script still
 * runs the post-build step that mode does not generate.
 */
function warnKeptCsrScaffold(
  config: GeneratorConfig,
  outputPath: string,
  plan: ReadonlyArray<{ readonly path: string; readonly action: WriteAction }>,
): void {
  if (!config.scaffold) return;
  if (config.render !== 'ssg') {
    warnKeptPostbuildStep(outputPath, plan);
    return;
  }
  const angularJson = plan.find((entry) => entry.path === 'angular.json');
  if (angularJson?.action !== 'keep-seed' && angularJson?.action !== 'skip-unowned') return;
  console.log(
    pc.yellow('render "ssg": angular.json, package.json, tsconfig.app.json and src/app/app.config.ts were kept as they are.'),
    'Until they carry the server entry, @angular/ssr and client hydration, ng build prerenders nothing.',
    'Compare with --dry-run, rerun with --overwrite, or generate into a fresh directory and merge.',
  );
}

/**
 * `proxy.conf.js` is a new seed beside an existing `package.json`, which is kept, so the app's
 * `start` script still passes the proxy config it was written with. A run that creates the proxy
 * and keeps `package.json` names the edit that points `npm start` at it.
 */
function warnKeptProxyStart(plan: ReadonlyArray<{ readonly path: string; readonly action: WriteAction }>): void {
  const proxy = plan.find((entry) => entry.path === 'proxy.conf.js');
  const packageJson = plan.find((entry) => entry.path === 'package.json');
  if (proxy?.action !== 'create') return;
  if (packageJson?.action !== 'keep-seed' && packageJson?.action !== 'skip-unowned') return;
  console.log(
    pc.yellow('proxy.conf.js was written and package.json was kept as it is.'),
    'If its start script passes --proxy-config proxy.conf.json, change it to proxy.conf.js;',
    'proxy.conf.json is not generated and is left in place.',
  );
}

/**
 * A kept `app.routes.ts` that does not import `app.routes.generated` holds the routes it was written
 * with: a view added to the metadata gets no route, and the shell and the prerender list are unused.
 * The run does not fail; it names the entry that carries the edit.
 */
function warnKeptRoutesSeed(
  config: GeneratorConfig,
  outputPath: string,
  plan: ReadonlyArray<{ readonly path: string; readonly action: WriteAction }>,
): void {
  if (!config.scaffold) return;
  const entry = plan.find((e) => e.path === 'src/app/app.routes.ts');
  if (entry?.action !== 'keep-seed' && entry?.action !== 'skip-unowned') return;
  let kept: string;
  try {
    kept = readFileSync(join(outputPath, entry.path), 'utf-8');
  } catch {
    return;
  }
  if (kept.includes('app.routes.generated')) return;
  console.log(
    pc.yellow('src/app/app.routes.ts was kept and does not import app.routes.generated.'),
    'Routes derived from the metadata are written to app.routes.generated.ts on every run, and a view added later is not routed until app.routes.ts spreads generatedRoutes.',
    'See "view routes, navigation and prerendered paths are in files the generator rewrites on every run" in the 0.12.0 train of docs/MIGRATION-0.x-to-1.0.md.',
  );
}

const MIGRATION_NOT_FOUND =
  '"a ** route to a not-found page, and 404.html under render: \'ssg\'" in the 0.12.0 train of docs/MIGRATION-0.x-to-1.0.md';

type WritePlan = ReadonlyArray<{ readonly path: string; readonly action: WriteAction }>;

/** The kept `package.json` of the output tree, or undefined when the run wrote it or it cannot be read. */
function readKeptPackageJson(outputPath: string, plan: WritePlan): string | undefined {
  const entry = plan.find((e) => e.path === 'package.json');
  if (entry?.action !== 'keep-seed' && entry?.action !== 'skip-unowned') return undefined;
  try {
    return readFileSync(join(outputPath, entry.path), 'utf-8');
  } catch {
    return undefined;
  }
}

/**
 * Under `render: 'csr'` the owned `exeris-postbuild.mjs` is pruned. A kept `package.json` whose build
 * script still runs it fails `npm run build`, so the run names the step to remove.
 */
function warnKeptPostbuildStep(outputPath: string, plan: WritePlan): void {
  const kept = readKeptPackageJson(outputPath, plan);
  if (kept === undefined || !kept.includes('exeris-postbuild.mjs')) return;
  console.log(
    pc.yellow('package.json was kept and its build script still runs exeris-postbuild.mjs, which is not generated under render "csr".'),
    'npm run build fails until the script drops the step.',
    `See ${MIGRATION_NOT_FOUND}.`,
  );
}

/**
 * Under `render: 'ssg'` a kept `package.json` whose build script does not run `exeris-postbuild.mjs`
 * builds without writing `404.html`. The run does not fail; it names the entry that carries the edit.
 */
function warnKeptBuildScript(config: GeneratorConfig, outputPath: string, plan: WritePlan): void {
  if (!config.scaffold || config.render !== 'ssg') return;
  const kept = readKeptPackageJson(outputPath, plan);
  if (kept === undefined || kept.includes('exeris-postbuild.mjs')) return;
  console.log(
    pc.yellow('package.json was kept and its build script does not run exeris-postbuild.mjs.'),
    '404.html is not written until the script is "ng build && node exeris-postbuild.mjs".',
    `See ${MIGRATION_NOT_FOUND}.`,
  );
}

/**
 * A not-found view that reads entity data is not prerendered, so `exeris-postbuild.mjs` has no
 * `404/index.html` to copy and the build stops. The run names the view and still emits it.
 */
function warnNotFoundViewNotPrerendered(config: GeneratorConfig, views: ViewMetadata[]): void {
  if (config.render !== 'ssg') return;
  const view = notFoundView(views);
  if (view === undefined || !viewReadsEntityData(view)) return;
  console.log(
    pc.yellow(`View ${view.name} is the not-found page and reads entity data, so it is not prerendered.`),
    'The post-build step that writes 404.html fails the build until the view reads no entity data.',
    `See ${MIGRATION_NOT_FOUND}.`,
  );
}

async function runGenerate(config: GeneratorConfig): Promise<void> {
  const inputPath = resolve(process.cwd(), config.inputPath);
  const outputPath = resolve(process.cwd(), config.outputPath);

  // Get backend strategy info
  const strategy = getStrategy(config.backend);
  const strategyConfig = strategy.getClientConfig();

  console.log(pc.blue('Exeris Code Generator v' + VERSION));
  console.log(pc.dim('─'.repeat(50)));
  console.log(pc.dim('Input:'), inputPath);
  console.log(pc.dim('Output:'), outputPath);
  console.log(pc.dim('Framework:'), config.framework);
  console.log(pc.dim('Backend:'), config.backend, strategyConfig.useHttp3 ? '(HTTP/3)' : '');
  console.log(pc.dim('Styling:'), config.styling);
  console.log(pc.dim('─'.repeat(50)));
  if (config.render === 'ssg' && !config.scaffold) {
    console.log(
      pc.yellow('render "ssg" without the scaffold emits view.routes.server.ts:'),
      'the server entry and builder options belong to the app that owns angular.json; spread viewServerRoutes into app.routes.server.ts',
    );
  }

  // Peer contracts (T42, ADR-048), loaded BEFORE the empty-input return: a declared peer
  // must never be silently dropped, and an app whose whole domain is a peer's is a real
  // shape. Loading fails the run on a missing manifest or a below-floor schemaVersion — a
  // peer contract that cannot be verified is not a weaker contract, and emitting types from
  // it would say otherwise.
  const peers: PeerContract[] = await resolvePeerContracts(config.peers, {
    localRepository: config.mavenLocalRepository,
    repositories: config.mavenRepositories,
  });
  if (peers.length > 0) {
    console.log(pc.green('Peers:'), peers.map((p) => `${p.name} (${p.domains.length} entity/ies)`).join(', '));
  }

  // Find metadata files
  const metadataFiles = findMetadataFiles(inputPath);

  if (metadataFiles.length === 0 && peers.length === 0) {
    // A run with no input deletes nothing. A missing or empty metadata directory is far more often
    // a wrong --input, or a `mvn clean` that has not been followed by a compile, than an app whose
    // every @ExerisDomain was removed, and pruning on it would delete every generated file and
    // release every seed. The output tree and its manifest are left as they are.
    if (!existsSync(inputPath)) {
      console.error(pc.red('Input path does not exist:'), inputPath);
      console.error(pc.dim('Nothing was generated or deleted. Run Maven compile first, or pass --input.'));
      process.exit(1);
    }
    console.error(pc.yellow('No metadata files found in'), inputPath);
    console.log(pc.dim('Nothing was generated or deleted. Make sure to run Maven compile first to generate metadata.'));
    return;
  }

  console.log(pc.green('Found'), metadataFiles.length, 'metadata file(s)');

  // Family split + parse live in models/metadata-files.ts — the peer path (T42) reads a
  // peer's contract through the same loader, which is what makes a peer contract the same
  // input model as the local one rather than a second one (ADR-048 §1).
  const { domains, enums, views } = loadMetadataFamilies(metadataFiles, (family, file) => {
    if (!config.verbose) return;
    const label = family === 'domain' ? '  Loading:' : `  Loading ${family}:`;
    console.log(pc.dim(label), basename(file));
  });

  console.log(pc.green('Loaded'), domains.length, 'domain(s)', '+', enums.length, 'enum(s)', '+', views.length, 'view(s)');

  // Compose what to write (pure step — see orchestrator.ts). T20: per-entity
  // artefacts + the enum module are emitted by the real generators under src/app
  // (one tree); generateAppStructure adds the scaffold only. The presentation-IR
  // views emit one page component + route each (RFC-2026-06-28).
  // CUSTOM block components are resolved here, from the consumer's block directory, so the
  // composition below reads no file (ADR-111, obligation 14).
  const customBlocks = resolveCustomBlocks(views, config, { outputPath, cwd: process.cwd() });
  const generatedFiles = buildGeneratedFiles(domains, enums, { ...config, customBlocks }, views, peers);
  warnNotFoundViewNotPrerendered(config, views);

  // Write files
  console.log(pc.dim('─'.repeat(50)));

  if (config.dryRun) {
    console.log(pc.yellow('Dry run - no files written'));
    const dryPlan = planWrites(outputPath, generatedFiles, { overwrite: config.overwrite });
    for (const entry of dryPlan) {
      console.log(pc.dim(`  ${DRY_RUN_LABEL[entry.action]}`), entry.path);
    }
    warnKeptCsrScaffold(config, outputPath, dryPlan);
    warnKeptProxyStart(dryPlan);
    warnKeptRoutesSeed(config, outputPath, dryPlan);
    warnKeptBuildScript(config, outputPath, dryPlan);
    const orphans = planOrphans(outputPath, generatedFiles, SEED_PATHS);
    for (const path of orphans.prune) {
      console.log(pc.dim('  Would prune:'), path);
    }
    for (const path of orphans.release) {
      console.log(pc.dim('  Would release (kept, no longer generated):'), path);
    }
  } else {
    // Ownership is the previous run's manifest (output/writer.ts): an owned file is rewritten when it
    // differs, an owned seed file is kept, and an existing file the manifest does not record is
    // replaced only under --overwrite. Orphans are pruned, orphaned seeds released, and this run's
    // manifest recorded.
    const { plan, pruned, released } = writeGeneratedFiles(outputPath, generatedFiles, {
      overwrite: config.overwrite,
      seedPaths: SEED_PATHS,
    });
    const count = (action: WriteAction): number => plan.filter((entry) => entry.action === action).length;
    warnKeptCsrScaffold(config, outputPath, plan);
    warnKeptProxyStart(plan);
    warnKeptRoutesSeed(config, outputPath, plan);
    warnKeptBuildScript(config, outputPath, plan);

    for (const entry of plan) {
      if (entry.action === 'create' || entry.action === 'rewrite') {
        console.log(pc.green('  ✓'), basename(entry.path));
      } else if (config.verbose && entry.action === 'skip-unowned') {
        console.log(pc.yellow('  Skipped (not generated here):'), entry.path);
      } else if (config.verbose && entry.action === 'keep-seed') {
        console.log(pc.dim('  Kept (yours to edit):'), entry.path);
      }
    }

    console.log(pc.dim('─'.repeat(50)));
    console.log(pc.green('Generated:'), count('create') + count('rewrite'), 'file(s)');
    if (count('unchanged') > 0) {
      console.log(pc.dim('Unchanged:'), count('unchanged'), 'file(s)');
    }
    if (count('keep-seed') > 0) {
      console.log(pc.dim('Kept:'), count('keep-seed'), 'file(s) written once for you to edit (use --overwrite to replace)');
    }
    if (count('skip-unowned') > 0) {
      console.log(
        pc.yellow('Skipped:'),
        count('skip-unowned'),
        'existing file(s) a previous run did not generate (use --overwrite to replace them)',
      );
    }
    if (pruned > 0) {
      console.log(pc.yellow('Pruned:'), pruned, 'orphaned file(s)');
    }
    if (released.length > 0) {
      console.log(pc.yellow('Released:'), released.length, 'file(s) (kept, no longer generated)');
      for (const path of released) {
        console.log(pc.dim('  Released:'), path);
      }
    }
  }

  console.log(pc.green('✓'), 'Done');
}

// ============================================================================
// Run CLI
// ============================================================================

program.parse();
