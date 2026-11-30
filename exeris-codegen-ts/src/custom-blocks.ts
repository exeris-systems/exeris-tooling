/**
 * Convention resolution of `@View` CUSTOM blocks (ADR-111, obligations 14 and 15).
 *
 * A CUSTOM block emits the element its customType names. This module finds the component behind
 * that element by reading the consumer's block directory, so `customBlocks` is only an override.
 * It runs in the CLI before composition; `buildGeneratedFiles` receives the resolved map and reads
 * no file. The directory is only read, never written.
 */

import { existsSync, readdirSync, readFileSync, realpathSync, statSync } from 'node:fs';
import { isAbsolute, join, posix, relative, resolve, sep } from 'node:path';
import type { ComponentNodeMetadata, ViewMetadata } from './models/domain-model.js';
import type { GeneratorConfig } from './config.js';
import { customBlockSelector, type CustomBlockEntry } from './generators/angular/view-gen.js';

/** Where the run writes, which decides where the block directory is and what the import is relative to. */
export interface CustomBlockLocation {
  /** Absolute output directory (`outputPath` resolved against the working directory). */
  readonly outputPath: string;
  /** Absolute working directory. */
  readonly cwd: string;
}

/**
 * Code-unit order: independent of the host locale.
 *
 * @param a - the first string
 * @param b - the second string
 */
function byCodeUnit(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

/**
 * Every customType a CUSTOM block names, across all views, sorted and distinct.
 *
 * @param views - the views of the run
 */
export function customTypesOf(views: ReadonlyArray<ViewMetadata>): string[] {
  const found = new Set<string>();
  const visit = (node: ComponentNodeMetadata): void => {
    if (node.type === 'CUSTOM' && node.customType) found.add(node.customType);
    node.children.forEach(visit);
  };
  for (const view of views) {
    for (const region of view.regions) region.components.forEach(visit);
  }
  return [...found].sort(byCodeUnit);
}

/**
 * The app root: the output directory with the scaffold on, the working directory with it off.
 *
 * @param config - the scaffold switch
 * @param where - the output and working directories
 */
function appRootOf(config: Pick<GeneratorConfig, 'scaffold'>, where: CustomBlockLocation): string {
  return config.scaffold ? where.outputPath : where.cwd;
}

/**
 * The directory the emitted pages are written to.
 *
 * @param config - the scaffold switch
 * @param where - the output and working directories
 */
function pagesDirOf(config: Pick<GeneratorConfig, 'scaffold'>, where: CustomBlockLocation): string {
  return config.scaffold ? join(where.outputPath, 'src', 'app', 'pages') : join(where.outputPath, 'pages');
}

/**
 * Whether `candidate` is `root` or below it. A child named `..blocks` is inside; `..` and `../x` are not.
 *
 * @param root - the containing directory
 * @param candidate - the path to test
 */
export function isInside(root: string, candidate: string): boolean {
  const rel = relative(root, candidate);
  return rel === '' || (rel !== '..' && !rel.startsWith(`..${sep}`) && !isAbsolute(rel));
}

/**
 * The absolute block directory, refused when it leaves the app root: an absolute path, a `..`
 * segment that climbs out, or a symlink that resolves outside.
 *
 * @param dir - the configured `customBlocksDir`
 * @param appRoot - the absolute app root
 */
function blockDirectory(dir: string, appRoot: string): string {
  if (isAbsolute(dir)) {
    throw new Error(`customBlocksDir '${dir}' is an absolute path; it must be relative to the app root ${appRoot}`);
  }
  const resolved = resolve(appRoot, dir);
  if (!isInside(appRoot, resolved)) {
    throw new Error(`customBlocksDir '${dir}' leaves the app root ${appRoot}; it must stay inside it`);
  }
  if (existsSync(resolved) && existsSync(appRoot) && !isInside(realpathSync(appRoot), realpathSync(resolved))) {
    throw new Error(`customBlocksDir '${dir}' resolves outside the app root ${appRoot} through a symbolic link`);
  }
  return resolved;
}

/**
 * A `.ts` component file name: not a spec file.
 *
 * @param name - a directory entry name
 */
function isComponentFile(name: string): boolean {
  return name.endsWith('.ts') && !name.endsWith('.spec.ts');
}

/**
 * The `.ts` files directly in the directory, `*.spec.ts` excluded, in code-unit order of name.
 *
 * A regular file counts. A symbolic link counts when it resolves to a regular file inside
 * `realRoot` (the real path of the app root); a link to anything else, a link that does not
 * resolve, and a link that leaves the root are ignored, so the directory cannot pull a file in
 * from outside the app.
 *
 * @param directory - the absolute block directory
 * @param realRoot - the real path of the app root a symbolic link must stay inside
 */
function blockFiles(directory: string, realRoot: string): string[] {
  if (!existsSync(directory) || !statSync(directory).isDirectory()) return [];
  return readdirSync(directory, { withFileTypes: true })
    .filter((entry) => {
      if (!isComponentFile(entry.name)) return false;
      if (entry.isFile()) return true;
      if (!entry.isSymbolicLink()) return false;
      try {
        const target = realpathSync(join(directory, entry.name));
        return statSync(target).isFile() && isInside(realRoot, target);
      } catch {
        return false;
      }
    })
    .map((entry) => entry.name)
    .sort(byCodeUnit);
}

/**
 * A copy of `source`, the same length and with the same line breaks, in which every comment is
 * blanked and the body of every string and template literal is blanked between its quotes. What
 * is left is the code, so a pattern matched on it cannot match inside a comment or a string.
 * Regular-expression literals are not recognised.
 *
 * @param source - TypeScript source text
 */
export function maskNonCode(source: string): string {
  const n = source.length;
  const out = source.split('');
  const blank = (from: number, to: number): void => {
    for (let k = from; k < to; k++) if (out[k] !== '\n') out[k] = ' ';
  };
  const commentEnd = (i: number): number => {
    if (source[i] !== '/') return -1;
    if (source[i + 1] === '/') {
      const eol = source.indexOf('\n', i);
      return eol === -1 ? n : eol;
    }
    if (source[i + 1] === '*') {
      const close = source.indexOf('*/', i + 2);
      return close === -1 ? n : close + 2;
    }
    return -1;
  };
  // Index after the literal that opens at `start`; a template skips its `${ }` code as a unit.
  const literalEnd = (start: number): number => {
    const quote = source[start];
    let i = start + 1;
    while (i < n) {
      const c = source[i];
      if (c === '\\') {
        i += 2;
      } else if (quote === '`' && c === '$' && source[i + 1] === '{') {
        i = codeEnd(i + 2);
      } else if (c === quote) {
        return i + 1;
      } else if (quote !== '`' && c === '\n') {
        return i;
      } else {
        i++;
      }
    }
    return n;
  };
  // Index after the `}` that closes the `${` whose code starts at `start`.
  const codeEnd = (start: number): number => {
    let depth = 0;
    let i = start;
    while (i < n) {
      const c = source[i];
      const end = commentEnd(i);
      if (end !== -1) {
        i = end;
      } else if (c === "'" || c === '"' || c === '`') {
        i = literalEnd(i);
      } else if (c === '{') {
        depth++;
        i++;
      } else if (c === '}') {
        if (depth === 0) return i + 1;
        depth--;
        i++;
      } else {
        i++;
      }
    }
    return n;
  };

  let i = 0;
  while (i < n) {
    const c = source[i];
    const end = commentEnd(i);
    if (end !== -1) {
      blank(i, end);
      i = end;
    } else if (c === "'" || c === '"' || c === '`') {
      const after = literalEnd(i);
      blank(i + 1, source[after - 1] === c && after - 1 > i ? after - 1 : after);
      i = after;
    } else {
      i++;
    }
  }
  return out.join('');
}

/**
 * The first `export class` after a `selector` string literal equal to `selector`, looking at code
 * only: a literal in a comment, or inside another string, does not count. Undefined when no
 * literal matches, null when one matches and no exported class follows it. Case-exact.
 *
 * @param source - the file's text
 * @param selector - the selector the page emits
 */
function componentOf(source: string, selector: string): string | undefined | null {
  const code = maskNonCode(source);
  const literal = /\bselector\s*:\s*(['"`])/g;
  for (let match = literal.exec(code); match !== null; match = literal.exec(code)) {
    const quote = match[1];
    const open = match.index + match[0].length - 1;
    const close = code.indexOf(quote, open + 1);
    if (close === -1) continue;
    const body = source.slice(open + 1, close);
    if (body !== selector) continue;
    const exported = /\bexport\s+(?:default\s+)?(?:abstract\s+)?class\s+([A-Za-z_$][A-Za-z0-9_$]*)/g;
    exported.lastIndex = close + 1;
    const klass = exported.exec(code);
    return klass === null ? null : klass[1];
  }
  return undefined;
}

/**
 * The CUSTOM block components of a run: `config.customBlocks` plus one entry for each customType a
 * view uses that has none, resolved from `config.customBlocksDir`. An entry in `customBlocks` wins
 * and its customType is not looked up. Entries are keyed in code-unit order.
 *
 * Case is exact: a selector `Stat-Tile` does not match `stat-tile`, and file names are never
 * case-folded. On a case-insensitive file system two files that differ only by case cannot both
 * exist; where both do, each is read, and two matches fail the run like any other duplicate.
 *
 * A regular `.ts` file in the directory is read; so is a symbolic link to a regular file whose real
 * path is inside the app root. Any other link is ignored.
 *
 * Only code counts: a `selector` literal inside a comment or inside another string is not a match.
 *
 * @param views - the views of the run
 * @param config - `customBlocks`, `customBlocksDir` and the scaffold switch
 * @param where - the output and working directories
 * @returns the override entries plus one entry per resolved customType
 * @throws Error naming the customType, the expected selector, the directory and the files that
 *   matched, when a customType has no entry and no file, or more than one file, declares its selector
 */
export function resolveCustomBlocks(
  views: ReadonlyArray<ViewMetadata>,
  config: Pick<GeneratorConfig, 'customBlocks' | 'customBlocksDir' | 'scaffold'>,
  where: CustomBlockLocation,
): Record<string, CustomBlockEntry> {
  const overrides = config.customBlocks ?? {};
  const missing = customTypesOf(views).filter((t) => !Object.hasOwn(overrides, t));
  const resolved: Record<string, CustomBlockEntry> = { ...overrides };
  if (missing.length === 0) return resolved;

  const appRoot = appRootOf(config, where);
  const directory = blockDirectory(config.customBlocksDir ?? 'src/app/blocks', appRoot);
  const pagesDir = pagesDirOf(config, where);
  const realRoot = existsSync(appRoot) ? realpathSync(appRoot) : appRoot;
  const files = blockFiles(directory, realRoot).map((name) => ({ name, source: readFileSync(join(directory, name), 'utf-8') }));

  for (const customType of missing) {
    const selector = customBlockSelector(customType);
    const matches = files.flatMap(({ name, source }) => {
      const symbol = componentOf(source, selector);
      return symbol === undefined ? [] : [{ name, symbol }];
    });
    const looked = `${directory}${sep}`;
    if (matches.length === 0) {
      throw new Error(
        `CUSTOM block customType '${customType}' has no customBlocks entry, and no *.ts file directly in ` +
          `${looked} declares the selector '${selector}'` +
          (files.length === 0 ? ' (the directory has no component files or does not exist)' : '') +
          `; add the component there, or set customBlocksDir, or add a customBlocks entry`,
      );
    }
    if (matches.length > 1) {
      throw new Error(
        `CUSTOM block customType '${customType}' (selector '${selector}') matches ${matches.length} files ` +
          `in ${looked}: ${matches.map((m) => m.name).join(', ')}; keep one, or add a customBlocks entry`,
      );
    }
    const [match] = matches;
    if (match.symbol === null) {
      throw new Error(
        `CUSTOM block customType '${customType}': ${match.name} in ${looked} declares the selector ` +
          `'${selector}' and no exported class follows it`,
      );
    }
    const target = join(directory, match.name).slice(0, -'.ts'.length);
    let specifier = relative(pagesDir, target).split(sep).join(posix.sep);
    if (!specifier.startsWith('.')) specifier = `./${specifier}`;
    resolved[customType] = { import: specifier, symbol: match.symbol };
  }

  return Object.fromEntries(Object.entries(resolved).sort(([a], [b]) => byCodeUnit(a, b)));
}
