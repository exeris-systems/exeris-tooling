/**
 * The `exeris-gen generate` command, run as a process: the guards that live in the CLI shell.
 *
 * Pinned: a missing or empty metadata directory generates and deletes nothing (the output tree and
 * its manifest are left as they are, a missing directory fails the run); `--dry-run` names the files
 * it would prune and release, and changes nothing.
 */

import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { MANIFEST_NAME } from '../src/output/manifest.js';

const pkgRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const cli = join(pkgRoot, 'src', 'index.ts');
const tsx = pathToFileURL(join(pkgRoot, 'node_modules', 'tsx', 'dist', 'loader.mjs')).href;

let work: string;

beforeEach(() => {
  work = mkdtempSync(join(tmpdir(), 'exeris-cli-'));
  // A config file in the working directory, so no file above it is picked up.
  writeFileSync(join(work, 'exeris-codegen.json'), '{}');
});

afterEach(() => {
  rmSync(work, { recursive: true, force: true });
});

function generate(...args: string[]): { status: number | null; output: string } {
  const run = spawnSync(process.execPath, ['--import', tsx, cli, 'generate', ...args], {
    cwd: work,
    encoding: 'utf-8',
    env: { ...process.env, NO_COLOR: '1' },
  });
  return { status: run.status, output: `${run.stdout}${run.stderr}` };
}

function view(dir: string, name: string): void {
  mkdirSync(dir, { recursive: true });
  writeFileSync(
    join(dir, `view_${name}.json`),
    JSON.stringify({
      name,
      packageName: 'com.site',
      qualifiedName: `com.site.${name}`,
      view: { name, route: name.toLowerCase(), regions: [] },
    }),
  );
}

describe('exeris-gen generate', () => {
  it.each(['react', 'vue'])('refuses --framework %s and writes nothing', (framework) => {
    view(join(work, 'meta'), 'About');
    const run = generate('-i', 'meta', '-o', 'out', '--framework', framework);
    expect(run.status).toBe(1);
    expect(run.output).toContain(`framework '${framework}' is not served`);
    expect(existsSync(join(work, 'out'))).toBe(false);
  });

  it('accepts --framework angular', () => {
    view(join(work, 'meta'), 'About');
    expect(generate('-i', 'meta', '-o', 'out', '--framework', 'angular').status).toBe(0);
  });

  it('fails on a missing metadata directory and deletes nothing', () => {
    view(join(work, 'meta'), 'About');
    expect(generate('-i', 'meta', '-o', 'out').status).toBe(0);
    const manifest = readFileSync(join(work, 'out', MANIFEST_NAME), 'utf-8');

    const run = generate('-i', 'missing', '-o', 'out');

    expect(run.status).toBe(1);
    expect(run.output).toContain('Input path does not exist');
    expect(existsSync(join(work, 'out', 'package.json'))).toBe(true);
    expect(existsSync(join(work, 'out', 'src/app/pages/about.component.ts'))).toBe(true);
    expect(readFileSync(join(work, 'out', MANIFEST_NAME), 'utf-8')).toBe(manifest);
  });

  it('generates and deletes nothing for an empty metadata directory', () => {
    view(join(work, 'meta'), 'About');
    generate('-i', 'meta', '-o', 'out');
    mkdirSync(join(work, 'empty'));

    const run = generate('-i', 'empty', '-o', 'out');

    expect(run.status).toBe(0);
    expect(run.output).toContain('Nothing was generated or deleted');
    expect(existsSync(join(work, 'out', 'src/app/pages/about.component.ts'))).toBe(true);
  });

  it('names what --dry-run would prune and release, and changes nothing', () => {
    view(join(work, 'meta'), 'About');
    view(join(work, 'meta'), 'Pricing');
    generate('-i', 'meta', '-o', 'out');
    rmSync(join(work, 'meta', 'view_Pricing.json'));
    const manifest = readFileSync(join(work, 'out', MANIFEST_NAME), 'utf-8');

    const pruning = generate('-i', 'meta', '-o', 'out', '--dry-run');

    expect(pruning.status).toBe(0);
    expect(pruning.output).toContain('Would prune: src/app/pages/pricing.component.ts');
    expect(pruning.output).toContain('Would prune: src/app/pages/pricing.route.ts');
    expect(existsSync(join(work, 'out', 'src/app/pages/pricing.component.ts'))).toBe(true);
    expect(readFileSync(join(work, 'out', MANIFEST_NAME), 'utf-8')).toBe(manifest);

    const releasing = generate('-i', 'meta', '-o', 'out', '--dry-run', '--no-scaffold');

    expect(releasing.output).toContain('Would release (kept, no longer generated): package.json');
    expect(releasing.output).toContain('Would prune: src/app/pages/about.component.ts');
    expect(existsSync(join(work, 'out', 'package.json'))).toBe(true);
  });

  it('names the start-script edit when proxy.conf.js is written beside a kept package.json', () => {
    mkdirSync(join(work, 'meta'), { recursive: true });
    writeFileSync(
      join(work, 'meta', 'Order.json'),
      JSON.stringify({ entityName: 'Order', packageName: 'com.shop', fields: [{ name: 'id', type: 'java.util.UUID' }] }),
    );
    expect(generate('-i', 'meta', '-o', 'out').status).toBe(0);
    const rerun = generate('-i', 'meta', '-o', 'out');
    expect(rerun.output).not.toContain('proxy.conf.js was written');

    // An owned package.json whose start script passes proxy.conf.json, and no proxy.conf.js on disk.
    rmSync(join(work, 'out', 'proxy.conf.js'));
    writeFileSync(join(work, 'out', 'package.json'), '{"scripts":{"start":"ng serve --proxy-config proxy.conf.json"}}');

    const dry = generate('-i', 'meta', '-o', 'out', '--dry-run');
    expect(dry.output).toContain('Would create: proxy.conf.js');
    expect(dry.output).toContain('proxy.conf.js was written and package.json was kept as it is.');

    const run = generate('-i', 'meta', '-o', 'out');
    expect(run.status).toBe(0);
    expect(run.output).toContain('change it to proxy.conf.js');
    expect(readFileSync(join(work, 'out', 'package.json'), 'utf-8')).toContain('proxy.conf.json');
    expect(existsSync(join(work, 'out', 'proxy.conf.js'))).toBe(true);
  });

  it('emits view.routes.server.ts under --render ssg without the scaffold and warns what the app has to wire', () => {
    view(join(work, 'meta'), 'About');

    const run = generate('-i', 'meta', '-o', 'out', '--no-scaffold', '--render', 'ssg', '--dry-run');

    expect(run.status).toBe(0);
    expect(run.output).toContain('render "ssg" without the scaffold emits view.routes.server.ts');
    expect(run.output).toContain('the server entry and builder options belong to the app that owns angular.json');
    expect(run.output).toContain('Would create: view.routes.server.ts');
    expect(run.output).not.toContain('main.server.ts');
  });

  it('emits the server files under --render ssg', () => {
    view(join(work, 'meta'), 'About');

    const run = generate('-i', 'meta', '-o', 'out', '--render', 'ssg', '--dry-run');

    expect(run.status).toBe(0);
    expect(run.output).not.toContain('without the scaffold');
    expect(run.output).toContain('Would create: src/main.server.ts');
    expect(run.output).toContain('Would create: src/app/app.routes.server.ts');
  });

  it('warns when a kept app.routes.ts does not import app.routes.generated, and not when it does', () => {
    view(join(work, 'meta'), 'About');
    expect(generate('-i', 'meta', '-o', 'out').status).toBe(0);
    const fresh = generate('-i', 'meta', '-o', 'out');
    expect(fresh.output).not.toContain('does not import app.routes.generated');

    // A kept seed that does not import app.routes.generated.
    writeFileSync(join(work, 'out', 'src/app/app.routes.ts'), "export const routes = [];\n");
    const dry = generate('-i', 'meta', '-o', 'out', '--dry-run');
    expect(dry.output).toContain('src/app/app.routes.ts was kept and does not import app.routes.generated.');

    const run = generate('-i', 'meta', '-o', 'out');
    expect(run.status).toBe(0);
    expect(run.output).toContain('docs/migration/0.12.0/ts-07-view-routes-and-navigation-owned.md');
    expect(readFileSync(join(work, 'out', 'src/app/app.routes.ts'), 'utf-8')).toBe('export const routes = [];\n');
  });

  it('warns when render ssg keeps the browser-only angular.json of an existing app', () => {
    view(join(work, 'meta'), 'About');
    expect(generate('-i', 'meta', '-o', 'out').status).toBe(0);

    const dry = generate('-i', 'meta', '-o', 'out', '--render', 'ssg', '--dry-run');
    expect(dry.output).toContain('Would keep (yours to edit): angular.json');
    expect(dry.output).toContain('render "ssg": angular.json, package.json, tsconfig.app.json');

    const run = generate('-i', 'meta', '-o', 'out', '--render', 'ssg');
    expect(run.status).toBe(0);
    expect(run.output).toContain('render "ssg": angular.json, package.json, tsconfig.app.json');
    expect(run.output).toContain('ng build prerenders nothing');
    expect(readFileSync(join(work, 'out', 'angular.json'), 'utf-8')).not.toContain('outputMode');
    expect(existsSync(join(work, 'out', 'src/app/app.routes.server.ts'))).toBe(true);
  });

  it('warns when render ssg skips an angular.json no previous run generated', () => {
    view(join(work, 'meta'), 'About');
    mkdirSync(join(work, 'out'), { recursive: true });
    writeFileSync(join(work, 'out', 'angular.json'), '{}');

    const run = generate('-i', 'meta', '-o', 'out', '--render', 'ssg', '--dry-run');

    expect(run.output).toContain('Would skip (not generated here): angular.json');
    expect(run.output).toContain('render "ssg": angular.json, package.json, tsconfig.app.json');
  });

  it('gives no kept-scaffold warning on a fresh ssg run, nor under --overwrite', () => {
    view(join(work, 'meta'), 'About');

    const fresh = generate('-i', 'meta', '-o', 'out', '--render', 'ssg');
    expect(fresh.status).toBe(0);
    expect(fresh.output).not.toContain('ng build prerenders nothing');
    expect(readFileSync(join(work, 'out', 'angular.json'), 'utf-8')).toContain('"outputMode": "static"');

    generate('-i', 'meta', '-o', 'csr-first');
    const overwritten = generate('-i', 'meta', '-o', 'csr-first', '--render', 'ssg', '--overwrite');
    expect(overwritten.output).not.toContain('ng build prerenders nothing');
    expect(readFileSync(join(work, 'csr-first', 'angular.json'), 'utf-8')).toContain('"outputMode": "static"');
  });

  it('warns when render ssg keeps a package.json whose build script does not run exeris-postbuild.mjs', () => {
    view(join(work, 'meta'), 'About');
    expect(generate('-i', 'meta', '-o', 'out', '--render', 'ssg').status).toBe(0);
    const pkgPath = join(work, 'out', 'package.json');
    const original = readFileSync(pkgPath, 'utf-8');
    expect(original).toContain('node exeris-postbuild.mjs');

    const fresh = generate('-i', 'meta', '-o', 'out', '--render', 'ssg');
    expect(fresh.output).not.toContain('does not run exeris-postbuild.mjs');

    writeFileSync(pkgPath, original.replace('ng build && node exeris-postbuild.mjs', 'ng build'));
    const dry = generate('-i', 'meta', '-o', 'out', '--render', 'ssg', '--dry-run');
    expect(dry.output).toContain('package.json was kept and its build script does not run exeris-postbuild.mjs.');
    const run = generate('-i', 'meta', '-o', 'out', '--render', 'ssg');
    expect(run.status).toBe(0);
    expect(run.output).toContain('docs/migration/0.12.0/ts-08-not-found-route-and-404-html.md');
    expect(readFileSync(pkgPath, 'utf-8')).not.toContain('exeris-postbuild.mjs');
  });

  it('gives no build-script warning when the package.json is written by the run, or under csr', () => {
    view(join(work, 'meta'), 'About');
    const fresh = generate('-i', 'meta', '-o', 'out', '--render', 'ssg');
    expect(fresh.output).not.toContain('does not run exeris-postbuild.mjs');

    generate('-i', 'meta', '-o', 'csr');
    writeFileSync(join(work, 'csr', 'package.json'), '{"scripts":{"build":"ng build"}}');
    const csr = generate('-i', 'meta', '-o', 'csr');
    expect(csr.status).toBe(0);
    expect(csr.output).not.toContain('exeris-postbuild.mjs');
  });

  it('warns when render csr keeps a package.json whose build script still runs exeris-postbuild.mjs', () => {
    view(join(work, 'meta'), 'About');
    expect(generate('-i', 'meta', '-o', 'out', '--render', 'ssg').status).toBe(0);

    const run = generate('-i', 'meta', '-o', 'out');
    expect(run.status).toBe(0);
    expect(run.output).toContain('package.json was kept and its build script still runs exeris-postbuild.mjs');
    expect(existsSync(join(work, 'out', 'exeris-postbuild.mjs'))).toBe(false);
    expect(readFileSync(join(work, 'out', 'package.json'), 'utf-8')).toContain('exeris-postbuild.mjs');
  });

  it('warns under render ssg that a not-found view reading entity data is not prerendered', () => {
    mkdirSync(join(work, 'meta'), { recursive: true });
    writeFileSync(
      join(work, 'meta', 'view_Gone.json'),
      JSON.stringify({
        name: 'Gone',
        packageName: 'com.site',
        qualifiedName: 'com.site.Gone',
        view: {
          name: 'Gone',
          route: '404',
          regions: [
            { components: [{ type: 'LIST', binding: { source: 'ENTITY', ref: 'Order' } }] },
          ],
        },
      }),
    );

    const ssg = generate('-i', 'meta', '-o', 'out', '--render', 'ssg', '--dry-run');
    expect(ssg.status).toBe(0);
    expect(ssg.output).toContain('View Gone is the not-found page and reads entity data');

    const csr = generate('-i', 'meta', '-o', 'out2', '--dry-run');
    expect(csr.output).not.toContain('is the not-found page and reads entity data');
  });

  it('names the files it releases in the summary', () => {
    view(join(work, 'meta'), 'About');
    generate('-i', 'meta', '-o', 'out');

    const run = generate('-i', 'meta', '-o', 'out', '--no-scaffold');

    expect(run.status).toBe(0);
    expect(run.output).toMatch(/Released: \d+ file\(s\) \(kept, no longer generated\)/);
    expect(run.output).toContain('Released: package.json');
    expect(existsSync(join(work, 'out', 'package.json'))).toBe(true);
  });

  it('shows a file a pre-ownership manifest lists but the run does not take over, under --dry-run', () => {
    view(join(work, 'meta'), 'About');
    mkdirSync(join(work, 'out', 'pages'), { recursive: true });
    writeFileSync(join(work, 'out', 'pages', 'about.component.ts'), 'hand-written');
    writeFileSync(
      join(work, 'out', MANIFEST_NAME),
      '# Exeris Tooling generated-output manifest - DO NOT EDIT MANUALLY\npages/about.component.ts\n',
    );

    const run = generate('-i', 'meta', '-o', 'out', '--no-scaffold', '--dry-run');

    expect(run.output).toContain('Would skip (not generated here): pages/about.component.ts');
    expect(run.output).toContain('Would create: pages/about.route.ts');
  });

  describe('CUSTOM blocks', () => {
    function customView(dir: string, customType: string): void {
      mkdirSync(dir, { recursive: true });
      writeFileSync(
        join(dir, 'view_Home.json'),
        JSON.stringify({
          name: 'Home',
          packageName: 'com.site',
          qualifiedName: 'com.site.Home',
          view: { name: 'Home', route: 'home', regions: [{ components: [{ type: 'CUSTOM', customType }] }] },
        }),
      );
    }

    it('imports the component found in the block directory into the generated page', () => {
      customView(join(work, 'meta'), 'StatTile');
      const blocks = join(work, 'out', 'src', 'app', 'blocks');
      mkdirSync(blocks, { recursive: true });
      writeFileSync(
        join(blocks, 'tile.ts'),
        "@Component({ selector: 'stat-tile', template: '' })\nexport class StatTileComponent {}\n",
      );

      const run = generate('-i', 'meta', '-o', 'out');

      expect(run.status).toBe(0);
      const page = readFileSync(join(work, 'out', 'src', 'app', 'pages', 'home.component.ts'), 'utf-8');
      expect(page).toContain("import { StatTileComponent } from '../blocks/tile';");
    });

    it('fails naming the customType, the selector and the directory when no component declares it', () => {
      customView(join(work, 'meta'), 'StatTile');

      const run = generate('-i', 'meta', '-o', 'out');

      expect(run.status).not.toBe(0);
      expect(run.output).toContain("customType 'StatTile'");
      expect(run.output).toContain("selector 'stat-tile'");
      expect(run.output).toContain(join(work, 'out', 'src', 'app', 'blocks'));
    });
  });
});
