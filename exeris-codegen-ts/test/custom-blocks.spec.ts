import { mkdirSync, mkdtempSync, rmSync, writeFileSync, readdirSync, symlinkSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, sep } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { customTypesOf, isInside, maskNonCode, resolveCustomBlocks } from '../src/custom-blocks.js';
import { GeneratorConfigSchema } from '../src/config.js';
import { buildGeneratedFiles } from '../src/orchestrator.js';
import { ViewMetadataSchema } from '../src/models/domain-model.js';

const component = (selector: string, klass: string): string =>
  `import { Component } from '@angular/core';\n\n@Component({\n  selector: '${selector}',\n  template: '',\n})\nexport class ${klass} {}\n`;

const viewWith = (...types: string[]) =>
  ViewMetadataSchema.parse({
    name: 'Home',
    regions: [{ components: [{ type: 'GRID', children: types.map((customType) => ({ type: 'CUSTOM', customType })) }] }],
  });

/** Whether this file system maps two names that differ only by case to one file. */
function caseInsensitive(): boolean {
  const dir = mkdtempSync(join(tmpdir(), 'v7-custom-blocks-case-'));
  try {
    writeFileSync(join(dir, 'a.txt'), '');
    return existsSync(join(dir, 'A.txt'));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

/** Whether a symbolic link can be created here. */
function canSymlink(): boolean {
  const dir = mkdtempSync(join(tmpdir(), 'v7-custom-blocks-link-'));
  try {
    writeFileSync(join(dir, 't'), '');
    symlinkSync(join(dir, 't'), join(dir, 'l'));
    return true;
  } catch {
    return false;
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

describe('resolveCustomBlocks', () => {
  let root: string;
  let blocks: string;

  const config = (extra: Record<string, unknown> = {}) => GeneratorConfigSchema.parse({ outputPath: 'out', ...extra });
  const where = () => ({ outputPath: join(root, 'out'), cwd: root });
  const put = (name: string, content: string): void => {
    mkdirSync(blocks, { recursive: true });
    writeFileSync(join(blocks, name), content);
  };

  beforeEach(() => {
    root = mkdtempSync(join(tmpdir(), 'v7-custom-blocks-spec-'));
    blocks = join(root, 'out', 'src', 'app', 'blocks');
  });
  afterEach(() => rmSync(root, { recursive: true, force: true }));

  it('collects the customTypes of every view, nested, sorted and distinct', () => {
    expect(customTypesOf([viewWith('Zed', 'Alpha', 'Zed')])).toEqual(['Alpha', 'Zed']);
  });

  it('resolves a customType from the file that declares its selector, whatever the file is called', () => {
    put('whatever.ts', component('stat-tile', 'StatTileComponent'));
    const resolved = resolveCustomBlocks([viewWith('StatTile')], config(), where());
    expect(resolved).toEqual({ StatTile: { import: '../blocks/whatever', symbol: 'StatTileComponent' } });
  });

  it('takes the first exported class after the selector literal', () => {
    put('a.ts', `export class Props {}\n${component('stat-tile', 'First')}\nexport class Second {}\n`);
    expect(resolveCustomBlocks([viewWith('StatTile')], config(), where()).StatTile.symbol).toBe('First');
  });

  it('matches the kebab-cased simple name of a qualified customType', () => {
    put('a.ts', component('price-tag', 'PriceTagComponent'));
    expect(resolveCustomBlocks([viewWith('com.shop.PriceTag')], config(), where())['com.shop.PriceTag'].symbol).toBe('PriceTagComponent');
  });

  it('lets a customBlocks entry win and does not look its customType up', () => {
    const entry = { import: './elsewhere', symbol: 'Elsewhere' };
    const resolved = resolveCustomBlocks([viewWith('StatTile')], config({ customBlocks: { StatTile: entry } }), where());
    expect(resolved).toEqual({ StatTile: entry });
  });

  it('fails with no match, naming the customType, the selector and the directory', () => {
    put('other.ts', component('other', 'Other'));
    const run = () => resolveCustomBlocks([viewWith('StatTile')], config(), where());
    expect(run).toThrow(/customType 'StatTile'/);
    expect(run).toThrow(/selector 'stat-tile'/);
    expect(run).toThrow(new RegExp(blocks.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')));
  });

  it('fails when the directory does not exist', () => {
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/does not exist/);
  });

  it('fails on more than one match, naming the files in code-unit order', () => {
    put('b.ts', component('stat-tile', 'B'));
    put('Z.ts', component('stat-tile', 'Upper'));
    put('a.ts', component('stat-tile', 'A'));
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/Z\.ts, a\.ts, b\.ts/);
  });

  it.skipIf(caseInsensitive())('fails on two files whose names differ only by case', () => {
    put('b.ts', component('stat-tile', 'Lower'));
    put('B.ts', component('stat-tile', 'Upper'));
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/B\.ts, b\.ts/);
  });

  it('ignores spec files, other extensions, sub-directories and a selector of another case', () => {
    put('a.spec.ts', component('stat-tile', 'Spec'));
    put('a.js', component('stat-tile', 'Js'));
    put('Upper.ts', component('Stat-Tile', 'Upper'));
    mkdirSync(join(blocks, 'nested'));
    writeFileSync(join(blocks, 'nested', 'n.ts'), component('stat-tile', 'Nested'));
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/no \*\.ts file/);
  });

  it('fails when no exported class follows the selector', () => {
    put('a.ts', `export class Before {}\n@Component({ selector: 'stat-tile' })\nclass Hidden {}\n`);
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/no exported class follows/);
  });

  it('reads a configured directory and computes the import from the emitted pages directory', () => {
    mkdirSync(join(root, 'out', 'src', 'ui', 'deep'), { recursive: true });
    writeFileSync(join(root, 'out', 'src', 'ui', 'deep', 'x.ts'), component('stat-tile', 'X'));
    const resolved = resolveCustomBlocks([viewWith('StatTile')], config({ customBlocksDir: 'src/ui/deep' }), where());
    expect(resolved.StatTile.import).toBe('../../ui/deep/x');
  });

  it('with the scaffold off reads under the working directory and imports from pages beside the output', () => {
    mkdirSync(join(root, 'src', 'app', 'blocks'), { recursive: true });
    writeFileSync(join(root, 'src', 'app', 'blocks', 'x.ts'), component('stat-tile', 'X'));
    const resolved = resolveCustomBlocks(
      [viewWith('StatTile')],
      config({ scaffold: false, outputPath: 'src/app/generated' }),
      { outputPath: join(root, 'src', 'app', 'generated'), cwd: root },
    );
    expect(resolved.StatTile.import).toBe('../../blocks/x');
  });

  it('refuses a directory that climbs out of the app root or is absolute', () => {
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config({ customBlocksDir: '../../elsewhere' }), where())).toThrow(/leaves the app root/);
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config({ customBlocksDir: root }), where())).toThrow(/absolute/);
  });

  it('refuses a directory that is a symbolic link out of the app root', () => {
    const outside = mkdtempSync(join(tmpdir(), 'v7-custom-blocks-outside-'));
    try {
      writeFileSync(join(outside, 'x.ts'), component('stat-tile', 'X'));
      mkdirSync(join(root, 'out'), { recursive: true });
      symlinkSync(outside, join(root, 'out', 'linked'));
      expect(() => resolveCustomBlocks([viewWith('StatTile')], config({ customBlocksDir: 'linked' }), where())).toThrow(/symbolic link/);
    } finally {
      rmSync(outside, { recursive: true, force: true });
    }
  });

  it('reads no directory when every customType has an entry, and writes nothing into it', () => {
    put('a.ts', component('stat-tile', 'A'));
    const before = readdirSync(blocks);
    const entry = { import: './elsewhere', symbol: 'Elsewhere' };
    // A directory that would be refused if it were resolved: a run that reads none never refuses it.
    const run = () =>
      resolveCustomBlocks([viewWith('StatTile')], config({ customBlocks: { StatTile: entry }, customBlocksDir: '../../elsewhere' }), where());
    expect(run).not.toThrow();
    expect(run()).toEqual({ StatTile: entry });
    expect(readdirSync(blocks)).toEqual(before);
  });

  it('accepts a directory whose name starts with two dots and refuses a real escape', () => {
    mkdirSync(join(root, 'out', '..blocks'), { recursive: true });
    writeFileSync(join(root, 'out', '..blocks', 'x.ts'), component('stat-tile', 'X'));
    const resolved = resolveCustomBlocks([viewWith('StatTile')], config({ customBlocksDir: '..blocks' }), where());
    expect(resolved.StatTile.symbol).toBe('X');
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config({ customBlocksDir: '..' }), where())).toThrow(/leaves the app root/);
    expect(() => resolveCustomBlocks([viewWith('StatTile')], config({ customBlocksDir: `..${sep}out2` }), where())).toThrow(/leaves the app root/);
  });

  it('isInside keeps a child named with two dots and refuses the parent', () => {
    expect(isInside('/r', '/r/..blocks')).toBe(true);
    expect(isInside('/r', '/r')).toBe(true);
    expect(isInside('/r', '/')).toBe(false);
    expect(isInside('/r', '/r/../x')).toBe(false);
  });

  describe.skipIf(!canSymlink())('symbolic links to component files', () => {
    it('follows a link whose target is inside the app root', () => {
      mkdirSync(join(root, 'out', 'src', 'lib'), { recursive: true });
      writeFileSync(join(root, 'out', 'src', 'lib', 'real.ts'), component('stat-tile', 'Linked'));
      mkdirSync(blocks, { recursive: true });
      symlinkSync(join(root, 'out', 'src', 'lib', 'real.ts'), join(blocks, 'linked.ts'));
      const resolved = resolveCustomBlocks([viewWith('StatTile')], config(), where());
      expect(resolved).toEqual({ StatTile: { import: '../blocks/linked', symbol: 'Linked' } });
    });

    it('ignores a link whose target is outside the app root', () => {
      const outside = mkdtempSync(join(tmpdir(), 'v7-custom-blocks-outside-'));
      try {
        writeFileSync(join(outside, 'real.ts'), component('stat-tile', 'Outside'));
        mkdirSync(blocks, { recursive: true });
        symlinkSync(join(outside, 'real.ts'), join(blocks, 'linked.ts'));
        expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/no \*\.ts file/);
      } finally {
        rmSync(outside, { recursive: true, force: true });
      }
    });

    it('ignores a link that does not resolve', () => {
      mkdirSync(blocks, { recursive: true });
      symlinkSync(join(root, 'missing.ts'), join(blocks, 'dangling.ts'));
      expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/no \*\.ts file/);
    });
  });

  describe('selector lookup reads code only', () => {
    it('does not match a selector in a line comment or a block comment', () => {
      put('a.ts', `// selector: 'stat-tile'\n/* selector: 'stat-tile' */\n${component('other', 'Other')}`);
      expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/no \*\.ts file/);
    });

    it('does not match a selector written inside a string of another property', () => {
      put('a.ts', `@Component({\n  selector: 'other',\n  template: "selector: 'stat-tile'",\n  styles: \`selector: 'stat-tile'\`,\n})\nexport class Other {}\n`);
      expect(() => resolveCustomBlocks([viewWith('StatTile')], config(), where())).toThrow(/no \*\.ts file/);
    });

    it('matches the real selector next to a commented-out one and ignores a commented class', () => {
      put('a.ts', `// selector: 'stat-tile'\n// export class Old {}\n${component('stat-tile', 'Real')}`);
      expect(resolveCustomBlocks([viewWith('StatTile')], config(), where()).StatTile.symbol).toBe('Real');
    });

    it('matches the normal decorator form', () => {
      put('a.ts', component('stat-tile', 'Normal'));
      expect(resolveCustomBlocks([viewWith('StatTile')], config(), where()).StatTile.symbol).toBe('Normal');
    });

    it('keeps the length and line breaks of the source and blanks comments and string bodies', () => {
      const source = "a('x'); // c\n/* d\ne */ `t ${'q' + `r`} u`; b";
      const masked = maskNonCode(source);
      expect(masked).toHaveLength(source.length);
      expect(masked.split('\n')).toHaveLength(source.split('\n').length);
      expect(masked).toBe("a(' ');     \n    \n     `                `; b");
    });
  });

  it('gives byte-identical generated output across two runs', () => {
    put('a.ts', component('stat-tile', 'A'));
    put('b.ts', component('callout', 'B'));
    const views = [viewWith('StatTile', 'Callout')];
    const generate = (): string => {
      const cfg = config();
      const customBlocks = resolveCustomBlocks(views, cfg, where());
      return JSON.stringify(buildGeneratedFiles([], [], { ...cfg, customBlocks }, views, []));
    };
    expect(generate()).toBe(generate());
  });

  it('feeds the page an import of the resolved component', () => {
    put('a.ts', component('stat-tile', 'StatTileComponent'));
    const views = [viewWith('StatTile')];
    const cfg = config();
    const files = buildGeneratedFiles([], [], { ...cfg, customBlocks: resolveCustomBlocks(views, cfg, where()) }, views, []);
    const page = files.find((f) => f.path === 'src/app/pages/home.component.ts');
    expect(page?.content).toContain("import { StatTileComponent } from '../blocks/a';");
  });
});
